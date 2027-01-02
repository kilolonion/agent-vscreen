package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr
import com.kilon.agentvscreen.trEn

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.view.Surface
import com.kilon.agentvscreen.host.ShizukuManager
import com.kilon.agentvscreen.host.Privileged
import com.kilon.agentvscreen.host.RootBackend
import com.kilon.agentvscreen.host.AppLogger
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import rikka.shizuku.Shizuku

/** Internal exception carrying localized user copy plus always-English diagnostic text so logs survive scrubbing. */
internal class ServiceFault(userMessage: String, val techMessage: String) : IllegalStateException(userMessage) {
    /** False: certain that the service was not asked to do anything. */
    var sent = true; private set
    fun unsent() = apply { sent = false }
}

internal fun Throwable.techMessage(): String = (this as? ServiceFault)?.techMessage ?: message ?: javaClass.simpleName

/** One screen-service client for Shizuku (UserService or [RootMain]) and root. */
internal object VScreenRemoteDisplay {
    private const val TAG = "VScreenRemoteDisplay"
    private const val BIND_TIMEOUT_S = 10L
    /** Both ways one after the other. */
    private const val BIND_BUDGET_MS = 32_000L
    /**
     * #162: a shell process that starts a second one, each a virtual machine of its own. A quarter of a second on most
     * phones; on an OPPO with Android 12 one alone was seen to take 7 s (scrcpy #6354).
     */
    internal const val LAUNCH_MS = 20_000L
    private const val STARTED_MS = 700L
    private const val LOOK_MS = 500L
    /** Left at the end to find out how far it got. */
    private const val TELL_MS = 2_000L
    /** 1.4.2: the longest one call to the screen service may take (a normal one is well under 100 ms). */
    internal const val CALL_TIMEOUT_MS = 10_000L
    /** What the service leaves of an input's time for its answer, and for letting go of a key that is still down. */
    private const val INPUT_ANSWER_MS = 7_000L
    /** On top for keys: an event may take 5 s (see [KeyRun]), and one key has two. */
    private const val KEYS_EXTRA_MS = 6_000L
    /** The Gate answers from memory, or opens a port. */
    private const val GATE_ASK_MS = 2_000L
    private const val GATE_SETUP_MS = 6_000L

    private val calls = ServiceCalls()

    internal fun notResponding(s: Long) = ServiceFault(
        tr(S.vscreen_remote_display_the_screen_service_has_not, s),
        trEn(S.vscreen_remote_display_the_screen_service_has_not, s),
    )

    /**
     * [ServiceCalls.run]. [controlMs]: what must get through while other calls hang, within that time. [target]: the
     * service whose health the call tells of. A fault says whether anything was sent ([ServiceFault.sent]).
     */
    internal fun <T> timed(what: String, extraMs: Long = 0L, controlMs: Long? = null, target: IBinder? = null, lane: ServiceCalls.Lane = ServiceCalls.Lane.CONTROL, block: (Long) -> T): T {
        val limit = controlMs ?: (CALL_TIMEOUT_MS + extraMs)
        return try {
            calls.run(what, limit, if (controlMs == null) ServiceCalls.Lane.WORK else lane, target, block)
        } catch (e: ServiceCalls.Busy) {
            AppLogger.warning(TAG, "$what: not sent, the service has not answered for ${e.forMs}ms")
            if (controlMs != null) throw TimeoutException("$what: not sent")
            throw notResponding((e.forMs / 1000).coerceAtLeast(CALL_TIMEOUT_MS / 1000)).unsent()
        } catch (e: ServiceCalls.Late) {
            AppLogger.warning(TAG, e.message.orEmpty())
            if (controlMs != null) throw e
            throw notResponding(limit / 1000)
        }
    }

    data class Created(val displayId: Int, val flags: Int) {
        val trusted: Boolean get() = VScreenDisplayService.isTrusted(flags)
    }

    private val binding = Binding(
        bind = ShizukuManager::bindDisplay,
        detach = ShizukuManager::detachDisplay,
        remove = ShizukuManager::removeDisplay,
        ping = ::ping,
        server = Shizuku::getBinder,
        authorized = { Privileged.via == Privileged.Via.SHIZUKU && ShizukuManager.shellAuthorized(it) },
        launchShell = Privileged::launchShell,
        primaryGone = ShizukuManager::displayProcessGone,
        preferShell = ShizukuManager::preferShell,
        rememberShell = ShizukuManager::rememberShell,
        destroy = ::destroy,
        lost = {
            if (Privileged.via == Privileged.Via.SHIZUKU) {
                BackgroundOperation.displayServiceLost()
                com.kilon.agentvscreen.host.HostService.server?.onPrivilegeChanged()
            }
        },
    )
    private val shizukuBinder get() = binding.live
    private val binder get() = if (Privileged.via == Privileged.Via.ROOT) RootBackend.binder else shizukuBinder

    private fun fault(id: Int, vararg args: Any?) = ServiceFault(tr(id, *args), trEn(id, *args))
    private fun now() = System.nanoTime() / 1_000_000L
    private fun identity(b: IBinder?) = System.identityHashCode(b).toString(16)

