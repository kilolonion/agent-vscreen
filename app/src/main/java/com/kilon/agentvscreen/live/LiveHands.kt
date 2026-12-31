package com.kilon.agentvscreen.live

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.cmd.Call
import com.kilon.agentvscreen.cmd.El
import com.kilon.agentvscreen.cmd.StepRefused
import com.kilon.agentvscreen.cmd.VScreenOffloadHandler
import com.kilon.agentvscreen.cmd.a11yRaw
import com.kilon.agentvscreen.cmd.doLaunch
import com.kilon.agentvscreen.cmd.labelAt
import com.kilon.agentvscreen.cmd.mergeElements
import com.kilon.agentvscreen.cmd.openNow
import com.kilon.agentvscreen.cmd.pagesNeedLight
import com.kilon.agentvscreen.cmd.payGuard
import com.kilon.agentvscreen.cmd.payGuardKey
import com.kilon.agentvscreen.cmd.payGuardPath
import com.kilon.agentvscreen.cmd.pressedAlong
import com.kilon.agentvscreen.cmd.wordHits
import com.kilon.agentvscreen.core.A11yTree
import com.kilon.agentvscreen.core.AppCatalog
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.Delivery
import com.kilon.agentvscreen.core.Guard
import com.kilon.agentvscreen.core.InputReach
import com.kilon.agentvscreen.core.InputRoute
import com.kilon.agentvscreen.core.TaskLog
import com.kilon.agentvscreen.core.VScreenDisplay
import com.kilon.agentvscreen.core.VScreenKnowledge
import com.kilon.agentvscreen.core.VScreenOcr
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.core.VScreenTyping
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.host.Consent
import com.kilon.agentvscreen.host.quiet
import com.kilon.agentvscreen.tr
import com.kilon.agentvscreen.ui.LiveHomeActivity
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Carries out a realtime model's commands on the background screen, under the same rules as an agent's `vscreen act`:
 * nothing after the user took over or stopped, the user's rule for each app, and a confirmation on the phone before
 * paying or a step that cannot be undone. One thread at a time (the session's worker).
 *
 * It is not `act`, though: there is no before, after or verdict. The model watches the screen, and the time from its
 * command to the next picture is the time it stands still. So nothing here waits to see what a step did, and what has to
 * be known before a tap is read while the pointer is still on its way ([ahead]).
 */
internal class LiveHands(
    private val app: Context,
    private val call: Call,
    private val screen: LiveScreen,
    /** False once what is being carried out has been taken back. */
    private val alive: () -> Boolean,
    private val board: LiveBoard,
    /** The pointer, as a share of the screen's width and height, whether a finger is down, and whether it just tapped. */
    private val show: (Float, Float, Boolean, Boolean) -> Unit,
    /** Something was refused: why, for the user. */
    private val note: (String) -> Unit,
    /** Asks the user; null when they did not answer. */
    private val ask: (String) -> Boolean?,
) {
    private companion object {
        /** A finger the model leaves down longer than this is taken away. */
        const val HOLD_MAX_MS = 10_000L
        const val DOUBLE_TAP_MS = 400L
        const val PAUSE_MAX_MS = 10_000L
        const val TAP_MS = 45
        /** What was read ahead is at most this old on a page that keeps moving: still newer than the picture the model decided on. */
        const val AHEAD_MS = 500L
        /** Refusals that mean "the screen is no longer what you saw", not "you may not". */
        val MOVED_ON = setOf("USER_TAKEOVER", "CONTROL_CHANGED", "REREAD_REQUIRED", "STALE_SCREEN", "HOST_RESTARTED", "NO_SCREEN")
    }

    private val handler = VScreenOffloadHandler(app)
    private val gesture = LiveGesture()
    val modifiers get() = gesture.held
    private val x get() = gesture.x
    private val y get() = gesture.y
    private val page = PageGuard()
    private var downAt = -1L
    private var tapAt = -1L
    private var tapX = -1
    private var tapY = -1
    /** What the first tap landed on. */
    private var tapOn: LivePicture? = null
    /** Writes the task record: on disk, so not in the way of the next step. */
    private val clerk = Executors.newSingleThreadExecutor { Thread(it, "vscreen-live-clerk").apply { isDaemon = true } }
    private val scout = Executors.newSingleThreadExecutor { Thread(it, "vscreen-live-scout").apply { isDaemon = true } }
    private var ahead: Pair<Point, Future<Spotted>>? = null

    /** Waits for the last record: the task it belongs to ends right after. */
    fun close() { scout.shutdownNow(); clerk.shutdown(); clerk.awaitTermination(2, TimeUnit.SECONDS) }

    /** For the log: presses on a place that no longer looked as in the picture they were decided on, though nothing had been done since. */
    var blind = 0; private set

    /** Why the last step was not carried out; a word or a code, for the log. */
    var why = ""; private set

    /** A wheel burst must not carry rejected input into a new picture, or discard the first fresh turn. */
    fun acrossRejection(first: LiveStep, next: LiveStep): Boolean = page.rejected >= 0 && first.stamp != next.stamp &&
        screen.rejected(first.stamp, page.rejected) != screen.rejected(next.stamp, page.rejected)

    fun perform(step: LiveStep): LiveOutcome {
        why = ""
        if (step.commands.isEmpty()) { why = "unknown"; return LiveOutcome.FAILED }
        (step.commands.first() as? LiveCommand.Ask)?.let { q ->
            val yes = ask(q.text) ?: return LiveOutcome.UNANSWERED
            if (!yes) return LiveOutcome.DENIED
            // The click that follows names no place: it means the one that was asked about.
            (step.commands.getOrNull(1) as? LiveCommand.Move)?.let { at -> screen.find(step.stamp)?.let { gesture.move(at, it) } }
            return LiveOutcome.DONE
        }
        val (pic, basis) = screen.decision(step.stamp)
        val state = BackgroundOperation.state.value
        val blocked = state.takeoverSessionId != null || state.userStopped || com.kilon.agentvscreen.core.VScreenOwnership.blocking(Live.SESSION) != null
        if (step.commands.any { needsPicture(it) } && (blocked || pic == null || !screen.current(pic))) {
            why = when { blocked -> "user has control"; pic == null -> "no picture, ${screen.lag(step.stamp)} ms"; else -> "screen changed" }
            lift()
            return LiveOutcome.STALE
        }
        if (page.stale(step.commands.last(), basis)) { why = MOVED; return LiveOutcome.STALE }
        val t0 = Clock.monoMs()
        var code = "OK"
        val words = ArrayList<String>()
        try {
            Call.with(call) {
                // The picture shows the page as it is under the present control, so a look owed after a hand-back is settled.
                if (pic != null) BackgroundOperation.acknowledgeReread(Live.SESSION)
                Control.withPlan(pic?.epoch ?: Control.epoch) {
                    for (raw in step.commands) {
                        if (!alive()) throw ActionError("STALE_SCREEN", "taken back")
                        if (overlay(raw, step, pic)) continue
                        val c = gesture.resolve(raw) ?: throw ActionError("INVALID_ARGS", "")
                        // What stood in for the screen says to leave the page; nothing else can be decided on it.
                        if (pic?.covered == true && needsPicture(c) && c != LiveCommand.Key("back")) throw ActionError("STALE_SCREEN", MOVED)
                        val word = one(c, pic, basis)
                        if (word != null) words += word
                        if (word != null || c == LiveCommand.Down || (c is LiveCommand.Move && gesture.downOn != null)) page.completed(Clock.monoMs())
                    }
                }
            }
            if (step.commands.any(::needsPicture)) screen.stepped()
            return LiveOutcome.DONE
        } catch (e: ActionError) {
            code = e.code
            return refused(e.code, e.message)
        } catch (e: StepRefused) {
            code = e.code
            return refused(e.code, e.message)
        } finally {
            if (words.isNotEmpty() || code != "OK") record(words.joinToString("; ").ifEmpty { step.commands.first().toString().substringBefore('(').lowercase() }, code, Clock.monoMs() - t0)
        }
    }

    private fun refused(code: String, text: String?): LiveOutcome {
        why = if (code == "STALE_SCREEN" && text == MOVED) MOVED else code
        lift()
        if (code == "INPUT_UNKNOWN") { screen.stepped(); return LiveOutcome.DONE }
        if (code in MOVED_ON) return LiveOutcome.STALE
        if (code == "THERMAL_STOP" || code == "USER_STOPPED") return LiveOutcome.FAILED
        text?.takeIf { it.isNotBlank() }?.let(note)
        return LiveOutcome.FAILED
    }

    private fun needsPicture(c: LiveCommand) = when (c) {
        is LiveCommand.Pause, is LiveCommand.Draw, is LiveCommand.Erase, is LiveCommand.Rub, is LiveCommand.Ask, is LiveCommand.Title,
        is LiveCommand.Open, LiveCommand.Home, LiveCommand.Finish, LiveCommand.HangUp, is LiveCommand.Release, LiveCommand.Up -> false
        else -> true
    }

    /** What lies over the screen and never touches it. */
    private fun overlay(c: LiveCommand, step: LiveStep, pic: LivePicture?): Boolean {
        when (c) {
            is LiveCommand.Draw -> (pic ?: screen.find(null))?.let { p -> board.draft(step.id, null); LivePrefs.shown(c.mark.shares(p.width, p.height))?.let(board::put) }
            is LiveCommand.Erase -> board.clear(c.id)
            is LiveCommand.Rub -> (pic ?: screen.find(null))?.let { p -> board.rub(c.along.map { Spot(it.x / p.width, it.y / p.height) }, c.r / p.width, p.height.toFloat() / p.width) }
            is LiveCommand.Title -> BackgroundOperation.setTitle(Live.SESSION, c.text)
            else -> return false
        }
        return true
    }

    /** Carry out [c]; returns it in the words of `vscreen act` for the task record, null when nothing was sent to the screen. */
    private fun one(c: LiveCommand, pic: LivePicture?, basis: LivePicture?): String? {
        when (c) {
            is LiveCommand.Pause -> { pause(c.ms); return null }
            LiveCommand.Up -> {
                val id = gesture.downOn ?: return null
                return act("drag") { d ->
                    if (id != d.displayId) throw ActionError("STALE_SCREEN", "")
                    sent(VScreenShell.finger(id, "up", 0, x, y).first)
                    gesture.downOn = null
                    shown(d); "drag to $x,$y"
                }
            }
            LiveCommand.Home -> { home(); return "home" }
            is LiveCommand.Open -> { launch(packageOf(c.app) ?: throw ActionError("NOT_FOUND", tr(S.live_no_such_app, c.app))); return "launch ${c.app}" }
            else -> {}
        }
        if (!needsPicture(c)) return null
        val p = pic ?: throw ActionError("STALE_SCREEN", "no picture")
        return when (c) {
            is LiveCommand.Move -> move(c, p)
            LiveCommand.Tap -> tap(basis)
            LiveCommand.LongPress -> act("press") { d ->
                aimed(d); guard(d, Guard.Act.INPUT); pay(d); checkTarget(basis); board.clearPlaced()
                ready(d); sent(VScreenShell.longPress(d.displayId, x, y, 600)); shown(d, tapped = true); "press $x,$y"
            }
            is LiveCommand.TapText -> {
                val d = BackgroundOperation.currentDisplay() ?: throw ActionError("NO_SCREEN", "")
                val hit = wordHits(read(d), c.text).firstOrNull() ?: throw ActionError("NOT_FOUND", tr(S.live_no_such_text, c.text))
                gesture.place(hit.box.centerX(), hit.box.centerY(), p)
                tap(null)
            }
            is LiveCommand.Pinch -> act("pinch") { d -> guard(d, Guard.Act.INPUT); ready(d); pinch(d, c.scale); "pinch ${c.scale}" }
            LiveCommand.Down -> act("drag") { d ->
                aimed(d); guard(d, Guard.Act.INPUT); pay(d, stays = true); checkTarget(basis); board.clearPlaced()
                ready(d)
                gesture.downOn = d.displayId // first: whatever cuts this short, [lift] takes the finger away
                sent(VScreenShell.finger(d.displayId, "down", 0, x, y).first)
                downAt = Clock.monoMs(); shown(d); null
            }
            is LiveCommand.Scroll -> scroll(c.dx, c.dy, p, glide = false)
            is LiveCommand.Fling -> scroll(c.dx, c.dy, p, glide = true)
            is LiveCommand.Key -> act("key") { d ->
                guard(d, if (c.key == "back") Guard.Act.BACK else Guard.Act.INPUT)
                press(d, c.key); board.clearPlaced(); "key ${c.key}"
            }
            is LiveCommand.Type -> act("type") { d ->
                guard(d, Guard.Act.INPUT)
                val text = c.text.trimEnd('\n')
                if (text.isNotEmpty()) {
                    if (!VScreenTyping.hasWritableNode(d.displayId)) ready(d)
                    VScreenTyping.typeNow(d.displayId, text)
                }
                if (text.length < c.text.length) press(d, "enter")
                // What was typed is the user's business: the record says how much.
                "type " + "•".repeat(text.length)
            }
            else -> null
        }
    }

    private fun <T> act(what: String, block: (VScreenDisplay) -> T): T =
        BackgroundOperation.agentAction(Live.SESSION, null, isRead = false, describe = what, block = block)

    private fun press(d: VScreenDisplay, key: String) {
        with(handler) { payGuardKey(Live.SESSION, d, key) }
        val slow = InputReach.keysSlow(d.displayId) || InputReach.probe(d.displayId) != InputReach.Reach.OK
        val box = if (key == "enter" && slow) VScreenTyping.enterNode(d.displayId) else null
        if (InputRoute.of(d.displayId, InputRoute.Kind.KEY, box != null) == InputRoute.Route.A11Y && VScreenTyping.enter(box!!) != Delivery.NOT_SENT) return
        ready(d, page = key == "enter")
        VScreenTyping.ensureInputFocus(d.displayId)
        sent(VScreenShell.key(d.displayId, key))
    }

    /** Input gets through to [d], or the phone is lit for it, or the user is told why not ([InputRoute], as for `act`). */
    private fun ready(d: VScreenDisplay, page: Boolean = false) {
        // Some makers keep apps from opening pages while the phone is dark: a tap or Enter would do nothing.
        if (page && with(handler) { pagesNeedLight(d) } != null) com.kilon.agentvscreen.core.VScreenAwake.lightForPages(d.displayId)
        InputRoute.open(d.displayId, InputRoute.of(d.displayId, InputRoute.Kind.POINT_OR_GESTURE))
    }

    /** Whether it did anything is for the model to see. Only what certainly went nowhere is a failure. */
    private fun sent(o: VScreenShell.Outcome) { if (o.delivery == Delivery.UNKNOWN) why = o.code else if (!o.ok) throw ActionError(o.code, o.message) }

    /** The pointer has to be somewhere before it can press. */
    private fun aimed(d: VScreenDisplay) {
        if (x !in 0 until d.width || y !in 0 until d.height) throw ActionError("OUT_OF_BOUNDS", tr(S.vscreen_act_is_outside_the_x_screen, x, y, d.width, d.height))
    }

    private fun shown(d: VScreenDisplay, tapped: Boolean = false) = show(x.toFloat() / d.width, y.toFloat() / d.height, gesture.downOn != null, tapped)

    private fun move(c: LiveCommand.Move, p: LivePicture): String? {
        val fromX = x; val fromY = y
        gesture.move(c, p)
        if (gesture.downOn == null) {
            show(x.toFloat() / p.screenWidth, y.toFloat() / p.screenHeight, false, false)
            BackgroundOperation.currentDisplay()?.let(::lookAhead)
            return null
        }
        // The finger is down and was let through; each point on its way is one event, sent as it comes.
        val d = BackgroundOperation.currentDisplay() ?: throw ActionError("NO_SCREEN", "")
        if (gesture.downOn != d.displayId) throw ActionError("STALE_SCREEN", "")
        // A finger does not jump: apps tell a drag by the points on the way.
        val n = (hypot((x - fromX).toDouble(), (y - fromY).toDouble()) / 90).toInt().coerceIn(1, 6)
        for (i in 1..n) {
            if (i > 1) Thread.sleep(6)
            if (!alive()) throw ActionError("STALE_SCREEN", "taken back")
            sent(VScreenShell.finger(d.displayId, "move", 0, fromX + (x - fromX) * i / n, fromY + (y - fromY) * i / n).first)
        }
        downAt = Clock.monoMs()
        shown(d)
        return null
    }

    private fun pinch(d: VScreenDisplay, scale: Float) {
        val cx = if (x < 0) d.width / 2 else x; val cy = if (y < 0) d.height / 2 else y
        val (from, to) = spread(scale, minOf(d.width, d.height))
        fun at(half: Int, side: Int) = (cx + side * half).coerceIn(1, d.width - 2)
        try {
            for (side in listOf(-1, 1)) sent(VScreenShell.finger(d.displayId, "down", if (side < 0) 0 else 1, at(from, side), cy).first)
            for (i in 1..12) {
                Thread.sleep(12)
                val half = from + (to - from) * i / 12
                for (side in listOf(-1, 1)) sent(VScreenShell.finger(d.displayId, "move", if (side < 0) 0 else 1, at(half, side), cy).first)
            }
            for (side in listOf(1, -1)) sent(VScreenShell.finger(d.displayId, "up", if (side < 0) 0 else 1, at(to, side), cy).first)
        } catch (e: Exception) { VScreenShell.finger(d.displayId, "cancel", 0, -1, -1); throw e } // also when a stop cuts it short
        board.clearPlaced()
    }

    private fun checkTarget(basis: LivePicture?, again: Boolean = false) {
        if (!alive()) throw ActionError("STALE_SCREEN", "taken back")
        if (basis?.covered == true || page.moved(basis, screen.latest, x, y, again)) throw ActionError("STALE_SCREEN", MOVED)
        if (!again && screen.latest?.let { basis?.same(it, x, y) } == false) blind++
    }

    private fun tap(basis: LivePicture?): String = act("tap") { d ->
        aimed(d)
        val now = Clock.monoMs()
        // The second half of a double tap: checked with the first, and late if it were checked again. On something new, such
        // as a dialog that came up under the first, it is a tap of its own.
        val again = tapAt >= 0 && now - tapAt < DOUBLE_TAP_MS && tapX == x && tapY == y && tapOn?.let { screen.latest?.let { l -> it.same(l, x, y) } } != false
        if (!again) { guard(d, Guard.Act.INPUT); pay(d) }
        checkTarget(basis, again)
        val before = screen.latest
        board.clearPlaced()
        shown(d, tapped = true)
        if (!byNode(d)) { ready(d, page = true); sent(VScreenShell.tap(d.displayId, x, y, TAP_MS)) }
        tapAt = if (again) -1L else Clock.monoMs()
        tapX = x; tapY = y
        tapOn = before
        "tap $x,$y"
    }

    /** Where touches do not get through, the control at the pointer is asked to click itself. */
    private fun byNode(d: VScreenDisplay): Boolean {
        if (InputReach.probe(d.displayId) == InputReach.Reach.OK) return false
        val snap = A11yTree.snapshot(d.displayId)
        val node = snap.clickableAt(x, y, d::toFrame)
        return InputRoute.of(d.displayId, InputRoute.Kind.ELEMENT_TAP, node != null) == InputRoute.Route.A11Y && snap.performClick(node!!) != Delivery.NOT_SENT
    }

    private fun scroll(byX: Int, byY: Int, p: LivePicture, glide: Boolean): String? {
        if (byX == 0 && byY == 0) return null
        return act("scroll") { d ->
            guard(d, Guard.Act.SCROLL)
            val slop = d.dpi / 20
            val dx = scale(byX, p.width, p.screenWidth); val dy = scale(byY, p.height, p.screenHeight)
            val (x1, x2) = sweep(if (x < 0) d.width / 2 else x, dx, d.width, slop)
            val (y1, y2) = sweep(if (y < 0) d.height / 2 else y, dy, d.height, slop)
            with(handler) { payGuardPath(Live.SESSION, d, listOf(x1 to y1, x2 to y2)) }
            board.clearPlaced()
            val way = abs(x2 - x1) + abs(y2 - y1)
            ready(d)
            // Held still for a moment before it lifts, or the page would glide past what was asked for.
            sent(if (glide) VScreenShell.swipe(d.displayId, x1, y1, x2, y2, 90) else VScreenShell.drag(d.displayId, x1, y1, x2, y2, 90 + way / 24, 48))
            "swipe $x1,$y1 $x2,$y2"
        }
    }

    private fun pause(ms: Long) {
        val w = Clock.Wait(ms.coerceIn(0, PAUSE_MAX_MS))
        while (alive()) {
            val left = w.remainingMs(50)
            if (left == 0L) return
            Thread.sleep(left)
        }
        throw ActionError("STALE_SCREEN", "taken back")
    }

    /** This screen's home: the app list. */
    fun home() {
        lift()
        board.clearPlaced()
        BackgroundOperation.agentAction(Live.SESSION, null, isRead = false, describe = "home", freshPage = true) { d ->
            sent(VScreenShell.open(d.displayId, app.packageName, LiveHomeActivity::class.java.name))
        }
    }

    /** [pkg] was picked in the app list, or is what the user wants to begin with. False: it did not open. */
    fun open(pkg: String): Boolean {
        val t0 = Clock.monoMs()
        var code = "OK"
        try {
            Call.with(call) { Control.withPlan(Control.epoch) {
                if (call.cancelled) throw ActionError("STALE_SCREEN", "")
                launch(pkg)
            } }
        } catch (e: ActionError) {
            code = e.code
            e.message?.takeIf { !call.cancelled }?.let(note)
        } finally { record("launch $pkg", code, Clock.monoMs() - t0) }
        screen.stepped()
        return code == "OK"
    }

    private fun launch(pkg: String) {
        lift()
        board.clearPlaced()
        Guard.require(Guard.Act.OPEN, pkg, Live.SESSION)
        with(handler) { if (!openNow(Live.SESSION, pkg) { if (!call.cancelled) note(tr(S.live_strayed, VScreenKnowledge.label(pkg) ?: pkg)) }) doLaunch(Live.SESSION, pkg, null, false) }
        com.kilon.agentvscreen.core.VScreenOwnership.agentLaunched(Live.SESSION, pkg)
    }

    private fun packageOf(app: String): String? = bestApp(AppCatalog.launchable(), app)?.pkg

    /** A finger left down is taken away (a cancel, never a lift, which would drop what is dragged). */
    fun lift() {
        tapAt = -1L
        gesture.cancel { id ->
            val d = BackgroundOperation.currentDisplay()
            if (d?.displayId == id && BackgroundOperation.state.value.ownerSessionId == Live.SESSION) {
                VScreenShell.finger(id, "cancel", 0, -1, -1)
                shown(d)
            }
        }
    }

    fun liftIfForgotten() { if (gesture.downOn != null && Clock.monoMs() - downAt > HOLD_MAX_MS) lift() }

    // ── the user's rules ──────────────────────────────────────────────────

    private fun onHome(d: VScreenDisplay) = VScreenShell.topActivity(d.displayId)?.endsWith(".LiveHomeActivity") == true

    private fun guard(d: VScreenDisplay, act: Guard.Act) {
        val pkg = VScreenShell.topPackage(d.displayId)
        when (val v = Guard.check(act, pkg, Live.SESSION)) {
            is Guard.Verdict.Deny -> throw ActionError(v.code, v.text)
            is Guard.Verdict.Ask -> {
                val name = VScreenKnowledge.label(v.pkg) ?: v.pkg
                Consent.require(app, v.key, tr(S.vscreen_act_act_in, name), call.tokenName, kind = Consent.APP, pkg = v.pkg)
            }
            Guard.Verdict.Allow -> {}
        }
    }

    /** What there is at a place: its words, and the page around it. [at]: when it was read (monotonic ms). */
    private class Spotted(val label: String?, val els: List<El>, val at: Long)

    private fun read(d: VScreenDisplay): List<El> = runCatching { mergeElements(d, a11yRaw(d), null).filter { !it.placeholder } }.getOrDefault(emptyList())

    /**
     * What is at [px], [py]: the accessibility tree's words, else the words on the picture right there. Only that patch is
     * read, not the page.
     */
    private fun spot(d: VScreenDisplay, px: Int, py: Int): Spotted {
        val at = Clock.monoMs()
        if (onHome(d)) return Spotted(null, emptyList(), at)
        val els = read(d)
        val label = labelAt(els, px, py) ?: run {
            // Between commands the shared picture may be a second old.
            d.catchUp()
            d.latestFrame()?.takeIf { !it.isRecycled }?.let { f ->
                val r = Rect(px - d.width / 4, py - d.height / 40, px + d.width / 4, py + d.height / 40)
                VScreenOcr.readCrop(f, r).minByOrNull { hypot((it.cx - px).toDouble(), (it.cy - py).toDouble()) }?.text
            }
        }
        return Spotted(label, els, at)
    }

    /** The pointer is on its way to [x], [y]: read what is there, so that the press that follows need not wait for it. */
    private fun lookAhead(d: VScreenDisplay) {
        val here = Point(x, y)
        if (ahead?.first == here) return
        ahead?.second?.cancel(false)
        ahead = runCatching { here to scout.submit(Callable { spot(d, here.x, here.y) }) }.getOrNull()
    }

    /**
     * A press here is checked as `act` checks a tap ([payGuard]). What was read ahead counts while the page has not changed
     * since, or only just. [stays]: the finger is not lifted yet ([pressedFrom]).
     */
    private fun pay(d: VScreenDisplay, stays: Boolean = false) {
        val read = ahead?.takeIf { it.first == Point(x, y) }?.second?.let { runCatching { it.get(2, TimeUnit.SECONDS) }.getOrNull() }
        ahead = null
        val s = read?.takeIf { !d.drewSince(it.at) || Clock.monoMs() - it.at < AHEAD_MS } ?: spot(d, x, y)
        val labels = if (stays) pressedFrom(s.label, s.els, x, y, d.width, d.dpi / 20) else listOfNotNull(s.label)
        for (label in labels) with(handler) { payGuard(Live.SESSION, d, label, x, y, contextEls = s.els) }
    }

    private fun record(words: String, code: String, ms: Long) = quiet("live-record") {
        clerk.execute {
            val argv = listOf("act", words)
            val exit = if (code == "OK") 0 else 1
            TaskLog.onCommand(Live.SESSION, call.tokenName, argv, code, exit, ms)
            Audit.command(call.tokenName, null, Live.SESSION, argv, code, exit, ms, source = "live")
        }
    }
}

private const val MOVED = "page moved on"

/** A changed target invalidates decisions through that content, not the stream. Only real input arms a comparison. */
internal class PageGuard {
    private var lastInput = -1L
    var rejected = -1L; private set
    fun completed(at: Long) { lastInput = at }

    fun stale(c: LiveCommand, p: LivePicture?): Boolean = when (c) {
        is LiveCommand.Move, LiveCommand.Tap, LiveCommand.LongPress, LiveCommand.Down, is LiveCommand.TapText,
        is LiveCommand.Pinch, is LiveCommand.Scroll, is LiveCommand.Fling, is LiveCommand.Hold, is LiveCommand.Press,
        is LiveCommand.Key, is LiveCommand.Type -> p?.content?.at?.let { it <= rejected } == true
        else -> false
    }

    fun moved(p: LivePicture?, latest: LivePicture?, x: Int, y: Int, again: Boolean): Boolean {
        val before = p?.content ?: return false
        if (again || before.at >= lastInput) return false
        val after = latest?.content ?: return false
        if (before.at >= after.at || !before.moved(after, x, y, p)) return false
        rejected = before.at
        lastInput = -1L // Don't block successive frames of an animation without another input.
        return true
    }
}

/** Only the worker changes the virtual keyboard and the physical finger. Decode never anticipates a hold or release. */
internal class LiveGesture {
    var downOn: Int? = null
    private val mods = linkedSetOf<String>()
    val held get() = mods.toList()
    private var px = -1.0
    private var py = -1.0
    var x = -1; private set
    var y = -1; private set

    fun cancel(send: (Int) -> Unit) {
        val id = downOn
        downOn = null
        mods.clear()
        if (id != null) send(id)
    }

    fun place(xx: Int, yy: Int, p: LivePicture) {
        x = xx; y = yy
        px = x.toDouble() * p.width / p.screenWidth; py = y.toDouble() * p.height / p.screenHeight
    }

    fun move(c: LiveCommand.Move, p: LivePicture) {
        fun to(a: Axis, now: Double, size: Int): Double = when (a) {
            is Axis.To -> a.at
            is Axis.By -> (if (now < 0) size / 2.0 else now) + a.delta
        }.coerceIn(0.0, size.toDouble())
        px = to(c.x, px, p.width); py = to(c.y, py, p.height)
        x = (px * p.screenWidth / p.width).roundToInt().coerceAtMost(p.screenWidth - 1)
        y = (py * p.screenHeight / p.height).roundToInt().coerceAtMost(p.screenHeight - 1)
    }

    fun resolve(c: LiveCommand): LiveCommand? = when (c) {
        is LiveCommand.Hold -> modifier(c.key)?.let { mods.add(it); LiveCommand.Pause(0) }
        is LiveCommand.Release -> when {
            c.key == null && downOn != null -> LiveCommand.Up
            c.key == null -> { mods.clear(); LiveCommand.Pause(0) }
            else -> { modifier(c.key)?.let(mods::remove); LiveCommand.Pause(0) }
        }
        is LiveCommand.Press -> press(c.key, c.character)
        is LiveCommand.Scroll -> if ("ctrl" in mods || "cmd" in mods) {
            if (c.dy == 0) LiveCommand.Pause(0) else LiveCommand.Pinch(1.25.pow(c.dy / -120.0).coerceIn(0.3, 3.0).toFloat())
        } else c
        else -> c
    }

    private fun press(key: String, character: String): LiveCommand? {
        if (key.isEmpty()) {
            if (character.isEmpty()) return null
            if (mods.isEmpty() || character.length != 1 || !(character[0].isLetterOrDigit() || character[0] in "+=-")) return LiveCommand.Type(character)
            return chord(mods, character.lowercase())
        }
        if (key.length == 1 && mods.isEmpty()) return LiveCommand.Type(key)
        // Keep a literal '+' as the final key of 'Ctrl++'.
        val parts = (if (key.endsWith("++")) key.dropLast(1) + "plus" else key).split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return chord(mods, key.lowercase())
        val with = parts.dropLast(1).map { modifier(it) ?: return null }
        return chord(mods + with, parts.last().lowercase())
    }

    private fun chord(keys: Set<String>, last: String): LiveCommand? {
        // Report Cmd as held, but use Android's Ctrl shortcuts when pressing a key.
        val with = if ("cmd" in keys) keys - "cmd" + "ctrl" else keys
        val k = NAMES[last] ?: last
        if (with.isEmpty()) return when {
            k == "home" -> LiveCommand.Home
            k in PLAIN || Regex("f([1-9]|1[0-2])").matches(k) || k in NAMES.values -> LiveCommand.Key(k)
            else -> null
        }
        return when {
            "ctrl" in with && k in setOf("+", "=", "plus", "equal", "equals") -> LiveCommand.Pinch(1.25f)
            "ctrl" in with && k in setOf("-", "minus") -> LiveCommand.Pinch(0.8f)
            with == setOf("ctrl") && k in setOf("space", "tab", "h") -> LiveCommand.Home
            with == setOf("ctrl") && k == "[" || with == setOf("alt") && k == "left" -> LiveCommand.Key("back")
            with == setOf("alt") && k == "tab" -> LiveCommand.Home
            k in PLAIN || (k.length == 1 && k[0] in 'a'..'z') -> LiveCommand.Key(with.joinToString("+") + "+" + k)
            else -> null
        }
    }

    private fun modifier(key: String): String? = when (key.lowercase().removePrefix("left_").removePrefix("right_").removeSuffix("_left").removeSuffix("_right")) {
        "shift" -> "shift"
        "alt", "option", "opt" -> "alt"
        "ctrl", "control" -> "ctrl"
        "cmd", "command", "meta", "super", "win" -> "cmd"
        else -> null
    }

    private companion object {
        val PLAIN = setOf("back", "enter", "tab", "backspace", "space", "up", "down", "left", "right", "page_up", "page_down")
        /** 112: KEYCODE_FORWARD_DEL, 123: KEYCODE_MOVE_END. */
        val NAMES = mapOf("return" to "enter", "numpad_enter" to "enter", "escape" to "back", "esc" to "back", "delete" to "backspace",
            "forward_delete" to "112", "forwarddelete" to "112", "end" to "123", "pageup" to "page_up", "pagedown" to "page_down",
            "arrow_up" to "up", "arrow_down" to "down", "arrow_left" to "left", "arrow_right" to "right",
            "arrowup" to "up", "arrowdown" to "down", "arrowleft" to "left", "arrowright" to "right",
            "up_arrow" to "up", "down_arrow" to "down", "left_arrow" to "left", "right_arrow" to "right")
    }
}

/**
 * What a finger that comes down at [x], [y] on [label] and stays may press: that, and a slider in its row ("slide to pay"),
 * whose handle has no words. Which way it goes shows only when it is under way, too late to ask.
 */
internal fun pressedFrom(label: String?, els: List<El>, x: Int, y: Int, width: Int, slop: Int): List<String> =
    (listOfNotNull(label) + pressedAlong(els, listOf(x to y, width - 1 to y, 0 to y), slop)).distinct()

/** The app [name] means: its package, its exact name, else the one app whose name holds it. Never a guess between several. */
internal fun bestApp(apps: List<AppCatalog.App>, name: String): AppCatalog.App? {
    val n = name.trim().lowercase()
    if (n.isEmpty()) return null
    return apps.firstOrNull { it.pkg.lowercase() == n } ?: apps.firstOrNull { it.label.lowercase() == n } ?: apps.filter { n in it.label.lowercase() }.singleOrNull()
}

/** How far each of two fingers is from the middle at the start and the end of a pinch by [scale] on a screen [side] wide. */
internal fun spread(scale: Float, side: Int): Pair<Int, Int> {
    val s = scale.takeIf { it.isFinite() && it > 0 }?.coerceIn(0.2f, 5f) ?: 1f
    val near = side * 0.09f; val far = side * 0.38f
    return if (s >= 1f) near.toInt() to minOf(near * s, far).toInt() else minOf(near / s, far).toInt() to near.toInt()
}

/** A length in the picture as a length on the screen. */
internal fun scale(v: Int, picture: Int, whole: Int): Int = (v.toDouble() * whole / picture).roundToInt()

/**
 * The finger's way along one axis that moves the content by [by] (positive: shows what is further along) from around
 * [from], kept clear of the edges, where the system takes swipes for itself. [slop]: what an app swallows before it scrolls.
 */
internal fun sweep(from: Int, by: Int, size: Int, slop: Int): Pair<Int, Int> {
    val lo = size / 10; val hi = size - lo
    if (by == 0) return from.coerceIn(lo, hi).let { it to it }
    val travel = (abs(by) + slop).coerceAtMost(hi - lo) * if (by > 0) -1 else 1
    var a = from.coerceIn(lo, hi)
    var b = a + travel
    if (b < lo) { a += lo - b; b = lo } else if (b > hi) { a -= b - hi; b = hi }
    return a to b
}
