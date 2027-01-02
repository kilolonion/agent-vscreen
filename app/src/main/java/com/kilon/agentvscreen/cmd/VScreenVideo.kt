package com.kilon.agentvscreen.cmd

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.A11yTree
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.core.Change
import com.kilon.agentvscreen.core.Guard
import com.kilon.agentvscreen.core.InputRoute
import com.kilon.agentvscreen.core.PlayerSession
import com.kilon.agentvscreen.core.Playing
import com.kilon.agentvscreen.core.VScreenActivity
import com.kilon.agentvscreen.core.VScreenDisplay
import com.kilon.agentvscreen.core.VScreenOcr
import com.kilon.agentvscreen.core.VScreenPerception
import com.kilon.agentvscreen.core.VScreenRemoteDisplay
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.tr
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.json.JSONArray
import org.json.JSONObject

// Watching a video. An agent that looked at one with `act "wait 2s"` got a small picture of the whole page every seven
// seconds, missed most subtitles and paid a turn for each. Here the phone watches: it goes through the whole piece in a
// few jumps, or plays a stretch of it, and answers once, with contact sheets (the same as `look --last`) of the picture
// alone and the subtitles as lines with their times. Anything else that moves (an animation, a game) is filmed the same way.

/** The player on [d]: what its media session says, else what its progress bar says in words. */
private class Deck(val d: VScreenDisplay, val app: String, private val call: Call?) {
    private var session: Boolean? = null

    fun now(): Playing? {
        if (session != false) VScreenRemoteDisplay.player(app)
            .onFailure { if (session == null) AppLogger.warning("Video", "the session of $app cannot be read: ${it.message}") }
            .getOrNull()?.takeIf { it.seeks }?.let { session = true; return it }
        if (session == null) session = false
        return bar()?.let { Playing(playing = !stopped, loading = false, it.at, it.length, 1f, 0L, "") }
    }
    val bySession: Boolean get() = session == true

    private class Bar(val box: Rect, val at: Long, val length: Long)
    private fun bar(): Bar? = onScreen { VideoTimes.progress(it) != null }
        .mapNotNull { n -> A11yTree.wordsOf(n)?.let(VideoTimes::progress)?.let { (at, len) -> Bar(boxOf(n), at, len) } }
        // The time beside the bar says the same; the bar is the wide one.
        .maxByOrNull { it.box.width() }?.also { under = it.box }
    /** Where the bar was last: the picture is over it. */
    private var under: Rect? = null
    /** The picture, or what is over the bar while nobody has looked for it yet. */
    private fun over(picture: Rect?): Rect? = picture ?: under?.let { Rect(0, 0, d.width, it.top) }?.takeIf { it.height() > d.width / 4 }

