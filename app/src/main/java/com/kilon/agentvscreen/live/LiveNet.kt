package com.kilon.agentvscreen.live

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.VScreenRemoteDisplay
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.quiet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** How this phone gets to a vendor: as this app, or as the shell ([com.kilon.agentvscreen.core.Egress]). */
enum class LiveWay { DIRECT, SHELL }

/** One [way] to one vendor's [hosts]. Everything a vendor sends over the network goes through this. */
class LiveRoute internal constructor(val way: LiveWay, private val hosts: List<String>) {
    fun open(url: String): HttpsURLConnection {
        val u = URL(url)
        if (way == LiveWay.DIRECT) return u.openConnection() as HttpsURLConnection
        val port = VScreenRemoteDisplay.egressProxy(hosts).getOrElse { throw noShell(it) }
        return u.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))) as HttpsURLConnection
    }

    /** What the other side is told about where we are: nothing about the loopback address, which is ours alone. */
    fun offer(sdp: String): String = if (way == LiveWay.DIRECT) sdp else withoutLoopback(sdp)

    /** The other side's WebRTC answer with every address in it reached by this way. */
    fun answer(sdp: String): String =
        if (way == LiveWay.DIRECT) sdp
        else relayed(sdp) { udp, ip, port -> VScreenRemoteDisplay.egressForward(udp, ip, port).onFailure { AppLogger.warning("Live", "forward: ${it.message}") }.getOrNull() }

    private fun noShell(e: Throwable): LiveFault {
        AppLogger.warning("Live", "no way out as shell: ${e.message}")
        return LiveFault(LiveFault.Kind.NETWORK, "shell")
    }
}

/**
 * Which way a vendor is reached (ADR-013). A VPN sorts traffic by app, and users take this app out of theirs because the
 * built-in Tailscale breaks inside one. The shell usually stays in, so when a VPN is on that leaves this app out, a
 * vendor is reached as the shell first. Nothing here changes the user's VPN or goes around it.
 */
object LiveNet {
    /** NONE is on; one is on and this app is in it ([IN]), or left out of it ([OUT]). */
    enum class Vpn { NONE, IN, OUT }

    sealed interface State {
        data object Unknown : State
        data object Checking : State
        data class Good(val way: LiveWay, val vpn: Vpn) : State
        data class Bad(val fault: LiveFault, val vpn: Vpn) : State
    }

    private val _state = MutableStateFlow<State>(State.Unknown)
    val state = _state.asStateFlow()
    /** The networks and the vendor the last good answer is for. */
    @Volatile private var goodFor: String? = null
    private val lock = Any()
    @Volatile private var checkedAt = 0L
    private const val HEAD_START_MS = 8_000L
    private const val WARM_MS = 60_000L

