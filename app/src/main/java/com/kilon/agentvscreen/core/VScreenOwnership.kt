package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.trPair
import android.content.Context
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 1.4.0-beta2: who has each app the agent uses. Three owners only:
 *  - the agent, on the background screen (no entry here);
 *  - the user, on the background screen (the existing takeover: BackgroundOperation.takeoverSessionId);
 *  - the user, on the main screen ([given]): handed out with `handoff out`, or pulled there by the user (opening the
 *    app from the launcher or recents moves a single-instance app's task off our screen).
 * Every way in (agent command, launcher, overlay button, notification) only changes this; the overlay, the replies and
 * the events read it. Detection compares task ids and display ids, never package names or app kinds, so it is the
 * same for every app.
 */
object VScreenOwnership {
    private const val TAG = "VScreenOwnership"
    /** How long after the user leaves a handed-over app before one notification asks whether to hand it back. */
    private const val NUDGE_MS = 30_000L
    /** On neither screen for this long, a task is gone; one that is being moved is missing for a moment only. */
    private const val GONE_MS = 3_000L
    private const val CLOSED = "closed"

    data class Given(
        val pkg: String, val taskId: Int, val session: String, val at: Long,
        /** "agent" (handoff out), "user" (the user opened it on the main screen) or "ours" (our action moved it there). */
        val why: String,
        /** The activity the app was on when it left the background screen. */
        val page: String?,
        val leftAt: Long = 0L, val nudged: Boolean = false,
        /** The agent launched another app after this one left: its actions are about that app now. */
        val agentMovedOn: Boolean = false,
    )

    private val _given = MutableStateFlow<Map<String, Given>>(emptyMap())
    val given: StateFlow<Map<String, Given>> = _given.asStateFlow()

    /** Notes for an agent's next reply (session → lines), e.g. "the user also opened X on the main screen". */
    private val pendingNotes = HashMap<String, MutableList<String>>()
    /** Packages already said to be open on both screens, per session (said once). */
    private val bothSaid = HashMap<String, MutableSet<String>>()

    @Volatile private var thread: Thread? = null
    /** Tasks seen on the background screen at the last tick: task id → package. */
    @Volatile private var lastOnScreen: Map<Int, String> = emptyMap()

    fun label(ctx: Context, pkg: String): String =
        runCatching { AppId.named(ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(AppId.pkg(pkg), 0)).toString(), pkg) }.getOrDefault(pkg)

    /** The entry that blocks [session]'s actions now: an app of its that the user has, and it has not moved on. */
    fun blocking(session: String?): Given? = session?.let { s -> _given.value.values.firstOrNull { it.session == s && !it.agentMovedOn } }

    fun givenFor(pkg: String): Given? = _given.value[pkg]

    /**
     * The agent launched [pkg]: entries of other apps stop blocking it (it works on another app meanwhile). [pkg] itself
     * is on our screen again, by its own task or, the user having agreed, as a second copy: there is nothing left to
     * hand back, and what the agent does there is its own (#161: it could look at the copy and do nothing).
     */
    fun agentLaunched(session: String, pkg: String) {
        val ours = BackgroundOperation.state.value.displayId?.let { VScreenHandoff.tasksOrNull(it) }.orEmpty().any { it.pkg == pkg }
        if (ours && _given.value[pkg]?.session == session) drop(pkg)
        _given.update { m -> m.mapValues { (k, g) -> if (g.session == session && k != pkg) g.copy(agentMovedOn = true) else g } }
    }

    private fun drop(pkg: String) {
        _given.update { it - pkg }
        missing.remove(pkg)
        runCatching { BackgroundOperation.appContext?.getSystemService(android.app.NotificationManager::class.java)?.cancel(nudgeId(pkg)) }
        com.kilon.agentvscreen.ui.Overlay.refresh()
    }
    /** Whether the main screen has [taskId], also with nothing in it to show just now; null = its list cannot be read. */
    private fun onMain(taskId: Int): Boolean? = runCatching { VScreenShell.taskSource(0) }.getOrNull()?.any { it.taskId == taskId }
    /** Handed-over apps whose task is on neither screen, and since when. */
    private val missing = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Apps on their way back to the background screen now: it takes a moment, and a second tap must not start another. */
    private val _returning = MutableStateFlow<Set<String>>(emptySet())
    val returning: StateFlow<Set<String>> = _returning.asStateFlow()

    /**
     * What "Hand back" means wherever it is offered: the app the user has goes back to the background screen, if they have
     * one, and the agent may go on. Null when done, else why the app could not be moved (then nothing has changed).
     */
    fun giveBack(ctx: Context, by: String): String? {
        val g = blocking(BackgroundOperation.state.value.ownerSessionId) ?: run { BackgroundOperation.userResume(); return null }
        val line = handBack(ctx, g.pkg, by)
        return line.takeIf { it.isNotEmpty() && _given.value[g.pkg] == g }
    }

    /**
     * [g] is no longer with the user. If they were holding the background screen too, or had stopped the agent on it, that
     * ends with it: one hand-back, not two. The user's own screen ([ManualScreen]) stays theirs: its app only moved. So does
     * one they show a lesson on, which has its own end. [closed]: they closed the app and handed nothing back, so a Stop stays.
     */
    private fun letGo(g: Given, closed: Boolean = false) {
        val s = BackgroundOperation.state.value
        if (g.agentMovedOn || s.ownerSessionId != g.session || ManualScreen.isManual(g.session)) return
        if (com.kilon.agentvscreen.cmd.Teach.lesson.value.let { it is com.kilon.agentvscreen.cmd.Lesson.Ready || it is com.kilon.agentvscreen.cmd.Lesson.Recording }) return
        if (s.takeoverSessionId == g.session || s.userStopped && !closed) BackgroundOperation.userResume(told = true)
    }

    fun takeNotes(session: String): List<String> = synchronized(pendingNotes) { pendingNotes.remove(session).orEmpty() }

    /** `handoff out` moved [pkg] (task [taskId]) to the main screen on purpose. */
    fun handedOut(ctx: Context, session: String, pkg: String, taskId: Int, page: String?) = record(ctx, Given(pkg, taskId, session, System.currentTimeMillis(), "agent", page))

    /** The user's own "move to main screen" button moved [pkg]: it is theirs until they hand it back. */
    fun movedByUser(ctx: Context, session: String, pkg: String, taskId: Int, page: String?) =
        record(ctx, Given(pkg, taskId, session, System.currentTimeMillis(), "user", page))

    /** Runs [block] while no watch tick can look (the tick holds the same lock). */
    fun <T> whileWatching(block: () -> T): T = synchronized(this) { block() }

    private fun record(ctx: Context, g: Given) {
        _given.update { it + (g.pkg to g) }
        AppLogger.info(TAG, "${g.pkg} (task ${g.taskId}) is with the user on the main screen (${g.why})")
        val app = label(ctx, g.pkg)
        if (g.why != "ours" && !ManualScreen.isManual(g.session)) com.kilon.agentvscreen.host.quiet("handover-event") {
            com.kilon.agentvscreen.api.EventHub.post(ctx, g.session, "handover", g.pkg,
                if (g.why == "user") tr(S.vscreen_ownership_the_user_opened_on_the, app)
                else tr(S.vscreen_ownership_is_with_the_user_a, app))
        }
        com.kilon.agentvscreen.ui.Overlay.refresh()
    }

    /**
     * Hand [pkg] back to the agent: its task goes back to the background screen on the page the user left it. When the
     * task is gone (closed on the main screen, app restarted) nothing is moved and the agent is told to launch again.
     * [by]: "overlay", "notification" or "agent". Returns what happened, for the caller to show.
     */
    fun handBack(ctx: Context, pkg: String, by: String): String {
        val g = _given.value[pkg] ?: return tr(S.vscreen_ownership_is_not_with_you, pkg)
        if (!synchronized(_returning) { (pkg !in _returning.value).also { if (it) _returning.update { r -> r + pkg } } }) return ""
        return try { handBack(ctx, g, by) } finally { _returning.update { it - pkg } }
    }

    private fun handBack(ctx: Context, g: Given, by: String): String {
        val pkg = g.pkg
        val vs = BackgroundOperation.state.value.displayId
        // A list that cannot be read is no proof that the page is gone: the move is tried, and says why it fails.
        val onMain = onMain(g.taskId) ?: true
        val app = label(ctx, pkg)
        val (moved, line) = when {
            vs == null -> false to tr(S.vscreen_ownership_the_screen_was_released_the, app)
            !onMain -> false to tr(S.vscreen_ownership_s_page_is_gone_closed, app)
            else -> {
                val m = com.kilon.agentvscreen.core.VScreenHandoff.move(g.taskId, pkg, vs)
                if (m.ok) true to tr(S.vscreen_ownership_is_back_on_the_background, app)
                else false to tr(S.vscreen_ownership_the_system_did_not_move, app, m.detail)
            }
        }
        if (!moved && vs != null && onMain) return line // nothing changed: it stays with the user
        drop(pkg)
        if (by != CLOSED) letGo(g)
        // 2.0.2-beta1: the app may come back turned (the user watched landscape on the main screen): the screen's
        // rotation is read again now, like `handoff in` does, not at the agent's next action.
        if (moved) runCatching { BackgroundOperation.currentDisplay()?.let { d -> BackgroundOperation.syncRotation(d); d.requestFreshFrame() } }
        val now = if (moved && vs != null) runCatching { VScreenShell.topActivity(vs) }.getOrNull() else null
        AppLogger.info(TAG, "$pkg handed back by $by (moved=$moved)")
        if (!ManualScreen.isManual(g.session)) com.kilon.agentvscreen.host.quiet("handback-event") {
            com.kilon.agentvscreen.api.EventHub.post(ctx, g.session, "handback", pkg, line + "。" +
                (if (moved) trPair("现在的页面 ${now ?: "?"}" + (if (now != null && g.page != null && now != g.page) "（交出时是 ${g.page}，用户换过页面）" else "") + "。先看一眼现在的画面再继续。",
                    "Page now: ${now ?: "?"}" + (if (now != null && g.page != null && now != g.page) " (it was ${g.page} when handed over; the user moved on)" else "") + ". Look at the screen before going on.")
                else tr(S.vscreen_ownership_launch_to_open_it_again, pkg)))
        }
        com.kilon.agentvscreen.ui.Overlay.refresh()
        return line
    }

    // ── stretches: the one place that decides who moved an app between the screens ─────────────────────────────

    /** An agent command that may move things (launch, act, stop, release): moves seen while it runs are ours, for an
     *  `act` ([sinceInput]) from its first input on: what the screens do before that is not its doing. */
    private class Stretch(val session: String, val pkgs: Set<String>, val sinceInput: Boolean, val at: Long = Clock.monoMs()) {
        private val admitted = Control.admitted
        val acted: Boolean get() = !sinceInput || Control.admitted != admitted
    }
    private val open = HashMap<Long, Stretch>()
    private var nextToken = 1L
    /** The last stretch that ended and when: an app that opens a page a moment after the last tap is still ours. */
    private var lastEnded: Pair<Stretch, Long>? = null
    private const val GRACE_MS = 1_500L
    /** Lines with code MAIN_SCREEN_CHANGED for the session's current reply. */
    private val leaks = HashMap<String, MutableList<String>>()

    /** A command of [session] that may touch apps [pkgs] starts. Returns the token for [stretchEnd]. */
    fun stretchBegin(ctx: Context, session: String, pkgs: Collection<String?>, sinceInput: Boolean = false): Long {
        val known = pkgs.filterNotNull().filter { it != ctx.packageName }.toSet()
        runCatching { tick(ctx) } // the baseline: what moved before this stretch is not ours
        // A session runs one command at a time: a stretch of it still open was left by a command that threw.
        return synchronized(this) { open.values.removeAll { it.session == session }; val t = nextToken++; open[t] = Stretch(session, known, sinceInput); t }
    }

    /** The stretch ends: one last look, then what of ours reached the main screen during it (null when nothing). */
    fun stretchEnd(ctx: Context, token: Long): String? {
        val st = synchronized(this) { open.remove(token)?.also { if (it.acted) lastEnded = it to Clock.monoMs() } } ?: return null
        runCatching { tick(ctx) }
        return synchronized(leaks) { leaks.remove(st.session) }?.distinct()?.joinToString(tr(S.agent_guide_sep))
    }

    @Synchronized private fun stretchRunning(): Stretch? = open.values.also { v -> v.removeAll { Clock.monoMs() - it.at > 10 * 60_000L } }.lastOrNull()

    /** The stretch a move seen now belongs to: the one running, or one that ended within [GRACE_MS]; only one that has done something. */
    @Synchronized private fun stretchNow(running: Stretch?): Stretch? = running?.takeIf { it.acted }
        ?: lastEnded?.takeIf { Clock.monoMs() - it.second < GRACE_MS }?.first

    private fun leak(session: String, ctx: Context, pkg: String, frontBefore: String?, frontNow: String?) {
        val app = label(ctx, pkg)
        synchronized(leaks) { leaks.getOrPut(session) { ArrayList() } += tr(S.vscreen_ownership_from_our_screen_came_to, app, frontBefore ?: "?", frontNow ?: "?") }
    }

    /** The screen is gone: nothing is with the user any more, no hand-back to ask for. */
    fun clear(ctx: Context, why: String) {
        val had = _given.value
        if (had.isEmpty() && lastOnScreen.isEmpty()) return
        _given.value = emptyMap()
        missing.clear()
        synchronized(this) { lastOnScreen = emptyMap(); emptySince = 0L; _empty.value = false }
        synchronized(bothSaid) { bothSaid.clear() }
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        for (g in had.values) runCatching { nm?.cancel(nudgeId(g.pkg)) }
        if (had.isNotEmpty()) AppLogger.info(TAG, "cleared ${had.keys} ($why)")
        com.kilon.agentvscreen.ui.Overlay.refresh()
    }

    /** One notification per handed-over app ("yours now", later "done with it?"); clear of the watch (7300+) and ask (7400–7899) ids. */
    fun nudgeId(pkg: String) = 8100 + (pkg.hashCode() and 0xff)

    fun handBackIntent(ctx: Context, pkg: String): android.app.PendingIntent = android.app.PendingIntent.getBroadcast(ctx, nudgeId(pkg),
        android.content.Intent(ctx, com.kilon.agentvscreen.host.NoteActions::class.java).setAction(com.kilon.agentvscreen.host.HostService.ACTION_HAND_BACK).putExtra("pkg", pkg),
        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)

    /** Start watching (idempotent). Runs while the service runs; ticks only do work while there is a screen. */
    fun start(ctx: Context) {
        if (thread?.isAlive == true) return
        val app = ctx.applicationContext
        BackgroundOperation.onScreenReleased { clear(app, "screen released") }
        thread = Thread({
            while (true) {
                try { Thread.sleep(1_000); tick(app) } catch (_: InterruptedException) { break } catch (t: Throwable) { com.kilon.agentvscreen.host.Swallowed.note("ownership", t) }
            }
        }, "vscreen-ownership").apply { isDaemon = true; start() }
    }

    /** Main-screen tasks at the last tick (null before the first one: nothing is "new" then). */
    private var lastMain: Map<Int, String>? = null
    private var lastFront: String? = null
    /** Since when no app has been on our screen (elapsed realtime; 0 = there is one, or there never was). */
    private var emptySince = 0L
    private val _empty = MutableStateFlow(false)
    /** The background screen is up and the last app on it has left. */
    val empty: StateFlow<Boolean> = _empty.asStateFlow()

    /** The picture has just gone blank: find out now, not at the next round, whether its app left and where to. Not on the main thread. */
    internal fun lookNow() { BackgroundOperation.appContext?.let { c -> runCatching { tick(c) } } }

    /**
     * One look at both screens. Every "an app of ours is on the main screen now" goes through here, once:
     *  - a task of ours moved to the main screen: during a stretch our action did it (MAIN_SCREEN_CHANGED in that reply,
     *    and the app counts as with the user until handoff in); otherwise the user pulled it (handover);
     *  - a new task of an app of ours came to the front of the main screen: during a stretch our action opened it
     *    there; otherwise the user opened their own copy (a note, once).
     * When either screen's task list cannot be read the round is skipped: unknown is not "gone".
     */
    @Synchronized private fun tick(ctx: Context) {
        val st = BackgroundOperation.state.value
        val vs = st.displayId
        val running = stretchRunning()
        val stretch = stretchNow(running)
        val session = st.ownerSessionId ?: running?.session
        val readAt = android.os.SystemClock.elapsedRealtime()
        val main = VScreenHandoff.tasksOrNull(0) ?: return
        val onScreenTasks = if (vs == null) emptyList<VScreenHandoff.TaskRef>() else (VScreenHandoff.tasksOrNull(vs) ?: return)
        // 2.0.2-beta1: the one rule for windows on our screen, whatever changed a mode (TaskWindows).
        if (vs != null && onScreenTasks.any { !TaskWindows.isFullscreen(it.windowingMode) }) VScreenHandoff.settleAsync(vs, "watch")
        val onScreen = onScreenTasks.associate { it.taskId to it.pkg }
        val mainIds = main.associate { it.taskId to it.pkg }
        val front = main.firstOrNull { it.visible }
        val frontBefore = lastFront
        if (session != null) {
            val seen = see(lastOnScreen, onScreen, mainIds, lastMain, front, running?.pkgs.orEmpty(), _given.value.keys)
            for ((id, pkg) in seen.moved) {
                if (stretch != null) leak(session, ctx, pkg, frontBefore, front?.pkg)
                record(ctx, Given(pkg, id, session, System.currentTimeMillis(), if (stretch != null) "ours" else "user",
                    runCatching { synchronized(com.kilon.agentvscreen.cmd.VScreenOffloadHandler.lastActivity) { vs?.let { com.kilon.agentvscreen.cmd.VScreenOffloadHandler.lastActivity[it] } } }.getOrNull()))
            }
            if (front != null && seen.came) {
                if (stretch != null) leak(session, ctx, front.pkg, frontBefore, front.pkg)
                else if (front.pkg in onScreen.values) {
                    val first = synchronized(bothSaid) { bothSaid.getOrPut(session) { HashSet() }.add(front.pkg) }
                    if (first) synchronized(pendingNotes) { pendingNotes.getOrPut(session) { ArrayList() } += tr(S.vscreen_ownership_the_user_is_also_using, label(ctx, front.pkg)) }
                }
            }
        }
        // A handed-over task back on our screen by another way (the agent's handoff in, recents): it is the agent's again.
        for (g in _given.value.values) if (g.taskId in onScreen) drop(g.pkg)
        // Swiped away, closed or stopped on the main screen: nobody has it any more. The agent hears it as a hand-back
        // with nothing in it, or it would wait for one that never comes (#161).
        for (g in _given.value.values) {
            if (g.taskId in mainIds || onMain(g.taskId) != false) missing.remove(g.pkg)
            else if (Clock.monoMs() - missing.getOrPut(g.pkg) { Clock.monoMs() } >= GONE_MS) {
                handBack(ctx, g.pkg, CLOSED)
                // They held the screen for this app and have closed it: with nothing left on it there is nothing to hold.
                // On a thread of its own: [letGo] takes other locks.
                if (onScreen.isEmpty()) Thread({ letGo(g, closed = true) }, "vscreen-let-go").apply { isDaemon = true }.start()
            }
        }
        if (vs == null || onScreen.isNotEmpty()) emptySince = 0L
        else {
            if (emptySince == 0L && lastOnScreen.isNotEmpty()) emptySince = readAt
            if (emptySince > 0L) BackgroundOperation.currentDisplay()?.takeIf { it.displayId == vs }?.cleared(emptySince)
        }
        _empty.value = emptySince > 0L
        lastOnScreen = onScreen
        lastMain = mainIds
        lastFront = front?.pkg
        checkLeft(ctx)
    }

    /** What one look found: tasks of ours now on the main screen, and whether the main screen's new front task is an app of ours. */
    internal data class Seen(val moved: List<Pair<Int, String>>, val came: Boolean)

    /** Pure: compare two looks. [stretchPkgs]: apps the running command works on; [given]: apps already with the user. */
    internal fun see(lastOnScreen: Map<Int, String>, onScreen: Map<Int, String>, mainIds: Map<Int, String>, prevMain: Map<Int, String>?,
            front: VScreenHandoff.TaskRef?, stretchPkgs: Set<String>, given: Set<String>): Seen {
        val moved = lastOnScreen.filter { (id, pkg) -> id !in onScreen && mainIds[id] == pkg && pkg !in given }.map { it.key to it.value }
        val ours = onScreen.values.toSet() + lastOnScreen.values + stretchPkgs
        val came = front != null && prevMain != null && front.taskId !in prevMain && front.taskId !in onScreen &&
            front.pkg in ours && front.pkg !in given && moved.none { it.first == front.taskId }
        return Seen(moved, came)
    }

    /** The user left a handed-over app: after [NUDGE_MS] one notification asks whether to hand it back. Never automatic. */
    private fun checkLeft(ctx: Context) {
        if (_given.value.isEmpty()) return
        val top = runCatching { VScreenShell.topPackage(0) }.getOrNull()
        val now = Clock.monoMs()
        for (g in _given.value.values) {
            if (ManualScreen.isManual(g.session)) continue // nobody waits for it
            val away = top != null && top != g.pkg
            when {
                !away && g.leftAt != 0L -> _given.update { it + (g.pkg to g.copy(leftAt = 0L)) }
                away && g.leftAt == 0L -> _given.update { it + (g.pkg to g.copy(leftAt = now)) }
                away && !g.nudged && now - g.leftAt >= NUDGE_MS -> {
                    _given.update { it + (g.pkg to g.copy(nudged = true)) }
                    val app = label(ctx, g.pkg)
                    val who = com.kilon.agentvscreen.api.Agents.nameOfSession(g.session)
                    VScreenHandoff.alert(ctx, nudgeId(g.pkg), tr(S.vscreen_ownership_done_with, app),
                        tr(S.vscreen_ownership_is_waiting_for_when_you, who, app),
                        com.kilon.agentvscreen.host.Needs.open(ctx, com.kilon.agentvscreen.host.Needs.Page.HOME, 7),
                        listOf(tr(S.vscreen_open_commands_hand_back) to handBackIntent(ctx, g.pkg)))
                }
            }
        }
    }
}