    /** Where it says it is, once its controls are out; they are brought out by a tap on [picture]. */
    fun shown(picture: Rect): Long? {
        bar()?.let { return it.at }
        // A tap soon after another touch counts as a double one, which most players take for play or pause.
        repeat(2) {
            nap(450)
            tap(picture.centerX(), picture.centerY())
            val t0 = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - t0 < 1_500L) { nap(100); bar()?.let { return it.at } }
        }
        return null
    }

    fun seek(to: Long, picture: Rect?) {
        if (bySession) { if (VScreenRemoteDisplay.tellPlayer(app, PlayerSession.SEEK, to).getOrDefault(false)) return else throw lost() }
        val p = over(picture)
        var b = bar() ?: p?.let { shown(it); bar() } ?: throw lost()
        if (b.box.width() < d.width / 4) throw lost()
        // By hand: the thumb is taken where it is and carried over. A bar's ends lie a little inside its box, so the
        // first try may be a little off; the second one starts from what it says then.
        repeat(2) {
            if (Math.abs(b.at - to) <= maxOf(1_500L, b.length / 200)) return
            fun x(t: Long) = (b.box.left + b.box.width() * (t.toDouble() / b.length)).toInt().coerceIn(b.box.left + 2, b.box.right - 2)
            drag(x(b.at), x(to), b.box.centerY())
            nap(500)
            b = bar() ?: return
        }
    }

    private fun button(names: Set<String>): Rect? = onScreen { it.trim().lowercase() in names }.firstOrNull()?.let(::boxOf)

    /** What [match]es, asked again at the app: a background screen's tree keeps old words, and a running clock read twice from it stood still. */
    private fun onScreen(match: (String) -> Boolean): List<AccessibilityNodeInfo> = runCatching { A11yTree.snapshot(d.displayId) }.getOrNull()?.nodes.orEmpty()
        .filter { it.visible && it.words?.let(match) == true }.map { it.info }
        .filter { n -> runCatching { n.refresh() }.getOrDefault(false) && n.isVisibleToUser && A11yTree.wordsOf(n)?.let(match) == true }
    private fun boxOf(n: AccessibilityNodeInfo) = d.toFrame(Rect().also { n.getBoundsInScreen(it) })

    /** Whether its time stands still; null when it says none. */
    private fun still(): Boolean? { val at = bar()?.at ?: return null; nap(1_200); return bar()?.let { it.at == at } }
    private fun press(r: Rect) { tap(r.centerX(), r.centerY()); nap(300) }

    /** [picture]: where a tap does what the player does with one, when no button for it is out. */
    fun play(picture: Rect?) {
        stopped = false; started = true
        if (bySession) { VScreenRemoteDisplay.tellPlayer(app, PlayerSession.PLAY); return }
        repeat(2) {
            val stands = still()
            if (stands == false) return
            (button(PLAY) ?: over(picture).takeIf { stands == true } ?: return).let(::press)
        }
        stopped = still() == true
    }
    /** False when it goes on playing. What the player does counts, not that it was told: some take the word late, or not at all just after a touch. */
    fun pause(picture: Rect?): Boolean {
        if (bySession) repeat(2) {
            if (!VScreenRemoteDisplay.tellPlayer(app, PlayerSession.PAUSE).getOrDefault(false)) return false
            val t0 = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - t0 < 1_200L) { nap(120); if (now()?.playing == false) return true }
        } else if (bar() != null || button(PAUSE) != null) {
            // Where it stands still already, the same tap would set it going.
            if (still() == true) { stopped = true; return true }
            // A tap on the picture stops it in some players and brings the button out in others; one right after a drag may not count.
            repeat(2) { if (!stopped) { (button(PAUSE) ?: over(picture) ?: return false).let(::press); stopped = still() ?: false } }
            return stopped
        }
        return false
    }
    private var stopped = false

    /** What the player has written over the picture itself: the words of its buttons. */
    fun controls(): List<String> = runCatching { A11yTree.snapshot(d.displayId) }.getOrNull()?.nodes.orEmpty().filter { it.visible && it.clickable }.mapNotNull { it.words?.trim()?.takeIf { w -> w.length in 1..12 } }.distinct()
    fun speed(x: Float): Boolean {
        val n = now()?.takeIf { it.setsSpeed } ?: return false
        if (!VScreenRemoteDisplay.tellPlayer(app, PlayerSession.SPEED, (x * 1000).toLong()).getOrDefault(false)) return false
        if (was == null) was = n.speed.takeIf { it > 0f } ?: 1f
        return true
    }
    /** The speed the user had, while it is another one. */
    private var was: Float? = null
    fun speedBack() { was?.let { speed(it); was = null } }
    /** A command that failed half way leaves no player running on, nor at our speed. Only by its session: the screen may be somebody else's by now. */
    fun abandon() {
        if (!bySession) return
        com.kilon.agentvscreen.host.quiet("video-abandon") { speedBack(); if (started) VScreenRemoteDisplay.tellPlayer(app, PlayerSession.PAUSE) }
    }
    private var started = false

    private fun lost() = ActionError("NO_PLAYER", tr(S.vscreen_video_no_player))

    fun nap(ms: Long) { val end = SystemClock.elapsedRealtime() + ms; while (true) { checkInterrupts(d, call); val left = end - SystemClock.elapsedRealtime(); if (left <= 0L) return; Thread.sleep(minOf(50L, left)) } }

    // ── fingers ──
    private fun ready() {
        Guard.require(Guard.Act.INPUT, VScreenShell.topPackage(d.displayId))
        InputRoute.open(d.displayId, InputRoute.of(d.displayId, InputRoute.Kind.POINT_OR_GESTURE))
    }
    private fun finger(op: String, x: Int, y: Int) { VScreenShell.finger(d.displayId, op, 0, x, y).first.let { if (!it.ok) throw ActionError(it.code, it.message) } }
    private inline fun touching(x: Int, y: Int, body: () -> Unit) {
        ready()
        var down = false
        try { finger("down", x, y); down = true; body(); down = false }
        finally { if (down) com.kilon.agentvscreen.host.quiet("video-cancel") { VScreenShell.finger(d.displayId, "cancel", 0, -1, -1) } }
    }
    fun tap(x: Int, y: Int) = touching(x, y) { nap(60); finger("up", x, y) }
    private fun drag(x0: Int, x1: Int, y: Int) = touching(x0, y) {
        nap(120)
        for (i in 1..12) { finger("move", x0 + (x1 - x0) * i / 12, y); nap(20) }
        nap(150); finger("up", x1, y)
    }
    private companion object {
        val PAUSE = setOf("暂停", "暂停播放", "暫停", "一時停止", "일시정지", "pause", "pause video", "pausa", "pausar")
        val PLAY = setOf("播放", "继续播放", "繼續播放", "再生", "재생", "play", "play video", "reproducir", "reproduzir", "lecture")
    }
    private var held: Pair<Int, Int>? = null
    fun hold(x: Int, y: Int) { ready(); finger("down", x, y); held = x to y }
    fun stillHeld() { held?.let { finger("move", it.first, it.second) } }
    fun letGo() { held?.let { held = null; com.kilon.agentvscreen.host.quiet("video-up") { VScreenShell.finger(d.displayId, "up", 0, it.first, it.second) } } }
}

