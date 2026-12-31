package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.kilon.agentvscreen.host.AppLogger

/**
 * [vscreen] v22 接力: move an app's task, as it is (page, login, half-filled form), between
 * the user's main screen and the background screen.
 *
 *  - in:  the user's app on the main screen -> the background screen, for the agent to go on.
 *  - out: the app on the background screen -> the front of the main screen, for a step only the
 *         user can do (pay, face/fingerprint, a code).
 *
 * The move is the system's own (moveRootTaskToDisplay, shell permission MANAGE_ACTIVITY_TASKS):
 * first `am display move-stack`, then the same call through the Shizuku display service. A
 * maker's system may refuse it; then nothing is moved and the caller says so plainly.
 * The app sees a configuration change (screen size/density) and normally keeps its page.
 */
internal object VScreenHandoff {
    private const val TAG = "VScreenHandoff"

    data class TaskRef(val taskId: Int, val pkg: String, val visible: Boolean, val foreground: Boolean = visible,
                       /** 2.0.2-beta1: the task's window mode ([TaskWindows]). */
                       val windowingMode: Int = TaskWindows.UNDEFINED)

    /** Standard (app) tasks on [displayId], top first. Home/recents/assistant tasks are left out. */
    fun tasksOn(displayId: Int): List<TaskRef> = tasksOrNull(displayId).orEmpty()

    /** [tasksOn], but null when the system's list could not be read (unknown, not "no tasks"). */
    fun tasksOrNull(displayId: Int): List<TaskRef>? {
        // The system's own per-display list (through the display service).
        VScreenShell.taskSource(displayId)?.let { list ->
            val frontId = list.firstOrNull { it.isAppTask && it.visible }?.taskId
            return list.filter { it.isAppTask }.mapNotNull { t ->
                val pkg = (t.component ?: t.rootTop)?.substringBefore('/')?.takeUnless { it == "unknown" }
                pkg?.let { TaskRef(t.taskId, it, t.visible, t.taskId == frontId, t.windowingMode) }
            }
                .distinctBy { it.taskId }.sortedByDescending { it.foreground }
        }
        // 1.2: no dumpsys fallback. Text scraped from dumpsys differs per maker and Android version and mixed up
        // displays; when the system's own list cannot be read the answer is "unknown" (null), never a guess.
        return null
    }

