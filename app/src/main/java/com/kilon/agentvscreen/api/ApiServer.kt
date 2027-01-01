package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.VScreenRemoteDisplay
import com.kilon.agentvscreen.core.techMessage
import android.os.IBinder
import com.kilon.agentvscreen.cmd.RunBook
import com.kilon.agentvscreen.cmd.collectedAsk
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.trPair
import com.kilon.agentvscreen.tr

import android.content.Context
import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.cmd.NativeOffloadRequest
import com.kilon.agentvscreen.cmd.NativeOffloadResult
import com.kilon.agentvscreen.cmd.ShotStore
import com.kilon.agentvscreen.cmd.VScreenOffloadHandler
import com.kilon.agentvscreen.host.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import com.kilon.agentvscreen.cmd.Call
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.host.quiet

/**
 * The one door every agent comes through: a small HTTP server on 127.0.0.1 (and, when the user turns it on, on this
 * phone's tailnet address — never on Wi-Fi or mobile interfaces).
 *
 *   GET  /v2/ping            no token  — is it running, which version, the phone's time
 *   GET  /v2/ready           token     — passive readiness; no wake or screen access
 *   GET  /v2/help            no token  — the full command reference (same text as `vscreen help all`)
 *   GET  /v2/codes           no token  — every result code and what to do next
 *   GET  /cli                no token  — the `vscreen` shell client (first install; updates come signed from /v2/cli)
 *   POST /v2/run             token     — run one command; JSON reply with the typed result (see [envelope])
 *   GET  /v2/shot/<name>     token     — a picture a command referenced
 *   GET  /v2/events          token     — events posted by kept watches (?session=&wait=30s&again=1)
 *   POST /mcp                token     — Model Context Protocol (streamable HTTP)
 *   /v1/run, /v1/shot, /v1/events      — the 1.1 forms, kept for one more version
 *
 * 1.2 hardening: bounded worker pool and connection cap, limits and deadlines on request size and arrival, chunked
 * bodies, per-agent tokens with scopes, signed requests (the token does not travel), replay protection, lockout of
 * a remote caller that keeps failing, cancellation when the caller disconnects, at-most-once execution per request
 * id, and an audit line for every command. Requests that carry a browser Origin, or a Host that is not this phone,
 * are refused, so a web page cannot drive the phone.
 */
class ApiServer(private val ctx: Context) {
    fun ctxFiles(): Context = ctx
    private val TAG = "ApiServer"
    private val handler = VScreenOffloadHandler(ctx)
    private val pool = ThreadPoolExecutor(4, MAX_CONN, 30, TimeUnit.SECONDS, SynchronousQueue()) { r -> Thread(r, "vscreen-http").apply { isDaemon = true } }
    internal val admission = HttpAdmission()
    private val listenerBudget = admission.Listener(MAX_CONN)
    /** Connections turned away because every worker was busy. */
    @Volatile var refused = 0L; private set
    /** Silent connections closed to make room for a new one. */
    @Volatile var evicted = 0L; private set
    /** Connections whose request has not fully arrived yet, oldest first. */
    private val reading = java.util.LinkedHashMap<Socket, Long>()
    internal val commandHandler: VScreenOffloadHandler get() = handler
    @Volatile private var server: ServerSocket? = null

    init {
        // Kept watches come back after an app restart (their conditions are evaluated by the command layer).
        com.kilon.agentvscreen.core.VScreenRules.hostFactory = { cond -> with(com.kilon.agentvscreen.cmd.KeepHosts) { handler.host(cond) } }
        quiet("keeps-restore") { com.kilon.agentvscreen.core.VScreenRules.restore() }
    }
    @Volatile var lastError: String? = null; private set
    /** 1.1.7: the port is held by some other program (the home page then offers another port). */
    @Volatile var portBusy = false; private set
    @Volatile var requests = 0L; private set
    @Volatile var lastClient: String? = null; private set
    @Volatile var lastCaller: String? = null; private set

    val running: Boolean get() = server?.isClosed == false
    @Volatile var starting = false; private set

    /** 1.2: the extra socket on this phone's Tailscale address (null: off, or no tailnet address now). */
    internal enum class TailOwner { OFF, APP, GATE }
    @Volatile private var tailOwner: TailOwner = TailOwner.OFF
    @Volatile private var tailServer: ServerSocket? = null
    @Volatile var tailAddress: String? = null; private set
    @Volatile var tailBoundPort: Int = 0; private set
    @Volatile private var tailNetworkHandle: Long = 0L
    @Volatile private var gateTailSecret: String = ""
    private val tailGen = AtomicInteger(0)
    private val tailWatchLock = java.util.concurrent.locks.ReentrantLock()
    private val tailWatchCond = tailWatchLock.newCondition()
    @Volatile private var acceptHandle: com.kilon.agentvscreen.core.LoopWatchdog.Handle? = null
    @Volatile private var tailAcceptHandle: com.kilon.agentvscreen.core.LoopWatchdog.Handle? = null
    @Volatile private var tailWatchHandle: com.kilon.agentvscreen.core.LoopWatchdog.Handle? = null
    internal var tailnetEndpointProvider: (() -> TailnetEndpoint?)? = null
    internal var gateTailStatusProvider: (() -> Pair<String?, Int>?)? = null
    internal var tailWatchIntervalMs: Long = 20_000L
    @Volatile private var startingTailnet = false

    /** Called when [lastError] / listening changes (the notification shows it). */
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile private var retry: Thread? = null
    @Volatile var bindFailures = 0; private set

    /**
     * 1.4.0-beta15 (rainbow: the service retried a taken port 51 times and nothing could be tested; "what if it is some
     * other service on my phone"). The port the user set is the one agents are told, not one the service must win: when
     * something else holds it (another app, a clone of this app in a parallel space, an old process of ours), the
     * service takes the next free port of [ApiConfig.PORT_SPAN] at once. The CLI and the Operit package look along the
     * same span and accept only the instance that proves it holds their token (`/v2/ping?me=&n=`), and the built-in
     * Tailscale node keeps answering on the set port and forwards to wherever the service is. Nobody is killed.
     */
    fun start(port: Int) {
        if (com.kilon.agentvscreen.host.ThermalGuard.locked) return
        val wantTail = wantSystemTailnetInGate()
        if (starting && wantedPort == port && startingTailnet == wantTail) return
        wantedPort = port
        if (!com.kilon.agentvscreen.host.Privileged.isReady()) {
            rebindGen.incrementAndGet()
            synchronized(bindLock) {
                closeLocalLocked()
                if (!bindAny(port)) retryBind(port)
                syncTailnetOwnerLocked(port, wantTail = ApiConfig.tailnet, gateOwnsTail = false, gateTailAddr = null)
            }
            return
        }
        val gen = rebindGen.incrementAndGet()
        starting = true
        startingTailnet = wantTail
        val task = {
            try {
                synchronized(bindLock) {
                    if (gen == rebindGen.get() && wantedPort == port) {
                        startWithGateOrFallbackLocked(port)
                    }
                }
            } finally {
                if (gen == rebindGen.get()) starting = false
            }
        }
        val onMain = runCatching { android.os.Looper.myLooper() == android.os.Looper.getMainLooper() }.getOrDefault(false)
        if (onMain) Thread(task, "vscreen-api-start").apply { isDaemon = true }.start() else task()
    }

    /**
     * 2.0.4: the user picked another port in the app. A server meant to listen (bound, starting or retrying) moves to
     * it now: Gate and the local socket rebind on the new span, and the built-in Tailscale node restarts to listen on it.
     * A server that is off just keeps the new port for its next start.
     */
    fun changePort(port: Int) {
        if (wantedPort > 0 && wantedPort != port) start(port)
        com.kilon.agentvscreen.host.Tailnet.portChanged(ctx)
        onChange?.invoke()
    }

    /** 2.0.0-beta2: re-run Gate setup when privileged service connects, reconnects (Shizuku restart) or switches (Root). */
    fun onPrivilegeChanged() {
        val port = wantedPort
        if (port <= 0) return
        val gen = rebindGen.incrementAndGet()
        starting = false
        Thread({
            synchronized(bindLock) {
                if (gen != rebindGen.get() || wantedPort != port) return@synchronized
                if (com.kilon.agentvscreen.host.Privileged.isReady()) {
                    if (usingGate && server?.isClosed == false && internalPort > 0) {
                        val wantTail = wantSystemTailnetInGate()
                        // Release any in-app tailnet socket BEFORE asking Gate to bind the same tailnet IP:port.
                        if (wantTail && tailOwner == TailOwner.APP) stopTailnetLocked()
                        val res = configureGateLocked(port, internalPort, wantTail)
                        if (res != null && res.boundPort > 0) {
                            boundPort = res.boundPort
                            lastError = null; portBusy = false; bindFailures = 0
                            portNote = if (res.boundPort == port) null else tr(S.api_server_port_is_held_so_is, port, res.boundPort)
                            syncTailnetOwnerLocked(res.boundPort, ApiConfig.tailnet, res.gateOwnsTail, res.gateTailAddress)
                            com.kilon.agentvscreen.host.Tailnet.retarget(ctx, res.boundPort)
                            onChange?.invoke()
                            AppLogger.info(TAG, "gate rebound on 127.0.0.1:${res.boundPort} -> internal 127.0.0.1:$internalPort")
                            return@synchronized
                        }
                        // The existing listener already tried Gate. Do not configure it again on a fresh port.
                        closeLocalLocked()
                        startDirectLocked(port)
                        return@synchronized
                    }
                    startWithGateOrFallbackLocked(port)
                } else if (usingGate) {
                    closeLocalLocked()
                    if (!bindAny(port)) retryBind(port)
                    syncTailnetOwnerLocked(port, wantTail = ApiConfig.tailnet, gateOwnsTail = false, gateTailAddr = null)
                }
            }
        }, "vscreen-gate-rebind").apply { isDaemon = true }.start()
    }

    /** The port the service listens on right now (0: none); [ApiConfig.port] is the one agents are told. */
    @Volatile var boundPort = 0; private set
    /** 2.0.0-beta2: internal loopback port when Gate forwards traffic to this server (0: direct mode). */
    @Volatile var internalPort = 0; private set
    /** 2.0.0-beta2: true while public loopback traffic arrives through the privileged Gate. */
    @Volatile var usingGate = false; private set
    /** Not an error: the set port was taken, another one is used (shown as a plain note). */
    @Volatile var portNote: String? = null; private set
    @Volatile private var wantedPort = 0
    private val bindLock = Any()
    private val rebindGen = AtomicInteger(0)

    private fun processName(): String =
        if (android.os.Build.VERSION.SDK_INT >= 28) runCatching { android.app.Application.getProcessName() }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: ctx.applicationInfo?.processName ?: ctx.packageName
        else ctx.applicationInfo?.processName ?: ctx.packageName

