package com.kilon.agentvscreen.core

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A private network other devices may reach this phone over, each opened by the user. The built-in Tailscale node is not
 * one of them: it is a process of ours that forwards to this phone. [bit] and [key] cross the Binder and the Gate's preface.
 */
internal enum class Net(val key: String, val bit: Int, val title: String) {
    /** The system's: its app, or a kernel tailscaled. */
    TAILSCALE("tailscale", 1, "Tailscale"),
    EASYTIER("easytier", 2, "EasyTier"),
    /** Wi-Fi, cable or this phone's own hotspot. The only one that does not encrypt: see [encrypted]. */
    LAN("lan", 4, "LAN");

    /** Whether the network itself keeps others from reading along. On one that does not, no token is ever sent or taken. */
    val encrypted: Boolean get() = this != LAN

    companion object {
        fun of(key: String?): Net? = entries.firstOrNull { it.key == key }
        fun of(bits: Int): Set<Net> = entries.filterTo(LinkedHashSet()) { bits and it.bit != 0 }
        fun bits(nets: Set<Net>): Int = nets.fold(0) { a, n -> a or n.bit }
    }
}

/** Which addresses of this phone belong to which [Net], and who may come in over it. One rule for the Gate and the app. */
internal object Nets {
    /** An address of this phone in [net]; [ifIndex] changes when its interface is built anew with the same address. */
    data class At(val net: Net, val address: InetAddress, val ifIndex: Int, val prefix: Int = 32, val iface: String = "") {
        val host: String get() = address.hostAddress.orEmpty()
    }

    /** A network interface, as far as the rules ask. */
    class Link(val name: String, val index: Int, val addresses: List<Pair<InetAddress, Int>>, val up: Boolean = true, val loopback: Boolean = false, val pointToPoint: Boolean = false)

    fun links(): List<Link> = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty().mapNotNull { n ->
        runCatching { Link(n.name.orEmpty(), n.index, n.interfaceAddresses.mapNotNull { a -> a?.address?.let { it to a.networkPrefixLength.toInt() } }, n.isUp, n.isLoopback, n.isPointToPoint) }.getOrNull()
    }

    fun find(want: Set<Net>, links: List<Link> = links(), privileged: Boolean = RootMain.isRootOrShell(android.os.Process.myUid())): List<At> {
        val live = links.filter { it.up && !it.loopback }
        return want.flatMap { net -> when (net) {
            Net.TAILSCALE -> listOfNotNull(live.filter { it.name.startsWith("tun") }.firstNotNullOfOrNull { l -> l.addresses.firstOrNull { isTailnet(it.first) }?.let { at(net, l, it) } }
                ?: if (privileged) kernelTailnet(live) else null)
            Net.EASYTIER -> live.filter { TUNNEL.containsMatchIn(it.name) }.flatMap { l -> l.addresses.filter { isPrivate(it.first) }.map { at(net, l, it) } }
            Net.LAN -> live.filter { LOCAL.containsMatchIn(it.name) }.flatMap { l -> l.addresses.filter { isPrivate(it.first) }.map { at(net, l, it) } }
        } }.distinctBy { it.address }
    }
    private fun at(net: Net, l: Link, a: Pair<InetAddress, Int>) = At(net, a.first, l.index, a.second, l.name)

    /** A native tailscaled has no VpnService. Only its exact device counts, with one address that no other link has. */
    private fun kernelTailnet(live: List<Link>): At? {
        val l = live.singleOrNull { it.name == "tailscale0" }?.takeIf { it.index > 0 && it.pointToPoint } ?: return null
        val a = l.addresses.singleOrNull { isTailnet(it.first) } ?: return null
        // A socket binds an address, not an interface.
        return if (live.any { o -> o !== l && o.addresses.any { it.first == a.first } }) null else at(Net.TAILSCALE, l, a)
    }

    /**
     * Whether a caller at [peer] can have come over [at]. A packet for a tunnel's address is also taken when it arrives by
     * Wi-Fi, so on a virtual network only its own subnet counts.
     */
    fun peerOk(at: At, peer: InetAddress?): Boolean = when (at.net) {
        Net.TAILSCALE -> isTailnet(peer)
        Net.EASYTIER -> isPrivate(peer) && sameSubnet(at, peer!!)
        Net.LAN -> isPrivate(peer)
    }
    /** What is left of [peerOk] to check behind the Gate, which has checked the subnet or found EasyTier's own relay ([NetRelay]). */
    fun peerKind(net: Net, peer: InetAddress?): Boolean = if (net == Net.TAILSCALE) isTailnet(peer) else isPrivate(peer) || net == Net.EASYTIER && peer?.isLoopbackAddress == true
    /** [text] as a private IPv4 address, written in full; null when it is anything else (a name is not looked up). */
    fun privateIp(text: String): String? = text.trim().takeIf { t -> t.split('.').let { p -> p.size == 4 && p.all { it.length in 1..3 && it.all(Char::isDigit) && it.toInt() < 256 } } }
        ?.takeIf { isPrivate(InetAddress.getByName(it)) }

