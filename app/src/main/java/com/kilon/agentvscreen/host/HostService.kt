package com.kilon.agentvscreen.host

import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.api.ApiServer
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.ui.MainActivity
import com.kilon.agentvscreen.ui.Overlay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Foreground start with the type this app declares (specialUse on 14+, none before). */
object Fg {
    /** [mic]: the user is talking to a realtime model; without this type the system mutes the microphone once the app is not in front. */
    fun start(s: Service, id: Int, n: Notification, mic: Boolean = false) {
        val talk = if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE
        if (Build.VERSION.SDK_INT >= 34) s.startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or talk)
        else s.startForeground(id, n, talk)
    }
}

/**
 * The always-on part: keeps the process alive in the foreground, owns the local API server and the floating window.
 * Started by the app (and on boot / package update when the user left it on); the notification says where it listens.
 */
class HostService : Service() {
    companion object {
        private val running = MutableStateFlow(false)
        internal val alive = running.asStateFlow()
        val isAlive get() = running.value
        @Volatile private var startedAt = 0L
        /** How long the service has been up; 0 while it is not. */
        val upMs: Long get() = if (isAlive) android.os.SystemClock.elapsedRealtime() - startedAt else 0L
        internal fun setAliveForTest(v: Boolean) { running.value = v }
        @Volatile var server: ApiServer? = null; private set
        private const val CHANNEL = "agent_vscreen_host"
        private const val NOTE_ID = 7001
        const val ACTION_STOP = "com.kilon.agentvscreen.STOP"
        const val ACTION_PAUSE = "com.kilon.agentvscreen.PAUSE"
        const val ACTION_ON = "com.kilon.agentvscreen.ON"
        const val ACTION_ALLOW = "com.kilon.agentvscreen.ALLOW"
        const val ACTION_SHOW_WINDOW = "com.kilon.agentvscreen.SHOW_WINDOW"
        const val ACTION_HAND_BACK = "com.kilon.agentvscreen.HAND_BACK"
        private const val STOP_CHANNEL = "agent_vscreen_stopped"
        private const val STOP_NOTE_ID = 7002

        /**
         * 1.3.0: a start sent and not yet foreground. Stopping the service then makes Android kill the app
         * (ForegroundServiceDidNotStartInTimeException); such a stop waits until the service is foreground.
         */
        @Volatile private var pendingAt = 0L
        @Volatile private var stopWhenUp = false
        /** Android allows 10 s for startForeground; a start older than that is not waited for. */
        private val pending get() = pendingAt > 0 && android.os.SystemClock.elapsedRealtime() - pendingAt < 10_000L

        fun start(ctx: Context) {
            if (ThermalGuard.locked) return
            val i = Intent(ctx, HostService::class.java)
            stopWhenUp = false
            if (!isAlive) pendingAt = android.os.SystemClock.elapsedRealtime()
            runCatching { ctx.startForegroundService(i) }
                .onFailure {
                    // Android 12+ refuses to start a foreground service from the background (e.g. the process was
                    // restarted by the system). Opening the app starts it again (MainActivity.onResume).
                    Liveness.foregroundFailed(tr(S.host_service_the_system_refused_to_start, it.javaClass.simpleName))
                    AppLogger.warning("HostService", "start: ${it.message}")
                    startFromShell(ctx.applicationContext)
                }
        }

        /**
         * Learned from android-vdisplay: a foreground service started by the shell (`am start-foreground-service`) is
         * not subject to the app's background-start ban. So when the system refuses our own start (process restarted
         * in the background), ask Shizuku — once it is up — to start it as the shell does. Still append-only: it only
         * starts this app's own service.
         */
        private fun startFromShell(app: Context) {
            Privileged.wakeRootIfNeeded(app, "shell start")
            Thread({
                val wait = Clock.Wait(60_000L)
                while (!Privileged.isReady()) {
                    val left = wait.remainingMs(1_000)
                    if (left == 0L) break
                    Thread.sleep(left)
                }
                if (!Privileged.isReady() || isAlive || ThermalGuard.locked) return@Thread
                val r = runCatching {
                    com.kilon.agentvscreen.core.VScreenShell.run(arrayOf("am", "start-foreground-service", "-n", "${app.packageName}/${HostService::class.java.name}"), 6_000L)
                }.getOrNull()
                AppLogger.info("HostService", "start via shell: ${r?.exitCode ?: "failed"} ${r?.combined?.take(120) ?: ""}")
            }, "vscreen-shell-start").apply { isDaemon = true }.start()
        }

        fun stop(ctx: Context) { if (pending) stopWhenUp = true else ctx.stopService(Intent(ctx, HostService::class.java)) }

        /** Re-post the foreground notification if running (e.g. after the user changes the notification close action). */
        fun refreshNotification(ctx: Context) {
            if (!isAlive) return
            runCatching { liveInstance?.renotify() }
        }
        @Volatile private var liveInstance: HostService? = null

        /** The microphone is in use by a realtime session. Turn it on while the app is in front: the system refuses it later. */
        @Volatile private var mic = false
        fun setMic(on: Boolean) {
            if (mic == on) return
            mic = on
            liveInstance?.let { s -> android.os.Handler(android.os.Looper.getMainLooper()).post { if (liveInstance === s) s.goForeground() } }
        }

        /**
         * 1.4.0-beta5: the local server outlives the service unless the user turned it off. On demand, the app's
         * process often lives on without the service (the accessibility service keeps it), and a server that went with
         * the service left agents a refused connection they could do nothing about. Now the process keeps listening and
         * the first request wakes the service ([wakeFor]).
         */
        fun ensureServer(ctx: Context): ApiServer {
            var created = false
            val srv = synchronized(this) {
                server ?: ApiServer(ctx.applicationContext).also { server = it; created = true }
            }
            if (created && synchronized(this) { server === srv }) srv.start(ApiConfig.port)
            return srv
        }

        @Volatile private var lastHeal = 0L

        /**
         * 2.0.1-beta1: make sure agents can connect now, in every mode but Off: the app came to the front, a local
         * agent's wake broadcast arrived, or the app was updated. Creates the server if needed, and binds it again
         * when its port does not answer (see [ApiServer.heal]). Off the main thread, at most every 5 s.
         */
        fun healServer(ctx: Context, why: String) {
            val app = ctx.applicationContext
            if (ServiceControl.now(app) == ServiceControl.State.BLOCKED || ThermalGuard.locked) return
            val now = android.os.SystemClock.elapsedRealtime()
            synchronized(this) { if (now - lastHeal < 5_000L) return; lastHeal = now }
            Thread({ quiet("server-heal") { ensureServer(app).heal(why) } }, "vscreen-server-heal").apply { isDaemon = true }.start()
        }

        fun dropServer() = synchronized(this) { server?.onChange = null; server?.stop(); server?.discardRunHandles(); server = null }

        /** A request arrived while the service sleeps: wake it and wait up to 8 s for it (false: off, or it did not come). */
        fun wakeFor(ctx: Context, why: String): Boolean {
            if (!ServiceControl.wake(ctx, why)) return false
            // Up to 8 s, counted in sleeps rather than clock reads, so a frozen or shadowed clock cannot make it wait forever.
            for (i in 0 until 80) { if (isAlive) break; Thread.sleep(100) }
            return isAlive
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (ServiceControl.now(this) == ServiceControl.State.BLOCKED) {
            refusedBlocked = true
            pendingAt = 0L
            // 2.0.0-beta2: an external start (uid 2000 / 0) must still respect the user's "Off" (BLOCKED).
            // Satisfy the foreground service contract, then exit without starting ApiServer, Gate, heartbeat, or OCR self-test.
            goForeground()
            AppLogger.info("HostService", "start ignored: service is off (BLOCKED)")
            stopSelf()
            return
        }
        startedAt = android.os.SystemClock.elapsedRealtime()
        running.value = true
        liveInstance = this
        Privileged.wakeRootIfNeeded(applicationContext, "service start")
        Liveness.init(applicationContext)
        Liveness.start()
        goForeground()
        pendingAt = 0L
        BackgroundOperation.setEnabled(true)
        ensureServer(applicationContext).onChange = { renotify() }
        startGateBeat()
        Overlay.attach(applicationContext)
        WaitingPill.attach(applicationContext)
        Presence.start(applicationContext)
        A11y.check(applicationContext, "service start")
        Tailnet.sync(applicationContext)
        PublicAccess.sync(applicationContext)
        com.kilon.agentvscreen.core.VScreenPower.heal(applicationContext, "service start")
        // 1.4.0-beta2 / 2.0.0-beta2: read a known picture once per app versionCode with both OCR engines, with a
        // crash guard persisted in private prefs so cold wakes do not repeat it or enter a crash loop.
        com.kilon.agentvscreen.core.VScreenOwnership.start(applicationContext)
        com.kilon.agentvscreen.core.VScreenOcr.maybeStartSelfTest(applicationContext)
        // 1.3 beta4: woken while hidden: go back once nothing needs the service (ServiceControl.shouldSleep).
        val sleeperDog = com.kilon.agentvscreen.core.LoopWatchdog.process.registerExternal("vscreen-host-sleeper", critical = true)
        sleeperWatchdog = sleeperDog
        // 2.0.2-beta2: asked every 10 s, not every minute: on demand the service goes as soon as the agent is done
        // (OnDemand), and the notification says what keeps it up when something does.
        sleeper = scope.launch {
            var lastKeep: OnDemand.Keep? = null
            var lastPublicCheck = 0L
            try {
                while (true) {
                    kotlinx.coroutines.delay(OnDemand.CHECK_EVERY_MS)
                    try {
                        sleeperDog.beat()
                        A11y.check(applicationContext, "watch")
                        val t = Clock.monoMs()
                        if (t - lastPublicCheck >= 60_000L) {
                            lastPublicCheck = t
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                PublicAccess.checkIdle(applicationContext)
                            }
                        }
                        val keep = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            ServiceControl.keptBy(applicationContext)
                        }
                        val sleepNow = keep == null && ServiceControl.now(applicationContext) == ServiceControl.State.HIDDEN
                        if (sleepNow) {
                            AppLogger.info("HostService", "nothing needs the service: hidden again")
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                BackgroundOperation.stopAndRelease(tr(S.host_service_done_hidden_automatically))
                            }
                            // Re-check after suspending: user may have switched to Always running or an agent woke it.
                            val stillSleep = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                ServiceControl.shouldSleep(applicationContext)
                            }
                            if (!stillSleep) {
                                lastKeep = null
                                renotify()
                                continue
                            }
                            stopSelf()
                            break
                        }
                        if (keep != lastKeep) { lastKeep = keep; renotify() }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        if (t is VirtualMachineError) throw t
                        val backoff = sleeperDog.recordError(t)
                        if (backoff < 0L) break
                        kotlinx.coroutines.delay(backoff)
                    }
                }
            } finally {
                if (!sleeperDog.tripped) sleeperDog.markStopped()
            }
        }
        // 1.1.6: the Stop lock and a hidden window are never silent: both live in the notification shade.
        val watchDog = com.kilon.agentvscreen.core.LoopWatchdog.process.registerExternal("vscreen-host-watch", critical = true)
        watchWatchdog = watchDog
        watch = scope.launch {
            try {
                while (true) {
                    try {
                        kotlinx.coroutines.flow.combine(
                            BackgroundOperation.state.map { Triple(it.userStopped, it.windowHidden && it.displayId != null, it.stoppedAt) }.distinctUntilChanged(),
                            Tailnet.status.map { it.state to it.ip }.distinctUntilChanged(),
                        ) { a, _ -> a }.collect { (stopped, _, _) ->
                            try {
                                watchDog.beat()
                                renotify()
                                stoppedNote(stopped)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (t: Throwable) {
                                if (t is VirtualMachineError) throw t
                                AppLogger.warning("HostService", "watch update failed: ${t.javaClass.simpleName}: ${t.message}")
                                Swallowed.note("HostService:watch", t)
                            }
                        }
                        break
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        if (t is VirtualMachineError) throw t
                        val backoff = watchDog.recordError(t)
                        if (backoff < 0L) break
                        kotlinx.coroutines.delay(backoff)
                    }
                }
            } finally {
                if (!watchDog.tripped) watchDog.markStopped()
            }
        }
    }

    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() +
            kotlinx.coroutines.Dispatchers.Main +
            kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
                if (t is VirtualMachineError) throw t
                AppLogger.error("HostService", "uncaught coroutine error", t)
                Swallowed.note("HostService:scope", t)
            },
    )
    private var watch: kotlinx.coroutines.Job? = null
    private var sleeper: kotlinx.coroutines.Job? = null
    private var watchWatchdog: com.kilon.agentvscreen.core.LoopWatchdog.ExternalHandle? = null
    private var sleeperWatchdog: com.kilon.agentvscreen.core.LoopWatchdog.ExternalHandle? = null
    private var refusedBlocked = false
    @Volatile private var beatHandle: com.kilon.agentvscreen.core.LoopWatchdog.Handle? = null

    /** 2.0.0-beta2: periodic heartbeat to Gate off the main thread; stops when HostService is destroyed. */
    private fun startGateBeat() {
        if (beatHandle?.alive == true) return
        beatHandle = com.kilon.agentvscreen.core.LoopWatchdog.process.startLoop(
            name = "vscreen-gate-beat",
            critical = true,
            shouldRun = { isAlive },
        ) { ctx ->
            while (ctx.active) {
                ctx.beat()
                quiet("gate-beat") { server?.beat() }
                Thread.sleep(1_000L)
            }
        }
    }

    /**
     * A separate, visible notification while the user's Stop holds: the user may have pressed it (or closed the screen
     * after it) and walked away; without this the agent just "stops working" for no visible reason.
     */
    private fun stoppedNote(stopped: Boolean) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (!stopped) { nm.cancel(STOP_NOTE_ID); return }
        if (nm.getNotificationChannel(STOP_CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(STOP_CHANNEL, tr(S.host_service_agent_stopped), NotificationManager.IMPORTANCE_DEFAULT))
        val allow = PendingIntent.getBroadcast(this, 3, Intent(this, NoteActions::class.java).setAction(ACTION_ALLOW), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 4, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE, com.kilon.agentvscreen.ui.MainDisplay.options())
        val at = BackgroundOperation.state.value.stoppedAt.takeIf { it > 0 }?.let { java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(it)) }
        val n = NotificationCompat.Builder(this, STOP_CHANNEL)
            .setSmallIcon(com.kilon.agentvscreen.R.drawable.ic_stat)
            .setContentTitle(tr(S.look_agent_stopped) + (at?.let { tr(S.public_guide_text, it) } ?: ""))
            .setContentText(tr(S.host_service_the_agent_s_actions_are))
            .setStyle(NotificationCompat.BigTextStyle().bigText(tr(S.host_service_you_tapped_stop_agent_on)))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(0xFFE5484D.toInt())
            .addAction(0, tr(S.overview_resume_agent), allow)
            .build()
        com.kilon.agentvscreen.host.quiet("HostService:132") { nm.notify(STOP_NOTE_ID, n) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (refusedBlocked || ServiceControl.now(this) == ServiceControl.State.BLOCKED) {
            if (!Liveness.foreground) goForeground()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (stopWhenUp) { stopWhenUp = false; AppLogger.info("HostService", "stopped as asked while it was starting"); stopSelf(); return START_NOT_STICKY }
        // 2.0.0-beta2: exported entry is start-only — ignore intent action and extras. Notification buttons dispatch
        // through the non-exported NoteActions BroadcastReceiver so uid 2000 callers cannot spoof user actions.
        // Started again (the user opened the app, boot, update): whatever failed before gets another go now.
        if (!Liveness.foreground) goForeground()
        Privileged.wakeRootIfNeeded(applicationContext, "service restart")
        if (server?.running != true && server?.starting != true) server?.start(ApiConfig.port)
        startGateBeat()
        Presence.start(applicationContext) // the overlay permission may have arrived since
        Tailnet.sync(applicationContext)
        PublicAccess.sync(applicationContext)
        com.kilon.agentvscreen.core.VScreenPower.heal(applicationContext, "service restart")
        renotify()
        return START_STICKY
    }

    /** Without a real foreground service nothing keeps this process running in the background: check, don't assume. */
    private fun goForeground() {
        runCatching { Fg.start(this, NOTE_ID, notification(), mic) }
            // The microphone type is refused when the app is not in front: the service itself must stay up all the same.
            .recoverCatching { if (!mic) throw it; mic = false; AppLogger.warning("HostService", "microphone type refused: ${it.message}"); Fg.start(this, NOTE_ID, notification()) }
            .onSuccess { Liveness.foregroundOk() }
            .onFailure { Liveness.foregroundFailed("${it.javaClass.simpleName}: ${it.message}") }
    }

    private fun renotify() {
        com.kilon.agentvscreen.host.quiet("HostService:161") { getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, notification()) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val cls = rootIntent?.component?.className
        // Only act when the main app task was swiped away from Recents (never for secondary excluded activities).
        if (cls != null && cls != MainActivity::class.java.name) return
        CloseBehavior.onRecentsSwiped(applicationContext)
    }

    override fun onDestroy() {
        if (liveInstance === this) liveInstance = null
        if (refusedBlocked) {
            Liveness.serviceGone()
            super.onDestroy()
            return
        }
        running.value = false
        beatHandle?.stop(); beatHandle = null
        watch?.cancel(); sleeper?.cancel()
        watchWatchdog?.markStopped(); watchWatchdog = null
        sleeperWatchdog?.markStopped(); sleeperWatchdog = null
        A11y.check(applicationContext, "service stopped")
        val mode = ServiceControl.now(this)
        Tailnet.onServiceDestroyed(applicationContext, mode)
        PublicAccess.onServiceDestroyed(applicationContext)
        com.kilon.agentvscreen.host.quiet("HostService:167") { getSystemService(NotificationManager::class.java)?.cancel(STOP_NOTE_ID) }
        Overlay.detach()
        WaitingPill.detach()
        Presence.stop()
        // On demand the server (and Gate) stay so the next request wakes the service; off (BLOCKED), dropServer stops Gate too.
        if (mode == ServiceControl.State.BLOCKED) dropServer() else server?.onChange = null
        Liveness.serviceGone()
        if (!Prefs.serviceOn(this)) BackgroundOperation.setEnabled(false)
        com.kilon.agentvscreen.host.quiet("HostService:model-release") { com.kilon.agentvscreen.core.ModelIdle.releaseAll() }
        if (mode == ServiceControl.State.HIDDEN) {
            runCatching { Wake.arm(applicationContext) }
            ServiceControl.sleptOnDemand(applicationContext)
        }
        super.onDestroy()
    }

    /** On demand, kept up by something that lasts (a watch, public access, the user's takeover…): say what. */
    private fun onDemandNote(): String? {
        if (!ServiceControl.awakeOnDemand(this)) return null
        val k = ServiceControl.keptBy(this) ?: return null
        return if (k in setOf(OnDemand.Keep.RECENT, OnDemand.Keep.SCREEN, OnDemand.Keep.TURN)) null else ServiceControl.keptText(k)
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm?.getNotificationChannel(CHANNEL) == null)
            nm?.createNotificationChannel(NotificationChannel(CHANNEL, tr(S.host_service_agent_vscreen_service), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE, com.kilon.agentvscreen.ui.MainDisplay.options())
        val stop = PendingIntent.getBroadcast(this, 1, Intent(this, NoteActions::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val err = server?.lastError ?: Liveness.problem()
        val s = BackgroundOperation.state.value
        val ts = Tailnet.status.value
        val where = "127.0.0.1:${ApiConfig.port}" + (if (ts.loggedIn) " · Tailscale ${ts.ip}" else "")
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(com.kilon.agentvscreen.R.drawable.ic_stat)
            .setContentTitle(when {
                s.userStopped -> tr(S.host_service_agent_vscreen_agent_stopped)
                s.windowHidden && s.displayId != null -> tr(S.host_service_agent_vscreen_agent_working_in)
                ServiceControl.awakeOnDemand(this) -> tr(S.host_service_agent_vscreen_running_on_demand)
                else -> tr(S.host_service_agent_vscreen_service_running)
            })
            .setContentText(err ?: onDemandNote() ?: "$where · CLI / HTTP / MCP")
            .setContentIntent(open)
            .setOngoing(true)
        if (s.windowHidden && s.displayId != null)
            b.addAction(0, tr(S.host_service_show_window), PendingIntent.getBroadcast(this, 5, Intent(this, NoteActions::class.java).setAction(ACTION_SHOW_WINDOW), PendingIntent.FLAG_IMMUTABLE))
        else b.addAction(0, tr(S.host_service_view_screen), PendingIntent.getActivity(this, 2, com.kilon.agentvscreen.ui.Surface.liveIntent(this), PendingIntent.FLAG_IMMUTABLE, com.kilon.agentvscreen.ui.MainDisplay.options()))
        val remote = Tailnet.Mode.BUILTIN == com.kilon.agentvscreen.api.ApiConfig.tailnetMode
        return b.addAction(0, CloseBehavior.notificationActionLabel(this, remote), stop).build()
    }
}

/** Small app-level switches. */
object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("agent_vscreen", Context.MODE_PRIVATE)
    fun serviceOn(ctx: Context) = p(ctx).getBoolean("service_on", true)
    fun setServiceOn(ctx: Context, on: Boolean) { p(ctx).edit().putBoolean("service_on", on).apply() }
    /**
     * 1.3 beta2: the service is off only until the next booked window ("pause"), not for good. Only the user sets it
     * (the switch on the home page); a booking alone never turns a service the user switched off back on.
     */
    /** 1.3 beta4: the user blocked agent access (really off; nothing wakes the service). */
    fun blocked(ctx: Context) = p(ctx).getBoolean("agents_blocked", false)
    fun setBlocked(ctx: Context, on: Boolean) { p(ctx).edit().putBoolean("agents_blocked", on).apply() }
}
