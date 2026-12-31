package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

import android.graphics.Bitmap
import android.os.SystemClock
import com.kilon.agentvscreen.host.AppLogger

/**
 * [vscreen] v49: the perception thread keeps LOOKING, it does not judge.
 *
 * While a session works on the background screen, a small thread looks at it whenever a new frame arrives (at most
 * 10 times a second; a static screen wakes it twice a second): every new frame goes to the recording track ([VScreenRecorder]), and about once a second (sooner when the picture
 * changed, or when someone asks) the words on it are read (OCR + the accessibility texts) and kept with the time.
 * That is all: what appeared, what went, what moved is told by the act return from these readings and the track
 * (facts), and what it means is the model's call. There are no event kinds, no progress, no pulses, no background
 * map any more. It stops by itself 5 minutes after the last command.
 */
object VScreenPerception {
    private const val TAG = "VScreenPerception"
    /** The shortest time between two looks, and the longest sleep without a new frame. */
    private const val MIN_GAP_MS = 100L
    private const val HEARTBEAT_MS = 500L
    private const val IDLE_STOP_MS = 300_000L
    private const val MAX_READINGS = 900
    const val BLANK_MS = 1_500L

    /** The words on the screen at one moment (epoch ms), as written there (trimmed), de-duplicated. */
    class Reading(
        val atMs: Long,
        val words: List<String>,
        val boxes: Map<String, android.graphics.Rect> = emptyMap(),
        var hits: Int = 1,
        var lastAtMs: Long = atMs,
    )

    /** 2.0.0-beta5 (5.8 #2/#3): latest OCR result with its frame version and capture epoch ms. */
    internal data class OcrReading(val result: VScreenOcr.Result, val version: Long, val epochMs: Long)

    private class Watcher(val d: VScreenDisplay) {
        @Volatile var running = true
        @Volatile var lastUse = SystemClock.elapsedRealtime()
        val readings = ArrayDeque<Reading>()
        @Volatile var reading: VScreenOcr.Result? = null
        @Volatile var readingAt = 0L            // elapsedRealtime of the frame behind [reading]
        @Volatile var readingEpoch = 0L         // wall-clock epoch ms of the frame behind [reading]
        @Volatile var readingVersion = -1L      // frame version behind [reading]
        @Volatile var readingFrame: Bitmap? = null  // that frame itself (is the picture still the same?); the display's, never recycled here
        @Volatile var forceOcr = false
        @Volatile var ocrRunning = false
        @Volatile var ocrMs = 0L
        @Volatile var ocrEngine: String = VScreenOcr.ENGINE
        @Volatile var blankSince = 0L
        /** 2.0.4-beta6 ([PictureFeed]): accessibility texts on the last reading taken while the picture was flat. */
        @Volatile var a11yWhileBlank = 0
        @Volatile var lastBlankProbeAt = 0L
        @Volatile var blankProbeRunning = false
        /** 2.0.4-beta6: the current stretch of a dead picture feed over a page, null = none. */
        @Volatile var stuck: PictureFeed.Episode? = null
        /** 2.0.4-beta7: the flat picture is a page that forbids screenshots; looked up per episode + top package. */
        @Volatile var secure = false
        /** The [blankSince] the [secure] lookup was made for (0 = none yet). */
        @Volatile var secureFor = 0L
        @Volatile var securePkg: String? = null
        @Volatile var lastReattachOk: Boolean? = null
        @Volatile var lastReattachVersion: Long = -1L
        /** 2.0.3-beta2 (#83): background readings in a row that found the picture changed again (an animated screen). */
        var changeStreak = 0
        /** 1.3: which cells keep moving on their own (video, carousel); fed with every frame. */
        @Volatile var motion: MotionTrack? = null
        var prevTiny: android.graphics.Bitmap? = null
        var stillFedAt = 0L
        /** Is the picture at rest, and is it worth waiting until it is. */
        val pace = ReadingPace()
        @Volatile var need = ReadingPace.Need.PLAIN
        /** When the background reading now running began, if it may be ended for another; and the last action of ours. */
        @Volatile var unaskedAt = 0L
        @Volatile var actedAt = 0L
        val lock = Object()
        var thread: Thread? = null

        /** The track for this grid. A new one starts after the launch that began this watcher: that is known to it too. */
        fun track(rows: Int): MotionTrack = motion?.takeIf { it.rows == rows }
            ?: MotionTrack(VScreenActivity.COLS, rows).also { motion = it; if (actedAt > 0L) it.action(actedAt) }
    }