/** Where the picture of a video was found last: the next look at the same player need not search. */
private class Found(val generation: Long, val page: String?, val w: Int, val h: Int, val area: Rect)
@Volatile private var found: Found? = null

internal object Film {
    const val GRID = 48
    /** More real time than this is not watched in one go. */
    const val LONGEST_MS = 180_000L
    const val MOST = 96
    private const val LEAST_AREA = 0.04

    /**
     * Where the video is, from [looks] at places far apart in it (small copies of the whole screen): what differs between
     * nearly all of them, as one box of a [w] x [h] screen. Null when nothing does.
     */
    fun areaOf(looks: List<Bitmap>, w: Int, h: Int): Rect? {
        val a = looks.firstOrNull() ?: return null
        val rows = (GRID.toLong() * a.height / maxOf(1, a.width)).toInt().coerceIn(8, 120)
        val pairs = looks.zipWithNext().mapNotNull { (x, y) -> VScreenActivity.cells(x, y, GRID, rows) }.filter { c -> c.any { it } }
        if (pairs.isEmpty()) return null
        val often = BooleanArray(GRID * rows) { i -> pairs.count { it[i] } * 5 >= pairs.size * 2 }
        val box = VScreenActivity.boxes(often, GRID, rows, w, h).maxByOrNull { it.width().toLong() * it.height() } ?: return null
        val share = box.width().toDouble() * box.height() / (w.toDouble() * h)
        if (share < LEAST_AREA) return null
        if (share > 0.85) return Rect(0, 0, w, h)
        // A part at its side may have stood still: a video as wide as that goes from edge to edge.
        if (box.width() >= w * 3 / 5) { if (box.left < w / 4) box.left = 0; if (box.right > w - w / 4) box.right = w }
        return box
    }

    /** Evenly [n] of [all], the first and last among them. */
    fun <T> thin(all: List<T>, n: Int): List<T> = if (all.size <= n) all else if (n <= 1) all.take(1) else (0 until n).map { all[(it.toLong() * (all.size - 1) / (n - 1)).toInt()] }

    /** The middles of [n] equal parts of [length]: what each shows stands for its part. */
    fun points(length: Long, n: Int): List<Long> = (0 until n).map { length * (2 * it + 1) / (2 * n) }

    /** Where the words under the picture are: its lower part, more of it when it is upright. */
    fun strip(area: Rect): Rect = Rect(area.left, area.bottom - (area.height() * if (area.height() > area.width()) 0.45 else 0.34).toInt(), area.right, area.bottom)
}

private class Shot(var at: Long, val bmp: Bitmap, val words: Future<List<String>>?)