    /** The launcher (home) packages, which are never handed over. */
    fun homePackages(): Set<String> {
        val r = VScreenShell.run(arrayOf("cmd", "package", "query-activities",
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME"), 8_000L)
        return homePackagesFrom(r.combined)
    }

    /**
     * 1.4.2-beta6: real launchers only. Settings carries a HOME activity too (FallbackHome, shown while the phone
     * boots, priority -1000), so a plain list of HOME handlers named Settings a launcher and refused to park or hand
     * it over on every phone. A handler with a negative priority is a fallback, not a launcher.
     */
    internal fun homePackagesFrom(out: String): Set<String> {
        val blocks = out.split(Regex("(?m)^\\s*Activity #\\d+:")).drop(1)
        if (blocks.isEmpty()) // an older shell without the long form: every listed component
            return out.lineSequence().map { it.trim() }.filter { it.contains('/') && !it.contains(' ') }
                .map { it.substringBefore('/') }.toSet()
        return blocks.mapNotNull { b ->
            val pkg = Regex("packageName=(\\S+)").find(b)?.groupValues?.get(1) ?: return@mapNotNull null
            val priority = Regex("priority=(-?\\d+)").find(b)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            pkg.takeIf { priority >= 0 }
        }.toSet()
    }

    data class Moved(val ok: Boolean, val via: String, val detail: String)

    /** Move task [taskId] (of [pkg]) to [toDisplay] and check that it is really there. */
    fun move(taskId: Int, pkg: String, toDisplay: Int): Moved {
        if (toDisplay != android.view.Display.DEFAULT_DISPLAY && pkg == com.kilon.agentvscreen.BuildConfig.APPLICATION_ID) {
            return Moved(false, "", "PROTECTED_APP")
        }
        val notes = ArrayList<String>()
        val r = VScreenShell.run(arrayOf("am", "display", "move-stack", taskId.toString(), toDisplay.toString()), 10_000L)
        val out = r.combined.trim()
        val shellErr = r.exitCode != 0 || Regex("Exception|Error|Unknown|unknown|Permission Denial|not found").containsMatchIn(out)
        notes += tr(S.vscreen_handoff_am_display_move_stack) + if (shellErr) (out.lines().firstOrNull { it.isNotBlank() }?.take(160) ?: "exit ${r.exitCode}") else tr(S.vscreen_handoff_done)
        if (!shellErr && landed(taskId, pkg, toDisplay)) return arrived(toDisplay, Moved(true, "am display move-stack", notes.joinToString(tr(S.agent_guide_sep))))
        val s = VScreenRemoteDisplay.moveTask(taskId, toDisplay)
        val okSvc = s.getOrNull()?.first == true
        notes += tr(S.vscreen_handoff_screen_service_moveroottasktodisplay) + if (okSvc) tr(S.vscreen_handoff_done) else (s.getOrNull()?.second ?: s.exceptionOrNull()?.message ?: tr(S.fullscreen_activity_failed))
        if (okSvc && landed(taskId, pkg, toDisplay)) return arrived(toDisplay, Moved(true, "moveRootTaskToDisplay", notes.joinToString(tr(S.agent_guide_sep))))
        if (okSvc || !shellErr) notes += tr(S.vscreen_handoff_the_command_ran_but_the)
        AppLogger.warning(TAG, "move task $taskId ($pkg) -> display $toDisplay failed: $notes")
        return Moved(false, "", notes.joinToString(tr(S.agent_guide_sep)))
    }

    /** A task reached [toDisplay]: on one of our screens it is made full screen before anyone looks ([settle]). */
    private fun arrived(toDisplay: Int, m: Moved): Moved {
        if (toDisplay != android.view.Display.DEFAULT_DISPLAY) settle(toDisplay, "moved in")
        return m
    }

    @Volatile private var settling = false

    /**
     * 2.0.2-beta1: every app task on our screen [displayId] full screen ([TaskWindows]). A task arrives in whatever window
     * mode it had (the user's floating window, split screen, picture-in-picture); left so, it is a small window over a
     * background nothing repaints, and the agent sees and taps the wrong picture. Called after every move onto our screen,
     * when the user hands the screen back, and from the ownership watch once a second (any other way a mode changes).
     * When the system refuses, the app is brought to the front once with a full-screen launch (`--windowingMode 1`),
     * the system's own launch path. Returns what changed (null when nothing did).
     */
    fun settle(displayId: Int, why: String): String? {
        // Only through the screen service, which holds our screens; never binds or waits for it here.
        if (displayId == android.view.Display.DEFAULT_DISPLAY || !VScreenRemoteDisplay.isConnected()) return null
        val r = VScreenRemoteDisplay.normalizeWindows(displayId).getOrElse {
            AppLogger.warning(TAG, "settle $displayId ($why): ${it.message}"); return null
        }
        val lines = ArrayList(r.changed)
        for ((task, comp, err) in r.refused) {
            val pkg = comp?.substringBefore('/') ?: continue
            val launcher = VScreenShell.resolveLauncher(pkg) ?: continue
            val copy = VScreenShell.taskSource(displayId)?.firstOrNull { it.taskId == task }?.pkg ?: pkg
            val res = VScreenShell.run(arrayOf("am", "start", *AppId.userArgs(copy), "--display", displayId.toString(), "--windowingMode", "1",
                "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", "0x10000000", "-n", launcher), 10_000L)
            lines += "task $task: $err; full-screen launch exit ${res.exitCode}"
        }
        if (lines.isEmpty()) return null
        AppLogger.info(TAG, "windows on $displayId ($why): $lines")
        runCatching { BackgroundOperation.currentDisplay()?.takeIf { it.displayId == displayId }?.requestFreshFrame() }
        return lines.joinToString("; ")
    }

    /** [settle] off the caller's thread, one at a time (the ownership watch and a hand-back may ask together). */
    fun settleAsync(displayId: Int?, why: String) {
        if (displayId == null || displayId == android.view.Display.DEFAULT_DISPLAY) return
        synchronized(this) { if (settling) return; settling = true }
        Thread({ try { settle(displayId, why) } finally { settling = false } }, "vscreen-settle").apply { isDaemon = true; start() }
    }

    /**
     * v23: "landed" = the app is the resumed one on top of [display]. A task whose record moved
     * but stayed STOPPED behind something else (seen on MagicOS after a half move) does not count:
     * it is brought to the front once with a launcher intent, then checked again.
     */
    private fun landed(taskId: Int, pkg: String, display: Int): Boolean {
        val t0 = SystemClock.elapsedRealtime()
        var present = false
        while (SystemClock.elapsedRealtime() - t0 < 2_000) {
            Thread.sleep(250)
            if (VScreenShell.topPackage(display) == pkg) return true
            present = present || tasksOn(display).any { it.taskId == taskId }
        }
        if (!present) return false
        if (!toFront(pkg, display)) return false
        repeat(8) { Thread.sleep(250); if (VScreenShell.topPackage(display) == pkg) return true }
        return false
    }

    /** As a tap on its icon: the app's task comes to the front of [display] with its page. False: it has no icon. */
    private fun toFront(pkg: String, display: Int): Boolean {
        val comp = VScreenShell.resolveLauncher(pkg) ?: return false
        VScreenShell.run(arrayOf("am", "start") + AppId.userArgs(pkg) + (if (display == 0) emptyArray() else arrayOf("--display", display.toString())) +
            arrayOf("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", comp), 10_000L)
        return true
    }

    /** The user's "Open" for a dual app that is with them. */
    fun showOnMain(pkg: String) { com.kilon.agentvscreen.host.quiet("show-on-main") { toFront(pkg, 0) } }

    /** The user's own button (full-screen view): put the app on the background screen in front of them. */
    fun userToMain(ctx: Context, sessionId: String): Pair<Boolean, String> {
        val d = BackgroundOperation.previewDisplayFor(sessionId) ?: return false to tr(S.vscreen_handoff_the_screen_is_gone)
        val pkg = VScreenShell.topPackage(d.displayId) ?: return false to tr(S.vscreen_handoff_no_app_on_the_screen)
        val task = VScreenShell.taskIdOn(d.displayId, pkg) ?: return false to tr(S.vscreen_handoff_cannot_find_s_task_on, pkg)
        // 2.0.2-beta1: the move and "the user has it now" are one step under the ownership watch's lock. Before, a watch
        // tick between them, while an agent command ran, filed the user's own move as the agent's (MAIN_SCREEN_CHANGED in
        // that agent's reply), and the app was never offered back with a hand-back notification.
        val page = runCatching { synchronized(com.kilon.agentvscreen.cmd.VScreenOffloadHandler.lastActivity) { com.kilon.agentvscreen.cmd.VScreenOffloadHandler.lastActivity[d.displayId] } }.getOrNull()
        val m = VScreenOwnership.whileWatching { move(task, pkg, 0).also { if (it.ok) VScreenOwnership.movedByUser(ctx, sessionId, pkg, task, page) } }
        return if (m.ok) true to tr(S.vscreen_handoff_moved_to_the_main_screen, pkg) else false to tr(S.vscreen_handoff_the_system_does_not_allow, m.detail.take(120))
    }

    // ── telling the user ──────────────────────────────────────────────────

    const val ALERT_CHANNEL = "vscreen_alert"

    fun ensureAlertChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(ALERT_CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, tr(S.vscreen_handoff_background_operation_alerts), NotificationManager.IMPORTANCE_HIGH))
    }