    private val watchers = HashMap<Int, Watcher>()
    private val ocrPaused = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicInteger>()
    private val ocrPool = java.util.concurrent.Executors.newCachedThreadPool { r ->
        Thread(r, "vscreen-percept-ocr").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    /** 2.0.0-beta4 (4.7): pause/resume starting new background full-screen OCR jobs for [displayId] (ref-counted). */
    fun setOcrPaused(displayId: Int, paused: Boolean) {
        if (paused) {
            ocrPaused.computeIfAbsent(displayId) { java.util.concurrent.atomic.AtomicInteger(0) }.incrementAndGet()
        } else {
            ocrPaused[displayId]?.let { c ->
                val v = c.decrementAndGet()
                if (v <= 0) {
                    c.set(0)
                    ocrPaused.remove(displayId, c)
                }
            }
        }
    }

    /** Whether new background full-screen OCR jobs are paused for [displayId]. */
    fun isOcrPaused(displayId: Int): Boolean = (ocrPaused[displayId]?.get() ?: 0) > 0

    /** Whether a background full-screen OCR job is currently executing for [displayId]. */
    fun isOcrRunning(displayId: Int): Boolean = watcher(displayId)?.ocrRunning == true

    /**
     * Wait up to [timeoutMs] for any in-flight background full-screen OCR (or PP-OCRv6 job) to finish before a
     * latency-sensitive closed-loop gesture touches down. Returns immediately (0ms) when idle.
     */
    fun awaitOcrIdle(displayId: Int, timeoutMs: Long, onTick: () -> Unit = {}) {
        fun active() = isOcrRunning(displayId) || (VScreenPaddleOcr.busy() && VScreenPaddleOcr.busyMs() < 10_000L)
        if (!active()) return
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (active()) {
            onTick()
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0L) break
            val w = watcher(displayId)
            val slice = minOf(50L, left)
            if (w != null) {
                synchronized(w.lock) {
                    if (active()) w.lock.wait(slice)
                }
            } else {
                Thread.sleep(slice)
            }
        }
    }

    /** Start (or keep alive) the watcher for [d]. Cheap to call on every command. */
    fun ensure(d: VScreenDisplay) {
        if (com.kilon.agentvscreen.host.ThermalGuard.limited || (VScreenAwake.screenOff && !BackgroundOperation.needsAwake())) return
        synchronized(watchers) {
            if (d.released) return
            val w = watchers[d.displayId]
            if (w != null && w.running && w.d === d) { w.lastUse = SystemClock.elapsedRealtime(); return }
            w?.running = false
            val nw = Watcher(d)
            watchers[d.displayId] = nw
            nw.thread = Thread {
                try { loop(nw) }
                catch (t: Throwable) { AppLogger.warning(TAG, "loop: ${t.message}") }
                finally {
                    finish(nw)
                    synchronized(watchers) { if (watchers[d.displayId] === nw) watchers.remove(d.displayId) }
                }
            }
                .apply { isDaemon = true; name = "vscreen-perception-${d.displayId}"; priority = Thread.MIN_PRIORITY; start() }
        }
    }

    /** Readings in a row on a changing picture before background reading backs off. */
    internal const val ANIMATED_STREAK = 3
    /** The longest background gap on an animated screen while no command runs. */
    internal const val ANIMATED_MAX_GAP_MS = 8_000L

    /**
     * 2.0.3-beta2 (#83): on a screen that never stops changing (a game, an animation, a video) every background reading
     * found a "new" picture, so reading ran back to back for minutes after the last command. While a command runs the
     * base gap holds; between commands the gap doubles per reading up to [ANIMATED_MAX_GAP_MS]. A command that needs
     * fresh words asks for them ([forceOcr]) and is not slowed.
     */
    internal fun backgroundOcrGap(baseGap: Long, changeStreak: Int, commandRunning: Boolean): Long {
        if (commandRunning || changeStreak < ANIMATED_STREAK) return baseGap
        val doublings = (changeStreak - ANIMATED_STREAK + 1).coerceAtMost(4)
        return maxOf(baseGap, minOf(ANIMATED_MAX_GAP_MS, baseGap shl doublings))
    }

    fun stop(displayId: Int) { synchronized(watchers) { watchers.remove(displayId)?.running = false } }

    private fun watcher(displayId: Int): Watcher? = synchronized(watchers) { watchers[displayId]?.takeIf { it.running } }

    fun running(displayId: Int): Boolean = watcher(displayId) != null

    /**
     * The latest OCR reading of a frame taken at or after [notBefore] (elapsedRealtime); when the latest is older a
     * new one is asked for and awaited up to [waitMs]. null = none new enough (yet).
     */
    internal fun reading(displayId: Int, notBefore: Long, waitMs: Long): VScreenOcr.Result? {
        val w = watcher(displayId) ?: return null
        fun ok() = w.reading != null && w.readingAt >= notBefore
        if (ok()) return w.reading
        w.forceOcr = true
        if (waitMs > 0) {
            val t = SystemClock.elapsedRealtime()
            synchronized(w.lock) { while (w.running && !ok() && SystemClock.elapsedRealtime() - t < waitMs) w.lock.wait(100L) }
        }
        return if (ok()) w.reading else null
    }

