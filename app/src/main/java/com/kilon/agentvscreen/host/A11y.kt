package com.kilon.agentvscreen.host

import android.content.Context
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.tr
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether this app's accessibility service is on, and the one place that turns it on or off. Before, a self-heal, the
 * setup page, `vscreen fix` and the home page each wrote the system setting by themselves.
 *
 * [Mode] is the user's choice; [reconcile] makes it so, one change at a time. Turning on adds this app to the system's
 * list and needs Shizuku or root; turning off is the service leaving by itself ([VScreenAccessibilityService]) and needs
 * nobody. The other services in the list are never touched, and a list that cannot be read is not written.
 *
 *  - Going off again shortly after we turned it on is the user (or the ROM) saying no: we stop, and the app says so.
 *  - Where the system blocks the write (MagicOS / HarmonyOS), that is remembered; the app shows the manual way.
 *
 * [Mode.IN_USE] was proposed and first written by issoso (#164): bank apps refuse to run beside an accessibility service.
 */
object A11y {
    enum class Mode {
        /** Never turned on by this app; the user may do so in the system settings. */
        OFF,
        /** On while something works on the background screen, off [LEAVE_AFTER_MS] later. */
        IN_USE,
        ALWAYS,
    }

    private const val TAG = "A11y"
    private const val MIN_GAP_MS = 60_000L
    private const val USER_OFF_WINDOW_MS = 10 * 60_000L
    /** Between two commands of a task it stays: turning on takes the system a moment, and the first look would miss it. */
    private const val LEAVE_AFTER_MS = 30_000L
    private const val BIND_MS = 4_000L

    private val serial = Executors.newSingleThreadExecutor { Thread(it, "vscreen-a11y").apply { isDaemon = true } }
    @Volatile private var triedAt = -1L
    @Volatile private var turnedOnAt = -1L
    @Volatile private var usedAt = -1L
    /** We are taking it off: its end is not the user's doing. */
    @Volatile private var leaving = false
    @Volatile var lastResult: String? = null; private set

    private fun p(ctx: Context) = ctx.getSharedPreferences("agent_vscreen", Context.MODE_PRIVATE)
    private val _mode = MutableStateFlow<Mode?>(null)
    val modeState = _mode.asStateFlow()

    fun mode(ctx: Context): Mode = _mode.value ?: p(ctx).let { p ->
        // Before there was a choice, "set up once" meant always.
        p.getString("a11y_mode", null)?.let { s -> Mode.entries.firstOrNull { it.name == s } } ?: if (p.getBoolean("a11y_wanted", false)) Mode.ALWAYS else Mode.OFF
    }.also { _mode.compareAndSet(null, it) }

    val connected: Boolean get() = VScreenAccessibilityService.getInstance() != null
    fun blocked(ctx: Context) = p(ctx).getBoolean("a11y_blocked", false)
    fun userOff(ctx: Context) = p(ctx).getBoolean("a11y_user_off", false)

    /** The user chose [mode]: earlier refusals are forgotten. */
    fun choose(ctx: Context, mode: Mode) {
        store(ctx, mode)
        serial.execute { quiet("a11y-choose") { if (mode == Mode.OFF) leave("turned off in the app") else reconcile(ctx.applicationContext, "chosen", force = true) } }
    }

    private fun store(ctx: Context, mode: Mode) {
        p(ctx).edit().putString("a11y_mode", mode.name).putBoolean("a11y_blocked", false).putBoolean("a11y_user_off", false).apply()
        _mode.value = mode
    }

    /** Whether it should be on now. */
    fun needed(ctx: Context): Boolean = when (mode(ctx)) {
        Mode.OFF -> false
        Mode.ALWAYS -> true
        Mode.IN_USE -> BackgroundOperation.needsAwake() || usedAt >= 0 && Clock.monoMs() - usedAt < LEAVE_AFTER_MS
    }

    /** Off, and rightly so: it comes on with the next task. */
    fun resting(ctx: Context): Boolean = !connected && mode(ctx) == Mode.IN_USE && !blocked(ctx) && !userOff(ctx) && (Privileged.isReady() || Privileged.isRootSleeping()) && !needed(ctx)

    /**
     * Something is about to work on the background screen. [Mode.IN_USE] waits until the service is there, as what follows
     * reads the screen; the others only see to it. Not on the main thread.
     */
    fun use(ctx: Context) {
        usedAt = Clock.monoMs()
        if (connected && !leaving) return
        val done = serial.submit(Callable { runCatching { reconcile(ctx.applicationContext, "in use") } })
        if (mode(ctx) == Mode.IN_USE) quiet("a11y-use") { done.get() }
    }

    /** Make it as it should be, soon. */
    fun check(ctx: Context, why: String) {
        if (connected == needed(ctx) || mode(ctx) == Mode.OFF) return
        serial.execute { quiet("a11y-check") { reconcile(ctx.applicationContext, why) } }
    }

    private fun reconcile(ctx: Context, why: String, force: Boolean = false) {
        if (mode(ctx) == Mode.OFF) return
        if (!needed(ctx)) { if (mode(ctx) == Mode.IN_USE) leave(why); return }
        if (connected || blocked(ctx) || userOff(ctx) || !Privileged.isReady()) return
        val now = Clock.monoMs()
        if (!force && triedAt >= 0 && now - triedAt < MIN_GAP_MS) return
        val r = turnOn(ctx)
        // One that came on may be needed again at once, for the next task; one that did not is given time.
        triedAt = if (r.on) -1L else now
        lastResult = r.text
        if (r.refused) p(ctx).edit().putBoolean("a11y_blocked", true).apply()
        AppLogger.info(TAG, "$why: ${r.text}")
    }

    private fun leave(why: String) {
        val s = VScreenAccessibilityService.getInstance() ?: return
        leaving = true
        s.disableSelf()
        // What comes next must not find it still there on its way out.
        val wait = Clock.Wait(2_000L)
        while (connected) { val left = wait.remainingMs(50); if (left == 0L) break; Thread.sleep(left) }
        AppLogger.info(TAG, "off ($why)")
    }

    /** The service has come up. Left on by an earlier process that was killed, it goes again. */
    internal fun onConnected(ctx: Context) {
        leaving = false
        if (blocked(ctx)) p(ctx).edit().putBoolean("a11y_blocked", false).apply()
        if (mode(ctx) == Mode.IN_USE && !needed(ctx)) check(ctx, "nothing to do")
    }

    /** The service has ended while the app runs. */
    internal fun onLost(ctx: Context) {
        if (leaving) { leaving = false; return }
        if (turnedOnAt < 0 || Clock.monoMs() - turnedOnAt >= USER_OFF_WINDOW_MS) return
        p(ctx).edit().putBoolean("a11y_user_off", true).apply()
        lastResult = tr(S.a11y_heal_accessibility_was_turned_off_right)
        AppLogger.info(TAG, "turned off right after it came on: left alone from now")
    }

    /** The user said no: chose [Mode.OFF], or turned it off after we had turned it on. */
    private fun refusedByUser(ctx: Context) = userOff(ctx) || p(ctx).getString("a11y_mode", null) == Mode.OFF.name

    /**
     * Turn it on because someone asked for it now. The user ([byUser]: setup, home page) thereby chooses: from [Mode.OFF]
     * it becomes [Mode.ALWAYS]. An agent (`fix`) chooses nothing, and does not get past a user who said no.
     * [restart]: end it first, for a service that is on and sees nothing.
     */
    fun repair(ctx: Context, restart: Boolean = false, byUser: Boolean): Pair<Boolean, String> {
        if (!Privileged.isReady()) return false to tr(S.heal_fix_first_fix_no_privilege, Privileged.name())
        if (byUser) store(ctx, mode(ctx).takeIf { it != Mode.OFF } ?: Mode.ALWAYS)
        else if (!connected && refusedByUser(ctx)) return false to tr(S.vscreen_screen_commands_turned_off_by_the_user)
        usedAt = Clock.monoMs()
        val r = serial.submit(Callable { turnOn(ctx.applicationContext, restart) }).get()
        lastResult = r.text
        return r.on to r.text
    }

    /** [refused]: the system would not have it, and trying again changes nothing. */
    private class Turned(val on: Boolean, val text: String, val refused: Boolean = false)

    private fun turnOn(ctx: Context, restart: Boolean = false): Turned {
        if (connected && !restart) return Turned(true, tr(S.heal_accessibility_turned_on_other_accessibil))
        fun awaited(ms: Long): Boolean {
            val wait = Clock.Wait(ms)
            while (!connected) { val left = wait.remainingMs(100); if (left == 0L) return false; Thread.sleep(left) }
            return true
        }
        fun failed(why: String, refused: Boolean = false) = Turned(false, tr(S.heal_accessibility_writing_system_settings_fa, why), refused)
        val read = VScreenShell.run(arrayOf("settings", "get", "secure", LIST))
        val now = (if (read.exitCode == 0) entries(read.stdout) else null) ?: return failed(read.combined.take(80))
        val others = now.filterNot { isOurs(it, ctx.packageName) }
        fun write(list: List<String>) = VScreenShell.run(
            if (list.isEmpty()) arrayOf("settings", "delete", "secure", LIST) else arrayOf("settings", "put", "secure", LIST, list.joinToString(":")))
        // Listed and not there: the system is just binding it, or it crashed, and then only leaving the list and coming
        // back binds it again.
        val listed = others.size < now.size
        if (listed && !restart && awaited(2_000L)) return Turned(true, tr(S.heal_accessibility_turned_on_other_accessibil))
        if (listed) { leaving = connected; write(others); Thread.sleep(500) }
        val w = write(others + "${ctx.packageName}/${VScreenAccessibilityService::class.java.name}")
        if (w.exitCode != 0) return failed(w.combined.take(80), refused = Privileged.isReady())
        // Not there in time: a phone that is busy, or a system that took our entry out again. Only the second is a no.
        if (!awaited(BIND_MS)) return Turned(false, tr(S.heal_accessibility_the_setting_was_written),
            refused = VScreenShell.run(arrayOf("settings", "get", "secure", LIST)).let { r -> r.exitCode == 0 && entries(r.stdout)?.none { isOurs(it, ctx.packageName) } == true })
        turnedOnAt = Clock.monoMs()
        return Turned(true, tr(S.heal_accessibility_turned_on_other_accessibil))
    }

    internal fun turnOnForTest(ctx: Context): Boolean = turnOn(ctx).on
    internal fun resetForTest() { _mode.value = null; usedAt = -1L; triedAt = -1L; turnedOnAt = -1L; leaving = false; lastResult = null }

    private const val LIST = "enabled_accessibility_services"

    /** The services in the system's list, as written there; null when [raw] is not such a list (an error text, for one). */
    internal fun entries(raw: String): List<String>? {
        val s = raw.trim()
        if (s.isEmpty() || s == "null") return emptyList()
        val all = s.split(':').filter { it.isNotEmpty() }
        return all.takeIf { l -> l.all { e -> e.none { it.isWhitespace() || it.isISOControl() } && e.indexOf('/').let { it > 0 && it < e.length - 1 } } }
    }

    /** The system also takes the short form of a class name, `pkg/.Name`. */
    internal fun isOurs(entry: String, pkg: String): Boolean {
        val cls = VScreenAccessibilityService::class.java.name
        return entry == "$pkg/$cls" || cls.startsWith(pkg) && entry == "$pkg/${cls.removePrefix(pkg)}"
    }
}
