package com.kilon.agentvscreen.host

import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.S
import android.content.Context
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one place the service is turned on and off, and the one answer to "is it on".
 *
 * 1.3 beta4: "off" meant two different things to the user: "get out of my notification shade and my background" and
 * "agents may not use my phone". They are now two states:
 *  - ON: always running (foreground service, its notification); agents on this phone and on other devices reach it
 *    at any time.
 *  - HIDDEN (the switch off, the default way to turn it off): no service, no notification, nothing in the background.
 *    Whatever needs it wakes it ([wake]): a booked window (exact alarm), a local agent's command (the CLI's wake
 *    broadcast), and when the system refuses a background start, Shizuku starts it as the shell. Woken, it runs as a
 *    foreground service for that use and goes back to hidden by itself once nothing needs it ([shouldSleep]):
 *    2.0.2-beta2: the screen and the apps on it close when the agent is done, then the service stops ([OnDemand]).
 *    Agents on other devices reach it only while it is awake: the built-in Tailscale node lives in the service.
 *  - BLOCKED: agents may not use the phone. Nothing wakes it; only the user turns it on.
 *
 * Every way to change it goes through here (the switch, the notification, the alarm, the CLI wake). What does not
 * change it, on purpose: swiping the app away from recents, and the × on the floating window (that closes the screen).
 */
object ServiceControl {
    enum class State { ON, HIDDEN, BLOCKED }

    private val _state = MutableStateFlow(State.ON)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile var wokeAt = 0L; private set // wall date displayed in diagnostics
    @Volatile private var wokeMonoAt: Long? = null
    @Volatile var wokeBy: String? = null; private set
    /** Bumped on every mode change / wake so a delayed [sleptOnDemand] shutdown never kills a freshly woken daemon. */
    private val sleepGen = java.util.concurrent.atomic.AtomicLong(0)

    internal fun currentSleepGenForTest(): Long = sleepGen.get()

    internal fun shouldFinishOnDemandSleep(gen: Long, state: State, alive: Boolean): Boolean =
        gen == sleepGen.get() && state == State.HIDDEN && !alive

    fun now(ctx: Context): State = when {
        ThermalGuard.locked -> State.BLOCKED
        Prefs.serviceOn(ctx) -> State.ON
        Prefs.blocked(ctx) -> State.BLOCKED
        else -> State.HIDDEN
    }.also { _state.value = it }

    /** Hidden, but running right now because something woke it. */
    fun awakeOnDemand(ctx: Context) = now(ctx) == State.HIDDEN && HostService.isAlive

    /** The start of the next booked window not opened yet (epoch ms), or null. */
    fun nextBooking(ctx: Context): Long? = runCatching { Wake.list(ctx).mapNotNull { it.pending(System.currentTimeMillis()) }.minOrNull() }.getOrNull()

    fun hhmm(at: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date(at))

    fun turnOn(ctx: Context, why: String) {
        if (ThermalGuard.locked) return
        sleepGen.incrementAndGet()
        val wasOff = Prefs.blocked(ctx)
        Prefs.setServiceOn(ctx, true); Prefs.setBlocked(ctx, false)
        Privileged.wakeRootIfNeeded(ctx, "service on: $why", includeIdle = wasOff)
        HostService.start(ctx)
        if (wasOff) { restoreAfterOff(ctx); runCatching { Wake.arm(ctx) } }
        now(ctx)
        AppLogger.info("ServiceControl", "on: $why")
    }

    /** Out of the shade and the background; still woken by whatever needs it (local Gate + booked Wake alarms + opt-in Gate tunnels). */
    fun hide(ctx: Context, why: String) {
        if (ThermalGuard.locked) return
        val app = ctx.applicationContext
        com.kilon.agentvscreen.ui.Overlay.dismissNow()
        Prefs.setServiceOn(app, false); Prefs.setBlocked(app, false)
        now(app)
        BackgroundOperation.endCurrentRun(tr(S.service_control_service_set_to_on_demand))
        HostService.ensureServer(app)
        // Hand off opt-in Tailscale / Public MCP tunnels to Gate BEFORE HostService tears down so sleep is seamless.
        if (Privileged.isReady() && (CloseBehavior.wantsGateBuiltinTailnet(app) || CloseBehavior.onDemandKeepPublicMcp(app))) {
            Thread({
                runCatching { PublicAccess.sync(app) }
                runCatching { Tailnet.sync(app) }
            }, "vscreen-gate-handoff").apply { isDaemon = true }.start()
        }
        runCatching { Wake.arm(app) }
        val wasAlive = HostService.isAlive
        HostService.stop(app)
        now(app)
        if (!wasAlive) sleptOnDemand(app)
        removeBackgroundTaskCardIfUnseen(app)
        AppLogger.info("ServiceControl", "hidden: $why")
    }