    /**
     * 2.0.0-beta5 (5.8 #2/#3): latest OCR reading together with its frame [Watcher.readingVersion] and capture epoch,
     * so callers can distinguish fresh OCR readings from cached polls and anchor rule claimed windows to frame time.
     */
    internal fun readingWithVersion(displayId: Int, notBefore: Long, waitMs: Long): OcrReading? {
        val w = watcher(displayId) ?: return null
        fun pick(): OcrReading? = synchronized(w.lock) {
            val r = w.reading
            if (r != null && w.readingAt >= notBefore) OcrReading(r, w.readingVersion, w.readingEpoch) else null
        }
        pick()?.let { return it }
        w.forceOcr = true
        if (waitMs > 0) {
            val t = SystemClock.elapsedRealtime()
            synchronized(w.lock) {
                while (w.running && (w.reading == null || w.readingAt < notBefore) && SystemClock.elapsedRealtime() - t < waitMs) {
                    w.lock.wait(100L)
                }
            }
        }
        return pick()
    }

    /**
     * v0.5: the latest reading when it was taken of exactly this picture: the same frame [version], or a frame with the
     * same pixels. Null = the words of [frame] are not known yet.
     */
    internal fun readingFor(displayId: Int, frame: Bitmap, version: Long): VScreenOcr.Result? {
        val w = watcher(displayId) ?: return null
        val (r, v, old) = synchronized(w.lock) { Triple(w.reading, w.readingVersion, w.readingFrame) }
        if (r == null || r.error != null) return null
        if (v == version) return r
        if (old == null) return null
        // 1.3: a playing area differs in every frame; outside it the picture is the same, and so are its words.
        // 1.4.0-beta5 (test: collect right after launching another app returned the previous app's words, 3 in
        // 9): when the moving areas cover most of the picture (an animated weather background), "the same
        // outside them" compares almost nothing, and another app's reading passed for this one. Then only the
        // same picture counts.
        val m = mask(displayId)?.takeUnless { it.mostly }
        val keep = if (m == null) emptyList() else still(r.items, m).map { it.box }
        return r.takeIf { Change.identicalBut(frame, old, m?.rectsIn(frame.width, frame.height).orEmpty(), keep) }
    }

    /** Confirm the latest reading is still on screen (e.g. when snapshot reuses it), counting as a consecutive look. */
    internal fun confirmLatest(displayId: Int) {
        val w = watcher(displayId) ?: return
        synchronized(w.lock) {
            w.readings.lastOrNull()?.let {
                it.hits++
                it.lastAtMs = System.currentTimeMillis()
            }
        }
    }

    private fun recordReadingLocked(
        w: Watcher,
        frameEpochMs: Long,
        words: List<String>,
        boxes: Map<String, android.graphics.Rect>,
    ) {
        val last = w.readings.lastOrNull()
        if (last == null || frameEpochMs >= last.atMs) {
            if (last != null && last.words == words) {
                last.hits++
                last.lastAtMs = maxOf(last.lastAtMs, frameEpochMs)
            } else {
                w.readings.addLast(Reading(frameEpochMs, words, boxes))
            }
        } else {
            val idx = w.readings.indexOfFirst { it.atMs > frameEpochMs }
            if (idx > 0 && w.readings[idx - 1].words == words) {
                w.readings[idx - 1].hits++
                w.readings[idx - 1].lastAtMs = maxOf(w.readings[idx - 1].lastAtMs, frameEpochMs)
            } else if (idx >= 0) {
                w.readings.add(idx, Reading(frameEpochMs, words, boxes))
            } else {
                w.readings.addLast(Reading(frameEpochMs, words, boxes))
            }
        }
        while (w.readings.size > MAX_READINGS) w.readings.removeFirst()
    }

    /** v0.5: a reading someone else made of [frame] becomes the watcher's latest (no second OCR of the same picture). */
    internal fun offerReading(
        displayId: Int,
        frame: Bitmap,
        version: Long,
        r: VScreenOcr.Result,
        a11y: List<String>,
        a11yBoxes: Map<String, android.graphics.Rect> = emptyMap(),
        frameEpochMs: Long = System.currentTimeMillis(),
    ) {
        val w = watcher(displayId) ?: return
        if (r.error != null) return
        val (words, boxes) = if (VScreenActivity.uniform(frame)) emptyList<String>() to emptyMap()
        else wordsAndBoxesOf(still(r.items, mask(displayId)), a11y.map { it to a11yBoxes[VScreenOcr.norm(it)] })
        synchronized(w.lock) {
            if (!w.running || w.d.released) return
            if (w.readingVersion > version) {
                recordReadingLocked(w, frameEpochMs, words, boxes)
                w.lock.notifyAll()
                return
            }
            w.reading = r; w.readingAt = SystemClock.elapsedRealtime(); w.readingEpoch = frameEpochMs; w.readingVersion = version
            w.readingFrame = frame
            w.forceOcr = false
            recordReadingLocked(w, frameEpochMs, words, boxes)
            w.lock.notifyAll()
        }
    }

