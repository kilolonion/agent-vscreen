package com.kilon.agentvscreen.host

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.SystemClock
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.api.ApiServer
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.core.LoopWatchdog
import com.kilon.agentvscreen.core.Net
import com.kilon.agentvscreen.core.Nets
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * Answers the one question the CLI asks a whole local network: "the phone of this token, where are you?" (ADR-019). A
 * computer has nothing but curl for it, so the question is a TFTP read request to a multicast group. Only a signed
 * question is answered; to anyone else the phone is not there. The answer is a hint, and the CLI verifies the address
 * before it sends a command.
 *
 * The socket listens while the local network is open and the service runs. Wi-Fi chips drop multicast to save power,
 * most surely with the screen off; the lock against that costs power for every packet of the network, so it is held for a
 * few minutes after a change of address only, and longer where the user is about to connect a computer.
 */
internal object LanFinder {
    /** In the range for local use of RFC 2365. */
    const val GROUP = "239.255.76.86"
    const val PORT = 18766
    private const val MOVED_MS = 3 * 60_000L
    private const val PAGE_MS = 10 * 60_000L
    private const val LOOK_MS = 15_000
    private const val TAG = "LanFinder"
    private val WIRED = listOf("eth", "usb", "rndis", "ncm", "bt")

    @Volatile private var loop: LoopWatchdog.Handle? = null
    @Volatile private var lockUntil = 0L
    /** How often it was asked and answered: what diagnostics show. */
    @Volatile var asked = 0; private set
    @Volatile var answered = 0; private set
    @Volatile var listening: List<String> = emptyList(); private set

    /** Called every second while the service runs: listens when there is something to listen in. */
    fun tick(ctx: Context) {
        if (loop?.alive == true || Net.LAN !in ApiConfig.nets) return
        loop = LoopWatchdog.process.startLoop(name = "vscreen-lan-finder", critical = false, shouldRun = { Net.LAN in ApiConfig.nets }) { c -> listen(ctx.applicationContext, c) }
    }

    /** The user is about to connect a computer. */
    fun expect() = hold(PAGE_MS)
    private fun hold(ms: Long) { lockUntil = maxOf(lockUntil, SystemClock.elapsedRealtime() + ms) }

    @SuppressLint("WifiManagerLeak") // the application's context
    private fun listen(ctx: Context, c: LoopWatchdog.LoopContext) {
        val lock = quiet("LanFinder:lock") { ctx.getSystemService(WifiManager::class.java)?.createMulticastLock("avs-lan-finder")?.apply { setReferenceCounted(false) } }
        val group = InetSocketAddress(InetAddress.getByName(GROUP), PORT)
        var joined = emptyMap<String, NetworkInterface>()
        MulticastSocket(null as java.net.SocketAddress?).use { s ->
            s.reuseAddress = true; s.bind(InetSocketAddress(PORT)); s.soTimeout = LOOK_MS
            val buf = ByteArray(600)
            var looked = -LOOK_MS.toLong(); var wifi = false
            try {
                while (c.active && Net.LAN in ApiConfig.nets) {
                    c.beat()
                    val since = SystemClock.elapsedRealtime()
                    val now = if (since - looked >= LOOK_MS) { looked = since; Nets.find(setOf(Net.LAN)).associate { it.host to it.iface } } else null
                    if (now != null && now.keys != joined.keys) {
                        joined.values.distinctBy { it.name }.forEach { i -> quiet("LanFinder:leave") { s.leaveGroup(group, i) } }
                        joined = now.entries.mapNotNull { (host, name) -> runCatching { NetworkInterface.getByName(name) }.getOrNull()?.let { host to it } }.toMap()
                        val heard = joined.values.distinctBy { it.name }.filter { i -> runCatching { s.joinGroup(group, i) }.onFailure { AppLogger.info(TAG, "cannot listen on ${i.name}: ${it.message}") }.isSuccess }
                        listening = joined.keys.toList()
                        Ways.note(listening)
                        // Only Wi-Fi drops anything.
                        wifi = heard.any { i -> WIRED.none { i.name.startsWith(it) } }
                        hold(MOVED_MS)
                    }
                    val hold = wifi && since < lockUntil
                    if (lock != null && lock.isHeld != hold) quiet("LanFinder:lock") { if (hold) lock.acquire() else lock.release() }
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                    val name = request(p.data, p.length) ?: continue
                    asked++
                    val from = p.address ?: continue
                    if (!Nets.peerOk(Net.LAN, from) || !allowed(from)) continue
                    val (host, iface) = joined.entries.firstOrNull { (_, i) -> sameSubnet(i, from) }?.toPair() ?: continue
                    val say = answer(name, System.currentTimeMillis() / 1000, Tokens.list.value.filter { !it.publicOnly && !it.revoked && !it.expired && it.key.isNotEmpty() }.map { it.key },
                        "${Net.LAN.scheme}://$host:${HostService.server?.boundPort?.takeIf { it > 0 } ?: ApiConfig.port}") ?: continue
                    runCatching { reply(ctx, host, iface, p, say) }.onSuccess { answered++ }.onFailure { AppLogger.info(TAG, "could not answer: ${it.message}") }
                }
            } finally {
                listening = emptyList()
                if (lock?.isHeld == true) quiet("LanFinder:lock") { lock.release() }
            }
        }
    }