    /** One callback per registration, one shared result per bind/verification. No IPC under the callback lock. */
    internal class Binding(
        private val bind: (ServiceConnection, ServiceConnection?) -> Unit,
        private val ping: (IBinder, Boolean) -> Unit,
        private val lost: () -> Unit,
        private val timeoutMs: Long = BIND_TIMEOUT_S * 1000,
        private val server: () -> IBinder? = { null },
        private val authorized: (IBinder) -> Boolean = { false },
        private val preferShell: () -> Boolean = { false },
        private val rememberShell: (Boolean) -> Unit = {},
        /** Starts the shell process for a request and returns at once: what counts is the binder it sends. Tells when it ended with an error; the answer says how far it got. */
        private val launchShell: (String, (Throwable) -> Unit) -> () -> String = { _, _ -> { "" } },
        /** For one registration: whether its process was there and is no more. */
        private val primaryGone: () -> () -> Boolean = { { false } },
        private val shellMs: Long = LAUNCH_MS,
        private val remove: (ServiceConnection) -> Unit = {},
        private val detach: (ServiceConnection) -> Unit = {},
        private val destroy: (IBinder) -> Unit = {},
    ) {
        private enum class State { DISCONNECTED, BINDING, CONNECTED, FAILED }
        private val lock = Any()
        private val registration = Any() // serialize registration with explicit shutdown, never with callback delivery
        private var state = State.DISCONNECTED
        private var bindGen = 0L
        private var link: Link? = null
        private var flight = CompletableFuture<Result<IBinder>>()
        private var failedAt = 0L
        @Volatile var live: IBinder? = null; private set
        @Volatile var error: Throwable? = null; private set
        @Volatile var errorAtMs = 0L; private set

        val launch get() = synchronized(lock) { link?.path?.takeIf { live?.isBinderAlive == true } }

        private inner class Link(val gen: Long, val source: String, val shell: Boolean, val origin: IBinder? = server()) : ServiceConnection {
            val path = if (shell) "SHELL_PROCESS" else "USER_SERVICE"
            val request = if (shell) java.util.UUID.randomUUID().toString() else null
            val arrived = CountDownLatch(1)
            /** Whoever waits has something to look at: [arrived], or the process is gone. */
            private val wake = CountDownLatch(1)
            @Volatile var candidate: IBinder? = null
            @Volatile var delivered = false
            @Volatile var nullBinding = false
            /** The launcher ended without starting anything. */
            @Volatile var refused: Throwable? = null
            @Volatile var progress: () -> String = { "" }
            var published = false // guarded by lock
            fun allowed(ms: Long = 2_000L) = origin != null && origin.isBinderAlive &&
                timed("shell authorization", controlMs = ms) { authorized(origin) }

            fun offer(b: IBinder?): Boolean = synchronized(lock) {
                if (gen != bindGen || arrived.count == 0L || (shell && state != State.BINDING)) return false
                candidate = b
                delivered = b != null
                nullBinding = b == null
                done()
                true
            }

            /** A binder that has arrived counts, whatever became of the launcher. */
            fun refuse(t: Throwable) = synchronized(lock) { if (gen == bindGen && arrived.count > 0L) { refused = t; done() } }

            /**
             * Until the binder is there, the attempt has failed or [ms] are over. #162: a UserService that crashes while it
             * starts never calls back; seen to have ended, it is not waited for. The looking is done aside: a binder that
             * comes meanwhile is taken at once.
             */
            fun await(ms: Long): Boolean {
                if (shell) {
                    wake.await(ms, TimeUnit.MILLISECONDS)
                    // A binder is in time or refused from here on, never taken and then thrown away.
                    return synchronized(lock) { (arrived.count == 0L).also { if (!it) done() } }
                }
                if (!wake.await(minOf(ms, STARTED_MS), TimeUnit.MILLISECONDS)) {
                    val wait = Clock.Wait(ms - STARTED_MS)
                    val looking = Thread({ runCatching { look(wait) } }, "vscreen-bind-look").apply { isDaemon = true; start() }
                    wake.await(wait.remainingMs(), TimeUnit.MILLISECONDS)
                    looking.interrupt()
                }
                return arrived.count == 0L
            }
            private fun look(wait: Clock.Wait) {
                if (!allowed()) return
                val gone = primaryGone()
                while (wait.remainingMs() > 0L && wake.count > 0L) {
                    if (gone()) { AppLogger.warning(TAG, "UserService process ended without connecting"); return wake.countDown() }
                    Thread.sleep(LOOK_MS)
                }
            }
            fun done() { arrived.countDown(); wake.countDown() }

            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val accepted = offer(service)
                AppLogger.info(TAG, "connected source=$source gen=$gen binder=${identity(service)} late=${!accepted}")
            }

            override fun onNullBinding(name: ComponentName) { offer(null) }
            override fun onServiceDisconnected(name: ComponentName?) = disconnected(candidate)

            fun disconnected(b: IBinder?) {
                synchronized(lock) {
                    if (gen != bindGen || candidate !== b || (live != null && live !== b)) return
                    candidate = null
                    done()
                    // Before delivery the owner can still recover; it alone completes a pending flight.
                    if (live == null) return
                    fail(fault(S.vscreen_remote_display_disconnected))
                    state = State.DISCONNECTED
                }
                AppLogger.warning(TAG, "disconnected launch=$path gen=$gen binder=${identity(b)}")
                lost()
            }
        }

        fun acceptShell(caller: Int, request: String, b: IBinder): IBinder? {
            val conn = synchronized(lock) { link?.takeIf { it.request == request && state == State.BINDING } } ?: return null
            if (!ShellLauncher.isSameUserShell(caller) || !runCatching { conn.allowed() }.getOrDefault(false) || !conn.offer(b)) return null
            return conn.origin
        }

        private fun fail(t: Throwable) {
            live = null
            state = State.FAILED
            failedAt = now()
            error = t
            errorAtMs = System.currentTimeMillis()
            flight.complete(Result.failure(t))
        }

        private fun discard(b: IBinder) {
            runCatching { timed("DESTROY", controlMs = 1_000L) { destroy(b) } }
                .onFailure { AppLogger.warning(TAG, "discard: ${it.techMessage()}") }
        }