    /** Tailscale hands out 100.64.0.0/10. Carriers do too, on the mobile interface, which no rule here names. */
    fun isTailnet(a: InetAddress?): Boolean = (a as? Inet4Address)?.address?.let { (it[0].toInt() and 0xff) == 100 && (it[1].toInt() and 0xc0) == 64 } == true
    /** 10/8, 172.16/12, 192.168/16. */
    fun isPrivate(a: InetAddress?): Boolean = a is Inet4Address && a.isSiteLocalAddress
    private fun sameSubnet(at: At, peer: InetAddress): Boolean {
        fun n(a: InetAddress) = a.address.fold(0) { v, b -> (v shl 8) or (b.toInt() and 0xff) }
        // Some tunnels carry a bare /32; then the usual /24 is meant.
        val bits = at.prefix.takeIf { it in 8..30 } ?: 24
        return (n(at.address) xor n(peer)) ushr (32 - bits) == 0
    }

    /** VpnService names its interface tunN; an easytier-core with root may have a name of its own. */
    private val TUNNEL = Regex("^(tun|et_|easytier)")
    /** Wi-Fi, this phone's hotspot, cable, USB and Bluetooth sharing. Never the mobile network. */
    private val LOCAL = Regex("^(s?wlan|softap|wifi_br|ap_br|ap\\d|br\\d|eth\\d|usb\\d|rndis\\d|ncm\\d|bt-pan)")
}

/**
 * The sockets on this phone's addresses in the networks that are open: one for each, bound again when an address comes,
 * goes or moves to a new interface. Owned by the Gate, or by the app where there is no Gate.
 */
internal class NetListeners(
    private val watchdog: LoopWatchdog,
    /** Its loops are named after it. A loop stops another of the same name, so no other loop of the owner may start with it. */
    private val name: String,
    private val find: (Set<Net>) -> List<Nets.At>,
    private val everyMs: Long,
    private val log: (String) -> Unit,
    private val accepted: (Socket, Nets.At) -> Unit,
) {
    internal class Bound(val at: Nets.At, val port: Int, val socket: ServerSocket, val loopName: String) {
        @Volatile var loop: LoopWatchdog.Handle? = null
        val alive: Boolean get() = !socket.isClosed && loop?.alive == true
    }

    private val lock = Any()
    @Volatile private var nets: Set<Net> = emptySet()
    private var ports: List<Int> = emptyList()
    private var watch: LoopWatchdog.Handle? = null
    private val wake = ReentrantLock()
    private val woken = wake.newCondition()
    /** A loop takes the place of one with the same name, so each has one of its own. */
    private val names = HashSet<String>()
    @Volatile var bound: List<Bound> = emptyList(); private set

    /** Listen in [open] on the first of [on] that is free, from now on; nothing open stops it. Returns where it listens. */
    fun set(open: Set<Net>, on: List<Int>): List<Bound> = synchronized(lock) {
        nets = open; ports = on.filter { it in 1..65535 }.distinct()
        if (nets.isEmpty() || ports.isEmpty()) { stop(); return@synchronized bound }
        sync()
        if (watch?.alive != true) watch = watchdog.startLoop(name = "$name-watch", critical = false, shouldRun = { nets.isNotEmpty() }) { ctx ->
            while (ctx.active) {
                ctx.beat()
                wake.withLock { if (nets.isNotEmpty()) woken.await(everyMs.coerceAtLeast(50L), TimeUnit.MILLISECONDS) }
                synchronized(lock) { if (nets.isNotEmpty()) sync() }
            }
        }
        bound
    }

    fun stop() = synchronized(lock) {
        nets = emptySet()
        watch?.stop(); watch = null
        nudge()
        bound.forEach(::close); bound = emptyList()
    }

    private fun nudge() = wake.withLock { woken.signalAll() }
    private fun close(b: Bound) { names -= b.loopName; b.loop?.stop(); runCatching { b.socket.close() } }

    private fun sync() {
        val want = runCatching { find(nets) }.getOrDefault(emptyList())
        val (keep, gone) = bound.partition { b -> b.alive && b.at in want && b.port in ports }
        gone.forEach(::close)
        bound = keep + want.filter { at -> keep.none { it.at == at } }.mapNotNull(::open)
    }

    private fun open(at: Nets.At): Bound? {
        var why: String? = null
        for (p in ports) {
            val ss = ServerSocket()
            try { ss.reuseAddress = true; ss.bind(InetSocketAddress(at.address, p), 50) } catch (e: Exception) { runCatching { ss.close() }; why = e.message; continue }
            val b = Bound(at, p, ss, generateSequence(1) { it + 1 }.map { "$name-${at.net.key}-$it" }.first { names.add(it) })
            b.loop = watchdog.startLoop(name = b.loopName, critical = false, shouldRun = { !ss.isClosed }) { ctx -> accept(ss, at, ctx) }
            log("listening on ${at.host}:$p (${at.net.key}, interface ${at.ifIndex})")
            return b
        }
        log("cannot listen on ${at.host}:${ports.joinToString("/")} (${at.net.key}): $why")
        return null
    }

    private fun accept(ss: ServerSocket, at: Nets.At, ctx: LoopWatchdog.LoopContext) {
        ctx.beat()
        while (!ss.isClosed && ctx.active) {
            val s = try { ss.accept() } catch (_: SocketException) { runCatching { ss.close() }; nudge(); return } catch (_: Exception) { continue }
            ctx.beat()
            accepted(s, at)
        }
    }
}
