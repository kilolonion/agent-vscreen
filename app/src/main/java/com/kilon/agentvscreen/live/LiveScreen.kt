package com.kilon.agentvscreen.live

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.Guard
import com.kilon.agentvscreen.core.VScreenDisplay
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.ThermalGuard
import com.kilon.agentvscreen.host.quiet
import java.nio.ByteBuffer
import java.util.TreeMap
import kotlin.math.abs

/**
 * What the screen was when a picture of it was sent: [width] x [height] of the picture itself, the size of the screen
 * it shows, and who controlled it. A command names the picture it was decided on, so these say whether it still fits.
 */
data class LivePicture(
    val width: Int, val height: Int, val screenWidth: Int, val screenHeight: Int, val epoch: Long, val generation: Long,
    val content: Luma? = null,
    /** Not the screen: what stood in for it while the model was not to see it. */
    val covered: Boolean = false,
) {
    /** Whether [later] shows the same thing at this place; also when one of them cannot tell. */
    internal fun same(later: LivePicture, x: Int, y: Int): Boolean = content?.let { c -> later.content?.let { !c.moved(it, x, y, this) } } ?: true
}

/**
 * The brightness and the detail of every 8 x 8 video pixels, before the pointer and marks. Detail tells one line of text
 * from another, where brightness alone hardly differs. Re-encoding a still never copies or dates it anew.
 */
class Luma private constructor(val at: Long, private val w: Int, private val h: Int, private val mean: ByteArray, private val detail: ByteArray) {
    companion object {
        private const val GRID = 8
        /** Every second pixel is looked at. The limits below were measured with this step and hold for no other. */
        private const val STEP = 2
        private const val RADIUS = 4
        private const val BRIGHTNESS = 50
        private const val DETAIL = 14
        /** And a fifth of what was there: a tint takes its part of the contrast of bold text too. */
        private const val DETAIL_SHARE = 5
        private const val CHANGED_PERCENT = 12

        internal fun sample(src: ByteBuffer, stride: Int, width: Int, height: Int, at: Long): Luma {
            val w = (width + GRID - 1) / GRID
            val h = (height + GRID - 1) / GRID
            val mean = ByteArray(w * h)
            val detail = ByteArray(w * h)
            val from = src.duplicate()
            val lines = Array(GRID / STEP) { ByteArray(width) }
            for (row in 0 until h) {
                var n = 0
                for (y in row * GRID until minOf(height, (row + 1) * GRID) step STEP) { from.position(y * stride); from.get(lines[n++]) }
                for (col in 0 until w) {
                    val left = col * GRID
                    val right = minOf(width, left + GRID)
                    var sum = 0; var count = 0
                    for (l in 0 until n) { val line = lines[l]; var x = left; while (x < right) { sum += line[x].toInt() and 255; count++; x += STEP } }
                    val m = (sum + count / 2) / count
                    var off = 0
                    for (l in 0 until n) { val line = lines[l]; var x = left; while (x < right) { off += abs((line[x].toInt() and 255) - m); x += STEP } }
                    mean[row * w + col] = m.toByte()
                    detail[row * w + col] = (off / count).toByte()
                }
            }
            return Luma(at, w, h, mean, detail)
        }
    }

    /** Whether something else is at this place now. A blinking caret or the usual tint of a pressed row is not. */
    internal fun moved(other: Luma, screenX: Int, screenY: Int, p: LivePicture): Boolean {
        if (this === other || w != other.w || h != other.h) return false
        fun apart(a: ByteArray, b: ByteArray, i: Int, least: Int, share: Int): Boolean {
            val one = a[i].toInt() and 255; val two = b[i].toInt() and 255
            return abs(one - two).let { it >= least && it * share >= maxOf(one, two) }
        }
        val x = screenX * w / p.screenWidth
        val y = screenY * h / p.screenHeight
        var total = 0; var different = 0
        for (row in maxOf(0, y - RADIUS)..minOf(h - 1, y + RADIUS)) {
            for (col in maxOf(0, x - RADIUS)..minOf(w - 1, x + RADIUS)) {
                val i = row * w + col
                if (apart(mean, other.mean, i, BRIGHTNESS, 255) || apart(detail, other.detail, i, DETAIL, DETAIL_SHARE)) different++
                total++
            }
        }
        return different * 100 >= total * CHANGED_PERCENT && total > 0
    }
}

/**
 * The background screen as a video source for a realtime vendor. It follows the screen through rebuilds, caps the rate,
 * and keeps the books: which picture was sent under which stamp ([book]), so that a command that comes back with that
 * stamp can be checked against the screen as it is now ([find], [current]).
 */