    /** Ask for a reading as soon as possible (a text condition is being waited for). */
    fun hurry(displayId: Int) { watcher(displayId)?.forceOcr = true }

    /** The readings kept between two epoch times (oldest first), plus the last one before [fromMs] first when there is one. */
    fun readings(displayId: Int, fromMs: Long, toMs: Long): List<Reading> = watcher(displayId)?.let { w ->
        synchronized(w.lock) {
            val before = w.readings.lastOrNull { it.atMs < fromMs }
            listOfNotNull(before) + w.readings.filter { it.atMs in fromMs..toMs }
        }
    }.orEmpty()

    /** The newest reading's words (null: none yet). */
    fun words(displayId: Int): Reading? = watcher(displayId)?.let { w -> synchronized(w.lock) { w.readings.lastOrNull() } }

    /** How long the picture has been one flat colour, when that is at least [BLANK_MS]; null = it has content. */
    fun blankFor(displayId: Int): Long? = watcher(displayId)?.blankSince?.takeIf { it > 0 }
        ?.let { SystemClock.elapsedRealtime() - it }?.takeIf { it >= BLANK_MS }

    /**
     * 2.0.4-beta6 ([PictureFeed]): the picture feed of [displayId] looks dead (flat picture, accessibility reads a page);
     * null = it does not. `status` reports it, `fix picture_stuck` reconnects it.
     */
    fun pictureStuck(displayId: Int): PictureFeed.Episode? = watcher(displayId)?.takeIf { it.running }?.stuck

    /**
     * 2.0.4-beta7: the picture of [displayId] is flat because the page forbids screenshots (a window with FLAG_SECURE:
     * banking, payment, passwords). Not a fault: `look` says so, and nothing is reconnected.
     */
    fun secureShown(displayId: Int): Boolean = watcher(displayId)?.let { it.running && it.blankSince > 0L && it.secure } == true

    /** 2.0.4-beta6: a reconnect from outside the loop (`fix picture_stuck`) brought a picture with content back. */
    fun feedBack(displayId: Int) {
        val w = watcher(displayId) ?: return
        if (w.stuck != null) PictureFeed.recoveries++
        w.stuck = null; w.blankSince = 0L; w.a11yWhileBlank = 0; w.secure = false; w.secureFor = 0L; w.securePkg = null
    }