    /**
     * v48: why the system would drop our notifications, or null when it would show them: the app switch, the runtime
     * permission (13+), the app-op some systems set to ignore, or our alert channel switched off.
     */
    fun notifyBlocked(context: Context): String? = runCatching {
        if (!androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) return@runCatching tr(S.vscreen_handoff_agent_vscreen_notifications_are_off)
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return@runCatching tr(S.vscreen_handoff_notification_permission_not_granted_post)
        val ops = context.getSystemService(android.app.AppOpsManager::class.java)
        if (ops != null) {
            val mode = runCatching { ops.unsafeCheckOpNoThrow("android:post_notification", context.applicationInfo.uid, context.packageName) }.getOrNull()
            if (mode != null && mode != android.app.AppOpsManager.MODE_ALLOWED && mode != android.app.AppOpsManager.MODE_DEFAULT)
                return@runCatching tr(S.vscreen_handoff_the_system_s_notification_switch)
        }
        ensureAlertChannel(context)
        val ch = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(ALERT_CHANNEL)
        if (ch != null && ch.importance == NotificationManager.IMPORTANCE_NONE) return@runCatching tr(S.vscreen_handoff_the_background_operation_alerts_channel)
        null
    }.getOrNull()

    /**
     * A heads-up notification; false when the system does not allow it (see [notifyBlocked]) or posting failed.
     * 1.4.0-beta11: [tap] is required: every notification opens the place where it is handled (host.Needs.open).
     */
    fun alert(context: Context, id: Int, title: String, body: String, tap: android.app.PendingIntent,
              actions: List<Pair<String, android.app.PendingIntent>> = emptyList()): Boolean = runCatching {
        if (notifyBlocked(context) != null) return@runCatching false
        ensureAlertChannel(context)
        val n = NotificationCompat.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(com.kilon.agentvscreen.R.drawable.ic_stat)
            .setContentTitle(title).setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(tap).apply { actions.forEach { (t, pi) -> addAction(0, t, pi) } }
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(id, n)
        true
    }.getOrElse { AppLogger.warning(TAG, "alert: ${it.message}"); false }
}