    @Suppress("DEPRECATION") // the one list that also names a VPN this app is not in
    private fun vpns(cm: ConnectivityManager) = cm.allNetworks.filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }

    private fun manager(ctx: Context) = ctx.applicationContext.getSystemService(ConnectivityManager::class.java)

    fun vpn(ctx: Context): Vpn = runCatching {
        val cm = manager(ctx)
        val on = vpns(cm)
        when { on.isEmpty() -> Vpn.NONE; cm.activeNetwork in on -> Vpn.IN; else -> Vpn.OUT }
    }.getOrDefault(Vpn.NONE)

    private fun networks(ctx: Context, p: LiveProvider): String = runCatching {
        val cm = manager(ctx)
        "${p.id} ${cm.activeNetwork} ${vpns(cm)}"
    }.getOrDefault(p.id)

    /**
     * In which order to try. With no VPN to be seen the shell still gets a turn: a transparent proxy on a rooted phone
     * sorts by app as well, and shows up nowhere. Inside a VPN it gets none: it might be the one that is left out.
     */
    internal fun ways(vpn: Vpn): List<LiveWay> = when (vpn) {
        Vpn.OUT -> listOf(LiveWay.SHELL, LiveWay.DIRECT)
        Vpn.NONE -> listOf(LiveWay.DIRECT, LiveWay.SHELL)
        Vpn.IN -> listOf(LiveWay.DIRECT)
    }

    /** Of two failures the one that says more: a vendor that answered "not from there" was at least reached. */
    internal fun telling(a: LiveFault?, b: LiveFault): LiveFault = if (a == null || a.kind == LiveFault.Kind.NETWORK && b.kind != LiveFault.Kind.NETWORK) b else a

    /** The way to [p] that works on the networks as they are, tried out when they changed. Blocks; throws [LiveFault]. */
    fun route(ctx: Context, p: LiveProvider, again: Boolean = false): LiveRoute = synchronized(lock) {
        val now = networks(ctx, p)
        val known = _state.value
        if (!again && known is State.Good && goodFor == now) return LiveRoute(known.way, p.hosts)
        _state.value = State.Checking
        val vpn = vpn(ctx)
        val t0 = Clock.monoMs()
        val (way, fault) = firstGood(ways(vpn), HEAD_START_MS) { w -> p.check(LiveRoute(w, p.hosts)) }
        AppLogger.info("Live", "${p.id} ${if (way != null) "reached: $way" else "not reached: ${fault?.message}"} (vpn $vpn, ${Clock.monoMs() - t0} ms)")
        if (way == null) {
            _state.value = State.Bad(fault!!, vpn)
            throw fault
        }
        goodFor = now
        checkedAt = Clock.monoMs()
        _state.value = State.Good(way, vpn)
        LiveRoute(way, p.hosts)
    }

    /**
     * The user is about to need [p]: have the way known and a connection standing. On a slow proxy node the TLS handshake
     * alone takes seconds, and those can pass before they have tapped or typed.
     */
    fun prepare(ctx: Context, p: LiveProvider) {
        if (_state.value == State.Checking || Clock.monoMs() - checkedAt < WARM_MS) return
        checkedAt = Clock.monoMs()
        Thread({
            // A way already known is only used here, not judged: whatever is wrong with it shows when it is needed.
            val known = _state.value is State.Good
            quiet("live-warm") { p.warm(ctx) }
            quiet("live-prepare") { runCatching { route(ctx, p).also { if (known) p.check(it) } } }
        }, "vscreen-live-prepare").apply { isDaemon = true }.start()
    }

    /**
     * Try [ways] in order, the next one when the one before fails or has not answered within [headStartMs]; the first that
     * works wins. Without one, the failure that says most.
     */
    internal fun firstGood(ways: List<LiveWay>, headStartMs: Long, check: (LiveWay) -> Unit): Pair<LiveWay?, LiveFault?> {
        val answers = LinkedBlockingQueue<Pair<LiveWay, LiveFault?>>()
        var next = 0; var open = 0
        var worst: LiveFault? = null
        fun begin() {
            val w = ways[next++]
            open++
            Thread({
                val f = try { check(w); null } catch (e: LiveFault) { e } catch (e: Exception) { LiveFault(LiveFault.Kind.NETWORK, e.javaClass.simpleName) }
                answers.put(w to f)
            }, "vscreen-live-check").apply { isDaemon = true }.start()
        }
        begin()
        while (open > 0) {
            val a = if (next < ways.size) answers.poll(headStartMs, TimeUnit.MILLISECONDS) else answers.take()
            if (a == null) { begin(); continue }
            open--
            val f = a.second ?: return a.first to null
            worst = telling(worst, f)
            if (next < ways.size) begin()
        }
        return null to worst
    }

    /** The way that worked no longer does: try again next time. */
    fun forget() { goodFor = null; checkedAt = 0L; _state.value = State.Unknown }

    /** Nothing needs the shell's way out any more. */
    fun release() = quiet("egress-close") { VScreenRemoteDisplay.egressClose() }
}

private val LOOPBACK = setOf("127.0.0.1", "::1")
private const val CANDIDATE = "a=candidate:"

internal fun withoutLoopback(sdp: String): String =
    sdp.split("\r\n").filterNot { it.startsWith(CANDIDATE) && it.split(' ').getOrNull(4) in LOOPBACK }.joinToString("\r\n")

/**
 * [sdp] with every candidate's address replaced by a loopback port that stands for it ([forward]: UDP or not, address,
 * port); one that has none is left out. WebRTC then talks to the relay as if it were the other side: what it checks
 * (the ICE password, the DTLS fingerprint) is not tied to an address.
 */
internal fun relayed(sdp: String, forward: (Boolean, String, Int) -> Int?): String {
    val known = HashMap<Triple<Boolean, String, Int>, Int?>()
    return sdp.split("\r\n").mapNotNull { line ->
        if (!line.startsWith(CANDIDATE)) return@mapNotNull line
        // foundation component transport priority address port "typ" type …
        val w = line.split(' ').toMutableList()
        val port = w.getOrNull(5)?.toIntOrNull() ?: return@mapNotNull null
        val udp = w[2].equals("udp", ignoreCase = true)
        val here = known.getOrPut(Triple(udp, w[4], port)) { forward(udp, w[4], port) } ?: return@mapNotNull null
        w[4] = "127.0.0.1"; w[5] = here.toString()
        w.joinToString(" ")
    }.joinToString("\r\n")
}