    /** From the address it names, by the network that address is in: with a VPN on, the phone would send it there instead. */
    private fun reply(ctx: Context, host: String, iface: NetworkInterface, to: DatagramPacket, say: ByteArray) = DatagramSocket(InetSocketAddress(InetAddress.getByName(host), 0)).use { out ->
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        quiet("LanFinder:network") { cm?.allNetworks?.firstOrNull { cm.getLinkProperties(it)?.interfaceName == iface.name }?.bindSocket(out) }
        out.send(DatagramPacket(say, say.size, to.address, to.port))
    }

    /** The user's list of devices that may connect holds here too. */
    private fun allowed(from: InetAddress) = ApiConfig.tailnetPeers.let { it.isEmpty() || from.hostAddress in it }
    private fun sameSubnet(i: NetworkInterface, a: InetAddress): Boolean = i.interfaceAddresses.any { m ->
        val own = m.address?.address ?: return@any false; val its = a.address
        own.size == its.size && (0 until m.networkPrefixLength.toInt().coerceIn(0, own.size * 8)).all { b -> (own[b / 8].toInt() xor its[b / 8].toInt()) shr (7 - b % 8) and 1 == 0 }
    }

    /** The file name in a TFTP read request: opcode 1, the name, 0, the mode, 0. Null for anything else. */
    fun request(d: ByteArray, length: Int): String? {
        if (length < 6 || d[0].toInt() != 0 || d[1].toInt() != 1) return null
        val end = (2 until length).firstOrNull { d[it].toInt() == 0 } ?: return null
        return String(d, 2, end - 2, Charsets.US_ASCII)
    }

    /**
     * What to say to [name] = `avs1.<time>.<nonce>.<sign>`, sign = sha256hex(K \n time \n nonce \n find \n K): a TFTP data
     * packet with a proof over the address, then the address. Null when no token of this phone ([keys]) signed it, or long ago.
     */
    fun answer(name: String, now: Long, keys: List<String>, url: String): ByteArray? {
        val p = name.split('.').takeIf { it.size == 4 && it[0] == "avs1" } ?: return null
        val at = p[1].toLongOrNull() ?: return null
        if (Math.abs(now - at) > ApiServer.SKEW_S || p[2].length !in 16..64 || !p[2].all { it.isLetterOrDigit() }) return null
        val k = keys.firstOrNull { ApiServer.constTimeEq(p[3].lowercase(), Tokens.sha256("$it\n${p[1]}\n${p[2]}\nfind\n$it")) } ?: return null
        return byteArrayOf(0, 3, 0, 1) + "${Tokens.sha256("$k\n${p[2]}\nfound\n$url\n$k")} $url\n".toByteArray(Charsets.US_ASCII)
    }
}