    /**
     * End the current active run while preserving the user's chosen service mode:
     * - In On-Demand (`HIDDEN`): immediately dismisses overlay, releases the virtual screen, stops `HostService`
     *   (keeping Gate on the local port and all booked [Wake] alarms alive), and clears any background Recents card
     *   when the app UI is not in foreground so every close entry point ends in the exact same clean resting state.
     * - In Always-On (`ON`): releases the current screen/run and returns to standby with `HostService` still ready.
     */
    fun endRun(ctx: Context, why: String) {
        val app = ctx.applicationContext
        val mode = now(app)
        com.kilon.agentvscreen.ui.Overlay.dismissNow()
        BackgroundOperation.endCurrentRun(tr(S.background_operation_you_closed_the_screen))
        if (mode == State.HIDDEN) {
            HostService.ensureServer(app)
            runCatching { Wake.arm(app) }
            val wasAlive = HostService.isAlive
            HostService.stop(app)
            if (!wasAlive) sleptOnDemand(app)
            removeBackgroundTaskCardIfUnseen(app)
        }
        AppLogger.info("ServiceControl", "endRun($mode): $why")
    }

    /** When ending an On-Demand run while the app UI is not in foreground, remove any lingering Recents task card. */
    private fun removeBackgroundTaskCardIfUnseen(app: Context) {
        if (AppFront.visible) return
        runCatching {
            val tasks = app.getSystemService(android.app.ActivityManager::class.java)?.appTasks.orEmpty()
            if (tasks.isEmpty()) return
            CloseBehavior.markInternalTaskRemoval()
            tasks.forEach { t -> runCatching { t.finishAndRemoveTask() } }
        }
    }

    /**
     * Agents may not use the phone until the user says so.
     *
     * 2.0.0-beta12 (rainbow: "关闭" must close it like killing it from recents, or we are as hard to get rid of as
     * malware): off leaves nothing running: public access (its tunnels and server), the built-in Tailscale node,
     * watches, tasks, booked-window alarms, the screen and the privileged screen service process, and at last this
     * app's own process once none of its pages is open.
     *
     * 2.0.4: public access stays open (its switch is "allowed", see [Reach]); it goes offline with the service and is
     * online again whenever the service runs. Nothing to remember and restore any more.
     */
    fun block(ctx: Context, why: String) {
        sleepGen.incrementAndGet()
        val app = ctx.applicationContext
        com.kilon.agentvscreen.ui.Overlay.dismissNow()
        PublicAccess.closePairingWindow()
        Prefs.setServiceOn(ctx, false); Prefs.setBlocked(ctx, true)
        runCatching { com.kilon.agentvscreen.cmd.Tasks.cancelForHeat() }
        // 1.4.2-beta6: off at once, not when the service gets round to onDestroy: until then a command still running
        // reconnected by itself (acquire connects whenever the service is on) and built a new screen to go on with.
        BackgroundOperation.setEnabled(false, tr(S.service_control_the_user_turned_agent_vscreen))
        if (!HostService.isAlive) HostService.dropServer()
        // 1.4.0-beta4: off is off: watches (their own notification) end too.
        runCatching { com.kilon.agentvscreen.core.VScreenRules.stopAll(tr(S.service_control_the_user_turned_the_service)) }
        HostService.stop(ctx)
        runCatching { Tailnet.stop("service off", stopGate = true) }
        runCatching { PublicAccess.stopAllIncludingGate(app, "service off") }
        runCatching { Wake.arm(app) }
        now(ctx)
        AppLogger.info("ServiceControl", "blocked: $why")
        Thread({
            // The screen is released above; then the privileged screen service process goes (it is a daemon that
            // otherwise outlives us so a restarted app can adopt its screen), then our own process when unseen.
            runCatching { Thread.sleep(1_500) }
            if (!Prefs.blocked(app)) return@Thread
            runCatching { com.kilon.agentvscreen.core.VScreenRemoteDisplay.shutdown(forSleep = true) }
            exitWhenUnseen(app)
        }, "vscreen-off").apply { isDaemon = true }.start()
    }

    private const val K_PUBLIC_WAS_ON = "public_was_on"
    private fun offPrefs(ctx: Context) = ctx.getSharedPreferences("service_off_v1", Context.MODE_PRIVATE)

    /** Before 2.0.4, "off" turned public access off and remembered it: an upgrade from that state opens it again once. */
    private fun restoreAfterOff(ctx: Context) {
        val p = offPrefs(ctx)
        if (!p.getBoolean(K_PUBLIC_WAS_ON, false)) return
        p.edit().remove(K_PUBLIC_WAS_ON).apply()
        if (!PublicAccess.enabled) runCatching { PublicAccess.enable(ctx) }
            .onFailure { AppLogger.warning("ServiceControl", "public access not restored: ${it.message}") }
    }