class LiveScreen : AutoCloseable {
    /** The vendor's side: encode and send. Both draw [over] on top: the model has to see its own marks and pointer. */
    interface Sink {
        /** A new frame, on the frame thread; [rgba] is only valid until this returns. [turn]: clockwise degrees that make it upright. */
        fun frame(rgba: ByteBuffer, width: Int, height: Int, rowStride: Int, turn: Int, picture: LivePicture, at: Long)
        /** The screen has not changed: send the last picture once more, as of now. */
        fun again()
        /** The last picture shows a screen that is gone, or none at all ([cover]). */
        fun forget()
        /** The model may not see the screen now: a plain picture that says why ([words]), in place of [picture]. */
        fun cover(picture: LivePicture, words: String)
    }

    companion object {
        const val MAX_FPS = 20
        private const val WARM_FPS = 10
        /**
         * A still screen is sent again this often. The model waits for a picture taken after what it did; when that
         * changed nothing (or not yet), this is the picture it waits for, so right after a step they come faster.
         */
        private const val STILL_MS = 250L
        private const val EAGER_MS = 100L
        private const val EAGER_FOR_MS = 1_500L
        private const val TICK_MS = 50L
        /** About half a minute of pictures at the full rate. */
        private const val KEEP = 600
        /** How often the app in front is looked up, when the user has closed one to background operation. */
        private const val LOOK_MS = 200L
        /** An app that closes is still on the picture while it goes. */
        private const val LEAVING_MS = 600L
        private const val USER_HAS_IT = "The user has taken over this screen. Wait until it is shown again."
        /** A page change passes over an empty picture; one that stays this long is told. */
        internal const val BLANK_MS = 1_000L
        private const val NOTHING = "There is no picture of this screen now: the page does not allow screenshots, or no app is open. " +
            "If this stays, press Escape or go home, or tell the user."
        private const val APP_CLOSED = "The user does not let you see this app. Go home or press Escape."

        internal fun gapMs(warm: Boolean): Long = 1000L / if (warm) WARM_FPS else MAX_FPS

        /** Whether the still screen is due again. [stepAgoMs]: since the last thing done on it. */
        internal fun stillDue(sinceSentMs: Long, stepAgoMs: Long, changedOver: Boolean, warm: Boolean): Boolean = when {
            changedOver -> sinceSentMs >= gapMs(warm)
            stepAgoMs < EAGER_FOR_MS && !warm -> sinceSentMs >= EAGER_MS
            else -> sinceSentMs >= if (warm) 2 * STILL_MS else STILL_MS
        }
    }

    /** What is drawn over the screen in the pictures sent. */
    class Over(val marks: List<LiveMark> = emptyList(), val pointer: Live.Pointer? = null) { val empty: Boolean get() = marks.isEmpty() && pointer == null }
    @Volatile var over = Over()
        set(v) { field = v; changedOver = true }
    @Volatile private var changedOver = false
    @Volatile private var steppedAt = 0L

    /** Something was just done on the screen: the model is waiting for what it looks like now. */
    fun stepped() { steppedAt = Clock.monoMs() }

    @Volatile private var sink: Sink? = null
    @Volatile private var closed = false
    @Volatile private var lastSentMs = 0L
    private var lastTakenNs = -1L
    @Volatile private var tapped: VScreenDisplay? = null
    /** What the phone sees now, even while the encoder is still working on it. */
    @Volatile internal var latest: LivePicture? = null
    private val thread = HandlerThread("vscreen-live-video").apply { start() }
    private val h = Handler(thread.looper)

    private val books = TreeMap<Long, LivePicture>()
    /** When the last picture left the phone. */
    @Volatile internal var bookedAt = 0L; private set
    /** How many pictures left the phone. */
    @Volatile var sent = 0; private set
    private val booked = Object()

    /** Send to [to] from now on; again with another one after a reconnect. */
    fun start(to: Sink) {
        sink = to
        h.removeCallbacks(tick)
        h.post {
            if (closed) return@post
            lastTakenNs = -1L
            bare = true
            tapped?.let { d -> cover?.let { to.cover(picture(d).copy(covered = true), it) }; d.requestFreshFrame() }
            tick.run()
        }
    }

    /** The sink has no picture of this screen yet. A screen that stands still draws none by itself: it starts with the one we have. */
    @Volatile private var bare = true
    private fun seed(d: VScreenDisplay) {
        val at = d.latestCaptureAtMs
        val p = picture(d)
        val f = d.latestFrame()?.takeIf { !it.isRecycled && it.config == Bitmap.Config.ARGB_8888 } ?: return
        val rgba = ByteBuffer.allocateDirect(f.rowBytes * f.height)
        f.copyPixelsToBuffer(rgba)
        rgba.rewind()
        if (!bare || d.latestCaptureAtMs != at) return
        bare = false
        lastSentMs = Clock.monoMs()
        sink?.frame(rgba, f.width, f.height, f.rowBytes, 0, p, at)
    }

