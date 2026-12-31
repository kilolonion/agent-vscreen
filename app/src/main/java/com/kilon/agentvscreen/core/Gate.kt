package com.kilon.agentvscreen.core

import android.os.SystemClock
import com.kilon.agentvscreen.api.ApiConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 2.0.0-beta2 [Gate]: byte-level TCP forwarder living in the privileged [VScreenDisplayService] process
 * (Shizuku daemon or RootMain).
 *
 * Holds the public loopback port (18765..18774 by default) and forwards bytes untouched to the app's
 * internal ApiServer port (18775..18784). When the app process is frozen or killed (heartbeat stale or
 * internal connect refused), Gate wakes it via `am unfreeze` (SDK >= 34) + `am start-foreground-service`
 * and waits up to [WAKE_WAIT_MS] for a heartbeat before returning an explicit HTTP 503 `NOT_READY`.
 */
internal class Gate(
    private val service: VScreenDisplayService?,
    private val clock: Clock = SystemClockImpl,
    private val shell: Shell = ProcessShell,
    private val cancelAgentFingers: () -> Int = { service?.cancelAgentFingersOnAllDisplays() ?: 0 },
    private val sleepFn: ((Long) -> Unit)? = null,
    private val startWatchThread: Boolean = true,
    private val appResponsive: (() -> Boolean)? = null,
    private val holdFile: java.io.File = java.io.File(HOLD_FILE),
    private val readWchan: ((Collection<String>) -> List<Pair<String, String>>?)? = null,
    private val resolveLaunchers: (() -> Set<String>)? = null,
    private val watchdog: LoopWatchdog = if (service != null) LoopWatchdog.process else LoopWatchdog(),
    private val tailnetEndpoint: (() -> TailnetEndpoint?)? = null,
    private val tailWatchMs: Long = TAILNET_WATCH_MS,
    private val allowLoopbackTailnetPeer: Boolean = false,
) {
    internal data class TailnetEndpoint(val address: InetAddress, val ifIndex: Int)
    /** Atomic forwarding target snapshot read together when opening an upstream connection + writing tailnet preface. */
    private data class ForwardTarget(val internalPort: Int, val tailnetEnabled: Boolean, val tailSecret: String)

    fun interface Clock {
        fun nowMs(): Long
    }

    fun interface Shell {
        fun run(argv: List<String>, timeoutMs: Long): Int
    }

    private object SystemClockImpl : Clock {
        override fun nowMs(): Long = SystemClock.elapsedRealtime()
    }

    private object ProcessShell : Shell {
        override fun run(argv: List<String>, timeoutMs: Long): Int {
            val p = ProcessBuilder(argv).redirectErrorStream(true).start()
            val drain = Thread {
                runCatching { p.inputStream.use { inp -> val b = ByteArray(1024); while (inp.read(b) >= 0) {} } }
            }.apply { isDaemon = true; name = "vscreen-gate-sh"; start() }
            val done = runCatching { p.waitFor(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!done) runCatching { p.destroyForcibly() }
            drain.join(500)
            return if (done) p.exitValue() else 124
        }
    }

    private val lifecycleLock = Any()
    private val holdLock = Any()
    private val wakeLock = ReentrantLock()
    private val wakeCond = wakeLock.newCondition()

    @Volatile var boundPort: Int = 0; private set
    @Volatile private var stopped: Boolean = false
    @Volatile private var server: ServerSocket? = null
    @Volatile private var wantPortStart: Int = 0
    @Volatile var internalPort: Int = 0; private set
    /** The app's key ([GateSeal]); until the app has given it, one that nobody can answer to. */
    @Volatile private var seal: ByteArray = GateSeal.key
    @Volatile private var forwardTarget = ForwardTarget(0, false, "")
    @Volatile private var pkg: String = ""
    @Volatile private var processName: String = ""
    @Volatile private var sdk: Int = 0

    @Volatile private var lastBeatMs: Long = 0L
    @Volatile private var hasBeat: Boolean = false
    private val beatSeq = AtomicLong(0L)
    private val cancelledForCurrentStale = AtomicBoolean(false)

    // 2.0.0-beta5 (5.1 & 5.8 #1): held app processes frozen between turns (owned by Gate so crash/force-stop still unholds).
    private val heldProcs = ArrayList<String>()
    @Volatile private var hasHeldProcs: Boolean = false
    @Volatile private var holdSinceMs: Long = 0L
    @Volatile private var holdDeadlineMs: Long = 0L

    private val activeConns = AtomicInteger(0)
    private val openSockets = Collections.synchronizedSet(HashSet<Socket>())
    @Volatile private var watchHandle: LoopWatchdog.Handle? = null
    @Volatile private var acceptHandle: LoopWatchdog.Handle? = null
    @Volatile private var tailnetEnabled: Boolean = false
    @Volatile private var tailSecret: String = ""
    @Volatile private var tailServer: ServerSocket? = null
    @Volatile var tailAddress: String? = null; private set
    @Volatile private var tailBoundPort: Int = 0
    @Volatile private var tailIfIndex: Int = -1
    @Volatile var tailBindGeneration: Long = 0L; private set
    @Volatile private var tailAcceptHandle: LoopWatchdog.Handle? = null
    @Volatile private var tailWatchHandle: LoopWatchdog.Handle? = null
    private val tailWakeLock = ReentrantLock()
    private val tailWakeCond = tailWakeLock.newCondition()

    // Public MCP wake-forwarder (127.0.0.1:18785 for Funnel/ngrok or 127.0.0.1:18790 for Cloudflare -> PublicServer internal port).
    @Volatile private var pubServer: ServerSocket? = null
    @Volatile var pubBoundPort: Int = 0; private set
    @Volatile private var pubInternalPort: Int = 0
    @Volatile private var pubAcceptHandle: LoopWatchdog.Handle? = null
    private val pubReadyLock = ReentrantLock()
    private val pubReadyCond = pubReadyLock.newCondition()

    // Stats & wake state (guarded by wakeLock for updates, read cleanly via statusJson).
    @Volatile private var staleCount: Long = 0L
    @Volatile private var wakeOk: Long = 0L
    @Volatile private var wakeFail: Long = 0L
    @Volatile private var notReady: Long = 0L
    @Volatile private var lastWakeMs: Long = 0L
    @Volatile private var lastWakeCmds: List<String> = emptyList()

    private var wakeInProgress: Boolean = false
    private var wakeGen: Long = 0L
    private var lastWakeSucceeded: Boolean = false
    private var consecutiveWakeFails: Int = 0
    private var cooldownUntilMs: Long = 0L

    // Start only after the service is initialized. An early hold must not overwrite the recovery file
    // before this worker even gets scheduled (holdLock alone would not enforce that order).
    private var startupCleanup: Thread? = null
    internal fun startCleanup() = Thread({
        val start = clock.nowMs()
        runCatching { cleanupLeftoverHolds() }
            .onSuccess { logInfo("startup cleanup: thawed=$it elapsed=${clock.nowMs() - start}ms") }
            .onFailure { logWarn("startup cleanup failed after ${clock.nowMs() - start}ms: ${it.message}") }
    }, "vscreen-gate-cleanup").apply { isDaemon = true; startupCleanup = this; start() }

    /**
     * Atomically update loopback port, internal target, and system-Tailscale listener + secret under [lifecycleLock]
     * before pulsing [beat]. Prevents any connection from seeing a new internal port paired with an old secret or vice versa.
     */
    fun configure(
        wantPort: Int,
        internalPort: Int,
        pkg: String,
        processName: String,
        sdk: Int,
        tailEnabled: Boolean,
        tailSecret: String,
        seal: ByteArray = GateSeal.key,
    ): Pair<Int, String?> {
        if (wantPort !in 1..65535 || internalPort !in 1..65535 || seal.size != GateSeal.KEY) return -1 to null
        val spanEnd = minOf(wantPort + ApiConfig.PORT_SPAN, 65536)
        synchronized(lifecycleLock) {
            stopped = false
            this.seal = seal
            this.tailnetEnabled = tailEnabled
            this.tailSecret = if (tailEnabled) tailSecret else ""
            val cur = server
            if (cur != null && !cur.isClosed && wantPortStart == wantPort && boundPort in wantPort until spanEnd) {
                this.internalPort = internalPort
                this.forwardTarget = ForwardTarget(internalPort, tailEnabled, this.tailSecret)
                this.pkg = pkg
                this.processName = processName
                this.sdk = sdk
                if (tailEnabled) {
                    syncTailnetOnceLocked()
                    ensureTailWatchLocked()
                } else {
                    closeTailListenerLocked(stopWatch = true)
                }
                beat()
                ensureWatchThreadLocked()
                return boundPort to tailAddress
            }
            closeListenerLocked()
            for (p in wantPort until spanEnd) {
                val ss = ServerSocket()
                try {
                    ss.reuseAddress = true
                    ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), p), 50)
                } catch (_: Exception) {
                    runCatching { ss.close() }
                    continue
                }
                server = ss
                boundPort = p
                wantPortStart = wantPort
                this.internalPort = internalPort
                this.forwardTarget = ForwardTarget(internalPort, tailEnabled, this.tailSecret)
                this.pkg = pkg
                this.processName = processName
                this.sdk = sdk
                acceptHandle = watchdog.startLoop(
                    name = "vscreen-gate-accept",
                    critical = true,
                    shouldRun = { !stopped && !ss.isClosed },
                ) { ctx -> acceptLoop(ss, ctx) }
                if (tailEnabled) {
                    syncTailnetOnceLocked()
                    ensureTailWatchLocked()
                }
                beat()
                ensureWatchThreadLocked()
                return p to tailAddress
            }
            this.forwardTarget = ForwardTarget(0, false, "")
            return -1 to null
        }
    }

    fun start(wantPort: Int, internalPort: Int, pkg: String, processName: String, sdk: Int, seal: ByteArray = GateSeal.key): Int =
        configure(wantPort, internalPort, pkg, processName, sdk, tailnetEnabled, tailSecret, seal).first

    fun beat() {
        lastBeatMs = clock.nowMs()
        hasBeat = true
        beatSeq.incrementAndGet()
        cancelledForCurrentStale.set(false)
        wakeLock.withLock {
            consecutiveWakeFails = 0
            cooldownUntilMs = 0L
            wakeCond.signalAll()
        }
    }

    fun stop() {
        runCatching { unhold() }
        synchronized(lifecycleLock) {
            stopped = true
            tailnetEnabled = false
            tailSecret = ""
            forwardTarget = ForwardTarget(0, false, "")
            watchHandle?.stop()
            watchHandle = null
            closePublicListenerLocked()
            closeListenerLocked()
            hasBeat = false
            cancelledForCurrentStale.set(false)
        }
    }

    /**
     * Configure Gate's public MCP loopback wake-forwarder ([listenPort] e.g. 18785 or 18790 -> [internalPort]).
     * Survives On-Demand sleep so incoming Cloudflare / Funnel / ngrok connections wake HostService automatically.
     */
    fun configurePublic(listenPort: Int, internalPort: Int, seal: ByteArray = GateSeal.key): Int {
        if (listenPort !in 1..65535 || internalPort !in 0..65535 || seal.size != GateSeal.KEY) return -1
        return synchronized(lifecycleLock) {
            if (stopped) return@synchronized -1
            this.seal = seal
            val cur = pubServer
            if (cur != null && !cur.isClosed && pubBoundPort == listenPort) {
                pubInternalPort = internalPort
                pubReadyLock.withLock { pubReadyCond.signalAll() }
                return@synchronized pubBoundPort
            }
            closePublicListenerLocked()
            val ss = ServerSocket()
            try {
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), listenPort), 50)
            } catch (e: Exception) {
                runCatching { ss.close() }
                logWarn("public gate bind 127.0.0.1:$listenPort failed: ${e.message}")
                return@synchronized -1
            }
            pubServer = ss
            pubBoundPort = listenPort
            pubInternalPort = internalPort
            pubAcceptHandle = watchdog.startLoop(
                name = "vscreen-gate-pub-accept",
                critical = false,
                shouldRun = { !stopped && !ss.isClosed },
            ) { ctx -> acceptPublicLoop(ss, ctx) }
            pubReadyLock.withLock { pubReadyCond.signalAll() }
            logInfo("public gate listening on 127.0.0.1:$listenPort -> internal 127.0.0.1:$internalPort")
            listenPort
        }
    }

    fun stopPublic() = synchronized(lifecycleLock) { closePublicListenerLocked() }

    private fun closePublicListenerLocked() {
        pubAcceptHandle?.stop()
        pubAcceptHandle = null
        val ps = pubServer
        pubServer = null
        pubBoundPort = 0
        pubInternalPort = 0
        runCatching { ps?.close() }
        pubReadyLock.withLock { pubReadyCond.signalAll() }
    }

    /**
     * Configure the privileged system-Tailscale listener (`100.64.0.0/10`) so On-Demand mode can wake a frozen
     * or killed app process when remote clients connect over system Tailscale.
     */
    fun setTailnet(enabled: Boolean, secret: String): String? = synchronized(lifecycleLock) {
        tailnetEnabled = enabled
        tailSecret = if (enabled) secret else ""
        forwardTarget = ForwardTarget(internalPort, enabled, tailSecret)
        if (!enabled || stopped || boundPort <= 0) {
            closeTailListenerLocked(stopWatch = true)
        } else {
            syncTailnetOnceLocked()
            ensureTailWatchLocked()
        }
        tailAddress
    }

    private fun closeTailListenerLocked(stopWatch: Boolean) {
        if (stopWatch) {
            tailWatchHandle?.stop()
            tailWatchHandle = null
            tailWakeLock.withLock { tailWakeCond.signalAll() }
        }
        tailAcceptHandle?.stop()
        tailAcceptHandle = null
        val ts = tailServer
        tailServer = null
        tailAddress = null
        tailBoundPort = 0
        tailIfIndex = -1
        runCatching { ts?.close() }
    }

    private fun ensureTailWatchLocked() {
        if (tailWatchHandle?.alive == true) return
        tailWatchHandle = watchdog.startLoop(
            name = "vscreen-gate-tail-watch",
            critical = false,
            shouldRun = { !stopped && tailnetEnabled && boundPort > 0 },
        ) { ctx ->
            while (ctx.active) {
                ctx.beat()
                synchronized(lifecycleLock) {
                    if (!stopped && tailnetEnabled && boundPort > 0) {
                        syncTailnetOnceLocked()
                    }
                }
                tailWakeLock.withLock {
                    if (!stopped && tailnetEnabled && boundPort > 0) {
                        tailWakeCond.await(tailWatchMs.coerceAtLeast(50L), TimeUnit.MILLISECONDS)
                    }
                }
            }
        }
    }

    private fun syncTailnetOnceLocked() {
        val port = boundPort
        if (port <= 0) return
        val ep = runCatching { (tailnetEndpoint ?: ::defaultTailnetEndpoint)() }.getOrNull()
        val cur = tailServer
        val healthy = cur != null && !cur.isClosed &&
            tailAcceptHandle?.alive == true &&
            ep != null &&
            ep.address.hostAddress == tailAddress &&
            ep.ifIndex == tailIfIndex &&
            tailBoundPort == port
        if (healthy) return

        closeTailListenerLocked(stopWatch = false)
        if (ep == null) return

        val ss = ServerSocket()
        try {
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(ep.address, port), 50)
        } catch (e: Exception) {
            runCatching { ss.close() }
            logWarn("tailnet bind ${ep.address.hostAddress}:$port failed: ${e.message}")
            return
        }
        tailServer = ss
        tailAddress = ep.address.hostAddress
        tailBoundPort = port
        tailIfIndex = ep.ifIndex
        tailBindGeneration++
        val boundAddr = ep.address.hostAddress.orEmpty()
        logInfo("tailnet listening on $boundAddr:$port (ifindex=${ep.ifIndex}) -> internal 127.0.0.1:$internalPort")
        tailAcceptHandle = watchdog.startLoop(
            name = "vscreen-gate-tail-accept",
            critical = false,
            shouldRun = { !stopped && tailnetEnabled && !ss.isClosed },
        ) { ctx -> acceptLoop(ss, ctx, viaTailnet = true, localTailAddr = boundAddr) }
    }

    private fun defaultTailnetEndpoint(): TailnetEndpoint? = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return@runCatching null
        for (nif in ifaces) {
            val name = nif.name.orEmpty()
            if (!name.startsWith("tun") || !nif.isUp || nif.isLoopback) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (isTailnet(addr)) return@runCatching TailnetEndpoint(addr, nif.index)
            }
        }
        // Native tailscaled bypasses VpnService. RootBackend also runs Gate as shell when su 2000 works.
        val nif = kernelTailnetInterface(android.os.Process.myUid(), ifaces) { it.name } ?: return@runCatching null
        kernelTailnetEndpoint(nif.index, nif.isUp, nif.isLoopback, nif.isPointToPoint, nif.inetAddresses.toList()) { addr ->
            // A ServerSocket binds a local IP, not an interface. Reject an address shared with another link.
            ifaces.any { it !== nif && it.inetAddresses.asSequence().contains(addr) }
        }
    }.getOrNull()

    private fun closeListenerLocked() {
        closeTailListenerLocked(stopWatch = true)
        acceptHandle?.stop()
        acceptHandle = null
        val ss = server
        server = null
        boundPort = 0
        wantPortStart = 0
        internalPort = 0
        runCatching { ss?.close() }
        val snap = synchronized(openSockets) { openSockets.toList().also { openSockets.clear() } }
        snap.forEach { s -> runCatching { s.close() } }
    }

    /**
     * 2.0.0-beta5 (5.1) + 2.0.0-beta6 (5.9 / 6.9): freeze [processes] via `am freeze --sticky`, record to [holdFile],
     * auto-unhold after [maxMs]. Gate itself (privileged side) refuses system_server, com.android.systemui, current
     * launcher(s), Shizuku, our own package, and any non-package-shaped process name without relying on App filtering.
     */
    fun hold(processes: List<String>, maxMs: Long = HOLD_MAX_MS): Int {
        startupCleanup?.join()
        val own = pkg.ifBlank { com.kilon.agentvscreen.BuildConfig.APPLICATION_ID }
        val launchers = runCatching { (resolveLaunchers ?: ::defaultResolveLaunchers)() }.getOrDefault(emptySet())
        val clean = ArrayList<String>()
        val seen = HashSet<String>()
        for (raw in processes) {
            val proc = raw.trim()
            if (proc.isEmpty() || !seen.add(proc)) continue
            if (!isHoldableProcess(proc, own, launchers)) {
                logWarn("hold: refused protected or invalid process '$proc'")
                continue
            }
            clean += proc
            if (clean.size >= HOLD_MAX_PROCS) break
        }
        if (clean.isEmpty()) return 0
        val effMaxMs = maxMs.coerceIn(1_000L, HOLD_MAX_MS)
        val frozenCount: Int
        synchronized(holdLock) {
            if (heldProcs.isNotEmpty()) unholdLocked()
            val frozen = ArrayList<String>(clean.size)
            for (proc in clean) {
                val rc = runCatching { shell.run(listOf("am", "freeze", "--sticky", proc), SHELL_TIMEOUT_MS) }.getOrDefault(-1)
                if (rc == 0) {
                    frozen += proc
                } else {
                    logWarn("hold: am freeze --sticky $proc failed (rc=$rc)")
                }
            }
            if (frozen.isNotEmpty()) {
                val now = clock.nowMs()
                heldProcs.addAll(frozen)
                hasHeldProcs = true
                holdSinceMs = now
                holdDeadlineMs = now + effMaxMs
                writeHoldFile(frozen)
                logInfo("hold: froze ${frozen.size} proc(s): ${frozen.joinToString(",")} (max_ms=$effMaxMs)")
            }
            frozenCount = frozen.size
        }
        if (frozenCount > 0) {
            synchronized(lifecycleLock) {
                if (!stopped) ensureWatchThreadLocked()
            }
        }
        return frozenCount
    }

    /**
     * 2.0.0-beta5 (5.1 & 5.8 #1): unfreeze all held processes and remove [holdFile].
     * Per 5.8 #1: runs `am unfreeze --sticky` (clears sticky flag) then `am unfreeze` (actual thaw on API 34/35);
     * when WCHAN is readable and a process remains in `do_freezer_trap`, retries `am unfreeze` once and logs a warning.
     */
    fun unhold(): Int = synchronized(holdLock) { unholdLocked() }

    /** 2.0.0-beta5 (5.1): startup recovery — unhold any processes left in [holdFile] from a prior crash and delete it. */
    internal fun cleanupLeftoverHolds(): Int = synchronized(holdLock) {
        val leftover = readHoldFile()
        if (leftover.isEmpty()) {
            deleteHoldFile()
            return 0
        }
        logWarn("startup cleanup: unholding ${leftover.size} leftover proc(s): ${leftover.joinToString(",")}")
        deleteHoldFile()
        unfreezeProcesses(leftover)
        leftover.size
    }

    private fun unholdLocked(): Int {
        val snap = if (heldProcs.isNotEmpty()) {
            heldProcs.toList().also { heldProcs.clear() }
        } else {
            readHoldFile()
        }
        hasHeldProcs = false
        holdSinceMs = 0L
        holdDeadlineMs = 0L
        deleteHoldFile()
        if (snap.isEmpty()) return 0
        unfreezeProcesses(snap)
        logInfo("unhold: thawed ${snap.size} proc(s): ${snap.joinToString(",")}")
        return snap.size
    }

    private fun unfreezeProcesses(procs: List<String>) {
        for (proc in procs) {
            runCatching { shell.run(listOf("am", "unfreeze", "--sticky", proc), SHELL_TIMEOUT_MS) }
            runCatching { shell.run(listOf("am", "unfreeze", proc), SHELL_TIMEOUT_MS) }
        }
        val wchans = runCatching { (readWchan ?: ::defaultReadWchan)(procs) }.getOrNull() ?: return
        for (proc in procs) {
            val stuck = wchans.any { (wchan, name) -> name == proc && wchan == FREEZER_WCHAN }
            if (stuck) {
                logWarn("unhold: $proc still in $FREEZER_WCHAN after unfreeze; retrying am unfreeze")
                runCatching { shell.run(listOf("am", "unfreeze", proc), SHELL_TIMEOUT_MS) }
            }
        }
    }

    private fun defaultReadWchan(procs: Collection<String>): List<Pair<String, String>>? {
        if (procs.isEmpty()) return emptyList()
        val p = ProcessBuilder("ps", "-A", "-o", "WCHAN:32,NAME").redirectErrorStream(true).start()
        val buf = StringBuilder()
        val reader = Thread {
            runCatching {
                p.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { buf.append(it).append('\n') }
                }
            }
        }.apply { isDaemon = true; name = "vscreen-gate-ps"; start() }
        val done = runCatching { p.waitFor(SHELL_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!done) runCatching { p.destroyForcibly() }
        reader.join(500)
        if (!done || p.exitValue() != 0) return null
        return parseWchanOutput(buf.toString())
    }

    @Volatile private var cachedLaunchersAtMs: Long = 0L
    @Volatile private var cachedLaunchers: Set<String> = emptySet()

    private fun defaultResolveLaunchers(): Set<String> {
        val now = clock.nowMs()
        if (cachedLaunchers.isNotEmpty() && now - cachedLaunchersAtMs < LAUNCHER_CACHE_MS) {
            return cachedLaunchers
        }
        val p = ProcessBuilder(
            "cmd", "package", "query-activities", "--brief",
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME",
        ).redirectErrorStream(true).start()
        val buf = StringBuilder()
        val reader = Thread {
            runCatching {
                p.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { buf.append(it).append('\n') }
                }
            }
        }.apply { isDaemon = true; name = "vscreen-gate-home"; start() }
        val done = runCatching { p.waitFor(SHELL_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!done) runCatching { p.destroyForcibly() }
        reader.join(500)
        val parsed = if (done && p.exitValue() == 0) parseLauncherOutput(buf.toString()) else emptySet()
        if (parsed.isNotEmpty()) {
            cachedLaunchers = parsed
            cachedLaunchersAtMs = now
        }
        return parsed.ifEmpty { cachedLaunchers }
    }

    private fun writeHoldFile(procs: List<String>) {
        runCatching { ShellFile.write(holdFile, procs.joinToString("\n") + "\n") }.onFailure { logWarn("hold: failed writing ${holdFile.path}: ${it.message}") }
    }

    private fun readHoldFile(): List<String> = runCatching {
        if (!holdFile.isFile || VScreenDisplayService.isSymlink(holdFile)) return@runCatching emptyList()
        val own = pkg.ifBlank { com.kilon.agentvscreen.BuildConfig.APPLICATION_ID }
        val launchers = runCatching { (resolveLaunchers ?: ::defaultResolveLaunchers)() }.getOrDefault(emptySet())
        holdFile.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && isHoldableProcess(it, own, launchers) }
            .distinct()
            .take(HOLD_MAX_PROCS)
    }.getOrDefault(emptyList())

    private fun deleteHoldFile() {
        runCatching { if (holdFile.exists() || VScreenDisplayService.isSymlink(holdFile)) holdFile.delete() }
    }

    internal fun heldProcsSnapshot(): List<String> = synchronized(holdLock) { heldProcs.toList() }

    /**
     * 2.0.0-beta5 (5.1): auto-unhold held processes if [HOLD_MAX_MS] elapsed or if app heartbeat is stale past
     * [HOLD_STALE_MS] (10s). Returns true iff an auto-unhold was triggered.
     */
    internal fun checkHoldExpiry(): Boolean {
        if (!hasHeldProcs) return false
        val reason: String? = synchronized(holdLock) {
            if (heldProcs.isEmpty()) {
                hasHeldProcs = false
                return false
            }
            val now = clock.nowMs()
            val maxHit = holdDeadlineMs > 0L && now >= holdDeadlineMs
            val staleHit = hasBeat && (now - lastBeatMs >= HOLD_STALE_MS)
            when {
                maxHit -> "maxMs reached"
                staleHit -> "app heartbeat stale (${(now - lastBeatMs).coerceAtLeast(0L)}ms)"
                else -> null
            }?.also { r ->
                logWarn("hold auto-unhold: $r")
                unholdLocked()
            }
        }
        return reason != null
    }

    fun statusJson(): JSONObject = JSONObject()
        .put("port", boundPort)
        .put("internal_port", internalPort)
        .put("beat_stale", isBeatStale())
        .put("beat_age_ms", if (hasBeat) (clock.nowMs() - lastBeatMs).coerceAtLeast(0L) else JSONObject.NULL)
        .put("tail_address", tailAddress ?: JSONObject.NULL)
        .put("tail_port", tailBoundPort)
        .put("public_port", pubBoundPort)
        .put("public_internal_port", pubInternalPort)
        .put("stale_count", staleCount)
        .put("wake_ok", wakeOk)
        .put("wake_fail", wakeFail)
        .put("not_ready", notReady)
        .put("last_wake_ms", lastWakeMs)
        .put("last_wake_cmds", JSONArray(lastWakeCmds))
        .put("held", JSONArray(heldProcsSnapshot()))
        .put("watchdogs", watchdog.jsonArray())
        .put("service_thread_deaths", ThreadGuard.deaths)
        .put("last_service_thread_death", ThreadGuard.last ?: JSONObject.NULL)

    internal fun isBeatStale(nowMs: Long = clock.nowMs()): Boolean =
        !hasBeat || (nowMs - lastBeatMs > BEAT_STALE_MS)

    internal fun isInCooldown(nowMs: Long = clock.nowMs()): Boolean = wakeLock.withLock {
        cooldownUntilMs > 0L && nowMs < cooldownUntilMs
    }

    private fun isAppResponsive(): Boolean = appResponsive?.invoke() ?: defaultProbeAppResponsive()

    /**
     * 2.0.0-beta2: probe whether the app's internal ApiServer is alive and unfrozen using the same
     * accept-ack byte (`0x06` within [ACCEPT_ACK_MS]) as normal forwarding.
     */
    private fun defaultProbeAppResponsive(): Boolean {
        val s = connectInternalWithAck() ?: return false
        runCatching { s.close() }
        return true
    }

    private fun logInfo(msg: String) {
        runCatching { android.util.Log.i(TAG, msg) }
    }

    private fun logWarn(msg: String) {
        runCatching { android.util.Log.w(TAG, msg) }
    }

    /**
     * 2.5: if the heartbeat is stale past [BEAT_STALE_MS] AND the internal port is unresponsive (fails
     * to send accept-ack `0x06` within [ACCEPT_ACK_MS], e.g. killed or frozen), cancel held agent fingers
     * on all displays created by [VScreenDisplayService]. Fires at most once per stale episode; resets on [beat].
     */
    internal fun checkStaleFingers(): Boolean {
        if (boundPort <= 0 || !hasBeat) return false
        val now = clock.nowMs()
        if (!isBeatStale(now)) return false
        if (cancelledForCurrentStale.get()) return false
        if (isAppResponsive()) return false
        if (!cancelledForCurrentStale.compareAndSet(false, true)) return false
        val beatGapMs = (now - lastBeatMs).coerceAtLeast(0L)
        val cancelled = runCatching { cancelAgentFingers() }.getOrDefault(0)
        if (cancelled > 0) {
            logWarn("cancelled $cancelled stale agent finger(s) (beat_gap_ms=$beatGapMs)")
        }
        return true
    }

    private fun ensureWatchThreadLocked() {
        if (!startWatchThread || watchHandle?.alive == true) return
        watchHandle = watchdog.startLoop(
            name = "vscreen-gate-watch",
            critical = true,
            shouldRun = { !stopped },
        ) { ctx ->
            while (ctx.active) {
                Thread.sleep(if (hasHeldProcs) HOLD_WATCH_MS else FINGER_WATCH_MS)
                ctx.beat()
                if (stopped) break
                runCatching { checkHoldExpiry() }
                runCatching { checkStaleFingers() }
            }
        }
    }

    private fun acceptPublicLoop(ss: ServerSocket, ctx: LoopWatchdog.LoopContext? = null) {
        ctx?.beat()
        while (!ss.isClosed && (ctx?.active != false)) {
            val client = try {
                ss.accept()
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                continue
            }
            ctx?.beat()
            if (activeConns.incrementAndGet() > MAX_CONN) {
                activeConns.decrementAndGet()
                runCatching { client.close() }
                continue
            }
            Thread({ handlePublicClient(client) }, "vscreen-gate-pub-conn").apply { isDaemon = true }.start()
        }
    }

    private fun handlePublicClient(client: Socket) {
        openSockets.add(client)
        try {
            val stale = isBeatStale(clock.nowMs())
            if (!stale) {
                val up = connectInternalWithAck(pubInternalPort)
                if (up != null) {
                    relayConfirmed(client, up)
                    return
                }
                if (tryWakeAndForwardPublic(client, requireNewBeat = true)) return
                sendNotReady(client)
                return
            }
            if (tryWakeAndForwardPublic(client, requireNewBeat = false)) return
            sendNotReady(client)
        } finally {
            openSockets.remove(client)
            runCatching { client.close() }
            activeConns.decrementAndGet()
        }
    }

    private fun tryWakeAndForwardPublic(client: Socket, requireNewBeat: Boolean): Boolean {
        if (!ensureAwake(requireNewBeat)) return false
        // After HostService wakes, PublicAccess.sync() starts PublicServer on its internal port and updates pubInternalPort.
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PUBLIC_READY_WAIT_MS)
        while (!stopped && pubBoundPort > 0) {
            val port = pubInternalPort
            if (port in 1..65535) {
                val up = connectInternalWithAck(port)
                if (up != null) {
                    relayConfirmed(client, up)
                    return true
                }
            }
            val leftMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (leftMs <= 0L) break
            pubReadyLock.withLock {
                runCatching { pubReadyCond.await(minOf(100L, leftMs), TimeUnit.MILLISECONDS) }
            }
        }
        return false
    }

    private fun acceptLoop(
        ss: ServerSocket,
        ctx: LoopWatchdog.LoopContext? = null,
        viaTailnet: Boolean = false,
        localTailAddr: String = "",
    ) {
        ctx?.beat()
        while (!ss.isClosed && (ctx?.active != false)) {
            val client = try {
                ss.accept()
            } catch (_: SocketException) {
                if (viaTailnet) {
                    runCatching { ss.close() }
                    tailWakeLock.withLock { tailWakeCond.signalAll() }
                }
                break
            } catch (_: Exception) {
                continue
            }
            ctx?.beat()
            if (activeConns.incrementAndGet() > MAX_CONN) {
                activeConns.decrementAndGet()
                runCatching { client.close() }
                continue
            }
            Thread({ handleClient(client, viaTailnet, localTailAddr) }, "vscreen-gate-conn").apply { isDaemon = true }.start()
        }
    }

    private fun handleClient(client: Socket, viaTailnet: Boolean = false, localTailAddr: String = "") {
        openSockets.add(client)
        try {
            if (viaTailnet) {
                val peer = client.inetAddress
                val allowed = isTailnet(peer) || (allowLoopbackTailnetPeer && peer?.isLoopbackAddress == true)
                if (!allowed) return
            }
            val stale = isBeatStale(clock.nowMs())
            if (!stale) {
                val snap = forwardTarget
                val up = connectInternalWithAck(snap.internalPort)
                if (up != null && (!viaTailnet || writeTailPreface(up, client, localTailAddr, snap))) {
                    relayConfirmed(client, up)
                    return
                }
                // Heartbeat was fresh, but internal port did not send 0x06 accept-ack (refused, reset during
                // SIGKILL teardown, frozen timeout, or unexpected byte). Zero client bytes were sent upstream,
                // so transition directly to wake and retry once.
                if (tryWakeAndForward(client, requireNewBeat = true, viaTailnet = viaTailnet, localTailAddr = localTailAddr)) return
                sendNotReady(client)
                return
            }
            if (tryWakeAndForward(client, requireNewBeat = false, viaTailnet = viaTailnet, localTailAddr = localTailAddr)) return
            sendNotReady(client)
        } finally {
            openSockets.remove(client)
            runCatching { client.close() }
            activeConns.decrementAndGet()
        }
    }

    private fun tryWakeAndForward(
        client: Socket,
        requireNewBeat: Boolean,
        viaTailnet: Boolean = false,
        localTailAddr: String = "",
    ): Boolean {
        if (!ensureAwake(requireNewBeat)) return false
        val snap = forwardTarget
        val up = connectInternalWithAck(snap.internalPort) ?: return false
        if (viaTailnet && !writeTailPreface(up, client, localTailAddr, snap)) return false
        relayConfirmed(client, up)
        return true
    }

    private fun writeTailPreface(up: Socket, client: Socket, localTailAddr: String, target: ForwardTarget): Boolean {
        val sec = target.tailSecret
        if (!target.tailnetEnabled || sec.isEmpty()) {
            runCatching { up.close() }
            return false
        }
        val peerIp = client.inetAddress?.hostAddress
        if (peerIp.isNullOrEmpty()) {
            runCatching { up.close() }
            return false
        }
        return try {
            val line = "${TAIL_PREFACE_BYTE.toChar()}$sec $peerIp $localTailAddr\n"
            val out = up.getOutputStream()
            out.write(line.toByteArray(Charsets.US_ASCII))
            out.flush()
            true
        } catch (_: IOException) {
            runCatching { up.close() }
            false
        }
    }

    /**
     * Connect to the app's internal loopback port and require its answer ([GateSeal]: `0x06` and a proof that it is the
     * app) within [ACCEPT_ACK_MS] before any client bytes are forwarded. Rejects EOF, RST, timeout (frozen process),
     * or any other answer by closing the socket and returning null.
     */
    private fun connectInternalWithAck(port: Int = forwardTarget.internalPort): Socket? {
        if (port !in 1..65535) return null
        val s = Socket()
        return try {
            s.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), CONNECT_TIMEOUT_MS)
            s.soTimeout = ACCEPT_ACK_MS
            if (!GateSeal.isApp(s, seal)) {
                runCatching { s.close() }
                return null
            }
            s.soTimeout = 0
            s
        } catch (_: IOException) {
            runCatching { s.close() }
            null
        }
    }

    /**
     * Single-flight wake: only one wake sequence runs at a time; concurrent connections wait for the same result.
     * Enforces cooldown after [MAX_CONSECUTIVE_WAKE_FAILS] consecutive failures for [COOLDOWN_MS].
     */
    internal fun ensureAwake(requireNewBeat: Boolean = false): Boolean {
        val myGen: Long
        val beatBefore: Long
        val beatGapMs: Long
        wakeLock.withLock {
            staleCount++
            val now = clock.nowMs()
            beatGapMs = if (hasBeat) (now - lastBeatMs).coerceAtLeast(0L) else -1L
            if (cooldownUntilMs > 0L) {
                if (now < cooldownUntilMs) {
                    logWarn("wake skipped in cooldown (beat_gap_ms=$beatGapMs, wake_fail=$wakeFail)")
                    return false
                }
                cooldownUntilMs = 0L
                consecutiveWakeFails = 0
            }
            if (wakeInProgress) {
                val waitGen = wakeGen
                val limit = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAKE_WAIT_MS + SHELL_TIMEOUT_MS * 2 + 1_000L)
                while (wakeInProgress && wakeGen == waitGen) {
                    val leftMs = TimeUnit.NANOSECONDS.toMillis(limit - System.nanoTime())
                    if (leftMs <= 0L) return false
                    try {
                        wakeCond.await(minOf(200L, leftMs), TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        return false
                    }
                }
                return lastWakeSucceeded
            }
            wakeInProgress = true
            myGen = ++wakeGen
            beatBefore = beatSeq.get()
        }

        val t0 = clock.nowMs()
        var woke = false
        try {
            val cmds = buildWakeCommands()
            lastWakeCmds = cmds.map { it.joinToString(" ") }
            logInfo("wake start (beat_gap_ms=$beatGapMs, require_new_beat=$requireNewBeat, cmds=${lastWakeCmds.joinToString("; ")})")
            for (cmd in cmds) {
                runCatching { shell.run(cmd, SHELL_TIMEOUT_MS) }
            }
            fun beatArrived(): Boolean {
                if (beatSeq.get() > beatBefore) return true
                if (!requireNewBeat && !isBeatStale(clock.nowMs())) return true
                return false
            }
            woke = beatArrived()
            while (!woke && !stopped) {
                val elapsed = clock.nowMs() - t0
                if (elapsed >= WAKE_WAIT_MS) break
                val step = minOf(WAKE_POLL_MS, WAKE_WAIT_MS - elapsed)
                try {
                    val customSleep = sleepFn
                    if (customSleep != null) {
                        customSleep(step)
                    } else {
                        wakeLock.withLock {
                            if (!beatArrived() && !stopped) {
                                wakeCond.await(step, TimeUnit.MILLISECONDS)
                            }
                        }
                    }
                } catch (_: InterruptedException) {
                    break
                }
                woke = beatArrived()
            }
        } finally {
            var took = 0L
            var okNow = 0L
            var failNow = 0L
            wakeLock.withLock {
                took = (clock.nowMs() - t0).coerceAtLeast(0L)
                lastWakeMs = took
                if (woke) {
                    wakeOk++
                    consecutiveWakeFails = 0
                    cooldownUntilMs = 0L
                } else {
                    wakeFail++
                    consecutiveWakeFails++
                    if (consecutiveWakeFails >= MAX_CONSECUTIVE_WAKE_FAILS) {
                        cooldownUntilMs = clock.nowMs() + COOLDOWN_MS
                    }
                }
                okNow = wakeOk
                failNow = wakeFail
                lastWakeSucceeded = woke
                if (wakeGen == myGen) wakeInProgress = false
                wakeCond.signalAll()
            }
            logInfo("wake ${if (woke) "ok" else "fail"} in ${took}ms (beat_gap_ms=$beatGapMs, wake_ok=$okNow, wake_fail=$failNow)")
        }
        return woke
    }

    internal fun buildWakeCommands(): List<List<String>> {
        val cmds = ArrayList<List<String>>(2)
        val pName = processName
        if (sdk >= MIN_UNFREEZE_SDK && pName.isNotBlank()) {
            cmds += listOf("am", "unfreeze", pName)
        }
        val appPkg = pkg
        if (appPkg.isNotBlank()) {
            cmds += listOf("am", "start-foreground-service", "-n", "$appPkg/com.kilon.agentvscreen.host.HostService")
        }
        return cmds
    }

    /**
     * Pure byte-level bidirectional relay after the internal server confirmed `accept()` with `0x06`.
     * Zero buffering, zero replay:
     * - If upstream disconnects before emitting its first response byte, probe the internal port once via
     *   [connectInternalWithAck] (and immediately close the probe socket on success):
     *   - If the probe succeeds, the app is still alive (e.g. `ApiServer` evicted an idle/slow connection), so
     *     simply close the client connection without returning `HOST_RESTARTED` or waking.
     *   - If the probe fails, the app exited mid-command: trigger a background single-flight wake and answer
     *     HTTP 503 `HOST_RESTARTED` (`next="look"`).
     * - If upstream disconnects after emitting at least one response byte, simply close both sockets.
     */
    private fun relayConfirmed(client: Socket, upstream: Socket) {
        openSockets.add(upstream)
        val upstreamReplied = AtomicBoolean(false)
        val clientWroteAny = AtomicBoolean(false)
        val clientClosed = AtomicBoolean(false)
        val c2s = Thread({
            val buf = ByteArray(COPY_BUF_SIZE)
            try {
                val inp = client.getInputStream()
                val out = upstream.getOutputStream()
                while (true) {
                    val n = try {
                        inp.read(buf)
                    } catch (_: IOException) {
                        clientClosed.set(true)
                        break
                    }
                    if (n < 0) {
                        clientClosed.set(true)
                        break
                    }
                    if (n > 0) {
                        clientWroteAny.set(true)
                        try {
                            out.write(buf, 0, n)
                            out.flush()
                        } catch (_: IOException) {
                            break
                        }
                    }
                }
            } finally {
                if (upstreamReplied.get()) {
                    runCatching { client.close() }
                    runCatching { upstream.close() }
                } else if (clientClosed.get()) {
                    // Forward EOF even after a complete request: ApiServer watches it while executing.
                    // Keep the response direction open for a peer that only half-closed.
                    runCatching { upstream.shutdownOutput() }.onFailure { runCatching { upstream.close() } }
                }
            }
        }, "vscreen-gate-c2s").apply { isDaemon = true }
        c2s.start()

        try {
            val buf = ByteArray(COPY_BUF_SIZE)
            val upIn = upstream.getInputStream()
            val clientOut = client.getOutputStream()
            while (true) {
                val n = upIn.read(buf)
                if (n < 0) break
                if (n > 0) {
                    upstreamReplied.set(true)
                    clientOut.write(buf, 0, n)
                    clientOut.flush()
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { upstream.close() }
            openSockets.remove(upstream)
        }

        if (!stopped && !upstreamReplied.get() && !(clientClosed.get() && !clientWroteAny.get())) {
            val probe = connectInternalWithAck()
            if (probe != null) {
                runCatching { probe.close() }
                logInfo("upstream closed without reply but app alive")
            } else {
                val beatGapMs = if (hasBeat) (clock.nowMs() - lastBeatMs).coerceAtLeast(0L) else -1L
                logWarn("upstream closed after accept-ack before first response byte (beat_gap_ms=$beatGapMs); waking in background and returning HOST_RESTARTED")
                Thread({ runCatching { ensureAwake(requireNewBeat = true) } }, "vscreen-gate-bg-wake")
                    .apply { isDaemon = true }.start()
                runCatching {
                    val out = client.getOutputStream()
                    out.write(hostRestartedHttpBytes())
                    out.flush()
                }
            }
        }
        runCatching { client.close() }
        runCatching { c2s.join(2_000L) }
    }

    private fun sendNotReady(client: Socket) {
        wakeLock.withLock { notReady++ }
        // Read the client's request headers (up to \r\n\r\n, max 16KB, max 1s) before writing 503.
        runCatching {
            client.soTimeout = NOT_READY_READ_TIMEOUT_MS
            val inp = client.getInputStream()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(NOT_READY_READ_TIMEOUT_MS.toLong())
            var read = 0
            var last4 = 0
            while (read < NOT_READY_HEAD_MAX && System.nanoTime() < deadline) {
                val b = inp.read()
                if (b < 0) break
                read++
                last4 = (last4 shl 8) or (b and 0xFF)
                if (last4 == 0x0D0A0D0A) break
            }
        }
        runCatching {
            val out = client.getOutputStream()
            out.write(notReadyHttpBytes())
            out.flush()
        }
    }

    companion object {
        private const val TAG = "Gate"
        const val MAX_CONN = 64
        const val BEAT_STALE_MS = 2_500L
        const val CONNECT_TIMEOUT_MS = 500
        const val ACCEPT_ACK_BYTE = 0x06
        const val PUBLIC_READY_WAIT_MS = 5_000L
        const val TAIL_PREFACE_BYTE = 0x01
        const val ACCEPT_ACK_MS = 300
        const val TAILNET_WATCH_MS = 10_000L
        const val COPY_BUF_SIZE = 16_384
        const val WAKE_POLL_MS = 100L
        const val WAKE_WAIT_MS = 3_000L
        const val NOT_READY_HEAD_MAX = 16_384
        const val NOT_READY_READ_TIMEOUT_MS = 1_000
        const val MAX_CONSECUTIVE_WAKE_FAILS = 3
        const val COOLDOWN_MS = 60_000L
        const val SHELL_TIMEOUT_MS = 2_000L
        const val FINGER_WATCH_MS = 500L
        const val HOLD_WATCH_MS = 250L
        const val MIN_UNFREEZE_SDK = 34
        /** 2.0.0-beta5 (5.1): max duration a foreground app may remain frozen between turns (120s). */
        const val HOLD_MAX_MS = 120_000L
        /** 2.0.0-beta5 (5.1): auto-unhold held processes if the app heartbeat is stale past 10s. */
        const val HOLD_STALE_MS = 10_000L
        const val HOLD_FILE = "/data/local/tmp/avs-holds.txt"
        const val HOLD_MAX_PROCS = 8
        const val FREEZER_WCHAN = "do_freezer_trap"
        const val LAUNCHER_CACHE_MS = 60_000L

        /** 2.0.0-beta6 (5.9 / 6.9): privileged-side hold denylist independent of App-side filtering. */
        private val HOLD_DENY_PACKAGES: Set<String> = setOf(
            "system_server",
            "android",
            "com.android.systemui",
            com.kilon.agentvscreen.BuildConfig.APPLICATION_ID,
        ) + com.kilon.agentvscreen.host.ShizukuBackend.KNOWN_MANAGER_PACKAGES

        /** Valid Android app process name: `pkg.name` (at least one dot) with optional `:subproc`. */
        private val APP_PROC_PATTERN = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+(:[a-zA-Z0-9_.-]+)?$")

        /**
         * 2.0.0-beta6 (5.9 / 6.9): whether [proc] may be frozen by Gate.HOLD.
         * Rejects `system_server`, `com.android.systemui`, current [launchers], Shizuku & compatible forks,
         * our own package ([ownPkg]) including sub-processes (`pkg:sub`), and non-package process names.
         */
        internal fun isHoldableProcess(
            proc: String,
            ownPkg: String,
            launchers: Set<String>,
            extraDenied: Set<String> = emptySet(),
        ): Boolean {
            if (!APP_PROC_PATTERN.matches(proc)) return false
            val base = proc.substringBefore(':')
            if (base in HOLD_DENY_PACKAGES) return false
            if (base in extraDenied) return false
            if (ownPkg.isNotBlank() && base == ownPkg) return false
            if (base in launchers) return false
            return true
        }

        /** Parse `cmd package query-activities --brief -a MAIN -c HOME` output into launcher package names. */
        internal fun parseLauncherOutput(output: String): Set<String> {
            val out = LinkedHashSet<String>()
            for (raw in output.lineSequence()) {
                val t = raw.trim()
                if (t.isEmpty() || t.contains(' ')) continue
                val slash = t.indexOf('/')
                if (slash > 0) {
                    val pkg = t.substring(0, slash)
                    if ('.' in pkg) out += pkg
                }
            }
            return out
        }

        /** Parse `ps -A -o WCHAN:32,NAME` output into `(wchan, processName)` pairs (pure). */
        internal fun parseWchanOutput(output: String): List<Pair<String, String>> {
            val out = ArrayList<Pair<String, String>>()
            for (raw in output.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("WCHAN", ignoreCase = true)) continue
                val parts = line.split(Regex("\\s+"))
                if (parts.size >= 2) {
                    out += parts[0] to parts.last()
                }
            }
            return out
        }

        internal fun <T> kernelTailnetInterface(uid: Int, interfaces: List<T>, name: (T) -> String?): T? =
            if (RootMain.isRootOrShell(uid)) interfaces.singleOrNull { name(it) == "tailscale0" } else null

        internal fun kernelTailnetEndpoint(
            index: Int, up: Boolean, loopback: Boolean, pointToPoint: Boolean,
            addresses: List<InetAddress>, usedElsewhere: (InetAddress) -> Boolean,
        ): TailnetEndpoint? {
            if (index <= 0 || !up || loopback || !pointToPoint) return null
            val addr = addresses.singleOrNull(::isTailnet) ?: return null
            if (usedElsewhere(addr)) return null
            return TailnetEndpoint(addr, index)
        }

        internal fun isTailnet(a: InetAddress?): Boolean {
            val b = (a as? Inet4Address)?.address ?: return false
            return (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
        }

        /** Fixed bilingual text: Gate runs in the privileged service without the app's language preference. */
        const val NOT_READY_TEXT =
            "Agent-VScreen 应用没有响应，已尝试唤醒一次。请用户打开 App 或在系统里允许它后台运行。 / " +
                "The Agent-VScreen app did not respond; it was woken once. Ask the user to open the app or allow it to run in the background."

        const val HOST_RESTARTED_TEXT =
            "Agent-VScreen 在处理这条命令时退出了，已重新唤醒。命令可能已经做了一部分：先 act（不带步骤）看一眼现在的画面，再决定是否重发。 / " +
                "Agent-VScreen exited while handling this command and has been woken again. The command may have partly run: look with act (no steps) first, then decide whether to send it again."

        internal fun notReadyBodyJson(): JSONObject = JSONObject()
            .put("ok", false)
            .put("code", "NOT_READY")
            .put("exit", 1)
            .put("next", "ask_user")
            .put("text", NOT_READY_TEXT)

        internal fun notReadyHttpBytes(): ByteArray = http503Bytes(notReadyBodyJson())

        internal fun hostRestartedBodyJson(): JSONObject = JSONObject()
            .put("ok", false)
            .put("code", "HOST_RESTARTED")
            .put("exit", 1)
            .put("next", "look")
            .put("text", HOST_RESTARTED_TEXT)

        internal fun hostRestartedHttpBytes(): ByteArray = http503Bytes(hostRestartedBodyJson())

        private fun http503Bytes(json: JSONObject): ByteArray {
            val body = json.toString().toByteArray(Charsets.UTF_8)
            val head = ("HTTP/1.1 503 Service Unavailable\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Retry-After: 3\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
            return head + body
        }
    }
}