/** `video`, `video 1:20-1:40`, `video 20s`, `video seek 1:20`, `video play|pause`. */
internal fun VScreenOffloadHandler.videoCmd(sid: String?, args: OffloadArgs): NativeOffloadResult {
    val s = sid ?: throw ActionError("NO_SESSION", tr(S.vscreen_act_no_session_header_x_vscreen))
    val p = args.positional
    val op = p.firstOrNull()?.lowercase()
    val detail = Detail.of(args)
    val count = args.getInt("count")?.let { bounded("count", it, 1, Film.MOST) }
    val every = args.get("every")?.let { boundedMs("every", parseDuration(it, 0L), 100L, 600_000L) }
    val speed = args.get("speed")?.let { it.lowercase().trimEnd('x').toFloatOrNull()?.takeIf { v -> v in 0.25f..4f } ?: throw ActionError("INVALID_ARGS", tr(S.vscreen_video_speed, it)) }
    val to = p.getOrNull(1)?.let { VideoTimes.parse(it) }
    val stretch = op?.let { VideoTimes.stretch(p.joinToString("")) }
    val length = if (stretch == null) op?.let { VideoTimes.parse(it) } else null
    if (op != null && op !in setOf("seek", "play", "pause") && stretch == null && length == null || op == "seek" && to == null)
        throw ActionError("INVALID_ARGS", tr(S.vscreen_video_write))
    if (stretch != null && stretch.second <= stretch.first) throw ActionError("INVALID_ARGS", tr(S.vscreen_frames_to_must_be_later_than))
    BackgroundOperation.requireNotParked(s)
    return BackgroundOperation.agentAction(s, null, isRead = false, describe = tr(S.vscreen_video_watching)) { d ->
        val app = VScreenShell.topPackage(d.displayId) ?: throw ActionError("NO_APP", tr(S.vscreen_video_no_player))
        Guard.require(Guard.Act.INPUT, app)
        VScreenPerception.ensure(d)
        val deck = Deck(d, app, Call.current())
        val run = Watching(this, s, d, deck, detail)
        VScreenPerception.setOcrPaused(d.displayId, true)
        try {
            when {
                op == "play" || op == "pause" -> {
                    deck.now() ?: throw ActionError("NO_PLAYER", tr(S.vscreen_video_no_player))
                    if (op == "play") deck.play(run.known()) else if (!deck.pause(run.known())) throw ActionError("NO_PLAYER", tr(S.vscreen_video_cannot_pause))
                    deck.nap(300); text(run.state())
                }
                op == "seek" -> run.seek(to!!)
                op == null -> run.overview(count ?: 12)
                else -> run.watch(stretch?.first, stretch?.second ?: length!!, every, count, speed)
            }
        } catch (t: Throwable) { deck.abandon(); throw t }
        finally { deck.letGo(); run.close(); VScreenPerception.setOcrPaused(d.displayId, false) }
    }
}

