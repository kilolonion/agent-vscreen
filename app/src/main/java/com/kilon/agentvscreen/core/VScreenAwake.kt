package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import com.kilon.agentvscreen.host.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Keeps the background screen awake while work runs on it, including with the phone's screen off,
 * driven reactively by [BackgroundOperation.state], [BackgroundOperation.activeTurns],
 * [BackgroundOperation.awakeHolds], and [VScreenStore.phoneScreenMode].
 */
object VScreenAwake {
    private val phoneWakeBudget = com.kilon.agentvscreen.host.WakeBudget()
    /**
     * Targeted wakes light only the display's own power group, but each one still turns the system interactive and
     * sends SCREEN_ON to every app. Normally the 5 s keep-awake heartbeat makes them rare; this loose cap stops a
     * display that keeps falling asleep from turning into a broadcast storm.
     */
    private val targetedWakeBudget = com.kilon.agentvscreen.host.WakeBudget(max = 10, windowMs = 120_000L, minGapMs = 3_000L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    internal fun suspendForHeat() {
        keeper?.interrupt(); releaseLock(); releaseScreenLock()
        val ctx = appContext ?: return
        val pi = PendingIntent.getBroadcast(ctx, 7291, Intent(ACTION_TICK).setPackage(ctx.packageName), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE) ?: return
        ctx.getSystemService(AlarmManager::class.java)?.cancel(pi)
    }

    private const val TAG = "VScreenAwake"
    internal const val CHECK_MS = 15_000L
    /** Refresh own-group virtual displays faster than Keyguard's 10 s global timeout (dims at 8 s). */
    internal const val KEEP_AWAKE_MS = 5_000L
    internal const val ENSURE_WAKE_TIMEOUT_MS = 2_000L
    internal const val TARGET_WAKE_FAIL_COOLDOWN_MS = 15_000L
    private const val ALARM_MS = 60_000L
    private const val ACTION_TICK = "com.kilon.agentvscreen.core.AWAKE_TICK"
    private const val OWN_DISPLAY_GROUP = 1 shl 11
    private const val ALWAYS_UNLOCKED = 1 shl 12

    @Volatile private var lastTargetedWakeFailMs: Long = Long.MIN_VALUE
    @Volatile private var lastKeepAwakeOk: Boolean = false
    private var keeperSleepingMs: Long = 0L
    private var keeperEpoch: Long = 0L
    private val keeperSignalLock = java.util.concurrent.locks.ReentrantLock()
    private val keeperSignalCond = keeperSignalLock.newCondition()

    @Volatile var wakes = 0; private set
    /** The last time the keeper woke the background screen; worded when read, in the reader's language. */
    class LastWake(val time: String, val woken: Boolean, val was: String, val phoneOff: Boolean) {
        fun describe(): String = tr(if (woken) S.vscreen_awake_last_woken else S.vscreen_awake_last_wake_failed, time, was,
            if (phoneOff) tr(S.vscreen_awake_last_wake_phone_off) else "")
    }

    @Volatile var lastWake: LastWake? = null; private set
    @Volatile var screenOff = false; private set
    @Volatile var screenWokeCount = 0; private set
    @Volatile private var appContext: Context? = null
    @Volatile private var keeper: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private data class LifecycleKey(
        val displayId: Int?,
        val ownerSessionId: String?,
        val userStopped: Boolean,
        val takeoverSessionId: String?,
        val turns: Set<String>,
        val holds: Int,
        val screenMode: VScreenStore.PhoneScreenMode,
    )

    fun init(ctx: Context) {
        if (appContext != null) return
        val app = ctx.applicationContext
        appContext = app
        val displays = app.getSystemService(DisplayManager::class.java)
        screenOff = !isMainInteractive(app)
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON -> updateMainScreen(app)
                    ACTION_TICK -> kick("timer")
                }
            }
        }
        displays?.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) updateMainScreen(app)
            }
        }, Handler(Looper.getMainLooper()))
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(ACTION_TICK) }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(rx, f, Context.RECEIVER_NOT_EXPORTED) else @Suppress("UnspecifiedRegisterReceiverFlag") app.registerReceiver(rx, f)
        }.onFailure { AppLogger.warning(TAG, "receiver: ${it.message}") }

        // Drive screen lock and keeper reactively from BackgroundOperation state, active turns, watches, and screen mode.
        scope.launch {
            var lastDisplayId: Int? = null
            combine(
                BackgroundOperation.state.map { listOf(it.displayId, it.ownerSessionId, it.userStopped, it.takeoverSessionId) }.distinctUntilChanged(),
                BackgroundOperation.activeTurns,
                BackgroundOperation.awakeHolds,
                VScreenStore.phoneScreenMode,
            ) { s, turns, holds, mode ->
                LifecycleKey(
                    displayId = s[0] as Int?,
                    ownerSessionId = s[1] as String?,
                    userStopped = s[2] as Boolean,
                    takeoverSessionId = s[3] as String?,
                    turns = turns,
                    holds = holds,
                    screenMode = mode,
                )
            }.distinctUntilChanged().collect { key ->
                runCatching {
                    if (key.displayId != lastDisplayId) {
                        InputReach.invalidate(lastDisplayId)
                        InputReach.invalidate(key.displayId)
                        lastDisplayId = key.displayId
                    }
                    reconcile("state changed")
                }.onFailure { AppLogger.warning(TAG, "lifecycle observer: ${it.message}") }
            }
        }
    }

    /** Synchronize screen wake lock and keeper immediately with current state (also invoked by the reactive collector). */
    internal fun reconcile(why: String = "state changed") {
        syncScreenLock()
        if (needed()) kick(why) else {
            releaseLock()
            keeper?.interrupt()
        }
    }

    /** Whether the background screen can be woken by itself on this phone (else waking it would wake the main screen). */
    fun canWakeAlone(d: VScreenDisplay): Boolean = canWakeAloneFlags(d.flags)

    internal fun canWakeAloneFlags(flags: Int): Boolean = Build.VERSION.SDK_INT >= 33 && (flags and OWN_DISPLAY_GROUP) != 0

    /** Display.STATE_* of [d] (null: unknown). */
    fun stateOf(d: VScreenDisplay): Int? = stateOfDisplay(d.displayId)

    private fun stateOfDisplay(displayId: Int): Int? = stateOfFn?.invoke(displayId) ?: runCatching {
        appContext?.getSystemService(DisplayManager::class.java)?.getDisplay(displayId)?.state
    }.getOrNull()

    private fun needsAwake(): Boolean = needsAwakeFn?.invoke() ?: BackgroundOperation.needsAwake()

    /**
     * The keyguard's 10 s timeout override only applies while the phone is locked (or its screen is off), so the
     * per-display heartbeat runs only then; with the phone unlocked the group follows the user's own timeout.
     */
    internal fun phoneLocked(): Boolean = screenOff || (keyguardLockedFn?.invoke() ?: runCatching {
        appContext?.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
    }.getOrDefault(false))

    private fun isMainInteractive(ctx: Context): Boolean = isInteractiveFn?.invoke(ctx) ?: when (
        ctx.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.state
    ) {
        Display.STATE_ON, Display.STATE_VR -> true
        Display.STATE_UNKNOWN, null -> !screenOff
        else -> false
    }

    private fun updateMainScreen(ctx: Context) {
        val off = !isMainInteractive(ctx)
        if (off == screenOff) return
        screenOff = off
        if (off) {
            InputReach.invalidate()
            kick("screen off")
        } else {
            InputReach.forgetObserved()
            releaseLock()
            syncScreenLock()
        }
    }

    /**
     * Before an action or a look: when [d] is asleep, wake it and wait (<= 2 s) until it is ON. Returns a fact for the
     * caller's notes when something was done or could not be done; null when it was awake. Never throws.
     * [light]: the phone may be lit for it if nothing else helps and the user chose "wake when needed"; not for what
     * merely watches, or it would light up again right after the user turned it off.
     */
    fun ensure(d: VScreenDisplay, light: Boolean = true): String? = ensureDisplay(d.displayId, d.flags, d.released, d.parked, light) {
        d.requestFreshFrame()
        d.awaitFrameAfter(SystemClock.elapsedRealtime(), 400)
    }

    internal fun ensureDisplay(
        displayId: Int,
        flags: Int,
        released: Boolean,
        parked: Boolean,
        light: Boolean = true,
        onWoken: () -> Unit = {},
    ): String? {
        if (com.kilon.agentvscreen.host.ThermalGuard.limited) return null
        if (released || parked) return null
        val st = stateOfDisplay(displayId) ?: return null
        val active = needsAwake()
        val alone = canWakeAloneFlags(flags)
        // 2.1.1-beta8 (#158): up to the first releases of Android 15 a display without a group of its own goes on saying ON
        // while it sleeps with the phone, and shows black. What tells is that the system takes it for not interactive.
        val black = st == Display.STATE_ON && !alone && screenOff && InputReach.interactiveProbe(displayId) == false
        // With a group of its own ON is sufficient for frames. Input reachability is checked separately by the touch router.
        if (st == Display.STATE_ON && !black) {
            // While locked, Keyguard overrides PowerManager's timeout to 10 s globally; refresh our own power group.
            if (active && alone && displayId != Display.DEFAULT_DISPLAY && phoneLocked()) {
                // Up to the first releases of Android 15 a display draws on when its group has fallen asleep, but takes
                // no touches. Waking the group lights nothing.
                if (screenOff && InputReach.interactiveProbe(displayId) == false && targetedWakeBudget.allow(monoClockMs()) && wakeDisplayFn(displayId)) {
                    InputReach.invalidate(displayId)
                    woken(displayId, true, "ASLEEP", true)
                }
                keepDisplayAwakeFn(displayId)
            }
            return null
        }
        // 2.0.1-beta1: with the phone screen off and no work pending (a read between turns), the display is not woken:
        // waking it can light the phone. The reply says the picture is from before it slept.
        val was = if (black) "ASLEEP" else stateName(st)
        if (screenOff && !active) return tr(S.vscreen_awake_the_phone_screen_is_off, was)
        require(displayId != Display.DEFAULT_DISPLAY) { "VScreenAwake must never run input on display 0" }
        val wasOff = screenOff
        // Lighting the phone wakes every display. With its screen on already that shows nobody anything new.
        val phone = if (wasOff) light && VScreenStore.phoneScreenMode.value == VScreenStore.PhoneScreenMode.WAKE_WHEN_NEEDED else alone
        if (!alone && !phone) {
            // With the phone on it is not asleep, only just made or just lit: it comes on by itself.
            if (!wasOff && awaitDisplayOn(displayId)) return null
            return tr(S.vscreen_awake_the_screen_is_asleep_state, was) + keepScreenHint()
        }
        val now = monoClockMs()
        val targeted = alone && (lastTargetedWakeFailMs == Long.MIN_VALUE || now - lastTargetedWakeFailMs >= TARGET_WAKE_FAIL_COOLDOWN_MS) &&
            targetedWakeBudget.allow(now)
        if (!targeted && !phone) return tr(S.vscreen_awake_repeated_display_wake_suppressed)
        var on = false
        // First the display's own power group: that never lights display 0.
        if (targeted && wakeDisplayFn(displayId)) {
            on = awaitDisplayOn(displayId)
            if (!on) lastTargetedWakeFailMs = monoClockMs()
        }
        if (!on && phone) {
            val why = lightPhone(displayId) { mainOn ->
                stateOfDisplay(displayId) == Display.STATE_ON && (!black || (mainOn && InputReach.interactiveProbe(displayId) != false))
            }
            on = why == null
            if (!on && !targeted) return why
        }
        woken(displayId, on, was, wasOff)
        if (on) {
            lastKeepAwakeOk = alone && phoneLocked() && keepDisplayAwakeFn(displayId)
            onWoken()
        }
        return if (on) tr(S.vscreen_awake_the_screen_had_gone_to, was, if (wasOff) "，手机熄屏中" else "", if (wasOff) ", phone screen off" else "") else tr(S.vscreen_awake_the_screen_is_asleep_and, was) + keepScreenHint()
    }

    private fun woken(displayId: Int, on: Boolean, was: String, phoneOff: Boolean) {
        wakes++
        val w = LastWake(java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date()), on, was, phoneOff)
        lastWake = w
        // 2.0.2-beta3 (#48): logs are English; what agents read is put in their language when they read it.
        AppLogger.info(TAG, "display $displayId: ${w.time} ${if (on) "woken" else "wake failed"} (was $was${if (phoneOff) ", phone screen off" else ""})")
    }

    private fun awaitDisplayOn(displayId: Int): Boolean {
        val t0 = monoClockMs()
        while (monoClockMs() - t0 < ENSURE_WAKE_TIMEOUT_MS && stateOfDisplay(displayId) != Display.STATE_ON) {
            sleepFn(wakePollStepMs)
        }
        return stateOfDisplay(displayId) == Display.STATE_ON
    }

    private fun stateName(s: Int) = when (s) {
        Display.STATE_OFF -> "OFF"; Display.STATE_DOZE -> "DOZE"; Display.STATE_DOZE_SUSPEND -> "DOZE_SUSPEND"
        Display.STATE_ON -> "ON"; else -> s.toString()
    }

    /** Work is pending on the background screen: a chat turn owns it, or a watch runs. */
    private fun needed(): Boolean = !com.kilon.agentvscreen.host.ThermalGuard.limited && needsAwake()

    /** One keeper iteration: refresh or wake the virtual display and return how long to wait until the next check. */
    internal fun keeperStep(
        displayId: Int?,
        flags: Int,
        released: Boolean,
        parked: Boolean,
        onWoken: () -> Unit = {},
    ): Long {
        syncScreenLock()
        if (displayId == null || released || parked) return CHECK_MS
        val ownGroup = canWakeAloneFlags(flags) && displayId != Display.DEFAULT_DISPLAY
        if (stateOfDisplay(displayId) == Display.STATE_ON) {
            val locked = ownGroup && phoneLocked()
            lastKeepAwakeOk = locked && keepDisplayAwakeFn(displayId)
            // Refused once, it is tried again as soon: at the slow pace the screen would sleep before the next try.
            return if (locked) KEEP_AWAKE_MS else CHECK_MS
        }
        lastKeepAwakeOk = false
        ensureDisplay(displayId, flags, released, parked, light = false, onWoken = onWoken)
        return if (ownGroup && phoneLocked() && stateOfDisplay(displayId) == Display.STATE_ON) KEEP_AWAKE_MS else CHECK_MS
    }

    /** Start the keeper if work is pending (called on screen off, on the timer, and on lifecycle changes). */
    fun kick(why: String) {
        val ctx = appContext ?: return
        syncScreenLock()
        if (!needed()) { releaseLock(); return }
        if (screenOff) { holdLock(ctx); scheduleTick(ctx) }
        synchronized(this) {
            if (keeper?.isAlive == true) {
                keeperSignalLock.lock()
                try {
                    if (keeperSleepingMs == 0L || keeperSleepingMs > KEEP_AWAKE_MS) {
                        keeperEpoch++
                        keeperSignalCond.signalAll()
                    }
                } finally {
                    keeperSignalLock.unlock()
                }
                return
            }
            keeper = Thread {
                AppLogger.info(TAG, "keeper start ($why)")
                try {
                    while (needed()) {
                        val epoch = keeperSignalLock.let { l -> l.lock(); try { keeperEpoch } finally { l.unlock() } }
                        val d = BackgroundOperation.currentDisplay()
                        val sleepMs = keeperStep(d?.displayId, d?.flags ?: 0, d?.released ?: true, d?.parked ?: false) {
                            d?.let { it.requestFreshFrame(); it.awaitFrameAfter(SystemClock.elapsedRealtime(), 400) }
                        }
                        keeperSignalLock.lock()
                        try {
                            if (keeperEpoch == epoch) {
                                keeperSleepingMs = sleepMs
                                try {
                                    keeperSignalCond.await(sleepMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                                } finally {
                                    keeperSleepingMs = 0L
                                }
                            }
                        } finally {
                            keeperSignalLock.unlock()
                        }
                    }
                } catch (_: InterruptedException) {
                } finally {
                    synchronized(this@VScreenAwake) { if (keeper === Thread.currentThread()) keeper = null }
                    releaseLock(); syncScreenLock()
                    // Work that began while this one was ending found it alive and started none of its own.
                    if (needed()) kick("again")
                }
            }.apply { isDaemon = true; name = "vscreen-awake"; start() }
        }
    }

    private fun holdLock(ctx: Context) = synchronized(this) {
        if (wakeLock?.isHeld == true) return@synchronized
        wakeLock = runCatching {
            ctx.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "minis:vscreen-awake")?.apply {
                setReferenceCounted(false); acquire(10 * 60_000L)
            }
        }.getOrNull()
    }

    private fun releaseLock() = synchronized(this) { runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }; wakeLock = null }

    /** The timer: an inexact alarm allowed in Doze, re-armed while the screen is off and work is pending. */
    private fun scheduleTick(ctx: Context) {
        runCatching {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(ctx, 7291, Intent(ACTION_TICK).setPackage(ctx.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ALARM_MS, pi)
        }.onFailure { AppLogger.warning(TAG, "alarm: ${it.message}") }
    }

    // ── Phone screen policy during active turns (issue #48 & #60) ──────────────────────────────────────────────────

    /** Plain keep-on lock (never carries ACQUIRE_CAUSES_WAKEUP). */
    private var keepOnLock: PowerManager.WakeLock? = null
    /** What lights the phone ([lightPhone]); held only until the screen is ready. */
    private var wakeInputLock: PowerManager.WakeLock? = null
    @Volatile var screenLockHeld = false; private set
    @Volatile internal var lastKeepOnLockFlags: Int = 0; private set
    @Volatile internal var lastInputWakeLockFlags: Int = 0; private set

    @Volatile internal var wakeLockFactory: ((Context, Int, String) -> PowerManager.WakeLock?)? = null
    @Volatile internal var isInteractiveFn: ((Context) -> Boolean)? = null
    @Volatile internal var wakeDisplayFn: (Int) -> Boolean = VScreenRemoteDisplay::wakeDisplay
    @Volatile internal var keepDisplayAwakeFn: (Int) -> Boolean = VScreenRemoteDisplay::keepDisplayAwake
    @Volatile internal var stateOfFn: ((Int) -> Int?)? = null
    @Volatile internal var needsAwakeFn: (() -> Boolean)? = null
    @Volatile internal var keyguardLockedFn: (() -> Boolean)? = null
    @Volatile internal var monoClockMs: () -> Long = { SystemClock.elapsedRealtime() }
    @Volatile internal var sleepFn: (Long) -> Unit = { Thread.sleep(it) }

    /** 2.0.2-beta3 (#48): HyperOS took more than 2 s to make the display interactive again after the screen lit. */
    @Volatile internal var wakeTimeoutMs: Long = WAKE_TIMEOUT_MS
    @Volatile internal var wakePollStepMs: Long = 100L

    /** Whether the screen lock should be held now under the 3-mode setting: pure, for unit tests. */
    internal fun wantsScreenLock(
        mode: VScreenStore.PhoneScreenMode,
        turnActive: Boolean,
        phoneScreenOff: Boolean,
        heatLimited: Boolean,
    ): Boolean = mode != VScreenStore.PhoneScreenMode.ALLOW_SLEEP && turnActive && !phoneScreenOff && !heatLimited

    /** Compatibility overload used by earlier tests. */
    internal fun wantsScreenLock(enabled: Boolean, turnActive: Boolean, phoneScreenOff: Boolean, heatLimited: Boolean): Boolean =
        wantsScreenLock(if (enabled) VScreenStore.PhoneScreenMode.KEEP_ON else VScreenStore.PhoneScreenMode.ALLOW_SLEEP, turnActive, phoneScreenOff, heatLimited)

    /** Take or let go of the screen lock to match the setting and the turn. Cheap; called on every change and tick. */
    fun syncScreenLock() {
        val ctx = appContext ?: return
        val want = wantsScreenLock(
            VScreenStore.phoneScreenMode.value,
            BackgroundOperation.agentTurnActive(),
            screenOff,
            com.kilon.agentvscreen.host.ThermalGuard.limited,
        )
        if (want) holdScreenLock(ctx) else releaseScreenLock()
    }

    private fun acquireWakeLock(ctx: Context, flags: Int, tag: String): PowerManager.WakeLock? {
        val custom = wakeLockFactory
        val lock = if (custom != null) custom(ctx, flags, tag) else runCatching {
            ctx.getSystemService(PowerManager::class.java)?.newWakeLock(flags, tag)
        }.getOrNull()
        lock?.setReferenceCounted(false)
        return lock
    }

    @Suppress("DEPRECATION") // SCREEN_DIM_WAKE_LOCK: still works; a background service has no window for FLAG_KEEP_SCREEN_ON.
    internal fun holdScreenLock(ctx: Context) = synchronized(this) {
        val flags = PowerManager.SCREEN_DIM_WAKE_LOCK
        val lock = keepOnLock ?: acquireWakeLock(ctx, flags, "agentvscreen:keep-screen-on")
            ?.also { keepOnLock = it } ?: return@synchronized
        lastKeepOnLockFlags = flags
        // Renewed on every keeper tick (15 s); the limit only matters if the process dies holding it.
        runCatching { lock.acquire(SCREEN_LOCK_MS) }.onFailure { AppLogger.warning(TAG, "screen lock: ${it.message}") }
        if (!screenLockHeld) AppLogger.info(TAG, "keeping the phone screen on during the agent turn")
        screenLockHeld = lock.isHeld
    }

    internal fun releaseScreenLock() = synchronized(this) {
        if (keepOnLock?.isHeld == true) { runCatching { keepOnLock?.release() }; AppLogger.info(TAG, "phone screen let go") }
        if (wakeInputLock?.isHeld == true) runCatching { wakeInputLock?.release() }
        screenLockHeld = false
    }

    internal data class InputWake(val via: String? = null, val error: String? = null)

    /** Recover blocked touch under `WAKE_WHEN_NEEDED`, preferring the virtual display's own power group. */
    internal fun wakeForInput(displayId: Int): InputWake {
        whyNotWake()?.let { return InputWake(error = it) }
        val start = monoClockMs()
        if (targetedWakeBudget.allow(start) && wakeDisplayFn(displayId)) {
            val deadline = monoClockMs() + TARGET_WAKE_TIMEOUT_MS
            while (true) {
                val remaining = deadline - monoClockMs()
                if (remaining <= 0) break
                if (InputReach.probeDirect(displayId, remaining).reach == InputReach.Reach.OK) {
                    AppLogger.info(TAG, "display $displayId input ready after targeted wake (${monoClockMs() - start} ms)")
                    return InputWake(via = "wake_display")
                }
                val sleep = (deadline - monoClockMs()).coerceIn(0L, wakePollStepMs)
                if (sleep > 0) sleepFn(sleep)
            }
        }
        // Always probe the target virtual display directly (never shortcut on !screenOff). With the main screen lit,
        // "unknown" is enough (2.0.2-beta3, #48): only a positive "blocked" from the system keeps waiting.
        val why = lightPhone(displayId) { mainOn ->
            val reach = InputReach.probeDirect(displayId).reach
            reach == InputReach.Reach.OK || (mainOn && reach == InputReach.Reach.UNKNOWN)
        }
        return if (why == null) InputWake(via = "wake") else InputWake(error = why)
    }

    /** What forbids lighting the phone for a step: the user's setting, heat, or no service. Null when it may be lit. */
    private fun whyNotWake(): String? = when {
        VScreenStore.phoneScreenMode.value != VScreenStore.PhoneScreenMode.WAKE_WHEN_NEEDED -> tr(S.vscreen_awake_wake_when_needed_mode_is)
        com.kilon.agentvscreen.host.ThermalGuard.limited -> tr(S.vscreen_awake_phone_is_thermally_throttled_automatic)
        appContext == null -> tr(S.vscreen_awake_service_not_initialized_cannot_wake)
        else -> null
    }

    /**
     * 2.1.1-beta8 (#160): under `WAKE_WHEN_NEEDED`, light the phone itself for an app that may not open pages while it is
     * dark ([Vendor.DarkPages]). Waking the background display's own power group is not enough: the rule asks about the
     * phone. Null when it is lit, else why not.
     */
    internal fun lightForPages(displayId: Int): String? = whyNotWake() ?: lightPhone(displayId) { mainOn -> mainOn }

    /**
     * Light the phone (it stays on its lock screen; every power group wakes with it) and wait until [ready], which is told
     * whether the main screen is on. Null when it is, else why not.
     */
    @Suppress("DEPRECATION")
    private fun lightPhone(displayId: Int, ready: (Boolean) -> Boolean): String? {
        val ctx = appContext ?: return tr(S.vscreen_awake_service_not_initialized_cannot_wake)
        if (!phoneWakeBudget.allow(monoClockMs())) return tr(S.vscreen_awake_screen_was_woken_too_frequently)
        val wakeFlags = PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP
        val wakeHeld = synchronized(this) {
            if (wakeInputLock?.isHeld == true) runCatching { wakeInputLock?.release() }
            val lock = wakeInputLock ?: acquireWakeLock(ctx, wakeFlags, "agentvscreen:wake-for-input")
                ?.also { wakeInputLock = it }
            lastInputWakeLockFlags = wakeFlags
            if (lock != null) {
                runCatching { lock.acquire(SCREEN_LOCK_MS) }.onFailure { AppLogger.warning(TAG, "wake lock: ${it.message}") }
            }
            lock?.isHeld == true
        }
        if (!wakeHeld) return tr(S.vscreen_awake_failed_to_acquire_wake_lock)
        if (screenOff) {
            screenWokeCount++
            AppLogger.info(TAG, "woke phone screen for display $displayId (count=$screenWokeCount)")
        }
        var done = false
        try {
            val t0 = monoClockMs()
            while (true) {
                val mainOn = isMainInteractive(ctx)
                if (mainOn && screenOff) {
                    screenOff = false
                    InputReach.forgetObserved()
                    releaseLock()
                }
                InputReach.invalidate(displayId)
                if (ready(mainOn)) { done = true; break }
                if (monoClockMs() - t0 >= wakeTimeoutMs) break
                sleepFn(wakePollStepMs)
            }
        } finally {
            // Hand off screen-on retention to the plain keep-on lock (never reusing ACQUIRE_CAUSES_WAKEUP).
            if (done && wantsScreenLock(VScreenStore.phoneScreenMode.value, BackgroundOperation.agentTurnActive(), screenOff, com.kilon.agentvscreen.host.ThermalGuard.limited)) {
                holdScreenLock(ctx)
            }
            synchronized(this) {
                if (wakeInputLock?.isHeld == true) runCatching { wakeInputLock?.release() }
                screenLockHeld = keepOnLock?.isHeld == true
            }
        }
        return if (done) null else tr(S.vscreen_awake_attempted_to_wake_the_main, wakeTimeoutMs / 1_000)
    }

    private const val SCREEN_LOCK_MS = 2 * 60_000L
    internal const val TARGET_WAKE_TIMEOUT_MS = 800L
    internal const val WAKE_TIMEOUT_MS = 5_000L

    /** One line for agents when a screen slept with the phone: what the user can do about it. */
    internal fun keepScreenHint(): String = if (VScreenStore.keepScreenOnEnabled) "" else
        tr(S.vscreen_awake_the_user_can_set_when)

    /** Test-only hook to simulate main-screen off/on transitions in unit tests. */
    internal fun setScreenOffForTest(off: Boolean) {
        screenOff = off
        if (off) InputReach.invalidate() else InputReach.forgetObserved()
    }

    internal fun resetWakeForTest(ctx: Context? = null) {
        // A keeper left by an earlier test syncs the screen lock as it ends, which would let go of this test's lock.
        appContext = null
        synchronized(this) { keeper }?.let { it.interrupt(); it.join(2_000) }
        synchronized(this) { clearForTest(ctx) }
    }

    private fun clearForTest(ctx: Context?) {
        appContext = ctx?.applicationContext
        if (keepOnLock?.isHeld == true) runCatching { keepOnLock?.release() }
        if (wakeInputLock?.isHeld == true) runCatching { wakeInputLock?.release() }
        keepOnLock = null
        wakeInputLock = null
        screenLockHeld = false
        lastKeepOnLockFlags = 0
        lastInputWakeLockFlags = 0
        wakeLockFactory = null
        isInteractiveFn = null
        wakeDisplayFn = VScreenRemoteDisplay::wakeDisplay
        keepDisplayAwakeFn = VScreenRemoteDisplay::keepDisplayAwake
        stateOfFn = null
        needsAwakeFn = null
        keyguardLockedFn = null
        monoClockMs = { SystemClock.elapsedRealtime() }
        sleepFn = { Thread.sleep(it) }
        wakeTimeoutMs = WAKE_TIMEOUT_MS
        wakePollStepMs = 100L
        lastTargetedWakeFailMs = Long.MIN_VALUE
        lastKeepAwakeOk = false
        targetedWakeBudget.reset()
        phoneWakeBudget.reset()
    }

    /** For status. */
    fun json(d: VScreenDisplay?): JSONObject {
        val mode = VScreenStore.phoneScreenMode.value
        val probed = when {
            d != null -> InputReach.probeResult(d.displayId)
            !screenOff -> InputReach.ProbeResult(InputReach.Reach.OK, "n/a")
            else -> InputReach.ProbeResult(InputReach.Reach.UNKNOWN, "n/a")
        }
        val inputReach = probed.reach.key
        return JSONObject()
            .put("phone_screen_off", screenOff)
            .put("display_state", d?.let { stateOf(it)?.let { s -> stateName(s) } } ?: JSONObject.NULL)
            .put("input", inputReach)
            .put("input_via", probed.via)
            .put("own_power_group", d?.let { canWakeAlone(it) } ?: JSONObject.NULL)
            .put("runs_when_locked", d?.let { (it.flags and ALWAYS_UNLOCKED) != 0 } ?: JSONObject.NULL)
            .put(
                "keep_screen_on",
                JSONObject()
                    .put("enabled", mode != VScreenStore.PhoneScreenMode.ALLOW_SLEEP)
                    .put("mode", mode.key)
                    .put("held", screenLockHeld)
                    .put("woke", screenWokeCount),
            )
            .put("flags_refused", org.json.JSONArray(VScreenRemoteDisplay.rejectedFlags))
            .put("wakes", wakes)
            .put("last_wake", lastWake?.describe() ?: JSONObject.NULL)
            .put(
                "note",
                when {
                    d != null && !canWakeAlone(d) -> tr(S.vscreen_awake_on_this_phone_the_screen) + (if (mode != VScreenStore.PhoneScreenMode.ALLOW_SLEEP) tr(S.vscreen_awake_keep_screen_on_is_active, mode.key) else keepScreenHint())
                    inputReach == InputReach.Reach.BLOCKED.key -> tr(S.vscreen_awake_while_the_phone_screen_is)
                    else -> tr(S.vscreen_awake_while_the_phone_screen_is_2)
                },
            )
    }
}