    /**
     * Why the model may not see [d] now; null: it may. An agent's `look` is refused while the user has the screen and in an
     * app they closed to background operation. A stream goes on by itself, so there it is covered.
     */
    private fun hidden(d: VScreenDisplay): String? {
        if (userHasIt()) return USER_HAS_IT
        if (VScreenStore.rules.value.none { it.value == VScreenStore.Rule.BLOCK }) return null
        val now = Clock.monoMs()
        if (now - lookedAt >= LOOK_MS) {
            lookedAt = now
            if (Guard.check(Guard.Act.READ, VScreenShell.topPackage(d.displayId), Live.SESSION) is Guard.Verdict.Deny) closedAt = now
        }
        return if (now - closedAt < LEAVING_MS) APP_CLOSED else null
    }
    private fun userHasIt() = BackgroundOperation.state.value.takeoverSessionId != null || com.kilon.agentvscreen.core.VScreenOwnership.blocking(Live.SESSION) != null
    /** Why there is nothing to send of [d] although the model may see it; null: there is, or it is only just gone. */
    private fun blank(d: VScreenDisplay): String? {
        if (d.needsUsableRecovery()) d.revive() else if (!d.emptied) { seenAgain(); return null }
        val now = Clock.monoMs()
        if (blankAt < 0) { blankAt = now; blanks++ }
        return if (now - blankAt < BLANK_MS) null else NOTHING
    }
    private fun seenAgain() {
        if (blankAt < 0) return
        val ms = Clock.monoMs() - blankAt
        blankAt = -1L
        blankMost = maxOf(blankMost, ms)
        if (ms >= BLANK_MS) AppLogger.info("Live", "the picture is back after $ms ms")
    }
    @Volatile private var blankAt = -1L
    @Volatile private var blankMost = 0L
    @Volatile private var blanks = 0
    /** For the log: how often the screen gave no picture, and the longest time (ms). */
    internal val blankFacts get() = "$blanks/${maxOf(blankMost, blankAt.let { if (it < 0) 0L else Clock.monoMs() - it })}"
    private var lookedAt = -LOOK_MS
    private var closedAt = -LEAVING_MS
    /** What [hidden] said last. */
    @Volatile private var cover: String? = null

    /** The pump can defer a frame to respect the rate limit. Keep its original control identity too. */
    private var deferred: Pair<Long, LivePicture>? = null
    private fun tap(d: VScreenDisplay) = VScreenDisplay.FrameTap { rgba, w, ht, stride, turn, stampNs, last ->
        val s = sink ?: return@FrameTap 0L
        if (closed || stampNs == lastTakenNs || d !== tapped || BackgroundOperation.state.value.ownerSessionId != Live.SESSION) return@FrameTap 0L
        if (cover != null || userHasIt()) { deferred = null; return@FrameTap 0L }
        val now = Clock.monoMs()
        // The frame the screen settles on always goes, whatever the cap: it is the one the model decides on.
        val wait = lastSentMs + gapMs(ThermalGuard.limitedOrFalse()) - now
        if (!last && wait > 0) { deferred = stampNs to picture(d); return@FrameTap wait }
        val p = deferred?.takeIf { it.first == stampNs }?.second ?: picture(d)
        deferred = null
        lastTakenNs = stampNs
        lastSentMs = now
        changedOver = false
        bare = false
        s.frame(rgba, w, ht, stride, turn, p, d.lastFrameAtMs)
        0L
    }

    private val tick = object : Runnable {
        override fun run() {
            if (closed) return
            try {
                val d = BackgroundOperation.currentDisplay()?.takeIf { BackgroundOperation.state.value.ownerSessionId == Live.SESSION }
                if (d !== tapped) {
                    tapped?.frameTap = null
                    sink?.forget()
                    latest = null
                    deferred = null
                    tapped = d
                    lastTakenNs = -1L
                    bare = true
                    cover = null
                    seenAgain()
                    if (d != null) { shade(d, hidden(d)); d.frameTap = tap(d) }
                    d?.requestFreshFrame()
                } else if (d != null) {
                    shade(d, hidden(d)?.also { blankAt = -1L } ?: blank(d))
                    if (cover == null && d.needsUsableRecovery()) return // only for [BLANK_MS]: a stream that stops leaves the model waiting for good
                    if (bare && cover == null) seed(d)
                    val now = Clock.monoMs()
                    if (stillDue(now - lastSentMs, now - steppedAt, changedOver, ThermalGuard.limitedOrFalse())) {
                        lastSentMs = now
                        changedOver = false
                        sink?.again()
                    }
                }
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                AppLogger.warning("Live", "video tick: ${t.javaClass.simpleName}: ${t.message}")
            } finally { h.postDelayed(this, TICK_MS) }
        }
    }