/** One `video` command at work. */
private class Watching(val h: VScreenOffloadHandler, val sid: String, val d: VScreenDisplay, val deck: Deck, val detail: Detail) {
    private val page = runCatching { VScreenShell.topActivity(d.displayId) }.getOrNull()
    private val reader = Executors.newSingleThreadExecutor { r -> Thread(r, "vscreen-video-words").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private val call = Call.current()
    private val buttons by lazy { deck.controls() }
    fun close() { reader.shutdownNow() }

    fun state(): String = deck.now()?.let { n ->
        val name = n.title.trim().takeIf { it.isNotEmpty() }?.let { "“" + ScreenText.clean(it, 60) + "” · " }.orEmpty()
        val at = VideoTimes.said(n.atMs) + if (n.lengthMs > 0L) " / " + VideoTimes.said(n.lengthMs) else ""
        name + at + " · " + tr(if (n.playing || n.loading) S.vscreen_video_playing else S.vscreen_video_paused)
    } ?: tr(S.vscreen_video_no_controls)

    /** Wait for the picture of [at]: the player has got there and something is drawn. Where it is instead, when it has not. */
    private fun arrive(at: Long, before: Bitmap?): Long {
        val t0 = SystemClock.elapsedRealtime()
        d.boost(8_000L)
        deck.nap(250)
        while (SystemClock.elapsedRealtime() - t0 < 6_000L) {
            val n = deck.now()
            val there = n == null || !n.loading && Math.abs(n.atMs - at) < 5_000L
            val f = d.latestFrame()
            if (there && f != null && !VScreenActivity.uniform(f)) {
                val small = VScreenPerception.small(f)
                val changed = before == null || Change.ratio(before, small) >= Change.CHANGED
                small.recycle()
                if (changed || SystemClock.elapsedRealtime() - t0 > 2_000L) { deck.nap(200); return at }
            }
            // Asking the player, or its page, costs more than looking at the picture.
            deck.nap(if (SystemClock.elapsedRealtime() - t0 < 1_500L) 100 else 300)
        }
        return deck.now()?.atMs?.takeIf { deck.bySession && Math.abs(it - at) >= 5_000L } ?: at
    }

    private fun frame(): Bitmap {
        if (VScreenPerception.secureShown(d.displayId)) throw ActionError("NO_FRAME", tr(S.vscreen_report_the_page_forbids_screenshots).trim())
        return d.latestFrame() ?: throw ActionError("NO_FRAME", tr(S.field_unavailable))
    }

    private fun cut(f: Bitmap, area: Rect, side: Int): Bitmap {
        val r = Rect(area).apply { if (!intersect(0, 0, f.width, f.height)) set(0, 0, f.width, f.height) }
        val k = minOf(1f, side.toFloat() / maxOf(r.width(), r.height()))
        val b = Bitmap.createBitmap(f, r.left, r.top, r.width(), r.height(), Matrix().apply { setScale(k, k) }, true)
        return if (b === f) f.copy(Bitmap.Config.ARGB_8888, false) else b
    }

    private fun words(f: Bitmap, area: Rect): Future<List<String>>? {
        if (reader.isShutdown) return null
        val part = cut(f, area, maxOf(area.width(), area.height()))
        return reader.submit(Callable {
            try { VScreenPerception.joinSplit(VScreenOcr.readCrop(part, Rect(0, 0, part.width, part.height)).filter { !VScreenOcr.isJunk(it) }).map { ScreenText.clean(it, 80).trim() }.filter { w -> VScreenOcr.norm(w).length >= 2 && !VideoTimes.clockOnly(w) && buttons.none { VScreenOcr.norm(it) == VScreenOcr.norm(w) } } }
            finally { part.recycle() }
        })
    }
    private fun Future<List<String>>?.now(): List<String> = this?.let { runCatching { it.get(20, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull() }.orEmpty()

    fun known(): Rect? = found?.takeIf { it.generation == d.generation && it.page == page && it.w == d.width && it.h == d.height }?.area
    private fun keep(area: Rect) { found = Found(d.generation, page, d.width, d.height, area) }

    fun seek(to: Long): NativeOffloadResult {
        deck.now() ?: throw ActionError("NO_PLAYER", tr(S.vscreen_video_no_player))
        val before = d.latestFrame()?.let { VScreenPerception.small(it) }
        try { deck.seek(to, known()); arrive(to, before) } finally { before?.recycle() }
        val f = frame()
        val area = known() ?: Rect(0, 0, d.width, d.height)
        val pic = cut(f, area, detail.nowSide)
        val ref = h.savePic(sid, pic, "video", detail.use); pic.recycle()
        return text(state() + "\n" + (ref ?: tr(S.vscreen_frames_not_saved)))
    }

    /** The whole piece in [n] jumps: how long it is and what each part shows. */
    fun overview(n: Int): NativeOffloadResult {
        val t0 = SystemClock.elapsedRealtime()
        val start = deck.now() ?: throw ActionError("NO_PLAYER", tr(S.vscreen_video_no_player))
        if (start.lengthMs <= 0L) throw ActionError("NO_PLAYER", tr(S.vscreen_video_no_length))
        val points = Film.points(start.lengthMs, n)
        val looks = ArrayList<Bitmap>(); val waiting = ArrayList<Pair<Long, Bitmap>>(); val shots = ArrayList<Shot>()
        var area: Rect? = null
        fun take(at: Long, f: Bitmap, a: Rect) {
            // Each one waiting to be read is a whole picture.
            if (shots.count { it.words?.isDone == false } >= WAITING) shots.first { it.words?.isDone == false }.words.now()
            shots += Shot(at, cut(f, a, detail.cellSide), words(f, a))
        }
        deck.play(known())
        try {
            for ((i, point) in points.withIndex()) {
                deck.seek(point, area ?: known())
                val at = arrive(point, looks.lastOrNull())
                val f = frame()
                looks += VScreenPerception.small(f)
                // The first few looks tell where the video is; until then they are kept whole.
                if (area == null && i < 2 && points.size > 2) { waiting += at to f; continue }
                val a = area ?: (Film.areaOf(looks, d.width, d.height) ?: known() ?: Rect(0, 0, d.width, d.height)).also { area = it }
                waiting.forEach { (t, b) -> take(t, b, a) }; waiting.clear()
                take(at, f, a)
            }
            val a = area ?: Rect(0, 0, d.width, d.height)
            waiting.forEach { (t, b) -> take(t, b, a) }
            keep(a)
            // Taken while the player was still loading: there again, now that it has that piece.
            for (i in shots.indices) if (shots[i].words.now().any(VideoTimes::loading)) {
                val at = shots[i].at
                deck.seek(at, a); arrive(at, null); deck.nap(800)
                shots[i].bmp.recycle()
                shots[i] = frame().let { Shot(at, cut(it, a, detail.cellSide), words(it, a)) }
            }
        } finally { looks.forEach { it.recycle() } }
        runCatching { deck.seek(start.atMs, area) }
        val paused = deck.pause(area)
        val told = Subtitles.of(shots.map { it.at to it.words.now() })
        val blank = shots.all { VScreenActivity.uniform(it.bmp) }
        val sb = StringBuilder(tr(S.vscreen_video_overview, state(), VideoTimes.said(start.lengthMs), shots.size, VideoTimes.said(start.lengthMs / n))).append('\n')
        val data = JSONArray()
        sheet(shots, sb) { k, shot, ref ->
            val said = shot.words.now().filter { w -> !Subtitles.noise(w) && told.always.none { Subtitles.same(it, w) } }
            val part = VideoTimes.said(start.lengthMs * k / n) + "–" + VideoTimes.said(start.lengthMs * (k + 1) / n) + if (shot.at == points[k]) "" else " " + tr(S.vscreen_video_not_there, VideoTimes.said(shot.at))
            sb.append("  ${k + 1}  $part").append(said.joinToString(" / ").take(160).let { if (it.isEmpty()) "" else "  $it" }).append('\n')
            data.put(JSONObject().put("n", k + 1).put("at_ms", shot.at).put("words", JSONArray(said)).put("image", ref ?: JSONObject.NULL))
        }
        always(told, sb)
        if (blank) sb.append(tr(S.vscreen_video_blank)).append('\n')
        sb.append(tr(S.vscreen_video_next_overview)).append(if (paused) "" else "\n" + tr(S.vscreen_video_still_playing))
        AppLogger.info("Video", "overview $n of ${start.lengthMs / 1000}s by ${if (deck.bySession) "session" else "bar"} in ${SystemClock.elapsedRealtime() - t0} ms, area $area")
        return NativeOffloadResult(0, sb.toString() + "\n", null, JSONObject().put("length_ms", start.lengthMs).put("frames", data))
    }

    /** From [from] (null: from here) to [end] (then: for so long), played and looked at all the way. */
    fun watch(from: Long?, end: Long, every: Long?, count: Int?, asked: Float?): NativeOffloadResult {
        val t0 = SystemClock.elapsedRealtime()
        val first = deck.now()
        if (from != null && first == null) throw ActionError("NO_PLAYER", tr(S.vscreen_video_no_player))
        val length = first?.lengthMs ?: 0L
        if (from != null && length in 1..from) throw ActionError("INVALID_ARGS", tr(S.vscreen_video_past_the_end, VideoTimes.said(length)))
        var area = known()
        if (from != null) {
            // Where the picture is, from three looks at places of its own.
            val looks = ArrayList<Bitmap>()
            fun go(at: Long) { deck.seek(at, area); arrive(at, looks.lastOrNull()); looks += VScreenPerception.small(frame()) }
            deck.play(known())
            try {
                if (area == null) { go((end + from) / 2); go(end.coerceAtMost((length - 1_000L).coerceAtLeast(from))) }
                go(from)
                if (area == null) area = Film.areaOf(looks, d.width, d.height)?.also { keep(it) }
            } finally { looks.forEach { it.recycle() } }
        } else if (area == null) {
            if (first != null) deck.play(known())
            d.boost(3_000L)
            val looks = ArrayList<Bitmap>()
            try { repeat(6) { looks += VScreenPerception.small(frame()); deck.nap(250) }; area = Film.areaOf(looks, d.width, d.height) } finally { looks.forEach { it.recycle() } }
        } else if (first != null) deck.play(known())
        val a = area ?: Rect(0, 0, d.width, d.height)
        val begin = from ?: first?.atMs ?: 0L
        val last = (if (from != null) end else begin + end).let { if (length > 0L) minOf(it, length) else it }
        val span = last - begin

        // How fast: what the caller says, else twice as fast where it is long and nothing was asked about its frames.
        val want = if (first == null) 1f else asked ?: if (every == null && span >= 30_000L) 2f else 1f
        var rate = 1f; var byHand = false
        if (want != (first?.speed?.takeIf { it > 0f } ?: 1f)) {
            if (deck.speed(want)) rate = want
            else if (want > 1f) { deck.hold(a.left + a.width() * 4 / 5, a.centerY()); rate = 2f; byHand = true }
        }
        // A finger speeds it up only once it counts as a long press, and seldom quite by two.
        val limit = minOf(Film.LONGEST_MS, if (byHand) (span / rate * 1.08f).toLong() + 700L else (span / rate).toLong())
        // A session tells the time all along, but goes on counting at the old pace under a finger.
        val asks = first != null && deck.bySession && !byHand
        val patience = if (asks) minOf(Film.LONGEST_MS, limit * 3 / 2 + 10_000L) else limit
        val most = count ?: if (every != null) Film.MOST else 24
        // No closer than what the reply can hold: the pictures in between would only fill the memory.
        val gap = (every ?: 200L).coerceAtLeast(span / most)
        val strip = Film.strip(a)
        val shots = ArrayList<Shot>(); val reads = ArrayList<Pair<Long, Future<List<String>>>>()
        val began = SystemClock.elapsedRealtime()
        val clock = PlayClock(begin, rate, began)
        fun here() = clock.here(SystemClock.elapsedRealtime())
        var seen = -1L; var due = 0L; var readAt = -1_000L; var heldAt = 0L; var askedAt = 0L; var toldAt = 0L; var kept: Bitmap? = null; var stillSince = began; var dropped = 0
        d.boost(patience + 3_000L)
        try {
            while (true) {
                checkInterrupts(d, call)
                val at = here()
                val real = SystemClock.elapsedRealtime() - began
                if (real >= patience || asks && at >= span) break
                if (asks && real - toldAt >= 1_000L) {
                    toldAt = real
                    val n = deck.now()
                    if (n != null && !clock.told(SystemClock.elapsedRealtime(), n.atMs, n.playing, n.speed)) break
                }
                if (real - askedAt >= 2_000L) {
                    askedAt = real
                    val top = VScreenShell.topPackage(d.displayId)
                    if (top != deck.app) { Guard.require(Guard.Act.READ, top); break }
                }
                val now = d.latestWithVersion()
                if (now != null && (now.second != seen || every != null && at >= due)) {
                    if (now.second != seen) stillSince = SystemClock.elapsedRealtime()
                    seen = now.second
                    // Most frames are looked at only, and for that a tiny copy will do; at a fixed rate not even that.
                    val tiny = if (every == null) cut(now.first, a, 64) else null
                    // Asked for a rate: every tick. Else a new scene at once, and one in a while of a long one.
                    val scene = every == null && shots.size < (most * 3).coerceAtMost(120) && at - (due - gap) >= gap / 3 && kept?.let { Change.ratio(it, tiny!!) >= Change.PAGE_OVER_MOTION } ?: true
                    if (at >= due || scene) {
                        shots += Shot(at, cut(now.first, a, detail.cellSide), null)
                        due = if (every != null) maxOf(due + gap, at - gap / 2) else at + gap
                        kept?.recycle(); kept = tiny
                    } else tiny?.recycle()
                    if (real - readAt >= READ_EVERY_MS) {
                        readAt = real
                        if (reads.count { !it.second.isDone } < WAITING) words(now.first, strip)?.let { reads += at to it } else dropped++
                    }
                }
                if (byHand && real - heldAt >= 5_000L) { heldAt = real; deck.stillHeld() }
                // The end of the piece, or a pause of its own.
                if (first != null && SystemClock.elapsedRealtime() - stillSince > 8_000L) break
                d.awaitNewFrame(seen, if (every != null) (((due - at) / rate).toLong()).coerceIn(5L, 50L) else 50L)
            }
        } finally { kept?.recycle(); deck.letGo() }
        val watched = here()
        if (shots.isEmpty()) throw ActionError("NO_FRAME", tr(S.field_unavailable))
        // A finger on the picture plays it faster, but how much faster is the app's own: the player's clock tells.
        var guessed = false
        if (byHand) {
            val off = SystemClock.elapsedRealtime()
            // It went on at its own pace until the clock could be read.
            val real = deck.shown(a)?.let { it - begin - (SystemClock.elapsedRealtime() - off) }?.takeIf { it > 0L }
            // Its session still counts at the old pace; a jump to where it is puts that right.
            val k = real?.let { it.toDouble() / watched }?.takeIf { it in 0.3..2.5 }
            runCatching { deck.seek(begin + (if (k != null) real else watched), a) }
            if (k == null) guessed = true else {
                shots.forEach { it.at = (it.at * k).toLong() }
                for (i in reads.indices) reads[i] = (reads[i].first * k).toLong() to reads[i].second
                rate *= k.toFloat()
            }
        }
        deck.speedBack()
        val covered = if (byHand && !guessed) (watched / 2f * rate).toLong() else watched
        val paused = first != null && deck.pause(area)
        val told = Subtitles.of(reads.map { it.first to it.second.now() })
        val chosen = Film.thin(shots, most).also { c -> shots.forEach { if (it !in c) it.bmp.recycle() } }

        val blank = chosen.all { VScreenActivity.uniform(it.bmp) }
        val sb = StringBuilder()
        if (first != null) sb.append(tr(S.vscreen_video_watched, VideoTimes.said(begin), VideoTimes.said(begin + covered), "%.1f".format(java.util.Locale.ROOT, rate).removeSuffix(".0"), chosen.size))
        else sb.append(tr(S.vscreen_video_filmed, VideoTimes.fine(covered), chosen.size))
        sb.append('\n')
        if (guessed) sb.append(tr(S.vscreen_video_times_guessed)).append('\n')
        val data = JSONArray(); val times = ArrayList<String>()
        val fine = gap < 1_000L || first == null
        fun say(at: Long) = (begin + at).let { if (fine) VideoTimes.fine(it) else VideoTimes.said(it) }
        sheet(chosen, sb, ::say) { k, shot, ref ->
            times += "${k + 1} ${say(shot.at)}"
            data.put(JSONObject().put("n", k + 1).put("at_ms", begin + shot.at).put("image", ref ?: JSONObject.NULL))
        }
        sb.append(times.joinToString(" · ")).append('\n')
        if (told.said.isNotEmpty()) {
            sb.append(tr(S.vscreen_video_words)).append('\n')
            var left = MAX_WORDS
            for (l in told.said) {
                val line = "  ${VideoTimes.said(begin + l.from)}  ${l.text}"
                left -= line.length
                if (left < 0) { sb.append("  ").append(tr(S.vscreen_video_words_cut, VideoTimes.said(begin + l.from))).append('\n'); break }
                sb.append(line).append('\n')
            }
        } else sb.append(tr(S.vscreen_video_no_words)).append('\n')
        always(told, sb)
        if (blank) sb.append(tr(S.vscreen_video_blank)).append('\n')
        if (begin + covered < last - 2_000L) sb.append(tr(S.vscreen_video_stopped_early, VideoTimes.said(begin + covered), VideoTimes.said(last))).append('\n')
        if (first != null) sb.append(if (paused) state() else tr(S.vscreen_video_still_playing))
        AppLogger.info("Video", "watched $span ms at $rate${if (byHand) " held" else ""} in ${SystemClock.elapsedRealtime() - t0} ms: ${shots.size} frames, ${reads.size} readings, $dropped left out, area $a")
        return NativeOffloadResult(0, sb.toString().trimEnd() + "\n", null, JSONObject().put("from_ms", begin).put("to_ms", begin + covered).put("speed", rate.toDouble()).put("frames", data)
            .put("words", JSONArray(told.said.map { JSONObject().put("at_ms", begin + it.from).put("text", it.text) })))
    }

    private fun always(told: Subtitles.Told, sb: StringBuilder) { if (told.always.isNotEmpty()) sb.append(tr(S.vscreen_video_always, told.always.take(6).joinToString(" / ") { it.take(40) })).append('\n') }

    private fun sheet(shots: List<Shot>, sb: StringBuilder, say: (Long) -> String = VideoTimes::said, line: (Int, Shot, String?) -> Unit) {
        val wide = shots.first().bmp.let { it.width > it.height }
        val big = detail == Detail.HIGH
        val per = if (big) 6 else 12
        val cols = if (wide) (if (big) 2 else 3) else (if (big) 3 else 4)
        val (pages, made) = h.sheets(sid, shots.map { Cell(it.at, it.bmp, "", emptyList(), emptyList(), say(it.at)) }, per, cols, detail, 1, 1, 0L, false, 1, sb) { n, _, ref -> line(n - 1, shots[n - 1], ref) }
        if (made < pages) sb.append(tr(S.vscreen_video_too_many)).append('\n')
    }

    private companion object {
        const val READ_EVERY_MS = 400L
        /** Pictures waiting to be read at one time. */
        const val WAITING = 3
        const val MAX_WORDS = 6_000
    }
}