    private fun newGateTailSecret(): String {
        val b = ByteArray(16)
        java.security.SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    internal data class GateConfigResult(val boundPort: Int, val gateOwnsTail: Boolean, val gateTailAddress: String?)

    /**
     * Atomically configure Gate loopback + system-Tailscale forwarding via op 7; falls back to op 6 + op 0 or
     * legacy op 0 (in-app tailnet) when talking to an older privileged daemon.
     */
    private fun configureGateLocked(wantPort: Int, intPort: Int, wantTail: Boolean): GateConfigResult? {
        val sec = if (wantTail) {
            gateTailSecret.takeIf { it.isNotEmpty() } ?: newGateTailSecret().also { gateTailSecret = it }
        } else {
            gateTailSecret = ""
            ""
        }
        val sdk = android.os.Build.VERSION.SDK_INT
        val proc = processName()
        val result = configureGate(wantTail,
            atomic = { VScreenRemoteDisplay.gateConfigure(wantPort, intPort, ctx.packageName, proc, sdk, wantTail, sec) },
            tail = { VScreenRemoteDisplay.gateSetTailnet(it, wantTail, sec) },
            start = { VScreenRemoteDisplay.gateStart(it, wantPort, intPort, ctx.packageName, proc, sdk) },
        )
        if (result?.gateOwnsTail != true) gateTailSecret = ""
        return result
    }

    /** Single owner switch for system-Tailscale listening: exactly one of OFF, APP, or GATE owns it at any time. */
    private fun syncTailnetOwnerLocked(port: Int, wantTail: Boolean, gateOwnsTail: Boolean, gateTailAddr: String?) {
        stopTailnetLocked()
        if (!wantTail) {
            tailOwner = TailOwner.OFF
            return
        }
        if (gateOwnsTail) {
            tailOwner = TailOwner.GATE
            tailAddress = gateTailAddr
            tailBoundPort = if (gateTailAddr != null) port else 0
            startGateTailAddressSyncLocked(tailGen.get())
        } else {
            tailOwner = TailOwner.APP
            startTailnetLocked(port, tailGen.get())
        }
    }

    private fun wantSystemTailnetInGate(): Boolean =
        ApiConfig.tailnet && (
            com.kilon.agentvscreen.host.ServiceControl.now(ctx) != com.kilon.agentvscreen.host.ServiceControl.State.HIDDEN ||
                com.kilon.agentvscreen.host.CloseBehavior.onDemandSystemTailnetAllowed(ctx)
        )

    private fun startWithGateOrFallbackLocked(port: Int) {
        // It listens where it should, and there is no Gate to get: leave it be.
        if (running && !usingGate && boundPort == port && com.kilon.agentvscreen.host.Privileged.isReady() && !gateThere()) {
            syncTailnetOwnerLocked(port, ApiConfig.tailnet, gateOwnsTail = false, gateTailAddr = null)
            return
        }
        closeLocalLocked()
        val wantGateTail = wantSystemTailnetInGate()
        val gateRes = bindWithGateLocked(port, wantGateTail)
        if (gateRes != null) {
            syncTailnetOwnerLocked(gateRes.boundPort, ApiConfig.tailnet, gateRes.gateOwnsTail, gateRes.gateTailAddress)
        } else startDirectLocked(port)
    }

    private fun startDirectLocked(port: Int) {
        if (!bindAny(port)) retryBind(port)
        syncTailnetOwnerLocked(boundPort.takeIf { it > 0 } ?: port, ApiConfig.tailnet, gateOwnsTail = false, gateTailAddr = null)
    }

    private fun bindWithGateLocked(port: Int, wantTail: Boolean = ApiConfig.tailnet): GateConfigResult? {
        if (!com.kilon.agentvscreen.host.Privileged.isReady()) return null
        var ss: ServerSocket? = null
        var intPort = 0
        for (p in ApiConfig.INTERNAL_BASE until ApiConfig.INTERNAL_BASE + ApiConfig.PORT_SPAN) {
            if (p > 65535) break
            val cand = ServerSocket()
            try {
                cand.reuseAddress = true
                cand.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), p), 50)
                ss = cand; intPort = p; break
            } catch (e: Exception) {
                com.kilon.agentvscreen.host.quiet("ApiServer:internal") { cand.close() }
                AppLogger.info(TAG, "bind internal $p: ${e.message}")
            }
        }
        if (ss == null || intPort <= 0) return null
        server = ss; internalPort = intPort
        acceptHandle = com.kilon.agentvscreen.core.LoopWatchdog.process.startLoop(
            name = "vscreen-http-accept",
            critical = true,
            shouldRun = { !ss.isClosed },
        ) { ctx -> acceptLoop(ss, sendAcceptAck = true, ctx = ctx) }
        // An answer that was lost is asked for once more: the Gate may have taken it, and setting it up twice does no harm.
        val res = configureGateLocked(port, intPort, wantTail) ?: gateStatus()?.let { configureGateLocked(port, intPort, wantTail) }
        if (res == null || res.boundPort <= 0) {
            acceptHandle?.stop(); acceptHandle = null
            com.kilon.agentvscreen.host.quiet("ApiServer:gate-fallback") { ss.close() }
            server = null; internalPort = 0; boundPort = 0; usingGate = false
            gateTailSecret = ""
            return null
        }
        boundPort = res.boundPort; usingGate = true; lastError = null; portBusy = false; bindFailures = 0
        portNote = if (res.boundPort == port) null else tr(S.api_server_port_is_held_so_is, port, res.boundPort)
        com.kilon.agentvscreen.host.Tailnet.retarget(ctx, res.boundPort)
        onChange?.invoke()
        AppLogger.info(TAG, "gate listening on 127.0.0.1:${res.boundPort} -> internal 127.0.0.1:$intPort")
        return res
    }

    private fun stopTailnetLocked() {
        tailGen.incrementAndGet()
        tailOwner = TailOwner.OFF
        tailWatchHandle?.stop(); tailWatchHandle = null
        tailWatchLock.lock(); try { tailWatchCond.signalAll() } finally { tailWatchLock.unlock() }
        tailAcceptHandle?.stop(); tailAcceptHandle = null
        runCatching { tailServer?.close() }; tailServer = null; tailAddress = null; tailBoundPort = 0; tailNetworkHandle = 0L
    }

    private fun closeLocalLocked() {
        retry?.interrupt(); retry = null
        usingGate = false
        gateTailSecret = ""
        acceptHandle?.stop(); acceptHandle = null
        runCatching { server?.close() }; server = null; boundPort = 0; internalPort = 0; portNote = null
        stopTailnetLocked()
    }

    private fun bindAny(port: Int): Boolean {
        val taken = ArrayList<String>()
        for (p in port until port + ApiConfig.PORT_SPAN) {
            if (p > 65535) break
            if (bindLocal(p)) {
                portNote = if (p == port || taken.isEmpty()) null else tr(S.api_server_port_is_held_by_so, port, taken.firstOrNull() ?: "别的程序", p, taken.firstOrNull() ?: "another program")
                if (p != port && taken.isNotEmpty()) AppLogger.warning(TAG, "port $port taken (${taken.joinToString()}), listening on $p")
                com.kilon.agentvscreen.host.Tailnet.retarget(ctx, p)
                onChange?.invoke()
                return true
            }
            // Our own Gate holds it for this server and is asked again shortly. Beside it, agents would find a door that leads nowhere.
            if (PortHolder.isOwnGate(p)) { onChange?.invoke(); return false }
            taken += holderOf(p)
        }
        bindFailures++
        portBusy = true
        lastError = tr(S.api_server_ports_to_are_all_taken, port, port + ApiConfig.PORT_SPAN - 1, taken.distinct().joinToString("、"), taken.distinct().joinToString(", "))
        onChange?.invoke()
        return false
    }

    /**
     * Bind 127.0.0.1:[port]. SO_REUSEADDR must be set BEFORE bind (setting it on a bound socket does nothing), so a
     * restart never trips over connections of the previous run still in TIME_WAIT.
     */
    private fun bindLocal(port: Int): Boolean {
        val ss = ServerSocket()
        try {
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 50)
        } catch (e: Exception) {
            com.kilon.agentvscreen.host.quiet("ApiServer:104") { ss.close() }
            AppLogger.info(TAG, "bind $port: ${e.message}")
            return false
        }
        server = ss; boundPort = port; internalPort = 0; usingGate = false; lastError = null; portBusy = false; bindFailures = 0
        acceptHandle = com.kilon.agentvscreen.core.LoopWatchdog.process.startLoop(
            name = "vscreen-http-accept",
            critical = true,
            shouldRun = { !ss.isClosed },
        ) { ctx -> acceptLoop(ss, ctx = ctx) }
        AppLogger.info(TAG, "listening on 127.0.0.1:$port")
        return true
    }

    /** No port yet: try the whole span again, soon at first and then every 30 s, quietly (no attempt counter on screen). */
    private fun retryBind(port: Int) {
        retry = Thread({
            var pause = 2_000L
            while (!Thread.currentThread().isInterrupted && server == null) {
                try { Thread.sleep(pause) } catch (_: InterruptedException) { break }
                pause = minOf(pause * 2, 30_000L)
                synchronized(bindLock) {
                    if (server != null || wantedPort != port) return@Thread
                    val wantGateTail = wantSystemTailnetInGate()
                    val gateRes = bindWithGateLocked(port, wantGateTail)
                    if (gateRes != null) {
                        syncTailnetOwnerLocked(gateRes.boundPort, ApiConfig.tailnet, gateRes.gateOwnsTail, gateRes.gateTailAddress)
                        return@Thread
                    }
                    if (bindAny(port)) {
                        syncTailnetOwnerLocked(boundPort.takeIf { it > 0 } ?: port, ApiConfig.tailnet, gateOwnsTail = false, gateTailAddr = null)
                        return@Thread
                    }
                }
            }
        }, "vscreen-http-rebind").apply { isDaemon = true }.also { it.start() }
    }

    /** Who holds 127.0.0.1:[port], in the user's words, read from the kernel's socket table ([PortHolder]). */
    private fun holderOf(port: Int): String = runCatching { PortHolder.name(ctx, port) }.getOrNull() ?: tr(S.api_server_another_program_is_using_this)

    /**
     * Whether what agents connect to is this server: its own socket, or the Gate, which then says so itself. Null: the
     * Gate gave no answer, so nothing is known. Never asked over the port: a connection there is a request, and wakes the app.
     */
    internal fun reachable(): Boolean? {
        if (!running || acceptHandle?.alive == false) return false
        if (!usingGate) return true
        return (gateStatus() ?: return null).let { it.first == boundPort && it.second == internalPort }
    }

    /**
     * Whether there is a Gate to be had. Binds the screen service if nobody has yet, while this server goes on listening:
     * right after Shizuku is granted nobody has, and that is no sign of a service that does not answer.
     */
    private fun gateThere(): Boolean = VScreenRemoteDisplay.gateStatus().isSuccess

    /** The port the Gate listens on and the one it forwards to; null when it does not answer, or is not connected. */
    private fun gateStatus(): Pair<Int, Int>? = VScreenRemoteDisplay.gateStatusIfConnected()
        ?.let { raw -> runCatching { JSONObject(raw).let { it.optInt("port") to it.optInt("internal_port") } }.getOrNull() }

    /**
     * Bind again when agents cannot reach this server and no bind is under way. Listening without the Gate works, but
     * nothing wakes the app when it sleeps: this is also the moment to get it back. Not on the main thread.
     */
    fun heal(why: String): Boolean = heal(why, false)
    /** [known]: it is known already that agents cannot reach this server. */
    private fun heal(why: String, known: Boolean): Boolean {
        if (com.kilon.agentvscreen.host.ThermalGuard.locked || starting) return false
        val lost = known || reachable() == false
        if (!lost && (usingGate || !com.kilon.agentvscreen.host.Privileged.isReady() || !gateThere())) return false
        AppLogger.warning(TAG, if (lost) "agents cannot reach ${boundPort.takeIf { it > 0 } ?: "-"} ($why): binding again" else "listening without the gate ($why): binding again")
        start(ApiConfig.port)
        return true
    }

    /**
     * Tells the Gate that the app is alive. It answers with what it holds, so a Gate that was replaced or stopped is
     * noticed within a second and not when the next agent fails.
     */
    internal fun beat() {
        if (!usingGate || starting || !com.kilon.agentvscreen.host.Privileged.isReady()) { beatsLost = 0; return }
        val port = boundPort; val inner = internalPort
        val held = VScreenRemoteDisplay.gateBeat().getOrElse {
            if (++beatsLost == BEATS_LOST) AppLogger.warning(TAG, "the gate does not take the heartbeat: ${it.techMessage()}")
            return
        }
        if (beatsLost >= BEATS_LOST) AppLogger.info(TAG, "the gate takes the heartbeat again")
        beatsLost = 0
        if (held != port to inner && usingGate && !starting && boundPort == port && internalPort == inner) heal("the gate holds $held", true)
    }
    /** Heartbeats in a row the Gate did not take. */
    @Volatile internal var beatsLost = 0; private set
    private val BEATS_LOST = 3

    private val stopGeneration = AtomicInteger()
    internal val continuationGeneration: Int get() = stopGeneration.get()
    internal fun discardRunHandles() = flights.retire()

    fun stop(stopGate: Boolean = true) {
        stopGeneration.incrementAndGet()
        McpTasks.serverStopped(this)
        rebindGen.incrementAndGet()
        starting = false
        val shouldStopGate = synchronized(bindLock) {
            wantedPort = 0
            val wasGate = usingGate
            closeLocalLocked()
            stopGate && wasGate
        }
        if (shouldStopGate) {
            Thread({ runCatching { com.kilon.agentvscreen.core.VScreenRemoteDisplay.gateStop() } }, "vscreen-gate-stop")
                .apply { isDaemon = true }.start()
        }
    }

    /**
     * When the privileged Gate owns the system-Tailscale listener, poll Gate's ACTUAL bound tailnet status
     * (never inferring "listening" from ConnectivityManager alone) without binding a duplicate socket in the app.
     */
    private fun queryGateTailStatus(): Pair<String?, Int>? {
        gateTailStatusProvider?.let { return runCatching(it).getOrNull() }
        val raw = com.kilon.agentvscreen.core.VScreenRemoteDisplay.gateStatusIfConnected() ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val addr = if (o.isNull("tail_address")) null else o.optString("tail_address").takeIf { it.isNotEmpty() }
            val port = o.optInt("tail_port", 0)
            addr to if (addr != null) port else 0
        }.getOrNull()
    }

    private fun startGateTailAddressSyncLocked(gen: Int) {
        tailWatchHandle?.stop(); tailWatchHandle = null
        tailWatchHandle = com.kilon.agentvscreen.core.LoopWatchdog.process.startLoop(
            name = "vscreen-tailnet-watch",
            critical = false,
            shouldRun = { tailOwner == TailOwner.GATE && tailGen.get() == gen },
        ) { ctx ->
            while (ctx.active && tailOwner == TailOwner.GATE && tailGen.get() == gen) {
                ctx.beat()
                val live = queryGateTailStatus()
                synchronized(bindLock) {
                    if (tailOwner == TailOwner.GATE && tailGen.get() == gen && live != null) {
                        tailAddress = live.first
                        tailBoundPort = live.second
                    }
                }
                tailWatchLock.lock()
                try {
                    if (ctx.active && tailOwner == TailOwner.GATE && tailGen.get() == gen) {
                        tailWatchCond.await(tailWatchIntervalMs.coerceAtLeast(50L), TimeUnit.MILLISECONDS)
                    }
                } finally {
                    tailWatchLock.unlock()
                }
            }
        }
    }

    private fun bindTailSocket(addr: InetAddress, port: Int): ServerSocket {
        val tryBind: (Int) -> ServerSocket = { p ->
            val ss = ServerSocket()
            try {
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(addr, p), 50)
                ss
            } catch (e: Exception) {
                runCatching { ss.close() }
                throw e
            }
        }
        return runCatching { tryBind(port) }.getOrElse {
            val fallback = boundPort.takeIf { p -> p > 0 && p != port } ?: throw it
            tryBind(fallback)
        }
    }

    /**
     * Other devices, off by default: listen ALSO on this phone's Tailscale address (100.64.0.0/10), never on Wi-Fi / mobile
     * interfaces. Only devices in the user's own tailnet can reach it, over WireGuard. Rebinds automatically when the
     * address changes, the VPN interface/network handle is recreated with the same IP, or the accept loop exits.
     */
    internal fun startTailnet(port: Int) = synchronized(bindLock) {
        stopTailnetLocked()
        tailOwner = TailOwner.APP
        startTailnetLocked(port, tailGen.get())
    }

    private fun startTailnetLocked(port: Int, gen: Int) {
        tailWatchHandle?.stop(); tailWatchHandle = null
        tailWatchHandle = com.kilon.agentvscreen.core.LoopWatchdog.process.startLoop(
            name = "vscreen-tailnet-watch",
            critical = false,
            shouldRun = { tailOwner == TailOwner.APP && tailGen.get() == gen },
        ) { ctx ->
            while (ctx.active && tailOwner == TailOwner.APP && tailGen.get() == gen) {
                ctx.beat()
                val want = (tailnetEndpointProvider ?: ::tailnetEndpoint)()
                val needRebind = synchronized(bindLock) {
                    if (tailOwner != TailOwner.APP || tailGen.get() != gen) return@synchronized false
                    val cur = tailServer
                    val healthy = cur != null && !cur.isClosed &&
                        tailAcceptHandle?.alive == true &&
                        want != null &&
                        want.address.hostAddress == tailAddress &&
                        want.networkHandle == tailNetworkHandle &&
                        (cur.localPort == port || (boundPort > 0 && cur.localPort == boundPort))
                    if (!healthy) {
                        tailAcceptHandle?.stop(); tailAcceptHandle = null
                        runCatching { tailServer?.close() }
                        tailServer = null; tailAddress = null; tailBoundPort = 0; tailNetworkHandle = 0L
                    }
                    !healthy && want != null
                }
                if (needRebind && want != null) {
                    val bound = runCatching { bindTailSocket(want.address, port) }
                        .onFailure { AppLogger.warning(TAG, "tailnet bind: ${it.message}") }
                        .getOrNull()
                    if (bound != null) {
                        val published = synchronized(bindLock) {
                            if (tailOwner != TailOwner.APP || tailGen.get() != gen) {
                                false
                            } else {
                                tailServer = bound
                                tailAddress = want.address.hostAddress
                                tailBoundPort = bound.localPort
                                tailNetworkHandle = want.networkHandle
                                AppLogger.info(TAG, "also listening on tailnet ${want.address.hostAddress}:${bound.localPort} (net=${want.networkHandle})")
                                tailAcceptHandle = com.kilon.agentvscreen.core.LoopWatchdog.process.startLoop(
                                    name = "vscreen-http-tail",
                                    critical = false,
                                    shouldRun = { !bound.isClosed && tailOwner == TailOwner.APP && tailGen.get() == gen },
                                ) { tailCtx -> acceptLoop(bound, ctx = tailCtx, isTailnet = true) }
                                true
                            }
                        }
                        if (!published) runCatching { bound.close() }
                    }
                }
                tailWatchLock.lock()
                try {
                    if (ctx.active && tailOwner == TailOwner.APP && tailGen.get() == gen) {
                        tailWatchCond.await(tailWatchIntervalMs.coerceAtLeast(50L), TimeUnit.MILLISECONDS)
                    }
                } finally {
                    tailWatchLock.unlock()
                }
            }
        }
    }

    /** 2.0.0-beta2 test helper: bind a loopback port directly in internal-Gate mode (answers what Gate asks). */
    internal fun startInternalForTests(port: Int, tailSecret: String = ""): Boolean = synchronized(bindLock) {
        closeLocalLocked()
        val ss = ServerSocket()
        try {
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 50)
        } catch (_: Exception) {
            quiet("ApiServer:test-internal") { ss.close() }
            return@synchronized false
        }
        server = ss; boundPort = port; internalPort = port; usingGate = true
        gateTailSecret = tailSecret
        tailOwner = if (tailSecret.isNotEmpty()) TailOwner.GATE else TailOwner.OFF
        acceptHandle = com.kilon.agentvscreen.core.LoopWatchdog.process.startLoop(
            name = "vscreen-http-accept",
            critical = true,
            shouldRun = { !ss.isClosed },
        ) { ctx -> acceptLoop(ss, sendAcceptAck = true, ctx = ctx) }
        true
    }

    private fun acceptLoop(
        ss: ServerSocket,
        sendAcceptAck: Boolean = false,
        ctx: com.kilon.agentvscreen.core.LoopWatchdog.LoopContext? = null,
        isTailnet: Boolean = false,
    ) {
        ctx?.beat()
        while (!ss.isClosed && (ctx?.active != false)) {
            val s = try { ss.accept() } catch (e: SocketException) {
                if (isTailnet) {
                    runCatching { ss.close() }
                    tailWatchLock.lock(); try { tailWatchCond.signalAll() } finally { tailWatchLock.unlock() }
                }
                break
            } catch (e: Exception) { continue }
            ctx?.beat()
            if (!sendAcceptAck) { place(s, gated = false); continue }
            // Behind Gate: it asks with the connection, and the answer shows it that this is the app, and awake
            // ([com.kilon.agentvscreen.core.GateSeal]). Not on this thread: others may connect and say nothing.
            try {
                asked.execute { if (com.kilon.agentvscreen.core.GateSeal.answer(s)) place(s, gated = true) else quiet("http-ask-close") { s.close() } }
            } catch (_: RejectedExecutionException) { quiet("http-ask-close") { s.close() } }
        }
    }

    private val asked = java.util.concurrent.ThreadPoolExecutor(0, 16, 10, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue()) { r ->
        Thread(r, "vscreen-http-ask").apply { isDaemon = true }
    }

    /** Give an accepted connection to a worker. */
    private fun place(s: Socket, gated: Boolean) {
        // 1.2: a bounded pool. When every worker is taken the connection is told so at once (503) instead of
        // one more thread being made for it: a flood of connections can no longer exhaust the app.
        // 1.2.0-beta2: a worker waiting for a request that has not come is not doing anything. When every worker
        // is taken, the connection that has been silent longest is closed and the new one gets its place, so
        // idle connections cannot keep real commands out.
        var placed = try { pool.execute { serve(s, acceptGatePreface = gated) }; true } catch (e: RejectedExecutionException) { false }
        if (!placed) {
            val victim = synchronized(reading) { reading.keys.firstOrNull()?.also { reading.remove(it) } }
            if (victim != null) {
                quiet("http-evict") { victim.close() }
                evicted++
                for (i in 0 until 40) {
                    placed = try { pool.execute { serve(s, acceptGatePreface = gated) }; true } catch (e: RejectedExecutionException) { false }
                    if (placed) break
                    try { Thread.sleep(5) } catch (_: InterruptedException) { break }
                }
            }
        }
        if (!placed) {
            refused++
            quiet("http-busy") { s.soTimeout = 500; write(s.getOutputStream(), Resp.err(503, "SERVER_BUSY", tr(S.api_server_too_many_connections_at_once, MAX_CONN))) }
            quiet("http-busy-close") { s.close() }
        }
    }

    // ── HTTP ──────────────────────────────────────────────────────────────

    /** Who a request is from, once checked. [signed]: it proved the token without sending it. */
    class Auth(val token: Tokens.Token, val signed: Boolean, val nonce: String?)

    class Req(val method: String, val target: String, val query: Map<String, List<String>>, val headers: Map<String, String>, val body: ByteArray) {
        val path: String get() = target.substringBefore('?')
        private var listener: HttpAdmission.Listener? = null
        private var ticket: HttpAdmission.Ticket? = null
        internal var afterAdmission: (() -> Unit)? = null

        // Wrap the actual write, not just route(): SSE executes during write and socket errors must release capacity.
        internal fun onConnection(budget: HttpAdmission.Listener, block: () -> Unit) {
            listener = budget
            try { block() } finally { ticket?.close(); ticket = null; listener = null; afterAdmission = null }
        }
        internal fun admit(lane: HttpAdmission.Lane, session: String? = null): Resp? {
            val budget = listener
            if (budget != null) {
                check(ticket == null)
                val key = if (lane == HttpAdmission.Lane.WAIT) HttpAdmission.Session(checkNotNull(auth).token.id, checkNotNull(session)) else null
                ticket = budget.open(lane, key) ?: return Resp.err(503, "SERVER_BUSY", "Request capacity reached; retry shortly.")
                    .plus(mapOf("Retry-After" to "1"))
            }
            afterAdmission?.also { afterAdmission = null; it() }
            return null
        }
        internal fun allowLargeResult(): Boolean = listener == null || ticket?.allowLargeResult() == true
        internal fun allowWait(session: String): Boolean = listener == null ||
            (ticket?.allowWait(HttpAdmission.Session(checkNotNull(auth).token.id, session)) == true)

        /** Who connected: loopback (this phone) or a tailnet peer. */
        @Volatile var peer: InetAddress? = null
        /** Local tailnet IP when forwarded by the privileged Gate's tailnet listener. */
        @Volatile var gateTailLocal: String? = null
        @Volatile internal var sock: Socket? = null
        internal var deferredCaller: DeferredCaller? = null
        @Volatile var auth: Auth? = null
        /** 2.0.0-beta7 (7.7): true when handled by [PublicServer] via Funnel; never treated as tailnet even if X-VScreen-Tailnet is present. */
        @Volatile var viaPublic: Boolean = false
        /** 2.0.0-beta7 (7.7): OAuth client_id when [viaPublic] is true. */
        @Volatile var publicClientId: String? = null
        /** Independent per-pairing OAuth authorization grant ID when [viaPublic] is true. */
        @Volatile var publicGrantId: String? = null
        /** 2.0.0-beta11: what this public credential may do now ([PublicOAuth.effectiveScope]); null off the public path. */
        @Volatile var publicScope: String? = null
        /** Forwarded by the built-in Tailscale node (loopback + its secret, never on public path). */
        val viaBuiltinTailnet: Boolean get() = !viaPublic && peer?.isLoopbackAddress == true &&
            headers["x-vscreen-tailnet"]?.let { constTimeEq(it, com.kilon.agentvscreen.host.Tailnet.secret) } == true
        val remote: Boolean get() = viaPublic || viaBuiltinTailnet || peer?.isLoopbackAddress == false
        /** The other device, as the tailnet names it (null on this phone). */
        val peerName: String? get() = when {
            viaPublic -> publicClientId?.let { "public:$it" } ?: "public"
            viaBuiltinTailnet -> headers["x-vscreen-peer"] ?: "?"
            peer?.isLoopbackAddress == false -> peer?.hostAddress
            else -> null
        }
        /** Who is calling, for the app's "last caller" line. */
        val caller: String get() = when {
            viaPublic -> tr(S.api_server_public) + (auth?.token?.let { " · ${it.name}" } ?: "")
            else -> (peerName?.let { "Tailscale: $it" } ?: tr(S.api_server_this_phone)) + (auth?.token?.takeIf { it.id != Tokens.MAIN }?.let { " · ${it.name}" } ?: "")
        }
        fun q(k: String) = query[k]?.firstOrNull()
        val bodyText: String get() = String(body, Charsets.UTF_8)
        fun accepts(type: String): Boolean = headers["accept"]?.contains(type) == true
    }

    /** Writes server-sent events on a response that stays open while a command runs. */
    class Emitter(private val out: OutputStream, private val chunked: Boolean = false) {
        private var finished = false

        @Synchronized fun send(event: String?, data: String) {
            if (finished) return
            val sb = StringBuilder()
            event?.let { sb.append("event: ").append(it).append('\n') }
            data.split('\n').forEach { sb.append("data: ").append(it).append('\n') }
            sb.append('\n')
            val bytes = sb.toString().toByteArray(Charsets.UTF_8)
            if (chunked) {
                out.write("${bytes.size.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
                out.write(bytes)
                out.write("\r\n".toByteArray(Charsets.US_ASCII))
            } else {
                out.write(bytes)
            }
            out.flush()
        }

        @Synchronized fun finish() {
            if (finished) return
            finished = true
            if (chunked) {
                runCatching {
                    out.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
            }
        }
    }

    class Resp(val status: Int, val type: String, val body: ByteArray, val headers: Map<String, String> = emptyMap(),
               /** When set, the response is a stream (text/event-stream): the body is written by this. */
               val stream: ((Emitter) -> Unit)? = null,
               /** 2.0.0-beta5 (5.6): callback invoked after the HTTP response is flushed & closed (e.g. --hold freeze). */
               val afterSend: (() -> Unit)? = null) {
        fun plus(h: Map<String, String>) = Resp(status, type, body, headers + h, stream, afterSend)
        fun withAfterSend(fn: (() -> Unit)?) = if (fn == null) this else Resp(status, type, body, headers, stream, fn)
        companion object {
            fun json(o: Any, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                Resp(status, "application/json; charset=utf-8", o.toString().toByteArray(), headers)
            fun text(t: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                Resp(status, "text/plain; charset=utf-8", t.toByteArray(), headers)
            fun html(h: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                Resp(status, "text/html; charset=utf-8", h.toByteArray(), headers)
            fun err(status: Int, code: String, msg: String, extra: JSONObject? = null) = json(JSONObject().put("ok", false).put("code", code).put("error", msg)
                .put("next", com.kilon.agentvscreen.cmd.Codes.next(code))
                .also { o -> extra?.let { ex -> for (k in ex.keys()) o.put(k, ex.get(k)) } }, status, mapOf("X-VScreen-Code" to code))
            fun sse(block: (Emitter) -> Unit) = Resp(200, "text/event-stream; charset=utf-8", ByteArray(0), stream = block)
        }
    }

    private fun readAsciiLine(inp: BufferedInputStream, sock: Socket, deadlineMs: Long, maxBytes: Int): String? {
        val buf = java.io.ByteArrayOutputStream(64)
        var readBytes = 0
        while (readBytes < maxBytes) {
            val rem = deadlineMs - HttpCore.monoClockMs()
            if (rem <= 0L) throw java.net.SocketTimeoutException("preface timeout")
            sock.soTimeout = rem.coerceIn(1L, 5_000L).toInt()
            val b = inp.read()
            if (b < 0) return null
            readBytes++
            if (b == '\n'.code) return buf.toString(Charsets.US_ASCII.name())
            if (b == '\r'.code) continue
            if (b < 0x20 || b > 0x7e) return null
            buf.write(b)
        }
        return null
    }

    private fun serve(s: Socket, acceptGatePreface: Boolean = false) {
        s.use { sock ->
            runCatching {
                // 1.2: the request must arrive promptly and be of sane size: a client that opens a connection and
                // sends nothing (or drips bytes) holds a worker for at most HEAD_MS, not forever.
                sock.soTimeout = 5_000
                val inp = BufferedInputStream(sock.getInputStream())
                val out = sock.getOutputStream()
                var gatePeer: InetAddress? = null
                var gateTailLocal: String? = null
                val req = try {
                    synchronized(reading) { reading[sock] = Clock.monoMs() }
                    val deadlineMs = HttpCore.monoClockMs() + HttpCore.HEAD_MS
                    if (acceptGatePreface && sock.inetAddress?.isLoopbackAddress == true) {
                        inp.mark(1)
                        val first = inp.read()
                        if (first == com.kilon.agentvscreen.core.Gate.TAIL_PREFACE_BYTE) {
                            val line = readAsciiLine(inp, sock, deadlineMs, 256) ?: return
                            val parts = line.split(' ')
                            val sec = gateTailSecret
                            if (parts.size != 3 || sec.isEmpty() || !constTimeEq(parts[0], sec)) return
                            val parsedPeer = runCatching { InetAddress.getByName(parts[1]) }.getOrNull() ?: return
                            if (!isTailnet(parsedPeer)) return
                            gatePeer = parsedPeer
                            gateTailLocal = parts[2].takeIf { it.isNotEmpty() }
                        } else if (first >= 0) {
                            inp.reset()
                        }
                    }
                    HttpCore.readRequest(inp, sock)
                } catch (e: HttpError) { write(out, Resp.err(e.status, e.code, e.message ?: e.code)); return }
                    catch (e: java.net.SocketTimeoutException) { quiet("http-408") { write(out, Resp.err(408, "REQUEST_TIMEOUT", "the request did not arrive in time")) }; return }
                    finally { synchronized(reading) { reading.remove(sock) } } ?: return
                req.peer = gatePeer ?: sock.inetAddress
                req.gateTailLocal = gateTailLocal
                req.sock = sock
                sock.soTimeout = 0 // a command (act --watch, events --wait) may take minutes
                req.onConnection(listenerBudget) {
                    val resp = try { route(req) } catch (t: Throwable) {
                        AppLogger.error(TAG, "route ${req.path}", t)
                        Resp.err(500, "INTERNAL_ERROR", "${t.javaClass.simpleName}: ${t.message}")
                    }
                    try {
                        // 2.0.4-beta5: replies that cross the network (tailnet, a forwarded remote peer) may go compressed.
                        val wire = HttpCore.gzipFor(remote = req.remote, acceptEncoding = req.headers["accept-encoding"], r = resp)
                        val sent = write(out, wire)
                        WireStats.record(WireStats.viaOf(public = req.viaPublic, remote = req.remote),
                            resp.body.size.toLong().takeIf { resp.stream == null } ?: sent, sent,
                            gzipped = wire !== resp, streamed = resp.stream != null)
                    } finally {
                        // --hold and similar hooks run only after flushing/closing. They still occupy this worker.
                        quiet("http-response-close") { sock.close() }
                        resp.afterSend?.let { quiet("http-after-send") { it() } }
                    }
                }
            }.onFailure { if (it !is SocketException && it !is java.io.IOException) AppLogger.warning(TAG, "serve: ${it.message}") }
        }
    }

    private fun write(out: OutputStream, r: Resp) = HttpCore.writeResponse(out, r, cliVersion())

    // ── routing ───────────────────────────────────────────────────────────

    internal fun route(r: Req): Resp {
        // No browser may drive the phone (CSRF / DNS rebinding): only known hosts, no Origin.
        val host = r.headers["host"]?.substringBeforeLast(':')?.lowercase()?.takeIf { it.isNotEmpty() } ?: r.headers["host"]?.lowercase()
        val remote = r.peer?.let { !it.isLoopbackAddress } == true
        if (r.viaBuiltinTailnet) {
            // Forwarded by our own Tailscale node (it alone knows the secret): the peer is a device of the user's tailnet,
            // identified and encrypted by Tailscale. 1.3: its Host is not checked any more. A caller that reaches us
            // through a local forwarder or a proxy names us by whatever it uses (127.0.0.1, a proxy's target); the
            // rebinding a Host check guards against needs a browser, and browsers are refused below, tokens required.
            if (!com.kilon.agentvscreen.host.Tailnet.status.value.loggedIn) return Resp.err(403, "NOT_ALLOWED", tr(S.api_server_built_in_tailscale_is_not))
        } else if (remote) {
            // Only a tailnet peer reaches this (the socket is bound to the Tailscale address); it must still name us by
            // that address or a tailnet name, so a web page cannot rebind a hostname onto us.
            if (!ApiConfig.tailnet || !isTailnet(r.peer)) return Resp.err(403, "NOT_ALLOWED", tr(S.api_server_access_from_other_devices_is))
            val expectedTailHost = r.gateTailLocal ?: tailAddress
            if (host != null && host != expectedTailHost && !ApiConfig.tailnetHostOk(host)) return Resp.err(403, "BAD_HOST", tr(S.api_server_use_this_phone_s_tailscale))
        } else if (host != null && host !in setOf("127.0.0.1", "localhost", "[::1]")) return Resp.err(403, "BAD_HOST", tr(S.api_server_only_127_0_0_1))
        if (r.headers["origin"].let { it != null && it != "null" } || r.headers["sec-fetch-site"].let { it != null && it != "none" })
            return Resp.err(403, "BROWSER_REFUSED", tr(S.api_server_requests_from_web_pages_are))
        // 1.2: the user may name the tailnet devices that are let in; every other peer of the tailnet is refused.
        if (r.remote) ApiConfig.tailnetPeers.takeIf { it.isNotEmpty() }?.let { allow ->
            val who = r.peerName.orEmpty().lowercase()
            if (allow.none { who == it || who.split(" @ ", " ").any { part -> part == it } }) {
                Audit.security("peer_denied", who)
                return Resp.err(403, "PEER_DENIED", tr(S.api_server_this_device_is_not_on, who))
            }
        }
        requests++
        if (r.path in HEALTH_PATHS || r.path in OPEN_PATHS) {
            val lane = if (r.method == "GET" && r.path in HEALTH_PATHS) HttpAdmission.Lane.CONTROL else HttpAdmission.Lane.NORMAL
            r.admit(lane)?.let { return it }
        }
        when (r.path) {
            "/", "/v1/ping", "/v2/ping" -> return Resp.json(JSONObject().put("ok", true).put("app", "agent-vscreen")
                // 1.4.0-beta15: proof that this instance holds the caller's token (the CLI looks along the port span and
                // takes only the one that answers this): sha256hex(K \n n \n ping \n K). Says nothing to anyone else.
                .also { o -> val kid = r.q("me"); val n = r.q("n")
                    if (kid != null && n != null && n.length in 8..64 && n.all { it.isLetterOrDigit() })
                        Tokens.byId(kid)?.takeIf { !it.publicOnly && it.key.isNotEmpty() }?.let { t -> o.put("you", Tokens.sha256("${t.key}\n$n\nping\n${t.key}")) } }
                .put("version", BuildConfig.VERSION_NAME).put("code", BuildConfig.VERSION_CODE).put("pid", android.os.Process.myPid())
                .put("time", System.currentTimeMillis() / 1000).put("api", JSONArray(listOf("v2", "v1")))
                // 1.3: ready + the codes of what blocks (no details before the token is checked).
                .also { o -> quiet("ping-ready") { val items = com.kilon.agentvscreen.host.Readiness.now(ctx)
                    o.put("ready", com.kilon.agentvscreen.host.Readiness.ready(items)).put("blocking", JSONArray(items.filter { it.blocking }.map { it.code })) } }
                .put("endpoints", JSONArray(listOf("/v2/run", "/v2/ready", "/v2/pair/exchange", "/v2/shot/<name>", "/v2/events", "/v2/help", "/v2/codes", "/mcp", "/cli"))))
            "/v1/help", "/v2/help" -> return langOf(r) { Resp.text(VScreenOffloadHandler.HELP + "\n") }
            "/v2/codes" -> return langOf(r) { Resp.json(JSONObject().put("codes", JSONArray(com.kilon.agentvscreen.cmd.Codes.all.map { JSONObject().put("code", it.name).put("next", it.next.key).put("text", it.text) }))) }
            "/cli" -> { if (r.q("via") == "install") AgentLedger.installed(r.q("id")?.takeIf { id -> Tokens.list.value.any { it.id == id } } ?: Tokens.MAIN); return Resp.text(cliScript()) }
            "/skill" -> return langOf(r) { Resp.text(AgentGuide.skill()) }
            "/memory" -> return langOf(r) { Resp.text(AgentGuide.memoryFor(when (r.q("via")) { "mcp" -> Abilities.Via.MCP; "http" -> Abilities.Via.HTTP; else -> Abilities.Via.CLI }, if (r.remote) null else ApiConfig.baseUrl, remote = r.remote) + "\n") }
            "/v2/pair/exchange" -> return langOf(r) { exchangeOnboardingCode(r) }
        }
        // 2.0.0-beta7 (7.8 #3): /mcp method check (GET/DELETE -> 405 + Allow: POST) runs BEFORE auth, shared with PublicServer.
        Mcp.preAuthCheck(r)?.let { return it }
        val auth = when (val a = authenticate(r)) { is Auth -> a; is Resp -> return a; else -> return Resp.err(401, "BAD_TOKEN", "?") }
        r.auth = auth
        // Passive, authenticated connection metadata/downloads never wake the service or run a command.
        if (r.path == "/v2/ready" || r.path == "/v2/cli") {
            val result = langOf(r) {
                if (r.method != "GET") Resp.err(405, "METHOD", "GET")
                else if (r.path == "/v2/cli") {
                    if (com.kilon.agentvscreen.host.ThermalGuard.locked)
                        Resp.err(503, "THERMAL_STOP", com.kilon.agentvscreen.host.ThermalGuard.reason(), com.kilon.agentvscreen.host.ThermalGuard.thermalErrorData())
                    else r.admit(HttpAdmission.Lane.NORMAL) ?: Resp.text(cliScript())
                }
                else r.admit(HttpAdmission.Lane.CONTROL) ?: run {
                    val ready = com.kilon.agentvscreen.host.Readiness.passive(ctx)
                    // Credential proof for the phone checklist, without counting this as agent activity.
                    com.kilon.agentvscreen.host.Readiness.noteAuthenticatedCheck(auth.token)
                    Resp.json(ready.json())
                }
            }
            return withProof(auth, result)
        }
        Tokens.used(auth.token.id)
        if (com.kilon.agentvscreen.host.ThermalGuard.locked) return Resp.err(503, "THERMAL_STOP", com.kilon.agentvscreen.host.ThermalGuard.reason(), com.kilon.agentvscreen.host.ThermalGuard.thermalErrorData())
        // 1.4.0-beta5: on demand, the server stays up in the app's process while the service sleeps (no notification,
        // no foreground service). A signed request is the agent needing the phone: wake the service and wait for it,
        // so any client (curl, Operit, MCP) wakes it, not only one with Android's `am` at hand.
        r.afterAdmission = {
            if (!com.kilon.agentvscreen.host.HostService.isAlive) com.kilon.agentvscreen.host.HostService.wakeFor(ctx, "agent request")
        }
        lastClient = r.headers["user-agent"]?.take(60)
        lastCaller = r.caller
        val resp = langOf(r) {
            val specialized = r.path == "/mcp" || r.path == "/v1/events" || r.path == "/v2/events" ||
                (r.method == "POST" && (r.path == "/v1/run" || r.path == "/v2/run"))
            if (!specialized) r.admit(HttpAdmission.Lane.NORMAL)?.let { return@langOf it }
            when {
                r.path == "/v2/run" -> if (r.method == "POST") run(r, auth, v2 = true) else Resp.err(405, "METHOD", "POST")
                r.path == "/v1/run" -> if (r.method == "POST") run(r, auth, v2 = false) else Resp.err(405, "METHOD", "POST")
                r.path.startsWith("/v1/shot/") || r.path.startsWith("/v2/shot/") -> shot(r.path.substringAfterLast('/'))
                r.path == "/v1/events" || r.path == "/v2/events" -> events(r, auth)
                r.path == "/mcp" -> Mcp.handle(this, r)
                else -> Resp.err(404, "NOT_FOUND", r.path)
            }
        }
        // 1.2: a signed request gets a signed answer, so the caller knows the reply (and a CLI update) came from this
        // phone and was not changed on the way.
        return withProof(auth, resp)
    }

    private fun withProof(auth: Auth, resp: Resp): Resp =
        if (auth.signed && auth.nonce != null && resp.stream == null) resp.plus(mapOf("X-VScreen-Proof" to proof(auth.token.key, auth.nonce, resp.body))) else resp

    /** All agent-facing API/MCP/CLI/HTTP replies use canonical English regardless of the app UI language. */
    private fun <T> langOf(@Suppress("UNUSED_PARAMETER") r: Req, block: () -> T): T = com.kilon.agentvscreen.I18n.with("en", block)
    internal fun <T> withLang(r: Req, block: () -> T): T = langOf(r, block)
    internal fun notePublicCaller(r: Req) {
        requests++
        lastClient = r.headers["user-agent"]?.take(60)
        lastCaller = r.caller
    }

    /**
     * Redeem a 10-minute single-use onboarding code (`avc_...`) for the agent's permanent token (`avs_...`).
     * Mounted ONLY on [ApiServer] (local loopback & Tailscale) after Host/browser/peer checks — NEVER on [PublicServer].
     */
    private fun exchangeOnboardingCode(r: Req): Resp {
        if (r.method != "POST") return Resp.err(405, "METHOD", "POST")
        if (r.q("code") != null) {
            return Resp.err(
                400,
                "BAD_REQUEST",
                tr(S.api_server_send_the_onboarding_code_in),
            )
        }
        val who = r.peerName ?: "local"
        failLimiter.checkLocked(who, r.remote)?.let { return it }
        if (com.kilon.agentvscreen.host.ThermalGuard.locked) {
            return Resp.err(503, "THERMAL_STOP", com.kilon.agentvscreen.host.ThermalGuard.reason(), com.kilon.agentvscreen.host.ThermalGuard.thermalErrorData())
        }
        val json = runCatching { JSONObject(r.bodyText) }.getOrNull()
            ?: return Resp.err(400, "BAD_JSON", tr(S.api_server_request_body_must_be_valid))
        val rawCode = json.optString("code", "").trim()
        if (rawCode.isEmpty()) {
            return Resp.err(400, "BAD_REQUEST", tr(S.api_server_missing_code_field))
        }
        val tokenId = OnboardingCodes.consume(rawCode)
            ?: return failed(
                r,
                "CODE_INVALID_OR_EXPIRED",
                tr(S.api_server_onboarding_code_is_invalid_expired),
            )
        val activated = Tokens.activateWithSecret(tokenId)
            ?: return failed(
                r,
                "CODE_INVALID_OR_EXPIRED",
                tr(S.api_server_the_onboarding_target_is_unavailable),
            )
        val (tok, rawToken) = activated
        Audit.security("onboard_code_exchanged", "${tok.name} ${tok.id} ${if (r.remote) r.peerName ?: "remote" else "local"}")
        AgentLedger.installed(tok.id)
        return Resp.json(
            JSONObject()
                .put("ok", true)
                .put("token", rawToken)
                .put("token_id", tok.id)
                .put("name", tok.name)
                .put("level", tok.level),
        )
    }

    // ── who is calling ───────────────────────────────────────────────────

    /** Shared auth failure lockout used by both [ApiServer] and [PublicServer] (7.3, 7.7). */
    internal val failLimiter = AuthFailLimiter(ctx)
    private val nonces = LinkedHashMap<String, Long>()

    private fun failed(r: Req, code: String, msg: String, status: Int = 401): Resp =
        failLimiter.recordFailure(r.peerName ?: "local", r.remote, r.path, code, msg, status)

    /**
     * [Auth] when the request proved a live token, else the refusal.
     *
     * Two ways to prove it:
     *  - Bearer (`Authorization: Bearer <token>` / `X-VScreen-Token`): the token itself is sent. Fine on this phone
     *    (loopback); from another device it is accepted only when the user turned "signed requests only" off.
     *  - Signed (1.2): `X-VScreen-Key: <token id>`, `X-VScreen-Time: <unix seconds>`, `X-VScreen-Nonce: <random>`,
     *    `X-VScreen-Sign: sha256hex(K \n time \n nonce \n METHOD \n target \n sha256hex(body) \n K)` with
     *    K = sha256hex(token secret). The token never travels, a captured request cannot be replayed (time window +
     *    nonce) or changed (the body is in the signature). The `?token=` query form of 1.1 is gone: URLs end up in
     *    logs and histories.
     */
    private fun authenticate(r: Req): Any {
        val who = r.peerName ?: "local"
        failLimiter.checkLocked(who, r.remote)?.let { return it }
        val kid = r.headers["x-vscreen-key"]
        if (kid != null) {
            val t = Tokens.byId(kid)?.takeIf { !it.publicOnly && it.key.isNotEmpty() }
                ?: return failed(r, "BAD_TOKEN", tr(S.api_server_no_such_token_revoked_by))
            val ts = r.headers["x-vscreen-time"]?.toLongOrNull() ?: return failed(r, "BAD_SIGNATURE", "X-VScreen-Time missing")
            val nonce = r.headers["x-vscreen-nonce"]?.takeIf { it.length in 8..64 && it.all { c -> c.isLetterOrDigit() } } ?: return failed(r, "BAD_SIGNATURE", "X-VScreen-Nonce missing (8-64 letters/digits)")
            val sign = r.headers["x-vscreen-sign"]?.lowercase() ?: return failed(r, "BAD_SIGNATURE", "X-VScreen-Sign missing")
            val now = System.currentTimeMillis() / 1000
            if (kotlin.math.abs(now - ts) > SKEW_S) return failed(r, "TIME_SKEW", tr(S.api_server_the_request_s_time_is, if (ts > now) "快" else "慢", kotlin.math.abs(now - ts), SKEW_S, now, if (ts > now) "ahead of" else "behind"))
            if (!constTimeEq(sign, signature(t.key, ts.toString(), nonce, r.method, r.target, r.body))) return failed(r, "BAD_SIGNATURE", tr(S.api_server_wrong_signature_the_token_does))
            synchronized(nonces) {
                val monoNow = Clock.monoMs()
                val cut = monoNow - 2 * SKEW_S * 1000
                nonces.entries.removeAll { it.value < cut }
                if (nonces.put("$kid:$nonce", monoNow) != null) return failed(r, "REPLAYED", tr(S.api_server_this_request_was_already_received))
            }
            return Auth(t, true, nonce)
        }
        val given = r.headers["authorization"]?.removePrefix("Bearer ")?.trim() ?: r.headers["x-vscreen-token"]
            ?: return failed(r, "BAD_TOKEN", trPair("缺少令牌：在 Agent-VScreen 里复制接入命令（Authorization: Bearer <令牌>，或签名请求）" + if (r.q("token") != null) "。1.2 起不再接受网址里的 ?token=" else "",
                "Missing token: copy the connect message in Agent-VScreen (Authorization: Bearer <token>, or a signed request)" + if (r.q("token") != null) ". Since 1.2 ?token= in the URL is no longer accepted" else ""))
        val t = Tokens.byBearer(given) ?: return failed(r, "BAD_TOKEN", tr(S.api_server_wrong_revoked_or_expired_token))
        // 1.3: through the built-in node the peer is a known tailnet device (WhoIs) on an encrypted tunnel: a token is
        // enough (MCP clients cannot sign). Signing stays required for the other remote way in, when the user wants it.
        val knownPeer = r.viaBuiltinTailnet && r.headers["x-vscreen-peer"].let { !it.isNullOrBlank() && it != "?" }
        if (r.remote && ApiConfig.remoteSigned && !knownPeer) return failed(r, "SIGNATURE_REQUIRED", tr(S.api_server_requests_from_other_devices_must))
        return Auth(t, false, null)
    }

    /**
     * The session a caller means: tokens other than the main one have their own session names (they cannot take each
     * other's screen), and the main one cannot name theirs.
     */
    fun sessionOf(r: Req, json: JSONObject? = null): String {
        val raw = (json?.optString("session")?.takeIf { it.isNotBlank() } ?: r.headers["x-vscreen-session"] ?: r.q("session"))
            ?.trim()?.take(64)?.replace(Regex("[^A-Za-z0-9_.:-]"), "_")?.takeIf { it.isNotEmpty() } ?: VScreenOffloadHandler.DEFAULT_SESSION
        val t = r.auth?.token
        return when {
            t != null && t.id != Tokens.MAIN -> "${t.id}.$raw"
            Agents.ofSession(raw) != Tokens.MAIN -> raw.replaceFirst('.', '_')
            else -> raw
        }
    }

    // ── running a command ────────────────────────────────────────────────

    /** Collect the phone's recorded answer, not the original argv. No command dispatch (including --again). */
    internal fun collectPhoneAnswer(ask: com.kilon.agentvscreen.host.UserAsk.Ask, argv: List<String>): NativeOffloadResult {
        val sub = argv.firstOrNull()
        return try {
            when {
                sub == "ask" && ask.kind !in setOf(com.kilon.agentvscreen.host.UserAsk.Kind.TEACH, com.kilon.agentvscreen.host.UserAsk.Kind.CONFIRM) -> {
                    val args = com.kilon.agentvscreen.cmd.VScreenOptions.args(sub, com.kilon.agentvscreen.cmd.VScreenOptions.normalize(sub, argv.drop(1)))
                    handler.collectedAsk(ask, args)
                }
                else -> NativeOffloadResult(0, tr(S.mcp_tasks_completed), "OK", JSONObject().put("answer", ask.reply ?: JSONObject()))
            }
        } catch (e: com.kilon.agentvscreen.core.BackgroundOperation.ActionError) {
            handler.err(e.code, e.message ?: e.code, data = e.data)
        } catch (_: Exception) {
            NativeOffloadResult(1, "INTERNAL_ERROR", "INTERNAL_ERROR")
        }
    }

    /** A command in flight or just finished, by request id: a retry of the same request gets the same result, not a second run. */
    private class Flight(val call: Call, override val run: RunBook.Run, val indexed: Boolean, now: () -> Long) : RunBook.Handle {
        override val retention = RunBook.Retention(run, if (indexed) RunBook.Policy.FLIGHT else RunBook.Policy.HISTORY, now = now)
        val done = CountDownLatch(1)
        @Volatile var res: NativeOffloadResult? = null
        val waiters = AtomicInteger(0)
    }
    private val flights = RunBook.Space<Flight>(RunBook.Policy.FLIGHT)
    @Volatile internal var idemClockMs: () -> Long = Clock::monoMs
    @Volatile internal var idemMax: Int = IDEM_MAX
    @Volatile internal var execOverride: ((List<String>, String) -> NativeOffloadResult)? = null

    /** Run one command for [session] (no caller identity: the app's own use and tests). */
    fun exec(argv: List<String>, session: String): NativeOffloadResult {
        val fresh = AgentLedger.call()
        // Two words that need no screen. `guide` = the short usage; `remembered <where>` = the agent reports where it
        // saved its note (the app shows it to the user).
        when (argv.firstOrNull()) {
            null, "guide" -> {
                val via = com.kilon.agentvscreen.cmd.Call.current()?.via ?: Abilities.Via.CLI
                val topicArg = argv.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                if (topicArg != null) {
                    Turns.bumpTurn(session)
                    val body = AgentGuide.topic(topicArg, via)
                    if (body != null) return NativeOffloadResult(0, body + "\n")
                    val avail = AgentGuide.TOPICS.joinToString(", ")
                    return NativeOffloadResult(
                        2,
                        tr(S.api_server_unknown_topic_available_topics, topicArg, avail),
                        "INVALID_ARGS",
                    )
                }
                val tid = com.kilon.agentvscreen.cmd.Call.current()?.tokenId ?: "main"
                val ack = AgentLedger.ackVersion(tid)
                val head = "Agent-VScreen ${com.kilon.agentvscreen.BuildConfig.VERSION_NAME}" +
                    (if (ack < com.kilon.agentvscreen.BuildConfig.VERSION_CODE) tr(S.api_server_your_note_is_not_confirmed) else "") + "\n\n"
                Turns.bumpTurn(session)
                return NativeOffloadResult(0, head + AgentGuide.guide(via))
            }
            "remembered" -> {
                val where = argv.drop(1).joinToString(" ").trim()
                if (where.isEmpty()) return NativeOffloadResult(2, tr(S.api_server_usage_vscreen_remembered_where_you))
                AgentLedger.remembered(where)
                Turns.bumpTurn(session)
                return NativeOffloadResult(0, tr(S.api_server_recorded_you_saved_the_agent, com.kilon.agentvscreen.BuildConfig.VERSION_NAME, where.take(80)))
            }
        }
        val passive = com.kilon.agentvscreen.cmd.CommandSpec.isPassiveReadOnly(argv)
        if (passive) com.kilon.agentvscreen.host.A11y.check(ctx, "command") else com.kilon.agentvscreen.host.A11y.use(ctx)
        val joinedTurn = Turns.beginCommand(session, passive)
        try {
            // 2.0.4-beta7: between commands the newest frame can be held back for up to a second; a command starts from it.
            com.kilon.agentvscreen.core.BackgroundOperation.currentDisplay()?.catchUp()
            val res0 = handler.handle(NativeOffloadRequest(listOf("vscreen") + argv, session))
            // 1.3 beta4: the agent's note is for an older version: what changed, and how to refresh it (AgentNews).
            val cur = com.kilon.agentvscreen.cmd.Call.current()
            val notice = AgentNews.notice(cur?.tokenId ?: "main", fresh, cur?.via ?: Abilities.Via.CLI, cur == null || cur.source == com.kilon.agentvscreen.cmd.Call.Source.LOCAL)
            // 2.0.0-beta11: the agent's permissions changed since its last reply (host/Permissions).
            val permNote = com.kilon.agentvscreen.host.Permissions.changeNotice(com.kilon.agentvscreen.cmd.Call.current())
            // First call after a long silence (likely a new conversation): one compact transport-matched pointer.
            val hint = if (notice == null && fresh && argv.first() != "help") when (cur?.via ?: Abilities.Via.CLI) {
                Abilities.Via.CLI -> tr(S.api_server_agent_vscreen_quick_usage_vscreen)
                Abilities.Via.MCP -> tr(S.api_server_quick_usage_mcp)
                Abilities.Via.HTTP -> tr(S.api_server_quick_usage_http)
            } else null
            return res0.copy(output = withNotices(res0.output, listOfNotNull(notice, permNote), hint))
        }
        finally { Turns.endCommand(joinedTurn) }
    }

    /**
     * Run a command for the caller of [r]: with its identity ([Call]: token, scope, peer), cancelled when the caller
     * goes away, and at most once per request id. Returns the result and whether it was a replay of an earlier run.
     */
    internal class ContinuationExecution(val run: RunBook.Run, val epoch: Long, val check: (Call) -> String?)

    internal fun runFor(
        r: Req,
        argv: List<String>,
        session: String,
        requestId: String?,
        onStep: ((String) -> Unit)? = null,
        continuation: ContinuationExecution? = null,
        onInitialResult: ((NativeOffloadResult) -> Unit)? = null,
    ): Pair<NativeOffloadResult, Boolean> {
        val auth = r.auth ?: return NativeOffloadResult(1, "", "BAD_TOKEN") to false
        if (com.kilon.agentvscreen.host.ThermalGuard.locked) return NativeOffloadResult(1, tr(S.api_server_thermal_stop) + com.kilon.agentvscreen.host.ThermalGuard.reason(), "THERMAL_STOP", data = com.kilon.agentvscreen.host.ThermalGuard.thermalErrorData()) to false
        val deferred = r.deferredCaller
        val t = if (deferred != null) deferred.liveToken() ?: return NativeOffloadResult(1, "BAD_TOKEN", "BAD_TOKEN") to false
            // Revoked while a batch was running: the rest of it is nobody's.
            else Tokens.byId(auth.token.id)?.takeIf { it.key == auth.token.key } ?: return NativeOffloadResult(1, "BAD_TOKEN", "BAD_TOKEN") to false
        // A batch is admitted as ordinary. Decide on actual argv/session before invoking a possibly blocking tool.
        if (HttpAdmission.command(argv) == HttpAdmission.Lane.WAIT && !r.allowWait(session))
            return NativeOffloadResult(1, "Request capacity reached; retry shortly.", "SERVER_BUSY") to false
        val via = when {
            r.path.startsWith("/mcp") -> Abilities.Via.MCP
            r.headers["x-vscreen-client"] == "cli" -> Abilities.Via.CLI
            else -> Abilities.Via.HTTP
        }
        val source = when {
            r.viaPublic -> Call.Source.PUBLIC
            r.viaBuiltinTailnet || r.peer?.isLoopbackAddress == false -> Call.Source.TAILNET
            else -> Call.Source.LOCAL
        }
        val scopes = if (r.viaPublic || t.publicOnly) t.scopes.intersect(Tokens.PUBLIC_SCOPES.toSet())
            .let { s -> if (r.viaPublic && r.publicScope != "operate") s.intersect(setOf("look")) else s } else t.scopes
        val call = Call(session, t.id, t.name, scopes, r.peerName, requestId, com.kilon.agentvscreen.I18n.code, t.trustUntil.takeIf { t.trusted } ?: 0L, via, source,
            srcAddr = if (r.viaPublic) r.headers["x-avs-public-src"]?.trim()?.take(64)?.takeIf { it.isNotEmpty() } else null)
        call.runOwner = r.publicGrantId?.takeIf { it.isNotBlank() } ?: t.id
        val receipt = continuation?.run ?: RunBook.Run(t.id, call.runOwner, session,
            argv.firstOrNull()?.takeIf { com.kilon.agentvscreen.cmd.CommandSpec.of(it) != null || it in com.kilon.agentvscreen.cmd.CommandSpec.TRANSPORT_WORDS } ?: "unknown",
            com.kilon.agentvscreen.cmd.CommandSpec.isPassiveReadOnly(argv))
        call.runReceipt = receipt
        if (continuation != null) {
            call.epoch = continuation.epoch
            call.deferredCheck = { continuation.check(call) }
        }
        call.progress = onStep
        val key = requestId?.let { "${if (deferred == null) "caller" else "continuation"}:${call.runOwner}:${t.id}:$it" }
        val flight = if (key == null) {
            Flight(call, receipt, false, Clock::monoMs).also { RunBook.remember(receipt, it.retention) }
        } else {
            val admission = flights.admit(key, idemMax) { Flight(call, receipt, true, idemClockMs) }
            val admitted = admission.handle ?: return NativeOffloadResult(1,
                tr(S.api_server_too_many_connections_at_once, idemMax), "SERVER_BUSY") to false
            if (admission.existing) {
                // Retrying an existing request joins its original session only after transport admission.
                val allowed = if (admitted.done.count == 0L) r.allowLargeResult() else r.allowWait(admitted.call.session)
                if (!allowed) return NativeOffloadResult(1, "Retry the same request shortly.", "SERVER_BUSY") to false
                admitted.waiters.incrementAndGet()
                val watch = watchDisconnect(r, admitted)
                try { admitted.done.await(15, TimeUnit.MINUTES) } finally { watch.interrupt() }
                return (admitted.res ?: NativeOffloadResult(1, "", "CANCELLED")) to true
            }
            admitted
        }
        call.captureAsyncAuthority = {
            val authority = deferred ?: DeferredCaller(r)
            val recheck: () -> Boolean = { authority.liveToken() != null }
            recheck
        }
        flight.waiters.incrementAndGet()
        val watch = watchDisconnect(r, flight)
        try {
            flight.run.begin()
            val raw = Call.with(call) { execOverride?.invoke(argv, session) ?: exec(argv, session) }
            flight.run.finish(raw.codeOrDefault, raw.exitCode == 0, raw.data)
            val res = raw.also { it.runReceipt = flight.run }
            flight.res = res
            // Bind any approved-tail alias while the origin still holds the run, even at capacity.
            onInitialResult?.invoke(res)
            return res to false
        } catch (t: Throwable) {
            if (flight.res == null) {
                flight.run.finish("INTERNAL_ERROR", false, null)
                flight.res = NativeOffloadResult(1, "INTERNAL_ERROR", "INTERNAL_ERROR")
            }
            throw t
        } finally {
            call.captureAsyncAuthority = null
            call.deferredCheck = null
            call.progress = null
            flight.done.countDown()
            flight.retention.complete()
            watch.interrupt()
        }
    }

    /**
     * 1.2: when the caller's connection goes away while its command runs, the command stops before its next step
     * (before, the phone kept working for nobody and held the screen). With a request id the caller gets
     * [GRACE_MS] to come back with the same id first.
     */
    private fun watchDisconnect(r: Req, f: Flight): Thread = Thread({
        val gone = try { r.sock?.getInputStream()?.read() ?: return@Thread; true } catch (e: Exception) { true }
        if (!gone || f.res != null || f.done.count == 0L || Thread.currentThread().isInterrupted) return@Thread
        val left = f.waiters.decrementAndGet()
        if (f.call.requestId != null) { try { Thread.sleep(GRACE_MS) } catch (e: InterruptedException) { return@Thread } }
        if ((f.call.requestId == null || f.waiters.get() <= 0) && left <= 0 && f.res == null && f.done.count != 0L) {
            if (f.retention.cancel()) AppLogger.info(TAG, "caller went away: cancelling ${f.call.session}")
        }
    }, "vscreen-http-watch").apply { isDaemon = true; start() }

    /** Picture URLs use the address the caller used (this phone: 127.0.0.1; a tailnet peer: our tailnet address). */
    fun shotUrl(name: String, r: Req? = null, v2: Boolean = true): String {
        val h = r?.headers?.get("host")?.takeIf { r.remote && it.isNotBlank() }
        return (if (h != null) "http://$h" else ApiConfig.baseUrl) + (if (v2) "/v2/shot/" else "/v1/shot/") + name
    }

    /**
     * POST /v2/run (and /v1/run, kept for one version). Body, any of:
     *   {"args":["act","tap Search"]} · {"cmd":"act \"tap Search\""} · {"command":"act","args":"tap Search","options":{"fast":true}}
     *   form a=…&a=… · `Content-Type: application/x-vscreen-hex` with one hex-encoded argument per line (the CLI)
     * plus optional "session", "request_id" (or headers X-VScreen-Session / X-VScreen-Request-Id).
     */
    private fun run(r: Req, auth: Auth, v2: Boolean): Resp {
        val ct = r.headers["content-type"].orEmpty()
        var json: JSONObject? = null
        val argv: List<String> = when {
            ct.startsWith("application/x-www-form-urlencoded") -> parseForm(r.bodyText)["a"].orEmpty()
            ct.startsWith("application/x-vscreen-hex") -> {
                val out = ArrayList<String>()
                for (l in r.bodyText.lines()) { val h = l.trim(); if (h.isEmpty()) continue; out += (unhex(h) ?: return Resp.err(400, "BAD_REQUEST", "bad hex argument")).let { if (it == "\u0000") "" else it } }
                out
            }
            else -> {
                json = runCatching { JSONObject(r.bodyText.ifBlank { "{}" }) }.getOrElse { return Resp.err(400, "BAD_JSON", "body must be JSON: {\"args\":[\"act\",\"tap Search\"]} or {\"cmd\":\"act \\\"tap Search\\\"\"}") }
                val command = json.optString("command").takeIf { it.isNotBlank() }
                if (command != null) {
                    val c = com.kilon.agentvscreen.cmd.CommandSpec.of(command) ?: return Resp.err(400, "UNKNOWN_COMMAND", command)
                    com.kilon.agentvscreen.cmd.CommandSpec.argvOf(c, json.opt("args")?.takeIf { it != JSONObject.NULL }?.toString(), json.optJSONObject("options"))
                } else json.optJSONArray("args")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                    ?: json.optString("cmd").takeIf { it.isNotBlank() }?.let { splitCommand(it) } ?: emptyList()
            }
        }
        val session = sessionOf(r, json)
        val requestId = (json?.optString("request_id")?.takeIf { it.isNotBlank() } ?: r.q("request_id") ?: r.headers["x-vscreen-request-id"])?.take(64)
        val streaming = v2 && r.accepts("text/event-stream")
        r.admit(if (streaming) HttpAdmission.Lane.WAIT else HttpAdmission.command(argv), session)?.let { return it }
        if (streaming) return Resp.sse { em ->
            val (res, replayed) = runFor(r, argv, session, requestId, onStep = { line -> quiet("sse-step") { em.send("step", line) } })
            quiet("sse-result") { em.send("result", envelope(res, session, requestId, replayed, r, true).toString()) }
            res.afterSend?.let { quiet("sse-after-send") { it() } }
        }
        val (res, replayed) = runFor(r, argv, session, requestId)
        val env = envelope(res, session, requestId, replayed, r, v2)
        val headers = mapOf("X-VScreen-Exit" to env.optInt("exit").toString(), "X-VScreen-Code" to env.optString("code"), "X-VScreen-Images" to env.optJSONArray("images").let { a -> (0 until (a?.length() ?: 0)).joinToString(",") { a!!.getJSONObject(it).optString("name") } }, "X-VScreen-Session" to session) +
            (if (v2) emptyMap() else mapOf("Deprecation" to "true", "Link" to "</v2/run>; rel=\"successor-version\""))
        return (if (r.q("format") == "text" || r.headers["accept"]?.startsWith("text/plain") == true) Resp.text(env.optString("text"), 200, headers)
        else Resp.json(env, 200, headers)).withAfterSend(res.afterSend)
    }

    /**
     * The reply to a command.
     *
     * /v2: {ok, code, exit, next, session, request_id, replayed, text, images[], …data}. `ok` is true only when the
     * command did what was asked: a stretch that stopped at a step is ok=false, exit=1, with the code of the step.
     * The command's structured data (outcome, steps[], screen{…elements[]}, notes[] for act / launch) sits beside the text.
     * /v1 (deprecated, one more version): as 1.1 — a stretch that stopped at a step still says ok=true, exit=0.
     */
    private fun envelope(res: NativeOffloadResult, session: String, requestId: String?, replayed: Boolean, r: Req, v2: Boolean): JSONObject {
        val all = ShotStore.refs(res.output)
        // 1.4.0-beta2: clients get only pictures that say something new (ImagePolicy). 1.4.0-beta5: the CLI too (test:
        // it got a fresh copy of an unchanged screen every time and its text never said "no picture"); it still gets
        // them at full size, since it prints paths instead of feeding a model directly.
        val cli = r.headers["x-vscreen-client"] == "cli"
        val shots = if (!v2) all else ImagePolicy.pick(res, all)
        val text = ShotStore.IN_TEXT.replace(res.output) { m -> val n = m.groupValues[1]; if (n in shots) shotUrl(n, r, v2) else ImagePolicy.leftOut() }
        val meter = com.kilon.agentvscreen.core.Meter.of(
            text,
            com.kilon.agentvscreen.core.Meter.sentDimensions(ctx, res, shots, fullSize = cli || !v2),
            structured = if (v2) res.data?.toString() else null,
        )
        val exit = if (!v2 && res.softFail) 0 else res.exitCode
        val code = if (!v2 && res.softFail) "OK" else res.codeOrDefault
        val o = if (v2) res.data?.let { projectShotRefs(it) { name -> shotUrl(name, r) } } ?: JSONObject()
        else JSONObject().put("data", text.trim().takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject.NULL)
        o.put("ok", exit == 0).put("exit", exit).put("code", if (v2 || exit != 0) code else JSONObject.NULL).put("session", session).put("text", text)
            .put("images", JSONArray(shots.map { n -> JSONObject().put("name", n).put("full_url", shotUrl(n, r, v2))
                .put("url", if (cli || !v2) shotUrl(n, r, v2) else shotUrl(ImagePolicy.sendName(ctx, res, n), r, v2)) }))
            .put("meter", meter.json())
            .put("returned_at", res.data?.optLong("returned_at")?.takeIf { it > 0L } ?: System.currentTimeMillis())
        if (v2) {
            o.put("next", com.kilon.agentvscreen.cmd.Codes.next(code).takeIf { exit != 0 } ?: "none")
            requestId?.let { o.put("request_id", it) }
            if (replayed) o.put("replayed", true)
        }
        return o
    }

    private fun shot(name: String): Resp {
        val f = ShotStore.file(ctx, name) ?: return Resp.err(404, "NO_SHOT", tr(S.api_server_no_such_picture_only_the, name))
        return Resp(200, "image/jpeg", f.readBytes())
    }

    private fun events(r: Req, @Suppress("UNUSED_PARAMETER") auth: Auth): Resp {
        val wait = r.q("wait")?.let { com.kilon.agentvscreen.cmd.VScreenOptions.durationMs(it) } ?: 0L
        val session = sessionOf(r)
        r.admit(if (wait > 0) HttpAdmission.Lane.WAIT else HttpAdmission.Lane.NORMAL, session)?.let { return it }
        val evs = EventHub.take(session, wait, r.q("again") in setOf("1", "true"))
        return Resp.json(JSONObject().put("ok", true).put("events", JSONArray(evs)))
    }

    private var cliCache: String? = null
    private fun cliScript(): String = (cliCache ?: ctx.assets.open("cli/vscreen.sh").bufferedReader().readText().also { cliCache = it })
        .replace(CLI_LANG) { it.groupValues[2] }
        .replace("@@PORT@@", ApiConfig.port.toString()).replace("@@VERSION@@", cliVersion())

    internal fun cliVersion() = "${BuildConfig.VERSION_NAME}-en"

    companion object {
        /** Only an explicitly unknown op permits another operation on the same daemon. */
        internal fun configureGate(
            wantTail: Boolean, atomic: () -> Result<Pair<Int, String?>>,
            tail: (IBinder) -> Result<String?>, start: (IBinder) -> Result<Int>,
        ): GateConfigResult? {
            fun failed(op: Int, reason: String) = AppLogger.warning("ApiServer", "Gate op $op failed: $reason")
            fun result(op: Int, port: Int, owns: Boolean, address: String?): GateConfigResult? {
                if (port <= 0) { failed(op, "bound port=$port"); return null }
                return GateConfigResult(port, owns, if (owns) address else null)
            }
            val reply = atomic()
            reply.getOrNull()?.let { (port, addr) -> return result(7, port, wantTail, addr) }
            val error = reply.exceptionOrNull()!!
            failed(7, error.techMessage())
            if (error !is VScreenRemoteDisplay.UnknownGateOp || error.op != 7) return null
            val service = error.service
            val tailSet = tail(service).onFailure {
                failed(6, it.techMessage())
                if (it !is VScreenRemoteDisplay.UnknownGateOp || it.op != 6 || it.service !== service) return null
            }
            val port = start(service).getOrElse { failed(0, it.techMessage()); return null }
            return result(0, port, wantTail && tailSet.isSuccess, tailSet.getOrNull())
        }

        /**
         * 2.0.1-beta1 (test: `vscreen status` after an update printed the "what changed" notice before its JSON, and
         * the agent's parser broke): notices go before a text reply and after the hint line, but INTO a JSON reply,
         * as `"notices": [...]`, so it stays one valid object.
         */
        internal fun withNotices(output: String, before: List<String>, hint: String?): String {
            if (before.isEmpty() && hint == null) return output
            val t = output.trim()
            if (t.startsWith("{") && t.endsWith("}")) {
                val o = runCatching { org.json.JSONObject(t) }.getOrNull()
                if (o != null) {
                    val arr = org.json.JSONArray()
                    (before + listOfNotNull(hint)).forEach { arr.put(it) }
                    o.put("notices", arr)
                    return (if ('\n' in t) o.toString(2) else o.toString()) + "\n"
                }
            }
            val head = before.joinToString("") { it + "\n" }
            return if (hint == null) head + output else head + output.trimEnd() + "\n\n" + hint + "\n"
        }
        private val HEALTH_PATHS = setOf("/", "/v1/ping", "/v2/ping")
        private val OPEN_PATHS = setOf("/v1/help", "/v2/help", "/v2/codes", "/cli", "/skill", "/memory", "/v2/pair/exchange")
        const val MAX_CONN = HttpCore.MAX_CONN
        const val MAX_HEAD = HttpCore.MAX_HEAD
        const val MAX_BODY = HttpCore.MAX_BODY
        const val HEAD_MS = HttpCore.HEAD_MS
        const val BODY_MS = HttpCore.BODY_MS
        const val SKEW_S = 300L
        const val MAX_FAILS = HttpCore.MAX_FAILS
        const val LOCK_MS = HttpCore.LOCK_MS
        const val GRACE_MS = 3_000L
        const val IDEM_MS = RunBook.FLIGHT_TTL_MS
        const val IDEM_MAX = RunBook.FLIGHT_LIMIT

        /** What a signed request signs. K = sha256hex(token secret). Pure. */
        fun signature(key: String, time: String, nonce: String, method: String, target: String, body: ByteArray): String =
            Tokens.sha256("$key\n$time\n$nonce\n${method.uppercase()}\n$target\n${Tokens.sha256(body)}\n$key")

        /** What a reply to a signed request carries in X-VScreen-Proof. Pure. */
        fun proof(key: String, nonce: String, body: ByteArray): String = Tokens.sha256("$key\n$nonce\nresp\n${Tokens.sha256(body)}\n$key")

        fun unhex(h: String): String? {
            if (h.length % 2 != 0 || !h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            return String(ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, Charsets.UTF_8)
        }

        private val CLI_LANG = Regex("«([^|»]*)\\|([^»]*)»")

        fun constTimeEq(a: String, b: String): Boolean {
            if (a.length != b.length) return false
            var d = 0; for (i in a.indices) d = d or (a[i].code xor b[i].code); return d == 0
        }

        /** Tailscale hands out 100.64.0.0/10 (CGNAT) addresses. */
        fun isTailnet(a: InetAddress?): Boolean {
            val b = (a as? java.net.Inet4Address)?.address ?: return false
            return (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
        }

        internal data class TailnetEndpoint(val address: InetAddress, val networkHandle: Long)

        /**
         * This phone's address (and Android [android.net.Network.getNetworkHandle] identity) in the system Tailscale
         * app's tailnet, if connected. Tracking [networkHandle] lets callers detect when Tailscale tears down and
         * recreates `tun0` with the exact same IPv4 address.
         */
        internal fun tailnetEndpoint(): TailnetEndpoint? = runCatching {
            val cm = com.kilon.agentvscreen.core.BackgroundOperation.appContextOrNull()?.getSystemService(android.net.ConnectivityManager::class.java) ?: return@runCatching null
            @Suppress("DEPRECATION")
            for (net in cm.allNetworks) {
                if (cm.getNetworkCapabilities(net)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) != true) continue
                val addr = cm.getLinkProperties(net)?.linkAddresses.orEmpty().map { it.address }.firstOrNull { isTailnet(it) }
                if (addr != null) return@runCatching TailnetEndpoint(addr, net.networkHandle)
            }
            null
        }.getOrNull()

        /**
         * This phone's address in the system Tailscale app's tailnet, if it is connected. 1.2: only addresses of a VPN
         * network count. Carriers also hand out 100.64.0.0/10 (carrier-grade NAT) on the mobile interface; taking
         * "any interface with such an address" could have put the server on the mobile network.
         */
        fun tailnetAddress(): InetAddress? = tailnetEndpoint()?.address

        fun parseForm(s: String): Map<String, List<String>> = HttpCore.parseForm(s)

        /** Shell-like split: spaces separate, "…" and '…' group, backslash escapes inside "…" and outside quotes. */
        fun splitCommand(s: String): List<String> {
            val out = ArrayList<String>(); val cur = StringBuilder(); var inTok = false
            var i = 0; var q: Char? = null
            while (i < s.length) {
                val c = s[i]
                when {
                    q == '\'' -> if (c == '\'') q = null else cur.append(c)
                    q == '"' -> when {
                        c == '"' -> q = null
                        c == '\\' && i + 1 < s.length && s[i + 1] in "\"\\$`" -> { cur.append(s[i + 1]); i++ }
                        else -> cur.append(c)
                    }
                    c == '"' || c == '\'' -> { q = c; inTok = true }
                    c == '\\' && i + 1 < s.length -> { cur.append(s[i + 1]); i++; inTok = true }
                    c.isWhitespace() -> { if (inTok) { out += cur.toString(); cur.clear(); inTok = false } }
                    else -> { cur.append(c); inTok = true }
                }
                i++
            }
            if (inTok) out += cur.toString()
            return out.let { if (it.firstOrNull() == "vscreen") it.drop(1) else it }
        }
    }
}