    /** Lightweight diagnostic summary of the current perception/feed state for [displayId]. */
    internal fun feedDiag(displayId: Int): String? = watcher(displayId)?.let { w ->
        val d = w.d
        val blankMs = w.blankSince.takeIf { it > 0L }?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) } ?: 0L
        val ep = w.stuck
        "blank_ms=$blankMs, a11y_while_blank=${w.a11yWhileBlank}, secure=${w.secure}, tries=${ep?.tries ?: 0}, " +
            "last_reattach_ok=${w.lastReattachOk}, frame_ver=${d.version}, last_reattach_ver=${w.lastReattachVersion}, " +
            "has_pending=${d.hasPendingFrame}"
    }

    /**
     * 1.3: the areas of [displayId] that keep moving on their own right now (a playing video, a carousel), or null.
     * Taken before an action, it tells the waits what not to wait for (see [MotionTrack]).
     */
    /** 1.3.0: an action of ours on [displayId] just happened (its motion is not the page's own). */
    fun noteAction(displayId: Int, spanMs: Long = 0L) { val now = SystemClock.elapsedRealtime(); watcher(displayId)?.let { it.actedAt = now; it.motion?.action(now - spanMs, now) } }

    /** Opening a page on a reused display must not inherit the previous page's motion mask. */
    fun noteLaunch(displayId: Int, app: String) {
        val w = watcher(displayId) ?: return
        val now = SystemClock.elapsedRealtime()
        w.actedAt = now
        w.motion?.apply { clear(); action(now) }
        w.pace.open(now, app)
    }

    /** What the command now starting on [displayId] says about how closely to look; it holds until the next one. */
    internal fun need(displayId: Int, need: ReadingPace.Need) { watcher(displayId)?.need = need }

    /** The picture has been changing without a rest for so long that reading it once more finds it no calmer. */
    internal fun restless(displayId: Int): Boolean =
        (watcher(displayId)?.pace?.restlessMs(SystemClock.elapsedRealtime()) ?: 0L) >= ReadingPace.LONGEST_MS

    fun mask(displayId: Int, minSpanMs: Long = MotionTrack.MIN_SPAN_MS, sinceMs: Long = 0L): Mask? = watcher(displayId)?.let { w ->
        val m = w.motion ?: return null
        m.moving(SystemClock.elapsedRealtime(), minSpanMs, sinceMs)?.let { Mask(it, m.cols, m.rows, w.d.width, w.d.height) }
    }

    /** OCR items outside the moving areas (the words inside a playing video are not the page's words). */
    // 1.4.0-beta5 (test: a game's title page listed no words, so `tap 进入世界` was NOT_FOUND although the words were
    // read): when nearly everything moves, the moving areas are the app itself, not a video inside a page; its words
    // are the page's words and stay listed.
    internal fun still(items: List<VScreenOcr.Item>, mask: Mask?): List<VScreenOcr.Item> = if (mask == null || mask.mostly) items else items.filter { !mask.coversMostOf(it.box) }

    fun engine(displayId: Int): String? = watcher(displayId)?.let { it.ocrEngine + if (it.ocrMs > 0) tr(S.vscreen_perception_about_ms_each, it.ocrMs) else "" }

    /** The words of one reading: OCR lines (no junk) + accessibility texts, trimmed, one each by normalised form. */
    internal fun wordsOf(items: List<VScreenOcr.Item>, a11y: List<String>): List<String> =
        wordsAndBoxesOf(items, a11y.map { it to null }).first

    /** Same as [wordsOf], also keeping the upright frame bounding box per normalised word key (for 3.6 toast checks). */
    internal fun wordsAndBoxesOf(
        items: List<VScreenOcr.Item>,
        a11y: List<Pair<String, android.graphics.Rect?>>,
    ): Pair<List<String>, Map<String, android.graphics.Rect>> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        val boxes = HashMap<String, android.graphics.Rect>()
        val ocrPairs = joinSplitWithBoxes(items.filter { !VScreenOcr.isJunk(it) })
            .map { (txt, box) -> txt.replace('\n', ' ').trim() to box }
        val a11yPairs = a11y.map { (txt, box) -> txt.replace('\n', ' ').trim() to box }
        for ((t, b) in ocrPairs + a11yPairs) {
            if (t.isEmpty() || t.length > 80) continue
            val k = VScreenOcr.norm(t)
            if (b != null && !b.isEmpty && k !in boxes) boxes[k] = android.graphics.Rect(b)
            if (seen.add(k)) out += t
        }
        return out to boxes
    }

    /**
     * 1.3.0: OCR sometimes cuts one line into pieces ("Auracast 音频广" + "播"). Pieces on one line with almost no gap
     * between them are one text again, so a word that went away is listed once, not as fragments.
     */
    internal fun joinSplit(items: List<VScreenOcr.Item>): List<String> = joinSplitWithBoxes(items).map { it.first }

    internal fun joinSplitWithBoxes(items: List<VScreenOcr.Item>): List<Pair<String, android.graphics.Rect>> {
        val left = items.sortedWith(compareBy({ it.box.top }, { it.box.left })).toMutableList()
        val out = ArrayList<Pair<String, android.graphics.Rect>>()
        while (left.isNotEmpty()) {
            var cur = left.removeAt(0)
            var text = cur.text.trim()
            var box = android.graphics.Rect(cur.box)
            while (true) {
                val h = maxOf(1, box.height())
                val next = left.filter { n -> Math.abs(n.box.centerY() - box.centerY()) <= h / 3 && Math.abs(n.box.height() - h) <= h / 2 &&
                    n.box.left >= box.right - h / 4 && n.box.left - box.right <= h * 2 / 5 }.minByOrNull { it.box.left } ?: break
                left.remove(next)
                val nt = next.text.trim()
                text += if (text.lastOrNull()?.let { it.code < 128 && it.isLetterOrDigit() } == true && nt.firstOrNull()?.let { it.code < 128 && it.isLetterOrDigit() } == true) " $nt" else nt
                box.union(next.box); cur = next
            }
            out += text to box
        }
        return out
    }

    private fun loop(w: Watcher) {
        val d = w.d
        var lastOcr = 0L
        var lastVersion = -1L
        var changedSinceOcr = true
        var pkg: String? = null; var pkgAt = 0L
        var seen = -1L
        while (w.running && !d.released && SystemClock.elapsedRealtime() - w.lastUse < IDLE_STOP_MS) {
            if (com.kilon.agentvscreen.host.ThermalGuard.limited || (VScreenAwake.screenOff && !BackgroundOperation.needsAwake())) break
            val t0 = SystemClock.elapsedRealtime()
            if (d.parked) { Thread.sleep(500); continue }
            if (d.colorFastMode) {
                d.takeColorFastRecordFrame()?.let { (small, recVer) ->
                    try { VScreenRecorder.offer(d, small, recVer, pkg) } finally { small.recycle() }
                }
                Thread.sleep(100)
                continue
            }
            d.takeColorFastRecordFrame()?.let { (small, recVer) ->
                try { VScreenRecorder.offer(d, small, recVer, pkg) } finally { small.recycle() }
            }
            // 1.2: frame-driven. The loop sleeps until the picture changes (or someone asks for a reading, or the
            // heartbeat is due) instead of waking 5 times a second whatever the screen does.
            var slept = 0L
            // A reading held back starts as soon as the picture rests, not at the next heartbeat.
            val nap = if (changedSinceOcr) ReadingPace.CALM_MS else HEARTBEAT_MS
            // A wait for a change would otherwise run out on a page whose last frame was an empty one.
            while (w.running && !w.forceOcr && !d.colorFastMode && slept < nap && !d.awaitNewFrame(seen, MIN_GAP_MS)) { slept += MIN_GAP_MS; d.revive() }
            seen = d.version
            if (d.colorFastMode) continue
            val fv = d.latestWithVersion()
            if (fv == null) { Thread.sleep(MIN_GAP_MS); continue }
            val now = SystemClock.elapsedRealtime()
            if (now - pkgAt > 5_000L || pkg == null) { pkg = VScreenShell.topPackage(d.displayId); pkgAt = now }
            if (!w.running || d.released) break
            val owner = BackgroundOperation.state.value.ownerSessionId
            if (ManualScreen.isManual(owner) || com.kilon.agentvscreen.live.Live.isLive(owner)) {
                // Manual local/private query screens must not retain background OCR or recording history. A realtime
                // model watches the video itself, so reading words off every frame would only heat the phone.
                Thread.sleep(MIN_GAP_MS)
                continue
            }
            if (!d.isAllZeroVersion(fv.second)) {
                VScreenRecorder.offer(d, fv.first, fv.second, pkg)
            }
            if (fv.second != lastVersion) {
                changedSinceOcr = fv.second != w.readingVersion; lastVersion = fv.second
                // 1.3: what changed since the last frame, cell by cell, for the moving-area track.
                var clear = false
                runCatching {
                    val tiny = small(fv.first, 160)
                    val rows = VScreenActivity.rowsFor(tiny.width, tiny.height)
                    val mt = w.track(rows)
                    VScreenActivity.cells(w.prevTiny, tiny, VScreenActivity.COLS, rows)?.let {
                        mt.feed(now, it)
                        clear = VScreenActivity.share(it) >= VScreenActivity.CLEAR_CHANGE_SHARE &&
                            VScreenActivity.share(mask(d.displayId)?.minus(it) ?: it) >= VScreenActivity.CLEAR_CHANGE_SHARE
                    }
                    w.prevTiny?.recycle(); w.prevTiny = tiny
                }
                w.pace.see(now, clear, pkg)
            } else {
                // At the heartbeat's rate whatever woke the loop: more looks without a change would hide a carousel.
                if (now - w.stillFedAt >= HEARTBEAT_MS) {
                    w.stillFedAt = now
                    w.motion?.let { it.feed(now, BooleanArray(it.cols * it.rows)) }
                }
                w.pace.see(now, false, pkg)
            }
            val uniform = VScreenActivity.uniform(fv.first)
            if (uniform) { if (w.blankSince == 0L) w.blankSince = now } else w.blankSince = 0L
            probeBlankHealth(w, now, uniform, pkg)
            checkFeed(w, now)
            val forced = w.forceOcr
            val baseGap = maxOf(1_000L, w.ocrMs * 2)
            // A screen that settled ends an animation streak; one that keeps changing backs off while no command runs.
            if (!changedSinceOcr && now - lastOcr >= baseGap) w.changeStreak = 0
            val mode = VScreenStore.readingPace.value
            val commandRunning = BackgroundOperation.commandsInFlight > 0
            val need = if (commandRunning) w.need else ReadingPace.Need.PLAIN
            val gap = backgroundOcrGap(baseGap, w.changeStreak,
                commandRunning && ReadingPace.steady(mode, need, mode == ReadingPace.Mode.AUTO && changedSinceOcr && mask(d.displayId)?.mostly == true))
            // Words are waited for, and what is being read is from before the action: they cannot be in it.
            if (forced && w.ocrRunning && w.unaskedAt in 1 until w.actedAt) VScreenPaddleOcr.giveWay(fv.first)
            // Nobody asked for this reading: it waits for the picture to rest, and for a reading that is running.
            val later = !forced && changedSinceOcr && mode != ReadingPace.Mode.OFTEN && (VScreenPaddleOcr.busy() ||
                w.pace.hold(now, mode, need, pkg))
            if (!later && !w.ocrRunning && !isOcrPaused(d.displayId) && (forced || (now - lastOcr >= gap && (changedSinceOcr || now - lastOcr >= 5_000L))) &&
                !VScreenRecorder.withheld(d.displayId)) {
                w.changeStreak = if (!forced && changedSinceOcr) w.changeStreak + 1 else 0
                // 2.0.4-beta5: no copy of its own. The display never recycles a frame it handed out (it only drops the
                // reference), and both OCR engines read their own copy, so this was a second full-size copy per reading.
                val frameCopy: Bitmap? = fv.first.takeUnless { it.isRecycled }
                if (frameCopy != null) {
                    lastOcr = now; w.forceOcr = false; changedSinceOcr = false; w.ocrRunning = true
                    val frameAt = now
                    // What a command watches for, or the user wants read at once, is read to its end.
                    val givesWay = !forced && need != ReadingPace.Need.WATCHING && mode != ReadingPace.Mode.OFTEN
                    w.unaskedAt = if (givesWay) now else 0L
                    val frameEpoch = System.currentTimeMillis()
                    val frameVer = fv.second
                    ocrPool.execute {
                        try {
                            if (!w.running || d.released || isOcrPaused(d.displayId)) return@execute
                            val a11yPairs = runCatching {
                                A11yTree.snapshot(d.displayId).nodes.asSequence()
                                    .filter { it.visible }
                                    .mapNotNull { n -> n.words?.take(120)?.let { it to d.toFrame(n.box) } }
                                    .take(200).toList()
                            }.getOrNull().orEmpty()
                            w.a11yWhileBlank = if (uniform) a11yPairs.count { it.first.isNotBlank() } else 0
                            // 2.0.4-beta7: a flat picture over a page accessibility can read is most often a page that
                            // forbids screenshots; looked up once per flat stretch (one window dump).
                            val flatSince = w.blankSince
                            if (uniform && flatSince > 0L && w.a11yWhileBlank > 0 && (w.secureFor != flatSince || w.securePkg != pkg)) {
                                val probedPkg = pkg
                                val isSec = VScreenShell.secureWindowOn(d.displayId) == true
                                if (w.blankSince == flatSince && w.running && !d.released) {
                                    w.secure = isSec
                                    w.secureFor = flatSince
                                    w.securePkg = probedPkg
                                }
                            }
                            if (!w.running || d.released || isOcrPaused(d.displayId)) return@execute
                            val r = runCatching { VScreenOcr.recognize(d.displayId, frameCopy, frameVer, accurate = VScreenOcr.accurateEnabled(), by = if (forced) "wait" else "background", givesWay = givesWay) }.getOrNull()
                            if (r != null && r.error == null) { w.ocrMs = r.ms; w.ocrEngine = r.engine }
                            if (r != null && r.error == null && w.running && !d.released) {
                                val (words, boxes) = if (uniform) emptyList<String>() to emptyMap()
                                else wordsAndBoxesOf(still(r.items, mask(d.displayId)), a11yPairs)
                                synchronized(w.lock) {
                                    if (w.running && !d.released) {
                                        if (frameVer >= w.readingVersion) {
                                            w.reading = r; w.readingAt = frameAt; w.readingEpoch = frameEpoch; w.readingVersion = frameVer
                                            w.readingFrame = frameCopy
                                        }
                                        recordReadingLocked(w, frameEpoch, words, boxes)
                                    }
                                    w.lock.notifyAll()
                                }
                            }
                        } catch (t: Throwable) {
                            AppLogger.warning(TAG, "ocr: ${t.message}")
                        } finally {
                            w.ocrRunning = false
                            synchronized(w.lock) { w.lock.notifyAll() }
                        }
                    }
                }
            }
            synchronized(w.lock) { w.lock.notifyAll() }
            // Never faster than [MIN_GAP_MS] (a video would otherwise spin this thread at the frame rate).
            val left = MIN_GAP_MS - (SystemClock.elapsedRealtime() - t0)
            if (left > 0) Thread.sleep(left)
        }
    }

    /**
     * Decouple lightweight picture-feed health evidence (visible a11y count + FLAG_SECURE check) from full OCR
     * scheduling so paused/busy OCR never blinds [checkFeed] during a flat-screen episode.
     */
    private fun probeBlankHealth(w: Watcher, now: Long, uniform: Boolean, pkg: String?) {
        if (!uniform || w.blankSince <= 0L) return
        if (now - w.blankSince < BLANK_MS) return
        if (w.blankProbeRunning || now - w.lastBlankProbeAt < 3_000L) return
        val d = w.d
        val flatSince = w.blankSince
        w.lastBlankProbeAt = now
        w.blankProbeRunning = true
        ocrPool.execute {
            try {
                if (!w.running || d.released || w.blankSince != flatSince) return@execute
                val a11yCount = runCatching {
                    A11yTree.snapshot(d.displayId).nodes.asSequence()
                        .filter { it.visible }
                        .mapNotNull { it.words?.takeIf(String::isNotBlank) }
                        .take(50).count()
                }.getOrNull() ?: return@execute
                if (w.blankSince != flatSince || !w.running || d.released) return@execute
                w.a11yWhileBlank = a11yCount
                if (a11yCount > 0 && (w.secureFor != flatSince || w.securePkg != pkg)) {
                    val isSec = VScreenShell.secureWindowOn(d.displayId) == true
                    if (w.blankSince == flatSince && w.running && !d.released) {
                        w.secure = isSec
                        w.secureFor = flatSince
                        w.securePkg = pkg
                    }
                }
            } catch (t: Throwable) {
                AppLogger.warning(TAG, "blank-probe: ${t.message}")
            } finally {
                w.blankProbeRunning = false
            }
        }
    }

    /**
     * 2.0.4-beta6 ([PictureFeed]): a picture that stays flat while accessibility reads a page may be a dead capture
     * feed, not the page. 2.0.4-beta7: unless the page forbids screenshots, the same surface is handed over again
     * where the app does not notice it (never detached, never rebuilt), a few times at most; a picture with content
     * again ends the episode. Detaching is left to `fix picture_stuck`.
     */
    private fun checkFeed(w: Watcher, now: Long) {
        val d = w.d
        val ep = w.stuck
        if (w.blankSince == 0L) {
            if (ep != null) {
                if (ep.tries > 0) {
                    PictureFeed.recoveries++
                    AppLogger.info(TAG, "picture feed on display ${d.displayId} is back after ${ep.tries} reconnect(s)")
                }
                w.stuck = null
            }
            w.a11yWhileBlank = 0
            w.secure = false; w.secureFor = 0L; w.securePkg = null
            w.lastReattachOk = null; w.lastReattachVersion = -1L
            return
        }
        if (w.secure || com.kilon.agentvscreen.ui.Surface.anySecureHostVisible) {
            // A page that forbids screenshots (or our own display-0 FLAG_SECURE window suppressing virtual-display
            // composition on MagicOS) is not a dead feed to repair.
            if (w.secure && ep != null) { w.stuck = null; AppLogger.info(TAG, "flat picture on display ${d.displayId} is a page that forbids screenshots") }
            return
        }
        if (ep == null && !PictureFeed.stuck(now - w.blankSince, w.a11yWhileBlank)) return
        val e = ep ?: PictureFeed.Episode(w.blankSince).also {
            w.stuck = it
            AppLogger.warning(TAG, "picture feed on display ${d.displayId} looks dead: flat for ${now - w.blankSince} ms, accessibility reads ${w.a11yWhileBlank} texts")
        }
        if (d.parked || d.released || d.colorFastMode) return
        if (PictureFeed.next(e.tries, now - e.lastTryAtMs, silent = d.shellOwned) != PictureFeed.Step.SOFT) return
        e.tries++; e.lastTryAtMs = now
        PictureFeed.reattaches++
        val verBefore = d.version
        val ok = runCatching { d.reattachSurface(hard = false) }
            .onFailure { AppLogger.warning(TAG, "picture feed reattach: ${it.message}") }
            .getOrDefault(false)
        w.lastReattachOk = ok
        w.lastReattachVersion = verBefore
        AppLogger.info(TAG, "picture feed soft reattach #${e.tries} on display ${d.displayId}: ok=$ok ver_before=$verBefore ver_now=${d.version} has_pending=${d.hasPendingFrame}")
    }

    private fun finish(w: Watcher) {
        w.running = false
        w.prevTiny?.recycle(); w.prevTiny = null
        synchronized(w.lock) {
            w.readingFrame = null
            w.lock.notifyAll()
        }
    }

    /** Small copy of [f] (long side [side]) for pixel comparisons; never the frame itself. */
    fun small(f: Bitmap, side: Int = 360): Bitmap {
        val k = side.toDouble() / maxOf(f.width, f.height)
        if (k >= 1.0) return f.copy(Bitmap.Config.ARGB_8888, false)
        val s = Bitmap.createScaledBitmap(f, maxOf(1, (f.width * k).toInt()), maxOf(1, (f.height * k).toInt()), true)
        return if (s === f) f.copy(Bitmap.Config.ARGB_8888, false) else s
    }
}