        fun service(source: String, force: Boolean = false, verify: Boolean = false): Result<IBinder> {
            val start = now()
            val budget = Clock.Wait(BIND_BUDGET_MS)
            val preferred = live?.isBinderAlive != true && preferShell()
            var conn: Link
            val result: CompletableFuture<Result<IBinder>>
            val owner: Boolean
            val register: Boolean
            val previous: Link?
            var notifyLost = false
            synchronized(lock) {
                if (!verify && state == State.CONNECTED) live?.takeIf { it.isBinderAlive }?.let { return Result.success(it) }
                owner = state != State.BINDING
                previous = link
                register = owner && previous?.candidate?.isBinderAlive != true
                if (owner) {
                    // Gate reconfigures immediately on loss. Passive callers still share the failed verification.
                    val recoveringGate = source == "gate" && previous?.published == true
                    if (register && !force && !recoveringGate && state == State.FAILED && now() - failedAt < 3_000L)
                        return Result.failure(checkNotNull(error))
                    if (register) {
                        notifyLost = live != null // death callback has not run yet
                        live = null
                        link = Link(++bindGen, source, preferred)
                    }
                    state = State.BINDING
                    flight = CompletableFuture()
                }
                conn = checkNotNull(link)
                result = flight
            }
            if (!owner) return runCatching { result.get(budget.remainingMs(), TimeUnit.MILLISECONDS).getOrThrow() }.also {
                AppLogger.info(TAG, "joined source=$source gen=${conn.gen} queue=${now()-start}ms")
            }

            var firstFailure: ServiceFault? = null
            var superseded: Link? = null
            var phaseStart = start
            try {
                if (notifyLost) lost()
                // The owner keeps a single flight and deadline across both registrations.
                repeat(2) { pass ->
                    val current = conn
                    val queued = now()
                    var bindMs = 0L
                    var awaitMs = 0L
                    var pingMs = 0L
                    var startupFailed = false
                    var checked: IBinder? = null
                    val attempt = runCatching {
                        if (result.isDone) return result.get()
                        if (register) try {
                            if ((current.shell || pass > 0) && !current.allowed(budget.remainingMs(2_000L)))
                                throw SecurityException("Shizuku shell unavailable")
                            if (current.shell) {
                                if (result.isDone) return result.get()
                                if (!result.isDone) current.progress = launchShell(checkNotNull(current.request), current::refuse)
                            } else synchronized(registration) {
                                if (result.isDone) return result.get()
                                timed("bind UserService", controlMs = budget.remainingMs(CALL_TIMEOUT_MS)) {
                                    if (!result.isDone) bind(current, previous?.takeIf { pass == 0 && !it.shell })
                                }
                            }
                        } finally { bindMs = now() - queued }
                        val bound = now()
                        val arrived = try {
                            current.await(if (current.shell) minOf(shellMs, budget.remainingMs() - TELL_MS) else budget.remainingMs(timeoutMs))
                        } finally { awaitMs = now() - bound }
                        if (result.isDone) return result.get()
                        current.refused?.let { throw ServiceFault(tr(S.vscreen_remote_display_bind_failed, "shell launcher"), it.message.orEmpty()) }
                        if (!arrived) {
                            if (current.shell) throw ServiceFault(tr(S.vscreen_remote_display_bind_failed, "shell delivery timeout"), "no binder from the shell process: " +
                                runCatching { timed("shell progress", controlMs = TELL_MS) { current.progress() } }.getOrDefault("?"))
                            startupFailed = true
                            throw fault(S.vscreen_remote_display_timed_out_waiting_for_shizuku)
                        }
                        startupFailed = current.nullBinding
                        val b = current.candidate ?: throw fault(S.vscreen_remote_display_disconnected)
                        checked = b
                        val received = now()
                        try {
                            timed("PING", controlMs = budget.remainingMs(CALL_TIMEOUT_MS)) {
                                if (register && current.shell) b.linkToDeath({ current.disconnected(b) }, 0)
                                ping(b, current.shell)
                            }
                        } finally { pingMs = now() - received }
                        if (!b.isBinderAlive) throw fault(S.vscreen_remote_display_disconnected)
                        if (current.shell && !current.allowed(budget.remainingMs(2_000L))) throw SecurityException("Shizuku grant lost")
                        // A timeout alone does not justify removing the SDK's shared daemon. Wait for
                        // our own replacement to pass PING and recheck the exact server and grant first.
                        superseded?.let { primary ->
                            synchronized(registration) {
                                if (result.isDone) return result.get()
                                timed("remove UserService", controlMs = budget.remainingMs(2_000L)) {
                                    check(primary.origin === server() && current.candidate === b && b.isBinderAlive)
                                    if (!result.isDone) remove(primary)
                                }
                            }
                        }
                        b
                    }
                    val problem = attempt.exceptionOrNull()
                    // Only a missing/null SDK delivery qualifies. A remembered shell can also fail during validation.
                    val retry = register && pass == 0 && !result.isDone && when {
                        // The last authorization check succeeded, but death may race publication below.
                        problem == null -> current.shell
                        !current.shell && (!startupFailed || current.delivered) -> false
                        problem !is Exception -> false
                        else -> generateSequence<Throwable>(problem) { it.cause }.none {
                            it is SecurityException || it is InterruptedException || it is java.util.concurrent.CancellationException
                        } && runCatching { current.allowed(budget.remainingMs(2_000L)) }.getOrDefault(false)
                    }
                    val label = "source=$source gen=${current.gen} launch=${current.path} queue=${queued-phaseStart}ms " +
                        "bind=${bindMs}ms await=${awaitMs}ms ping=${pingMs}ms elapsed=${now()-phaseStart}ms"
                    var discarded: IBinder? = null
                    val failure: String?
                    notifyLost = false
                    synchronized(lock) {
                        if (result.isDone) return result.get()
                        val b = attempt.getOrNull()
                        if (b != null && current.candidate === b) {
                            failure = null
                            current.published = true
                            live = b
                            state = State.CONNECTED
                            error = null
                            result.complete(attempt)
                        } else {
                            val t = problem ?: fault(S.vscreen_remote_display_disconnected)
                            val err = if (t is ServiceFault) t else fault(S.vscreen_remote_display_bind_failed, t.techMessage())
                            val reason = "$label: ${t.techMessage()}"
                            failure = reason
                            if (current.shell) discarded = current.candidate
                            // Ordinary SDK timeouts still accept late callbacks. A failed PING never does.
                            if (checked != null || current.shell) current.candidate = null
                            if (retry && (current.shell || !current.delivered)) {
                                firstFailure = ServiceFault(err.message.orEmpty(), reason)
                                if (!current.shell) superseded = current
                                phaseStart = now()
                                conn = Link(++bindGen, source, !current.shell, current.origin)
                                link = conn
                            } else {
                                notifyLost = live != null
                                fail(firstFailure?.let { ServiceFault("${it.message} | ${err.message}", "${it.techMessage} | $reason") } ?: err)
                            }
                        }
                    }
                    if (failure == null) { AppLogger.info(TAG, label); if (register) onNewService() }
                    else AppLogger.warning(TAG, failure + if (conn !== current) ", trying ${conn.path}" else "")
                    if (current.shell && (register || failure != null)) runCatching { rememberShell(failure == null) }
                        .onFailure { AppLogger.warning(TAG, "shell preference: ${it.techMessage()}") }
                    if (notifyLost) lost()
                    discarded?.let(::discard)
                    if (superseded === current) synchronized(registration) {
                        if (!result.isDone) timed("detach UserService", controlMs = budget.remainingMs(2_000L)) { detach(current) }
                    }
                    if (result.isDone) return result.get()
                }
            } catch (t: Throwable) {
                synchronized(lock) {
                    if (!result.isDone) fail(fault(S.vscreen_remote_display_bind_failed,
                        listOfNotNull(firstFailure?.techMessage, t.techMessage()).joinToString(" | ")))
                }
            }
            return result.get()
        }