    @Volatile private var exitWatch = false
    private var startedPages = 0

    /**
     * End this process once the service is off and no page of the app is on screen (now, or when the last one goes).
     * Waits 2 s after the last page stops so a rotation or a page switch does not count.
     */
    private fun exitWhenUnseen(app: Context) {
        val a = app as? android.app.Application ?: return
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        fun check() {
            // 2.0.0-beta15 (test B8: after 关闭 and HOME the same process stayed, still listed in recents): the process
            // importance used here never fell below "visible" while the accessibility service is bound by the system,
            // so the process never ended. Whether a page is open is now our own count of started pages, and the app's
            // tasks leave the recents list before the process ends. (With accessibility on, Android starts the process
            // again for that service alone; nothing else runs until the user turns the service back on.)
            if (!Prefs.blocked(app) || startedPages > 0 || AppFront.visible || HostService.isAlive) return
            AppLogger.info("ServiceControl", "off: no page open, process ends")
            runCatching { app.getSystemService(android.app.ActivityManager::class.java)?.appTasks?.forEach { t -> runCatching { t.finishAndRemoveTask() } } }
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        main.post {
            if (!exitWatch) {
                exitWatch = true
                startedPages = if (AppFront.visible) 1 else 0
                a.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
                    override fun onActivityStarted(act: android.app.Activity) { startedPages++ }
                    override fun onActivityStopped(act: android.app.Activity) {
                        startedPages = (startedPages - 1).coerceAtLeast(0)
                        if (startedPages == 0) main.postDelayed({ check() }, 2_000L)
                    }
                    override fun onActivityCreated(act: android.app.Activity, b: android.os.Bundle?) {}
                    override fun onActivityResumed(act: android.app.Activity) {}
                    override fun onActivityPaused(act: android.app.Activity) {}
                    override fun onActivitySaveInstanceState(act: android.app.Activity, b: android.os.Bundle) {}
                    override fun onActivityDestroyed(act: android.app.Activity) {}
                })
            }
            main.postDelayed({ check() }, 2_000L)
        }
    }

    /** From blocked back to hidden (woken on demand) without turning it on. */
    fun allow(ctx: Context, why: String) {
        if (ThermalGuard.locked) return
        sleepGen.incrementAndGet()
        val wasOff = Prefs.blocked(ctx)
        Prefs.setBlocked(ctx, false); now(ctx)
        HostService.ensureServer(ctx)
        if (wasOff) { restoreAfterOff(ctx); runCatching { Wake.arm(ctx) } }
        AppLogger.info("ServiceControl", "allowed (hidden): $why")
    }

    /** Something needs the service now. False when the user blocked agents. */
    fun wake(ctx: Context, why: String): Boolean {
        when (now(ctx)) {
            State.BLOCKED -> { AppLogger.info("ServiceControl", "not woken ($why): blocked"); return false }
            State.ON -> {
                sleepGen.incrementAndGet()
                Privileged.wakeRootIfNeeded(ctx, "wake: $why")
                if (!HostService.isAlive) HostService.start(ctx)
            }
            State.HIDDEN -> {
                sleepGen.incrementAndGet()
                wokeAt = Clock.wallMs(); wokeMonoAt = Clock.monoMs(); wokeBy = why
                Privileged.wakeRootIfNeeded(ctx, "wake: $why")
                if (!HostService.isAlive) { AppLogger.info("ServiceControl", "woken: $why"); HostService.start(ctx) }
            }
        }
        return true
    }

    /** A booked window is due. */
    internal fun windowDue(ctx: Context): Boolean = wake(ctx, "booked window")

    /** What keeps the woken on-demand service up right now ([OnDemand]); null: it may stop. Not on demand: null. */
    fun keptBy(ctx: Context): OnDemand.Keep? {
        if (now(ctx) != State.HIDDEN) return null
        val t = Clock.monoMs()
        val wall = Clock.wallMs()
        val bg = BackgroundOperation.state.value
        val turn = com.kilon.agentvscreen.api.Turns.sessions().isNotEmpty() || BackgroundOperation.activeTurns.value.isNotEmpty()
        return OnDemand.why(OnDemand.Facts(
            now = t,
            wokeAt = wokeMonoAt ?: Long.MIN_VALUE / 2,
            lastCallAt = com.kilon.agentvscreen.api.AgentLedger.lastCallMonoAt()
                // There is no monotonic stamp from the previous process. Reject a future persisted date.
                ?: com.kilon.agentvscreen.api.AgentLedger.snap.value.lastCallAt.takeIf {
                    Clock.recentWallStamp(it, wall, OnDemand.SLEEP_GRACE_MS - 1)
                }?.let { t - (wall - it) } ?: Long.MIN_VALUE / 2,
            screen = bg.displayId != null,
            takeover = bg.displayId != null && bg.takeoverSessionId != null,
            turn = turn,
            windowOpen = Wake.windowOpen(ctx, wall),
            liveAsk = UserAsk.open.value.any { it.live },
            userPage = UserHold.active || com.kilon.agentvscreen.cmd.Teach.lesson.value is com.kilon.agentvscreen.cmd.Lesson.Review,
            watches = runCatching { com.kilon.agentvscreen.core.VScreenRules.running().isNotEmpty() }.getOrDefault(false),
            tasks = runCatching { com.kilon.agentvscreen.cmd.Tasks.running() > 0 }.getOrDefault(false),
        ))
    }

    /** Asked every [OnDemand.CHECK_EVERY_MS] by the running service: a woken hidden service goes back once nothing needs it. */
    fun shouldSleep(ctx: Context): Boolean = now(ctx) == State.HIDDEN && keptBy(ctx) == null

    /**
     * The woken on-demand service went back by itself ([HostService] has stopped): the privileged screen service
     * gives back its screens and what they held, and keeps only its Gate on the local port so that any local client,
     * not just the CLI, wakes the app again (2.0.4; before, the whole process ended). Not when the user changed the
     * mode in between, or something woke it again. Off ([block]) still ends it.
     */
    fun sleptOnDemand(ctx: Context) {
        val app = ctx.applicationContext
        val gen = sleepGen.incrementAndGet()
        Thread({
            runCatching { Thread.sleep(1_500) }
            if (!shouldFinishOnDemandSleep(gen, now(app), HostService.isAlive)) return@Thread
            runCatching { com.kilon.agentvscreen.core.VScreenRemoteDisplay.sleep() }
            AppLogger.info("ServiceControl", "on demand: screens released, Gate kept")
        }, "vscreen-on-demand-sleep").apply { isDaemon = true }.start()
    }

    /** The home page's status line when the service is not always on: the state, then what it means. */
    fun title(ctx: Context): String = when (now(ctx)) {
        State.ON -> tr(S.service_control_always_running)
        State.HIDDEN -> if (HostService.isAlive) tr(S.service_control_on_demand_running)
            else {
                val builtin = Tailnet.Mode.BUILTIN == com.kilon.agentvscreen.api.ApiConfig.tailnetMode
                val remoteWake = (builtin && Reach.wakesOnDemand(ctx, Reach.Way.TAILSCALE_BUILTIN)) ||
                    Reach.Way.entries.any { it.net in com.kilon.agentvscreen.api.ApiConfig.nets && Reach.wakesOnDemand(ctx, it) }
                val publicWake = PublicAccess.enabled && Reach.wakesOnDemand(ctx, Reach.Way.PUBLIC)
                when {
                    remoteWake || publicWake -> tr(S.service_control_on_demand_remote_wake)
                    builtin || PublicAccess.enabled -> tr(S.service_control_on_demand_remote_offline)
                    else -> tr(S.connect_on_demand)
                }
            }
        State.BLOCKED -> tr(S.automation_off)
    }

    fun sub(ctx: Context): String? = when (now(ctx)) {
        State.ON -> null
        State.HIDDEN -> if (HostService.isAlive) keptText(keptBy(ctx))
            else {
                val builtinOff = Tailnet.Mode.BUILTIN == com.kilon.agentvscreen.api.ApiConfig.tailnetMode &&
                    !Reach.wakesOnDemand(ctx, Reach.Way.TAILSCALE_BUILTIN)
                val pubOff = PublicAccess.enabled && !Reach.wakesOnDemand(ctx, Reach.Way.PUBLIC)
                if (builtinOff || pubOff) tr(S.service_control_on_demand_local_only_hint)
                else tr(S.service_control_starts_when_an_agent_uses)
            }
        State.BLOCKED -> if (ThermalGuard.locked) ThermalGuard.reason() else tr(S.service_control_will_not_start_automatically_use)
    }

    /** Why the woken on-demand service is still running, in the words of the home page and the notification. */
    fun keptText(k: OnDemand.Keep?): String = when (k) {
        OnDemand.Keep.TAKEOVER -> tr(S.service_control_kept_takeover)
        OnDemand.Keep.ASK -> tr(S.service_control_kept_ask)
        OnDemand.Keep.WATCH -> tr(S.service_control_kept_watch)
        OnDemand.Keep.TASK -> tr(S.service_control_kept_task)
        OnDemand.Keep.WINDOW -> tr(S.service_control_kept_window)
        OnDemand.Keep.USER -> tr(S.service_control_kept_user)
        OnDemand.Keep.SCREEN, OnDemand.Keep.TURN -> tr(S.service_control_kept_in_use)
        OnDemand.Keep.RECENT, null -> tr(S.service_control_stops_automatically_when_idle)
    }

    /** The full story behind the "?" next to the status line. */
    fun help(): String = tr(S.service_control_the_power_button_at_the)
}