    /** Cover the screen, or show it again: with a frame taken from now on, never the one that was kept back. */
    private fun shade(d: VScreenDisplay, why: String?) {
        if (why == cover) return
        cover = why
        if (why == null) {
            d.catchUp()
            sink?.forget()
            latest = null
            lastTakenNs = -1L
            bare = true
            d.requestFreshFrame()
            return
        }
        lastSentMs = Clock.monoMs()
        sink?.cover(picture(d).copy(covered = true), why)
    }

    private fun picture(d: VScreenDisplay) = LivePicture(d.width, d.height, d.width, d.height, Control.epoch, d.generation)

    @Volatile internal var exact = 0; private set
    @Volatile internal var neighbour = 0; private set

    /** Keep the original early-clock allowance for ownership, never borrow future pixels to explain a decision. */
    internal fun decision(stamp: Long?): Pair<LivePicture?, LivePicture?> = synchronized(booked) {
        if (stamp == null) return@synchronized books.lastEntry()?.value.let { it to it }
        val identity = seen(books, stamp)
        if (books.containsKey(stamp)) exact++ else if (identity != null) neighbour++
        identity to contentAt(books, stamp)
    }

    internal fun rejected(stamp: Long?, through: Long): Boolean = synchronized(booked) {
        val p = if (stamp == null) books.lastEntry()?.value else contentAt(books, stamp)
        p?.content?.at?.let { it <= through } == true
    }

    /** [p] left the phone under [stamp]. */
    fun book(stamp: Long, p: LivePicture) = synchronized(booked) {
        books[stamp] = p
        sent++
        bookedAt = Clock.monoMs()
        while (books.size > KEEP) books.pollFirstEntry()
        booked.notifyAll()
    }

    /** The picture a command was decided on ([seen]); without a stamp, the last one sent. */
    fun find(stamp: Long?): LivePicture? = synchronized(booked) { if (stamp == null) books.lastEntry()?.value else seen(books, stamp) }

    /** For the log: how far [stamp] is from the last picture sent. */
    fun lag(stamp: Long?): Long? = synchronized(booked) { if (stamp == null || books.isEmpty()) null else books.lastKey() - stamp }

    /** Whether the screen [p] shows is still there, the same way up, under the same control. */
    fun current(p: LivePicture): Boolean {
        val d = BackgroundOperation.currentDisplay() ?: return false
        return BackgroundOperation.state.value.ownerSessionId == Live.SESSION && (p.covered || !d.needsUsableRecovery()) && fits(p, d.width, d.height, d.generation, Control.epoch)
    }

    /** Wait until a picture has been sent since [before] of them had been ([sent]). */
    fun awaitPicture(timeoutMs: Long, before: Int = 0): Boolean = synchronized(booked) {
        val w = Clock.Wait(timeoutMs)
        while (sent <= before && !closed) {
            val left = w.remainingMs(200)
            if (left == 0L) break
            booked.wait(left)
        }
        sent > before
    }

    override fun close() {
        closed = true
        sink = null
        h.removeCallbacks(tick)
        h.post {
            quiet("live-tap") { tapped?.frameTap = null }
            tapped = null
            thread.quitSafely()
        }
        synchronized(booked) { books.clear(); booked.notifyAll() }
        latest = null
        thread.join() // A successor can install its frame tap only after ours is detached.
    }
}

internal fun fits(p: LivePicture, width: Int, height: Int, generation: Long, epoch: Long): Boolean =
    p.epoch == epoch && p.generation == generation && p.screenWidth == width && p.screenHeight == height

/** A service may go by its own clock instead of our stamp: the time a picture was taken, a little before it was encoded. */
private const val EARLY_MS = 250L

internal fun contentAt(books: TreeMap<Long, LivePicture>, stamp: Long): LivePicture? = books.floorEntry(stamp)?.value

/**
 * The picture on show at [stamp]: the one sent under it, or the last before it. A neighbour will do: what is asked of it is
 * only whether the screen it shows is still there, and that does not change from one picture to the next unnoticed. Null
 * when the stamp is older than everything kept.
 */
internal fun <T> seen(books: TreeMap<Long, T>, stamp: Long): T? = (books[stamp] ?: books.floorEntry(stamp + EARLY_MS)?.value)