        fun shutdown(switching: Boolean = false, retireShell: (Boolean) -> Unit = {}) {
            val old = synchronized(registration) {
                val old = synchronized(lock) detachLink@{
                    val old = link
                    // A healthy SDK daemon already had its Gate stopped on a switch. Leave it available as before.
                    if (switching && old?.shell == false && state == State.CONNECTED) return@detachLink null
                    // A late, unverified SDK callback does not give us ownership of a shared daemon.
                    if (old != null && !old.shell && (switching || live == null)) old.candidate = null
                    ++bindGen
                    flight.complete(Result.failure(fault(S.vscreen_remote_display_disconnected)))
                    old?.done()
                    link = null
                    live = null
                    error = null
                    state = State.DISCONNECTED
                    old
                }
                // Unregister only our listener. Global removal is reserved for an eligible SDK -> shell retry.
                if (old != null && !old.shell) runCatching {
                    timed("detach UserService", controlMs = 1_000L) { detach(old) }
                }
                old
            }
            val b = old?.candidate
            b?.let(::discard)
            retireShell(old?.shell == true && b != null && !b.isBinderAlive)
        }
    }

    val displayLaunch get() = if (Privileged.via == Privileged.Via.SHIZUKU) binding.launch else null
    internal fun acceptShell(caller: Int, request: String, b: IBinder) = binding.acceptShell(caller, request, b)

    /** A service process was reached for the first time: what lives only in that process has to be asked of it again. */
    @Volatile internal var onNewService: () -> Unit = {}

    val lastBindError get() = binding.error?.techMessage()
    val lastBindErrorAtMs get() = binding.errorAtMs

    private fun ping(b: IBinder, shell: Boolean = false) {
        val d = Parcel.obtain(); val r = Parcel.obtain()
        try {
            d.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
            if (!b.transact(VScreenDisplayService.PING, d, r, 0) || r.dataAvail() < 4)
                throw fault(S.vscreen_remote_display_bind_failed, "PING: no reply")
            if (r.readInt() != 0) throw fault(S.vscreen_remote_display_bind_failed, "PING: ${r.readString()}")
            if (r.dataAvail() < 8) throw fault(S.vscreen_remote_display_bind_failed, "PING: missing UID or protocol")
            val uid = r.readInt(); val protocol = r.readInt()
            val allowedUid = when {
                shell -> ShellLauncher.isSameUserShell(uid)
                b === RootBackend.binder -> RootMain.isRootOrShell(uid) && uid == RootBackend.uid
                else -> uid == 0 || uid == 2000
            }
            if (!allowedUid || protocol != VScreenDisplayService.PROTOCOL)
                throw fault(S.vscreen_remote_display_bind_failed, "PING uid=$uid protocol=$protocol expected=${VScreenDisplayService.PROTOCOL}")
        } finally { d.recycle(); r.recycle() }
    }

    private fun service(source: String, force: Boolean = false, verify: Boolean = false): Result<IBinder> {
        if (Privileged.via == Privileged.Via.ROOT) return RootBackend.awaitBinder().mapCatching {
            if (verify) timed("PING", target = it) { _ -> ping(it) }
            it
        }
        if (!ShizukuManager.isReady()) return Result.failure(fault(S.vscreen_remote_display_shizuku_not_ready))
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            if (!verify) shizukuBinder?.takeIf { it.isBinderAlive }?.let { return Result.success(it) }
            AppLogger.warning(TAG, "refusing blocking Shizuku UserService bind on main thread source=$source")
            return Result.failure(fault(S.vscreen_remote_display_connecting_to_the_screen_service))
        }
        return binding.service(source, force, verify)
    }

    fun verifyService(force: Boolean = false): Result<Unit> = service("verify", force, verify = true).map { }

    /** On-demand sleep releases screens and keeps Gate. An older helper without SLEEP is ended as before. */
    fun sleep() {
        val b = binder?.takeIf { it.isBinderAlive } ?: return
        val ok = runCatching {
            val d = Parcel.obtain(); val r = Parcel.obtain()
            try {
                d.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                b.transact(VScreenDisplayService.SLEEP, d, r, 0) && r.readInt() == 0
            } finally { d.recycle(); r.recycle() }
        }.getOrDefault(false)
        if (!ok) { AppLogger.warning(TAG, "sleep not served, ending the service"); shutdown(forSleep = true) }
    }

    /** Off releases the helper too. Root can rest in [RootBackend.Phase.SLEEPING] until the next wake. */
    fun shutdown(forSleep: Boolean = false) {
        if (Privileged.via == Privileged.Via.ROOT) { RootBackend.stop(sleeping = forSleep); return }
        retireShizuku()
    }

    internal fun retireShizuku(switching: Boolean = false) = binding.shutdown(switching, ShizukuManager::retireShell)

    private fun destroy(b: IBinder) {
        if (b.isBinderAlive) runCatching {
            val d = Parcel.obtain(); val r = Parcel.obtain()
            try { b.transact(VScreenDisplayService.DESTROY_CODE, d, r, 0) } finally { d.recycle(); r.recycle() }
        }
    }

    /** 2.0.0: flag sets the service tried before the one the screen got, with the reason each was refused. */
    @Volatile var rejectedFlags: List<String> = emptyList(); private set
    /** 0: the service walks its flag ladder. The emulator tests ask for a display as a stricter system would give it. */
    @Volatile internal var askedFlags = 0

    fun create(name: String, width: Int, height: Int, dpi: Int, surface: Surface): Result<Created> = runCatching {
        val b = service("create").getOrThrow()
        timed("create", target = b) {
            val data = Parcel.obtain(); val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                data.writeString(name); data.writeInt(width); data.writeInt(height); data.writeInt(dpi)
                data.writeInt(askedFlags)
                surface.writeToParcel(data, 0)
                b.transact(VScreenDisplayService.CREATE, data, reply, 0)
                if (reply.readInt() != 0) error(reply.readString() ?: "unknown error")
                Created(reply.readInt(), reply.readInt()).also {
                    // 2.0.0: an older service sends no reasons; a newer one lists the refused flag sets.
                    rejectedFlags = if (reply.dataAvail() > 0) reply.readString().orEmpty().lines().filter { l -> l.isNotBlank() } else emptyList()
                }
            } finally { data.recycle(); reply.recycle() }
        }
    }.onFailure { AppLogger.warning(TAG, "remote create failed: ${it.techMessage()}") }

    fun createParking(active: Int, width: Int, height: Int, dpi: Int): Result<Int> =
        call(VScreenDisplayService.CREATE_PARKING, {
            it.writeInt(active); it.writeInt(width); it.writeInt(height); it.writeInt(dpi)
        }) { it.readInt() }

    fun releaseParking(displayId: Int): Result<Unit> = call(VScreenDisplayService.RELEASE, { it.writeInt(displayId) }) { }

    fun release(displayId: Int) {
        val b = binder?.takeIf { it.isBinderAlive } ?: return
        try {
            timed("release", target = b) {
                val data = Parcel.obtain(); val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                    data.writeInt(displayId)
                    b.transact(VScreenDisplayService.RELEASE, data, reply, 0)
                } finally { data.recycle(); reply.recycle() }
            }
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "remote release($displayId) failed: ${t.message}")
        }
    }

    /** Only an actual error reply from this Binder authorizes the legacy Gate sequence. */
    class UnknownGateOp(val op: Int, val service: IBinder) : IllegalStateException("unknown gate op $op")

    /** [controlMs]: see [timed]. [write] is told the deadline (elapsed realtime, the same clock in both processes). */
    private fun <T> call(code: Int, write: (Parcel) -> Unit, extraMs: Long = 0L, bound: IBinder? = null, controlMs: Long? = null,
                         lane: ServiceCalls.Lane = ServiceCalls.Lane.CONTROL, read: (Parcel) -> T): Result<T> =
        callBy(code, { p, _ -> write(p) }, extraMs, bound, controlMs, lane, read)

    private fun <T> callBy(code: Int, write: (Parcel, Long) -> Unit, extraMs: Long = 0L, bound: IBinder? = null, controlMs: Long? = null,
                           lane: ServiceCalls.Lane = ServiceCalls.Lane.CONTROL, read: (Parcel) -> T): Result<T> = runCatching {
        val b = bound ?: service(when (code) {
            VScreenDisplayService.GATE -> "gate"
            VScreenDisplayService.LIST -> "list"
            VScreenDisplayService.FENCE -> "fence"
            VScreenDisplayService.HIDE_IME -> "hideIme"
            else -> "call:$code"
        }).getOrElse { throw (it as? ServiceFault ?: ServiceFault(it.message ?: it.javaClass.simpleName, it.techMessage())).unsent() }
        if (bound != null && (bound !== binder || !bound.isBinderAlive)) throw fault(S.vscreen_remote_display_disconnected).unsent()
        timed("call $code", extraMs, controlMs, b, lane) { deadline ->
            val data = Parcel.obtain(); val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                write(data, deadline)
                if (!b.transact(code, data, reply, 0)) throw ServiceFault(
                    tr(S.vscreen_remote_display_the_screen_service_does_not),
                    trEn(S.vscreen_remote_display_the_screen_service_does_not),
                ).unsent()
                if (reply.dataAvail() < 4) throw fault(S.vscreen_remote_display_bind_failed, "call $code: no reply")
                if (reply.readInt() != 0) {
                    val message = reply.readString() ?: "unknown error"
                    if (code == VScreenDisplayService.GATE) when (message) {
                        "unknown gate op 7", "IllegalArgumentException: unknown gate op 7" -> throw UnknownGateOp(7, b)
                        "unknown gate op 6", "IllegalArgumentException: unknown gate op 6" -> throw UnknownGateOp(6, b)
                    }
                    error(message)
                }
                read(reply)
            } finally { data.recycle(); reply.recycle() }
        }
    }

    /**
     * 1.4.2-beta3: a command run by the service's user (the root way in has no Shizuku to spawn it). The output streams
     * back through pipes, read here while the call runs, so a long `dumpsys` is not cut by the binder size limit.
     */
    fun exec(argv: Array<String>, env: Array<String>?, cwd: String?, timeoutMs: Long): ShizukuManager.ProcessResult {
        val b = service("exec").getOrElse { return ShizukuManager.ProcessResult(126, "", it.message ?: "service unavailable") }
        val outPipe = android.os.ParcelFileDescriptor.createPipe()
        val errPipe = android.os.ParcelFileDescriptor.createPipe()
        fun reader(fd: android.os.ParcelFileDescriptor, name: String) = PipeText(android.os.ParcelFileDescriptor.AutoCloseInputStream(fd), name)
        val out = reader(outPipe[0], "vscreen-exec-out"); val err = reader(errPipe[0], "vscreen-exec-err")
        var failed: String? = null
        val code = try {
            // No target: a slow command says nothing of the service.
            timed("exec ${argv.firstOrNull()}", timeoutMs + 2_000L) {
                val data = Parcel.obtain(); val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                    data.writeStringArray(argv); data.writeStringArray(env); data.writeString(cwd); data.writeLong(timeoutMs)
                    outPipe[1].writeToParcel(data, 0); errPipe[1].writeToParcel(data, 0)
                    if (!b.transact(VScreenDisplayService.EXEC, data, reply, 0)) throw ServiceFault(
                        tr(S.vscreen_remote_display_the_screen_service_is_too),
                        trEn(S.vscreen_remote_display_the_screen_service_is_too),
                    )
                    if (reply.readInt() != 0) error(reply.readString() ?: "unknown error")
                    reply.readInt()
                } finally { data.recycle(); reply.recycle() }
            }
        } catch (t: Throwable) {
            failed = t.message ?: t.javaClass.simpleName
            1
        } finally {
            // Our copies of the write ends: closed, so the readers see the end once the service closes its own.
            runCatching { outPipe[1].close() }; runCatching { errPipe[1].close() }
        }
        val (o, all) = out.text(3_000); val (e, _) = err.text(3_000)
        // Half an answer must not pass for one: lists read from it are written back.
        return if (code == 0 && !all) ShizukuManager.ProcessResult(1, o, "output cut off")
        else ShizukuManager.ProcessResult(code, o, listOfNotNull(e.ifEmpty { null }, failed).joinToString("\n"))
    }

    /**
     * One input. The service gets less time than we wait, so that its answer (how much of it went out) is still heard.
     * [spanMs]: how long the input itself takes.
     */
    private fun input(code: Int, spanMs: Long, epoch: Long, write: (Parcel) -> Unit): InputReport =
        callBy(code, { p, deadline -> write(p); p.writeLong(epoch); p.writeLong(deadline - INPUT_ANSWER_MS) }, extraMs = spanMs, read = InputReport::read)
            .getOrElse(InputReport::failed)

    /** Key event with the display id set (reaches a display with its own focus). */
    fun injectKey(displayId: Int, keyCode: Int, longPress: Boolean = false, epoch: Long = Control.wireEpoch()): InputReport =
        input(VScreenDisplayService.INJECT_KEY, KEYS_EXTRA_MS, epoch) { it.writeInt(displayId); it.writeInt(keyCode); it.writeInt(if (longPress) 1 else 0) }

    /** 1.4.0-beta13: a key with modifier keys held (see VScreenDisplayService.injectCombo). */
    fun injectCombo(displayId: Int, keyCode: Int, mods: List<Int>, epoch: Long = Control.wireEpoch()): InputReport =
        input(VScreenDisplayService.INJECT_COMBO, KEYS_EXTRA_MS, epoch) { it.writeInt(displayId); it.writeInt(keyCode); it.writeInt(mods.size); mods.forEach { m -> it.writeInt(m) } }

    /** 1.2: characters typed as key events on [displayId] (ASCII; see VScreenDisplayService.injectText). */
    fun injectText(displayId: Int, text: String, epoch: Long = Control.wireEpoch()): InputReport =
        input(VScreenDisplayService.INJECT_TEXT, KEYS_EXTRA_MS, epoch) { it.writeInt(displayId); it.writeString(text) }

    /** Finger drag (or tap when start == end) on [displayId]; see VScreenDisplayService.injectDrag. */
    fun injectDrag(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int, epoch: Long = Control.wireEpoch()): InputReport =
        input(VScreenDisplayService.INJECT_DRAG, (durationMs.coerceAtLeast(0) + holdMs.coerceAtLeast(0)).toLong(), epoch) {
            it.writeInt(displayId); it.writeInt(x1); it.writeInt(y1); it.writeInt(x2); it.writeInt(y2); it.writeInt(durationMs); it.writeInt(holdMs)
        }

    /** (rotation, logicalWidth, logicalHeight) as the system sees [displayId]. */
    fun rotation(displayId: Int): Result<Triple<Int, Int, Int>> =
        call(VScreenDisplayService.ROTATION, { it.writeInt(displayId) }) { Triple(it.readInt(), it.readInt(), it.readInt()) }

    /** Held finger: op 0 down, 1 move, 2 up (x,y < 0 keeps the last point), 3 lift all. Returns (injected, fingers still down). */
    fun pointer(displayId: Int, op: Int, pointerId: Int, x: Float, y: Float, epoch: Long = Control.wireEpoch()): Result<Pair<Boolean, Int>> =
        call(VScreenDisplayService.POINTER, {
            it.writeInt(displayId); it.writeInt(op); it.writeInt(pointerId); it.writeFloat(x); it.writeFloat(y); it.writeLong(epoch)
        }) { (it.readInt() != 0) to it.readInt() }

    /**
     * 1.4.2-beta6: tell the service a change of control on [displayId] ([InputFence]): agent input needs [epoch] or newer
     * and is refused while ![agentAllowed]. Returns the number of agent fingers it cancelled, once the agent's input in
     * flight has ended.
     */
    fun fence(displayId: Int, epoch: Long, agentAllowed: Boolean): Result<Pair<Int, Long>> =
        call(VScreenDisplayService.FENCE, { it.writeInt(displayId); it.writeLong(epoch); it.writeInt(if (agentAllowed) 1 else 0) }, controlMs = GATE_ASK_MS, lane = ServiceCalls.Lane.FENCE) { it.readInt() to it.readLong() }

    /** Remove [taskId] only if the system says it is on [displayId] (the service checks; refuses otherwise). */
    fun removeTask(taskId: Int, displayId: Int): Result<Boolean> =
        call(VScreenDisplayService.REMOVE_TASK, { it.writeInt(taskId); it.writeInt(displayId) }) { it.readInt() != 0 }

    /** A task on a display, as ActivityTaskManager reports it (display-scoped by the system, not by parsing dumpsys). */
    data class DisplayTask(val taskId: Int, val component: String?, val visible: Boolean, val activityType: Int, val rootTop: String?,
                           /** 2.0.2-beta1: its root's window mode ([TaskWindows]); 0 = undefined (inherits the screen's). */
                           val windowingMode: Int = TaskWindows.UNDEFINED) {
        val pkg: String? get() = (rootTop ?: component)?.substringBefore('/')
        /** HOME = 2, RECENTS = 3, ASSISTANT = 4, DREAM = 5. */
        val isAppTask: Boolean get() = activityType !in setOf(2, 3, 4, 5)
    }

    fun isConnected(): Boolean = binder?.isBinderAlive == true

    /** [listTasks] only when the service is already connected (never binds or waits); null otherwise. */
    fun listTasksIfConnected(displayId: Int): List<DisplayTask>? {
        val b = binder ?: return null
        return listTasks(displayId, b).getOrNull()
    }

    fun listTasks(displayId: Int, bound: IBinder? = null): Result<List<DisplayTask>> = call(VScreenDisplayService.LIST_TASKS, { it.writeInt(displayId) }, bound = bound) { r ->
        val n = r.readInt()
        (0 until n).map {
            val id = r.readInt(); val comp = r.readString(); val visible = r.readInt() != 0; val type = r.readInt(); val top = r.readString(); val mode = r.readInt()
            // Here a task gets its app's name, down to the copy ([AppId]); everything after this compares names.
            val user = r.readInt()
            DisplayTask(id, AppId.mark(comp, user), visible, type, AppId.mark(top, user), mode)
        }
    }

    /** What [normalizeWindows] did: lines for what changed, and the tasks the system refused (id, component, why). */
    data class WindowFix(val changed: List<String>, val refused: List<Triple<Int, String?, String>>)

    /** 2.0.2-beta1: every app task on [displayId] (a screen of ours) full screen; see [TaskWindows]. */
    fun normalizeWindows(displayId: Int): Result<WindowFix> = call(VScreenDisplayService.NORMALIZE_WINDOWS, { it.writeInt(displayId) }) { r ->
        val changed = List(r.readInt()) { r.readString().orEmpty() }
        val refused = List(r.readInt()) { Triple(r.readInt(), r.readString(), r.readString().orEmpty()) }
        WindowFix(changed, refused)
    }

    /** (displayId, taskId) that has the system's input focus. */
    fun focused(): Result<Pair<Int, Int>> = call(VScreenDisplayService.FOCUSED, {}) { it.readInt() to it.readInt() }

    fun focusTask(taskId: Int, expectedDisplay: Int? = null): Result<Boolean> =
        call(VScreenDisplayService.FOCUS_TASK, { it.writeInt(taskId); expectedDisplay?.let(it::writeInt) }) { it.readInt() != 0 }

    /** v22 接力: (moved, system's message when not). */
    fun moveTask(taskId: Int, displayId: Int, source: Int? = null): Result<Pair<Boolean, String>> =
        call(VScreenDisplayService.MOVE_TASK, { it.writeInt(taskId); it.writeInt(displayId); source?.let(it::writeInt) }) { (it.readInt() != 0) to (it.readString() ?: "") }

    data class Existing(val displayId: Int, val width: Int, val height: Int, val dpi: Int, val flags: Int)

    /** Displays the service still holds (e.g. left by a previous app process). */
    fun list(): Result<List<Existing>> = call(VScreenDisplayService.LIST, {}) { r ->
        val n = r.readInt()
        (0 until n).map { Existing(r.readInt(), r.readInt(), r.readInt(), r.readInt(), r.readInt()) }
    }

    fun setSurface(displayId: Int, surface: Surface): Result<Unit> =
        call(VScreenDisplayService.SET_SURFACE, { it.writeInt(displayId); surface.writeToParcel(it, 0) }) { }

    /** v21: take the surface away (display off) to save power; setSurface brings it back. */
    fun park(displayId: Int): Result<Unit> =
        call(VScreenDisplayService.PARK, { it.writeInt(displayId) }) { }

    /** Honor/Huawei APS state of [pkg] (available=false on other phones). */
    fun apsGet(pkg: String): Result<VScreenDownscale.Aps> =
        call(VScreenDisplayService.APS, { it.writeInt(0); it.writeString(pkg) }) { r ->
            if (r.readInt() == 0) VScreenDownscale.Aps(false, 1f, 1f, false, null, r.readString())
            else VScreenDownscale.Aps(true, r.readFloat(), r.readFloat(), r.readInt() != 0, r.createByteArray())
        }

    /** Set the APS ratio; (return code, ratio read back). */
    fun apsSet(pkg: String, ratio: Float): Result<Pair<Int, Float>> =
        call(VScreenDisplayService.APS, { it.writeInt(1); it.writeString(pkg); it.writeFloat(ratio) }) { it.readInt() to it.readFloat() }

    /** Put the saved APS entry back (or delete ours when there was none); returns the ratio read back. */
    data class ApsRestored(val readBack: Float, val hasEntry: Boolean, val detail: String)

    fun apsRestore(pkg: String, hadEntry: Boolean, entry: ByteArray?, ratio: Float): Result<ApsRestored> =
        call(VScreenDisplayService.APS, {
            it.writeInt(2); it.writeString(pkg); it.writeInt(if (hadEntry) 1 else 0); it.writeByteArray(entry); it.writeFloat(ratio)
        }) { ApsRestored(it.readFloat(), it.readInt() != 0, it.readString() ?: "") }

    /** Keep-alive for the orphan reaper; cheap, fire-and-forget. */
    /** 1.4.0-beta11: the service owns the sound of apps on our screens (see VScreenDisplayService.Sound). */
    fun soundMute(pkg: String): Result<Int> = call(VScreenDisplayService.SOUND, { it.writeInt(0); it.writeString(pkg) }) { it.readInt() }
    fun soundGive(pkg: String): Result<Unit> = call(VScreenDisplayService.SOUND, { it.writeInt(1); it.writeString(pkg) }) { }
    fun soundGiveAll(): Result<Unit> = call(VScreenDisplayService.SOUND, { it.writeInt(3) }) { }
    fun soundList(): Result<List<String>> = call(VScreenDisplayService.SOUND, { it.writeInt(2) }) { r -> List(r.readInt()) { r.readString().orEmpty() } }
    /** Silence an app that is about to be opened on our screen; true when this call did it. */
    fun soundAhead(pkg: String): Result<Boolean> = call(VScreenDisplayService.SOUND, { it.writeInt(7); it.writeString(pkg) }) { it.readInt() == 1 }
    /** 2.1.1-beta8 (#154): silence uid [uid] for good without the app-op ([SilentRoute]), or end that. True when it is as asked. */
    fun soundHand(uid: Int, on: Boolean): Result<Boolean> = call(VScreenDisplayService.SOUND, { it.writeInt(5); it.writeInt(uid); it.writeInt(if (on) 1 else 0) }) { it.readInt() == 1 }
    /** Every uid silenced that way, and whether it is heard all the same. */
    fun soundRoutes(): Result<Map<Int, Boolean>> = call(VScreenDisplayService.SOUND, { it.writeInt(6) }) { r -> (0 until r.readInt()).associate { r.readInt() to (r.readInt() == 1) } }
    fun soundScan(): Result<String> = call(VScreenDisplayService.SOUND, { it.writeInt(4) }, extraMs = 80_000L) { it.readString().orEmpty() }

    /** What the player of [app] (an [AppId]) says about itself; null when it keeps no media session. */
    fun player(app: String): Result<Playing?> = call(VScreenDisplayService.PLAYER, { it.writeInt(0); it.writeString(AppId.pkg(app)); it.writeInt(AppId.user(app) ?: AppId.ownUser) }) { if (it.readInt() == 1) Playing.read(it) else null }
    /** [what]: one of [PlayerSession]'s. False when the player does not take it. */
    fun tellPlayer(app: String, what: Int, value: Long = 0L): Result<Boolean> =
        call(VScreenDisplayService.PLAYER, { it.writeInt(what); it.writeString(AppId.pkg(app)); it.writeInt(AppId.user(app) ?: AppId.ownUser); it.writeLong(value) }) { it.readInt() == 1 }

    /** 2.0.2-beta2 (protocol 21): put [text] on the clipboard as the shell user; true when the user's clip was saved. */
    fun clipPut(text: String, label: String = "agent-vscreen"): Result<Boolean> =
        call(VScreenDisplayService.CLIP, { it.writeInt(0); it.writeString(text); it.writeString(label) }) { it.readInt() != 0 }

    /** Put the user's clip back after [clipPut]: "restored" | "cleared" | "kept" (the user copied something since). */
    fun clipRestore(): Result<String> = call(VScreenDisplayService.CLIP, { it.writeInt(1) }) { it.readString().orEmpty() }

    /** Protocol 19: set DISPLAY_IME_POLICY_HIDE directly in the privileged service (no sh -c / app_process). */
    fun hideIme(displayId: Int): Result<Boolean> =
        call(VScreenDisplayService.HIDE_IME, { it.writeInt(displayId) }) { it.readInt() != 0 }

    /** Protocol 19: restore focus back to the visible top app task on display 0 when our virtual display took focus. */
    fun restoreMainFocus(fromDisplayId: Int, mainTaskId: Int): Result<Boolean> =
        call(VScreenDisplayService.RESTORE_MAIN_FOCUS, { it.writeInt(fromDisplayId); it.writeInt(mainTaskId) }) { it.readInt() != 0 }

    /** Probe whether [displayId] is interactive according to the privileged PowerManager / IPowerManager API. Null if unavailable. */
    fun isDisplayInteractive(displayId: Int): Boolean? {
        if (binder?.isBinderAlive != true) return null
        val code = call(VScreenDisplayService.IS_DISPLAY_INTERACTIVE, { it.writeInt(displayId) }) { it.readInt() }.getOrNull() ?: return null
        return when (code) {
            1 -> true
            0 -> false
            else -> null
        }
    }

    /** False when the target is ineligible or the installed Android/service has no targeted wake API. */
    fun wakeDisplay(displayId: Int): Boolean = powered("wake", VScreenDisplayService.WAKE_DISPLAY, displayId)

    /** False when the target is ineligible or the installed Android/service has no per-display userActivity API. */
    fun keepDisplayAwake(displayId: Int): Boolean = powered("keep awake", VScreenDisplayService.KEEP_DISPLAY_AWAKE, displayId)

    /** Why the last such call was refused: every few seconds the same answer is one line in the log. */
    private val refused = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private fun powered(what: String, code: Int, displayId: Int): Boolean {
        val why = if (binder?.isBinderAlive != true) "no screen service"
            else call(code, { it.writeInt(displayId) }) { it.readString() }.getOrElse { it.message ?: it.javaClass.simpleName }
        if (why == null) refused.remove(code)
        else if (refused.put(code, why) != why) AppLogger.warning(TAG, "display $displayId: $what refused: $why")
        return why == null
    }

    fun touch(displayId: Int) {
        if (binder?.isBinderAlive != true) return
        call(VScreenDisplayService.TOUCH, { it.writeInt(displayId) }) { }
    }

    /** A CONNECT proxy to [hosts] that goes out as the service's user ([Egress]); its loopback port. */
    fun egressProxy(hosts: List<String>): Result<Int> = call(VScreenDisplayService.EGRESS, { it.writeInt(0); it.writeStringArray(hosts.toTypedArray()) }) { it.readInt() }

    /** A loopback port that stands for a public [ip] and [port], reached as the service's user. */
    fun egressForward(udp: Boolean, ip: String, port: Int): Result<Int> =
        call(VScreenDisplayService.EGRESS, { it.writeInt(1); it.writeInt(if (udp) 1 else 0); it.writeString(ip); it.writeInt(port) }) { it.readInt() }

    fun egressClose() { if (binder?.isBinderAlive == true) call(VScreenDisplayService.EGRESS, { it.writeInt(2) }) { } }

    /** 2.0.0-beta2 [Gate]: TCP forwarder in the privileged service process. */
    fun gateStart(bound: IBinder, wantPort: Int, internalPort: Int, pkg: String, processName: String, sdk: Int): Result<Int> =
        call(VScreenDisplayService.GATE, bound = bound, controlMs = GATE_SETUP_MS, write = {
            it.writeInt(0); it.writeInt(wantPort); it.writeInt(internalPort)
            it.writeString(pkg); it.writeString(processName); it.writeInt(sdk)
            it.writeByteArray(GateSeal.key)
        }) { it.readInt() }

    /** The app is alive. Answers with the port the Gate listens on and the one it forwards to. */
    fun gateBeat(): Result<Pair<Int, Int>> = call(VScreenDisplayService.GATE, { it.writeInt(1) }, controlMs = GATE_ASK_MS, lane = ServiceCalls.Lane.BEAT) { it.readInt() to it.readInt() }

    fun gateStop(): Result<Unit> = call(VScreenDisplayService.GATE, { it.writeInt(2) }, controlMs = GATE_ASK_MS) { }

    fun gateStatus(): Result<String> = call(VScreenDisplayService.GATE, { it.writeInt(3) }, controlMs = GATE_ASK_MS) { it.readString().orEmpty() }

    /** 2.0.0-beta5 (5.1): ask Gate to freeze [processes] for up to [maxMs] ms; returns count frozen. */
    fun gateHold(processes: List<String>, maxMs: Long): Result<Int> =
        call(VScreenDisplayService.GATE, {
            it.writeInt(4)
            val list = processes.take(Gate.HOLD_MAX_PROCS)
            it.writeInt(list.size)
            list.forEach { p -> it.writeString(p) }
            it.writeLong(maxMs)
        }) { it.readInt() }

    /** 2.0.0-beta5 (5.1): ask Gate to unfreeze all held processes and clear its hold file. */
    fun gateUnhold(): Result<Int> = call(VScreenDisplayService.GATE, { it.writeInt(5) }) { it.readInt() }

    /** Configure Gate's privileged system-Tailscale listener (On-Demand wake for 100.64.0.0/10). */
    fun gateSetTailnet(bound: IBinder, enabled: Boolean, secret: String): Result<String?> =
        call(VScreenDisplayService.GATE, bound = bound, controlMs = GATE_SETUP_MS, write = {
            it.writeInt(6)
            it.writeInt(if (enabled) 1 else 0)
            it.writeString(secret)
        }) { it.readString()?.takeIf { s -> s.isNotEmpty() } }

    /** Atomically configure Gate loopback + system-Tailscale forwarding in one Binder round-trip (GATE op 7). */
    fun gateConfigure(
        wantPort: Int,
        internalPort: Int,
        pkg: String,
        processName: String,
        sdk: Int,
        tailnetEnabled: Boolean,
        tailnetSecret: String,
    ): Result<Pair<Int, String?>> =
        call(VScreenDisplayService.GATE, {
            it.writeInt(7)
            it.writeInt(wantPort)
            it.writeInt(internalPort)
            it.writeString(pkg)
            it.writeString(processName)
            it.writeInt(sdk)
            it.writeInt(if (tailnetEnabled) 1 else 0)
            it.writeString(tailnetSecret)
            it.writeByteArray(GateSeal.key)
        }, controlMs = GATE_SETUP_MS) { it.readInt() to it.readString()?.takeIf { s -> s.isNotEmpty() } }

    /** Configure Gate's public MCP loopback wake-forwarder (GATE op 8). */
    fun gateConfigurePublic(listenPort: Int, internalPort: Int): Result<Int> =
        call(VScreenDisplayService.GATE, {
            it.writeInt(8)
            it.writeInt(listenPort)
            it.writeInt(internalPort)
            it.writeByteArray(GateSeal.key)
        }) { it.readInt() }

    /** Stop Gate's public MCP loopback wake-forwarder (GATE op 9). */
    fun gateStopPublic(): Result<Unit> = call(VScreenDisplayService.GATE, { it.writeInt(9) }) { }

    /** Start or update a Gate-hosted tunnel daemon (`tailnet` or `public`, GATE op 10). */
    fun gateTunnelStart(
        slot: String,
        binPath: String,
        appFilesDir: String,
        stateKey: String,
        argsJson: String,
        envJson: String,
        metricsPort: Int = 0,
    ): Result<Pair<Boolean, String?>> =
        call(VScreenDisplayService.GATE, {
            it.writeInt(10)
            it.writeString(slot)
            it.writeString(binPath)
            it.writeString(appFilesDir)
            it.writeString(stateKey)
            it.writeString(argsJson)
            it.writeString(envJson)
            it.writeInt(metricsPort)
        }) { (it.readInt() != 0) to it.readString()?.takeIf { s -> s.isNotEmpty() } }

    /** Send a control command (`stop`, `stop_all`, `stdin:<line>`) to a Gate-hosted tunnel (GATE op 11). */
    fun gateTunnelCommand(slot: String, cmd: String): Result<Boolean> =
        call(VScreenDisplayService.GATE, {
            it.writeInt(11)
            it.writeString(slot)
            it.writeString(cmd)
        }) { it.readInt() != 0 }

    /** Passively read Gate-hosted tunnel status JSON without binding/waking if disconnected (GATE op 12). */
    fun gateTunnelStatusIfConnected(slot: String): String? {
        if (binder?.isBinderAlive != true) return null
        return call(VScreenDisplayService.GATE, { it.writeInt(12); it.writeString(slot) }) { it.readString().orEmpty() }.getOrNull()
    }

    /** Push/pull/wipe `tailscaled.state` for Gate-hosted built-in Tailscale (GATE op 13). */
    fun gateTunnelStatePush(appFilesDir: String, stateKey: String, payloadJson: String): Result<Boolean> =
        call(VScreenDisplayService.GATE, { it.writeInt(13); it.writeInt(0); it.writeString(appFilesDir); it.writeString(stateKey); it.writeString(payloadJson) }) { it.readInt() != 0 }

    fun gateTunnelStatePull(appFilesDir: String, stateKey: String): Result<String> =
        call(VScreenDisplayService.GATE, { it.writeInt(13); it.writeInt(1); it.writeString(appFilesDir); it.writeString(stateKey); it.writeString("") }) { it.readString().orEmpty() }

    fun gateTunnelStateWipe(appFilesDir: String, stateKey: String): Result<Boolean> =
        call(VScreenDisplayService.GATE, { it.writeInt(13); it.writeInt(2); it.writeString(appFilesDir); it.writeString(stateKey); it.writeString("") }) { it.readInt() != 0 }

    /** [gateStatus] only when the service is already connected (never binds or waits); null otherwise. */
    fun gateStatusIfConnected(): String? {
        if (binder?.isBinderAlive != true) return null
        return gateStatus().getOrNull()
    }

    /** Stop Gate on the Shizuku binder specifically (used when switching from Shizuku to Root). */
    fun gateStopShizuku() {
        val b = shizukuBinder?.takeIf { it.isBinderAlive } ?: return
        Thread({
            val data = Parcel.obtain(); val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                data.writeInt(2)
                b.transact(VScreenDisplayService.GATE, data, reply, 0)
            } catch (_: Throwable) {
            } finally {
                data.recycle(); reply.recycle()
            }
        }, "vscreen-gate-stop").apply { isDaemon = true }.start()
    }
}
