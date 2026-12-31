package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.kilon.agentvscreen.host.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/** Passive subscribers don't change the cadence. A direct request bypasses it once, without falsifying frame age. */
internal class CaptureThrottle {
    /** Elapsed realtime of the newest request nothing has answered yet; [NONE] = no request. */
    private val askedAt = AtomicLong(NONE)
    private var lastStartMs: Long? = null // pump thread only

    /** A reader wants the picture as of [now]: frames skip the limit until one captured since then is converted. */
    fun request(now: Long = 0L) { askedAt.accumulateAndGet(now) { a, b -> maxOf(a, b) } }
    fun isUrgent(): Boolean = askedAt.get() != NONE

    fun delayMs(now: Long, intervalMs: Long): Long = when {
        isUrgent() -> 0L
        else -> lastStartMs?.let { (intervalMs - (now - it)).coerceAtLeast(0) } ?: 0L
    }

    /**
     * A frame captured at [capturedAt] was converted at [now]. It answers the requests made up to its capture; a frame
     * the limit held back since before a request does not (2.0.4-beta7), so the next frame is still taken at once.
     */
    fun onConvert(now: Long, capturedAt: Long = now) {
        lastStartMs = now
        while (true) {
            val a = askedAt.get()
            if (a == NONE || capturedAt < a || askedAt.compareAndSet(a, NONE)) return
        }
    }

    private companion object { const val NONE = -1L }
}

/**
 * [vscreen] One agent-owned virtual display plus its frame pump.
 *
 * Surface contract (learned from the OpenMinis-Linux vscreen work): the
 * display is created WITH an ImageReader surface and keeps it for its whole
 * lifetime. A surface-less virtual display is put to sleep by WMS, which
 * hides its windows and drops injected input.
 *
 * Frame contract (the reason this class exists instead of reading the
 * reader only on demand): the reader is drained on EVERY frame by a
 * dedicated HandlerThread, whether or not anybody is looking. Holding
 * images in the reader's queue stalls the producer, so the display stops
 * updating and eventually sleeps. Collapsing the chat preview therefore only
 * stops the UI from redrawing; it never stops this pump. The pump converts
 * at most one frame per [minFrameIntervalMs] into a Bitmap that the
 * preview and the agent's screenshots share.
 *
 * Flags: PUBLIC | OWN_CONTENT_ONLY. PUBLIC lets the shell (`am start
 * --display`) put other apps' activities on it and lets the accessibility
 * framework track its windows; OWN_CONTENT_ONLY keeps it from mirroring the
 * user's screen and needs no CAPTURE_VIDEO_OUTPUT permission. If the ROM
 * refuses a public display we retry private and say so in [note].
 */
class VScreenDisplay private constructor(
    val displayId: Int,
    /** Size of the surface (natural orientation). The agent works in [width] x [height]. */
    val physWidth: Int,
    val physHeight: Int,
    val dpi: Int,
    /** Monotonic per-process counter; a late action aimed at an older screen is refused. */
    val generation: Long,
    val isPublic: Boolean,
    private val virtualDisplay: VirtualDisplay?,
    @Volatile private var reader: ImageReader,
    @Volatile private var thread: HandlerThread,
    /** Created by the Shizuku shell service: owned by the shell uid, so `am start --display` may use it. */
    val shellOwned: Boolean = false,
    /** VIRTUAL_DISPLAY_FLAG_TRUSTED was granted (Android 13+ shell display). */
    val trusted: Boolean = false,
    /** VIRTUAL_DISPLAY_FLAG_* actually granted (0 = unknown / app-owned fallback). */
    val flags: Int = 0,
) {
    // ── orientation ─────────────────────────────────────────────────────────
    // The display is created ROTATES_WITH_CONTENT: when a landscape app (a game) asks for
    // landscape, the LOGICAL display rotates (input and the app use 2800x1264) while the surface
    // stays 1264x2800, so the picture arrives turned by 90 degrees. Every frame is turned back
    // here, so OCR, vision, screenshots, the preview and all coordinates are in the logical,
    // upright space, which is also the space injected input uses. Nobody does rotation maths.

    /** Logical rotation of the display (Surface.ROTATION_*), from DisplayManager or the shell. */
    @Volatile var rotation: Int = 0
        private set
    /** Calibration: the default turn for this rotation came out upside down (text check). */
    @Volatile var flip180: Boolean = false
    /** Calibration: this system letterboxes the rotated content upright instead of turning it (no turn needed). */
    @Volatile var noTurn: Boolean = false
    /** Fixed turn in degrees set by `screen rotate`, or null for automatic. */
    @Volatile var turnOverride: Int? = null
    /** Rotations whose direction has been checked against on-screen text. */
    val calibrated = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    /** Called (any thread) when the logical size changes. */
    @Volatile var onGeometryChanged: (() -> Unit)? = null

    /** Clockwise degrees applied to each surface frame to make it upright. */
    val bufferTurn: Int get() {
        turnOverride?.let { return ((it % 360) + 360) % 360 }
        if (noTurn) return 0
        val base = when (rotation) { 1 -> 270; 2 -> 180; 3 -> 90; else -> 0 }
        return if (flip180 && base != 0) (base + 180) % 360 else base
    }
    /** Logical (agent / input) width and height. */
    val width: Int get() = if (bufferTurn % 180 != 0) physHeight else physWidth
    val height: Int get() = if (bufferTurn % 180 != 0) physWidth else physHeight

    /** Size of the display as the system and injected input see it (rotates with the content). 0 = unknown. */
    @Volatile var inputWidth: Int = 0
        private set
    @Volatile var inputHeight: Int = 0
        private set

    /** [r] = Surface.ROTATION_*, [lw]x[lh] = the logical size the system reports (0 = derive from [r]). */
    fun setRotation(r: Int, lw: Int = 0, lh: Int = 0) {
        val n = ((r % 4) + 4) % 4
        val nw = if (lw > 0) lw else if (n % 2 == 1) physHeight else physWidth
        val nh = if (lh > 0) lh else if (n % 2 == 1) physWidth else physHeight
        if (n == rotation && nw == inputWidth && nh == inputHeight) return
        val oldW = width; val oldR = rotation
        rotation = n; inputWidth = nw; inputHeight = nh
        if (n != oldR) requestFreshFrame()
        if (width != oldW || n != oldR) onGeometryChanged?.invoke()
    }

    /**
     * Frame (agent) pixel -> input pixel. Identity when the upright frame and the logical display
     * have the same size (the normal case); otherwise the logical display is fitted into the
     * frame (letterbox) and the point is mapped back through that fit.
     */
    fun toInput(x: Float, y: Float): Pair<Float, Float> {
        val iw = inputWidth.takeIf { it > 0 } ?: width
        val ih = inputHeight.takeIf { it > 0 } ?: height
        val fw = width; val fh = height
        if (iw == fw && ih == fh) return x to y
        val s = minOf(fw.toFloat() / iw, fh.toFloat() / ih)
        val ox = (fw - iw * s) / 2f; val oy = (fh - ih * s) / 2f
        return ((x - ox) / s).coerceIn(0f, iw - 1f) to ((y - oy) / s).coerceIn(0f, ih - 1f)
    }

    /** 1.4.0-beta13: input pixel -> frame (agent) pixel, the inverse of [toInput], for bounds the system reports. */
    fun toFrame(r: android.graphics.Rect): android.graphics.Rect {
        val iw = inputWidth.takeIf { it > 0 } ?: width
        val ih = inputHeight.takeIf { it > 0 } ?: height
        val fw = width; val fh = height
        if (iw == fw && ih == fh) return r
        val s = minOf(fw.toFloat() / iw, fh.toFloat() / ih)
        val ox = (fw - iw * s) / 2f; val oy = (fh - ih * s) / 2f
        return android.graphics.Rect((r.left * s + ox).toInt(), (r.top * s + oy).toInt(), (r.right * s + ox).toInt(), (r.bottom * s + oy).toInt())
    }

    /** Human description of frame space vs input space, for results and `screen info`. */
    fun geometryJson(): org.json.JSONObject {
        val iw = inputWidth.takeIf { it > 0 } ?: width
        val ih = inputHeight.takeIf { it > 0 } ?: height
        val identity = iw == width && ih == height
        return org.json.JSONObject()
            .put("display_rotation", rotation * 90)
            .put("surface", "${physWidth}x$physHeight")
            .put("frame_space", tr(S.vscreen_display_x_upright_read_look_screenshot, width, height))
            .put("input_space", tr(S.vscreen_display_x_logical_coordinates_the_system, iw, ih))
            .put("frame_turn_deg", bufferTurn)
            .put("turn_source", if (turnOverride != null) tr(S.vscreen_display_screen_rotate_manual) else if (flip180) tr(S.vscreen_display_auto_flipped_180_after_text) else tr(S.vscreen_display_auto))
            .put("transform", if (identity) tr(S.vscreen_display_identity_picture_coordinates_input_coord)
                else tr(S.vscreen_display_letterbox_the_x_logical_screen, iw, ih, width, height))
    }

    private var listener: DisplayManager.DisplayListener? = null

    /** Follow rotation through DisplayManager (works when the display is PUBLIC). False if not visible. */
    fun watchRotation(context: Context): Boolean {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
        val disp = runCatching { dm.getDisplay(displayId) }.getOrNull() ?: return false
        applyDisplay(disp)
        if (listener == null) {
            val l = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(id: Int) {}
                override fun onDisplayRemoved(id: Int) {}
                override fun onDisplayChanged(id: Int) {
                    if (id == displayId) runCatching { dm.getDisplay(id) }.getOrNull()?.let { applyDisplay(it) }
                }
            }
            listener = l
            com.kilon.agentvscreen.host.quiet("VScreenDisplay:158") { dm.registerDisplayListener(l, pumpHandler ?: Handler(thread.looper)) }
            watchContext = context.applicationContext
        }
        return true
    }
    private var watchContext: Context? = null

    private fun applyDisplay(disp: android.view.Display) {
        val pt = android.graphics.Point()
        @Suppress("DEPRECATION") runCatching { disp.getRealSize(pt) }
        setRotation(disp.rotation, pt.x, pt.y)
    }

    /** The display has its own input focus (Android 14+ OWN_FOCUS): key events reach it without stealing focus. */
    val ownFocus: Boolean get() = flags and (1 shl 14) != 0

    private data class FrameRecord(
        val bitmap: Bitmap,
        val version: Long,
        val capturedAtMs: Long,
        val turn: Int,
    )

    @Volatile private var latestRecord: FrameRecord? = null
    private val latestRaw: Bitmap? get() = latestRecord?.bitmap
    /**
     * The newest usable frame, turned the way [bufferTurn] says NOW: when the turn changes while the
     * screen is static (no new frame arrives) the kept frame is re-turned here, once.
     */
    private val latest: Bitmap?
        get() {
            val rec = latestRecord ?: return null
            val want = bufferTurn
            if (want == rec.turn) return rec.bitmap
            synchronized(frameLock) {
                if (released) return null
                val cur = latestRecord ?: return null
                if (want == cur.turn) return cur.bitmap
                val m = android.graphics.Matrix().apply { postRotate(((want - cur.turn + 360) % 360).toFloat()) }
                val t = runCatching { Bitmap.createBitmap(cur.bitmap, 0, 0, cur.bitmap.width, cur.bitmap.height, m, false) }.getOrNull() ?: return cur.bitmap
                val nextVer = _frameVersion.value + 1
                latestRecord = cur.copy(bitmap = t, version = nextVer, turn = want)
                _frameVersion.value = nextVer
                return t
            }
        }
    private val throttle = CaptureThrottle()
    /** Elapsed-realtime when [latestFrame] was captured (-1 = none yet). */
    val latestCaptureAtMs: Long get() = latestRecord?.capturedAtMs ?: -1L
    @Volatile private var fullConversions = 0L
    @Volatile var released = false
        private set

    /** Frame counter; the preview collects it to know when to redraw. */
    private val _frameVersion = MutableStateFlow(0L)
    val frameVersion: StateFlow<Long> = _frameVersion.asStateFlow()

    @Volatile var minFrameIntervalMs: Long = DEFAULT_FRAME_INTERVAL_MS

    /** Until this elapsed-realtime, frames are converted at ~30 fps (held fingers, watch, fast reactions). */
    @Volatile var boostUntilMs: Long = 0L
    fun boost(ms: Long) { boostUntilMs = maxOf(boostUntilMs, SystemClock.elapsedRealtime() + ms) }
    private val frameInterval: Long get() = frameIntervalFor(SystemClock.elapsedRealtime(), boostUntilMs, minFrameIntervalMs, liveWanted())

    /** Elapsed-realtime of the last frame the producer delivered, 0 = none yet. */
    @Volatile var lastFrameAtMs: Long = 0L
        private set
    /** Whether the screen drew anything after [monoMs] ([Clock.monoMs]). */
    internal fun drewSince(monoMs: Long): Boolean = lastFrameAtMs > monoMs

    /** Live single-point mean color watch sampled directly from each incoming ImageReader frame with zero allocation. */
    internal class ColorWatch(val x: Int, val y: Int, val radius: Int = 2) {
        @Volatile var color: Int = 0
        @Volatile var sampledAtMs: Long = -1L
        @Volatile var samples: Int = 0
        @Volatile var lastImgAgeMs: Long = -1L
        @Volatile var maxImgAgeMs: Long = -1L
    }

    /**
     * 2.0.0-beta5 (5.7 #1): lightweight color-fast mode during pure-color `press … hold`.
     * Samples [ColorWatch] at native fps without holding pending ImageReader buffers, while still refreshing
     * preview and full-frame conversion (and thus `VScreenRecorder`) at least every [COLOR_FAST_INTERVAL_MS] (500ms).
     */
    @Volatile var colorFastMode: Boolean = false
    private var lastColorFastFrameMs: Long = 0L
    private val colorFastRecLock = Any()
    private var colorFastRecFrame: Pair<Bitmap, Long>? = null
    private var colorFastRecSeq: Long = 0L

    /** Drain the latest lightweight 480px thumbnail produced during [colorFastMode] for [VScreenRecorder]; caller recycles. */
    internal fun takeColorFastRecordFrame(): Pair<Bitmap, Long>? = synchronized(colorFastRecLock) {
        colorFastRecFrame.also { colorFastRecFrame = null }
    }

    private val colorWatches = java.util.concurrent.CopyOnWriteArrayList<ColorWatch>()

    /**
     * Sees the raw frames as the screen draws them (the video a realtime model watches), ahead of the throttled bitmap
     * everybody else shares. Called on the pump thread; [rgba] is only valid until it returns. [stampNs] tells frames
     * apart. Returns 0 when it is done with the frame, or how many ms from now it would take it: should the screen stay
     * on this frame, it comes again then, with [last].
     */
    fun interface FrameTap {
        fun frame(rgba: java.nio.ByteBuffer, width: Int, height: Int, rowStride: Int, turn: Int, stampNs: Long, last: Boolean): Long
    }
    @Volatile var frameTap: FrameTap? = null

    private fun tapFrame(img: android.media.Image, last: Boolean): Long {
        val tap = frameTap ?: return 0L
        val p = img.planes[0]
        p.buffer.rewind()
        return tap.frame(p.buffer, img.width, img.height, p.rowStride, bufferTurn, img.timestamp, last).also { p.buffer.rewind() }
    }

    /**
     * Whoever watches the screen live (a realtime model, the user's window) ends on the frame the screen ends on, at
     * their own rate. The full conversion of a held-back frame may be a second away ([IDLE_FRAME_INTERVAL_MS]): long
     * enough for a model to decide on the middle of a page change.
     */
    private var pendingTapped = true
    private val showPending = Runnable {
        val p = pending ?: return@Runnable
        if (released || (pendingGen != activeReaderGen && pendingGen != swapCandidateGen)) return@Runnable
        try {
            if (!pendingTapped) { pendingTapped = true; tapFrame(p, last = true) }
            if (!pendingWasPreviewed && previewIntervalMs != Long.MAX_VALUE) { pendingWasPreviewed = true; drawPreview(p) }
        } catch (t: Throwable) {
            if (t is VirtualMachineError) throw t
            AppLogger.warning(TAG, "showing the held frame failed on display $displayId: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** Pump thread only: show the frame just held to those who have not seen it, unless its conversion comes first. */
    private fun showHeldIn(h: Handler, tapWaitMs: Long, convertInMs: Long) {
        h.removeCallbacks(showPending)
        pendingTapped = tapWaitMs <= 0L
        val preview = if (pendingWasPreviewed) Long.MAX_VALUE else previewWaitMs(SystemClock.elapsedRealtime() - lastPreviewMs, previewIntervalMs)
        val due = minOf(if (pendingTapped) Long.MAX_VALUE else tapWaitMs, preview)
        if (due < convertInMs) h.postDelayed(showPending, due)
    }
    private val colorSignal = Object()
    @Volatile private var colorSampleSeq = 0L
    internal val latestColorSampleSeq: Long get() = colorSampleSeq

    internal fun watchColor(x: Int, y: Int, radius: Int = 2): ColorWatch {
        val w = ColorWatch(x, y, radius)
        colorWatches.add(w)
        return w
    }

    internal fun unwatchColor(w: ColorWatch) {
        colorWatches.remove(w)
    }

    /** Wait up to [timeoutMs] for a live color sample newer than [afterSeq]; wakes immediately on the next frame. */
    internal fun awaitColorSample(afterSeq: Long, timeoutMs: Long): Long {
        if (colorSampleSeq > afterSeq || timeoutMs <= 0L) return colorSampleSeq
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        synchronized(colorSignal) {
            while (!released && colorSampleSeq <= afterSeq) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0L) break
                colorSignal.wait(left)
            }
            return colorSampleSeq
        }
    }

    /**
     * Pump thread only: sample all active [colorWatches] directly from [img]'s raw RGBA buffer (zero allocations).
     * [onlyNewer]: a held-back frame delivered late; watches that already hold it (or a later one) keep their sample.
     */
    private fun sampleColors(img: android.media.Image, capturedAt: Long, onlyNewer: Boolean = false) {
        if (released || colorWatches.isEmpty()) return
        try {
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val turn = bufferTurn
            val imgAge = (capturedAt - img.timestamp / 1_000_000L).coerceAtLeast(0L)
            var updated = false
            for (w in colorWatches) {
                if (onlyNewer && w.sampledAtMs >= capturedAt) continue
                val c = sampleRgbaColor(buf, img.width, img.height, rowStride, pixelStride, turn, w.x, w.y, w.radius)
                if (c != null) {
                    w.color = c
                    w.lastImgAgeMs = imgAge
                    if (imgAge > w.maxImgAgeMs) w.maxImgAgeMs = imgAge
                    w.samples = w.samples + 1
                    w.sampledAtMs = capturedAt
                    updated = true
                }
            }
            if (updated) {
                synchronized(colorSignal) {
                    colorSampleSeq++
                    colorSignal.notifyAll()
                }
            }
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "sampleColors failed on display $displayId: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /**
     * Pump-thread only: the newest frame the throttle held back, delivered when the throttle opens, when a reader asks
     * for the picture ([requestFreshFrame], [catchUp]) or when a pure-color hold ends. Never dropped while it is the
     * newest (2.0.4-beta7): between commands it can be held for up to [IDLE_FRAME_INTERVAL_MS], and a press-hold that
     * started then and closed it judged a static screen by the picture before it.
     */
    private var pending: android.media.Image? = null
    private var pendingGen: Long = -1L
    @Volatile private var pumpHandler: Handler? = null
    private val pumpLock = Any()
    @Volatile private var pumpWatchdog: LoopWatchdog.ExternalHandle? = null
    /** When [pending] arrived (elapsed realtime), -1 = no frame is held back. Written on the pump thread only. */
    @Volatile private var heldAtMs = -1L
    /** A timed-out catch-up must not turn a superseded picture into an exact observation. */
    internal val hasPendingFrame: Boolean get() = heldAtMs >= 0L
    private var pendingWasPreviewed = false

    /** Pump thread only: keep [img] as the held-back frame; the one held before is older and is closed. */
    private fun hold(img: android.media.Image, at: Long, previewed: Boolean, gen: Long) {
        pending?.let { old -> com.kilon.agentvscreen.host.quiet("VScreenDisplay:hold") { old.close() } }
        pending = img
        pendingGen = gen
        pendingWasPreviewed = previewed
        heldAtMs = at
    }

    /** Pump thread only: close the held-back frame (or only when owned by [onlyGen]) because a newer frame arrived or a reader retired. */
    private fun dropHeld(onlyGen: Long? = null) {
        if (onlyGen != null && pendingGen != onlyGen) return
        pending?.let { old -> com.kilon.agentvscreen.host.quiet("VScreenDisplay:245") { old.close() } }
        pending = null
        pendingGen = -1L
        pendingWasPreviewed = false
        heldAtMs = -1L
    }

    private val flushPending = Runnable {
        val p = pending ?: return@Runnable
        val pGen = pendingGen
        val at = heldAtMs
        pending = null
        pendingGen = -1L
        var handed = false
        try {
            if (pGen != activeReaderGen && pGen != swapCandidateGen) {
                com.kilon.agentvscreen.host.quiet("VScreenDisplay:flush-stale") { p.close() }
                handed = true
                return@Runnable
            }
            // Watches set up while the frame was held (a hold that starts on a static screen gets no other frame).
            if (colorWatches.isNotEmpty()) sampleColors(p, at, onlyNewer = true)
            // The trailing frame is also the picture the viewer must end on.
            val copiedScratch = if (previewIntervalMs != Long.MAX_VALUE && !pendingWasPreviewed) drawPreview(p) else null
            pendingWasPreviewed = false
            handed = true
            convert(p, at, preCopied = copiedScratch)
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "flushPending failed on display $displayId: ${t.javaClass.simpleName}: ${t.message}")
            pumpWatchdog?.recordError(t)
        } finally {
            if (!handed) com.kilon.agentvscreen.host.quiet("VScreenDisplay:flush-close") { p.close() }
            heldAtMs = -1L
            synchronized(frameSignal) { frameSignal.notifyAll() }
        }
    }

    private fun startPump() {
        synchronized(pumpLock) {
            pumpWatchdog = LoopWatchdog.process.registerExternal(
                name = "minis-vscreen-frames",
                critical = true,
                aliveProbe = { !released && thread.isAlive },
            )
            attachPumpListenerLocked()
        }
    }

    /** If the frame pump HandlerThread died unexpectedly while display is active, rebuild it under watchdog backoff. */
    fun ensurePumpAlive(): Boolean {
        if (released) return false
        if (thread.isAlive && thread.looper != null) return true
        return synchronized(pumpLock) {
            if (released) return@synchronized false
            if (thread.isAlive && thread.looper != null) return@synchronized true
            val dog = pumpWatchdog
            if (dog != null && dog.recordError(IllegalStateException("frame pump thread died")) < 0L) {
                return@synchronized false
            }
            runCatching {
                val next = HandlerThread("minis-vscreen-frames").apply { start() }
                thread = next
                attachPumpListenerLocked()
                listener?.let { l ->
                    val dm = watchContext?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                    if (dm != null) {
                        runCatching { dm.unregisterDisplayListener(l) }
                        runCatching { dm.registerDisplayListener(l, pumpHandler) }
                    }
                }
                dog?.markAlive()
                AppLogger.warning(TAG, "rebuilt frame pump thread on display $displayId")
                true
            }.onFailure { t ->
                if (t is VirtualMachineError) throw t
                AppLogger.warning(TAG, "failed to rebuild frame pump thread: ${t.javaClass.simpleName}: ${t.message}")
            }.getOrDefault(false)
        }
    }

    /** Monotonic ImageReader generation so retired readers never publish frames or drop a successor's pending frame. */
    @Volatile private var activeReaderGen: Long = 1L
    @Volatile private var swapCandidateGen: Long = -1L
    private var nextReaderGen: Long = 1L
    private val swapInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True when one or more all-zero suppressed frames arrived since the last usable frame (never serves stale frame as fresh). */
    @Volatile var latestAllZero: Boolean = false
        private set
    @Volatile private var suppressedSinceVersion: Long = -1L
    @Volatile private var suppressedCount: Long = 0L

    /** True when the display has not yet delivered a usable frame since launch or since the last all-zero suppression. */
    internal fun needsUsableRecovery(): Boolean = latestAllZero || latestRecord == null

    internal fun isAllZeroVersion(version: Long): Boolean = latestAllZero && version > 0L && version <= suppressedSinceVersion

    private fun attachPumpListenerLocked(target: ImageReader = reader, gen: Long = activeReaderGen, reuseHandler: Boolean = false) {
        val h = (if (reuseHandler) pumpHandler else null) ?: Handler(thread.looper).also { pumpHandler = it }
        target.setOnImageAvailableListener({ r ->
            try {
                pumpWatchdog?.beat()
                // Always acquire, and never hold more than one image (the pending one):
                // the queue must never fill up.
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                if (released || (gen != activeReaderGen && gen != swapCandidateGen)) {
                    img.close(); return@setOnImageAvailableListener
                }
                val dropForHeat = com.kilon.agentvscreen.host.ThermalGuard.ocrPaused ||
                    // A realtime model needs the picture to act at all: it takes fewer by itself (LiveScreen).
                    (com.kilon.agentvscreen.host.ThermalGuard.limited && !throttle.isUrgent() && latestRaw != null && frameTap == null)
                if (dropForHeat || (VScreenAwake.screenOff && !BackgroundOperation.needsAwake())) {
                    img.close(); return@setOnImageAvailableListener
                }
                val now = SystemClock.elapsedRealtime()
                lastFrameAtMs = now
                // Classify suppressed all-zero RGBA frames BEFORE preview/color-watch/conversion publication so
                // MagicOS display-0 FLAG_SECURE blanking never contaminates LiveFrame, OCR, motion, or ColorWatch,
                // while still marking [latestAllZero]=true so exact readers never mistake an older frame as current.
                val plane0 = img.planes[0]
                val imgFmt = img.format
                val hwFmt = rawHwFormat(img)
                val forceOpaque = shouldForceOpaque(imgFmt, hwFmt)
                val rawAllZero = !forceOpaque && runCatching {
                    isAllZeroRgba(plane0.buffer, img.width, img.height, plane0.rowStride, plane0.pixelStride)
                }.getOrDefault(false)
                if (rawAllZero) {
                    val curVer = _frameVersion.value
                    synchronized(frameLock) {
                        latestAllZero = true
                        suppressedSinceVersion = curVer
                        suppressedCount++
                    }
                    h.removeCallbacks(flushPending)
                    dropHeld()
                    val probe = FrameProbe(
                        version = curVer,
                        imgFormat = imgFmt,
                        hwFormat = hwFmt,
                        pixelStride = plane0.pixelStride,
                        rowStride = plane0.rowStride,
                        width = img.width,
                        height = img.height,
                        preCopied = false,
                        allZero = true,
                        rawMinAlpha = 0,
                        rawMaxAlpha = 0,
                        rawMinLum = 0,
                        rawMaxLum = 0,
                        rawUniform = true,
                        exactUniform = true,
                        hostPane = com.kilon.agentvscreen.ui.Surface.page.value?.name ?: "NONE",
                        hostSecure = com.kilon.agentvscreen.ui.Surface.anySecureHostVisible,
                        hostHideOverlays = com.kilon.agentvscreen.ui.Surface.hostHideOverlays,
                        previewLongSide = previewLongSide,
                    )
                    lastProbe = probe
                    if (!wasAllZero) {
                        wasAllZero = true
                        wasExactFlat = true
                        AppLogger.info(TAG, "frame probe transition on display $displayId: ${probe.line()}")
                    }
                    com.kilon.agentvscreen.host.quiet("VScreenDisplay:zero-close") { img.close() }
                    synchronized(frameSignal) { frameSignal.notifyAll() }
                    return@setOnImageAvailableListener
                }
                val tapWait = tapFrame(img, last = false)
                if (colorWatches.isNotEmpty()) sampleColors(img, now)
                if (colorFastMode && latestRaw != null) {
                    val previewBefore = _previewVersion.value
                    if (colorFastFrameDue(now, maxOf(lastColorFastFrameMs, latestCaptureAtMs))) {
                        lastColorFastFrameMs = now
                        val iw = img.width
                        val ih = img.height
                        val turn = bufferTurn
                        val sc = runCatching { copyToScratch(img) }.getOrNull()
                        if (sc != null && !sc.isRecycled) {
                            if (previewIntervalMs != Long.MAX_VALUE) {
                                runCatching { paintPreview(sc, iw, ih, turn) }
                            }
                            val small = runCatching { scaleForRecorder(sc, iw, ih, turn) }.getOrNull()
                            if (small != null) {
                                val recVer = _frameVersion.value * 1_000L + (++colorFastRecSeq)
                                val old = synchronized(colorFastRecLock) {
                                    colorFastRecFrame.also { colorFastRecFrame = small to recVer }
                                }
                                old?.first?.recycle()
                            }
                        }
                    }
                    hold(img, now, previewed = _previewVersion.value != previewBefore, gen = gen)
                    h.removeCallbacks(flushPending)
                    h.postDelayed(flushPending, if (throttle.isUrgent()) 0L else COLOR_FAST_INTERVAL_MS)
                    showHeldIn(h, tapWait, COLOR_FAST_INTERVAL_MS)
                    return@setOnImageAvailableListener
                }
                val previewBefore = _previewVersion.value
                val copiedScratch = if (now - lastPreviewMs >= previewIntervalMs) drawPreview(img) else null
                val previewed = _previewVersion.value != previewBefore
                val wait = throttle.delayMs(now, frameInterval)
                if (wait > 0 && latestRaw != null && !latestAllZero) {
                    hold(img, now, previewed, gen = gen)
                    h.removeCallbacks(flushPending)
                    h.postDelayed(flushPending, if (throttle.isUrgent()) 0L else wait)
                    showHeldIn(h, tapWait, wait)
                    return@setOnImageAvailableListener
                }
                h.removeCallbacks(flushPending)
                dropHeld()
                convert(img, now, preCopied = copiedScratch)
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (t: Throwable) {
                AppLogger.warning(TAG, "frame pump callback failed on display $displayId: ${t.javaClass.simpleName}: ${t.message}")
                pumpWatchdog?.recordError(t)
            }
        }, h)
    }

    /** Pump thread only: copy [img]'s raw RGBA/RGBX plane into the reused pump-local [scratch] bitmap. */
    private fun copyToScratch(img: android.media.Image): Bitmap {
        val plane = img.planes[0]
        val rowPx = plane.rowStride / plane.pixelStride
        var sc = scratch
        if (sc == null || sc.isRecycled || sc.width != rowPx || sc.height != img.height) {
            sc?.recycle()
            sc = Bitmap.createBitmap(rowPx, img.height, Bitmap.Config.ARGB_8888)
            scratch = sc
        }
        val buf = plane.buffer
        buf.rewind()
        sc.copyPixelsFromBuffer(buf)
        buf.rewind()
        if (shouldForceOpaque(img.format, rawHwFormat(img))) sc.setHasAlpha(false)
        else sc.setHasAlpha(true)
        return sc
    }

    /** Latest raw ImageReader probe recorded at conversion time (read by `vscreen diag` without touching pixels again). */
    internal data class FrameProbe(
        val version: Long,
        val imgFormat: Int,
        val hwFormat: Int,
        val pixelStride: Int,
        val rowStride: Int,
        val width: Int,
        val height: Int,
        val preCopied: Boolean,
        val allZero: Boolean,
        val rawMinAlpha: Int,
        val rawMaxAlpha: Int,
        val rawMinLum: Int,
        val rawMaxLum: Int,
        val rawUniform: Boolean,
        val exactUniform: Boolean,
        val hostPane: String,
        val hostSecure: Boolean,
        val hostHideOverlays: Boolean,
        val previewLongSide: Int,
    ) {
        fun line(): String =
            "v=$version fmt=${formatName(imgFormat)}(hw=${formatName(hwFormat)}) ${width}x$height ps=$pixelStride rs=$rowStride " +
                "preCopied=$preCopied all_zero=$allZero raw_a=$rawMinAlpha..$rawMaxAlpha raw_lum=$rawMinLum..$rawMaxLum raw_flat=$rawUniform " +
                "exact_flat=$exactUniform host=$hostPane(S=${if (hostSecure) 1 else 0},H=${if (hostHideOverlays) 1 else 0}) " +
                "preview_px=$previewLongSide"
    }

    @Volatile internal var lastProbe: FrameProbe? = null
        private set
    @Volatile private var wasAllZero: Boolean = false
    @Volatile private var wasExactFlat: Boolean = false
    @Volatile private var formatMismatchCount: Long = 0L

    private fun rawHwFormat(img: android.media.Image): Int =
        if (android.os.Build.VERSION.SDK_INT >= 28) runCatching { img.hardwareBuffer?.use { it.format } ?: -1 }.getOrDefault(-1) else -1

    /** Convert [img] into the shared bitmap and close it. Pump thread only. */
    private fun convert(img: android.media.Image, capturedAt: Long, preCopied: Bitmap? = null) {
        try {
            if (released) return
            throttle.onConvert(SystemClock.elapsedRealtime(), capturedAt)
            tapFrame(img, last = true)
            val plane = img.planes[0]
            val imgFmt = img.format
            val hwFmt = rawHwFormat(img)
            val forceOpaque = shouldForceOpaque(imgFmt, hwFmt)
            if (imgFmt != PixelFormat.RGBA_8888 || (hwFmt > 0 && hwFmt != android.hardware.HardwareBuffer.RGBA_8888)) {
                val n = ++formatMismatchCount
                if (n <= 5L || n % 50L == 0L) {
                    AppLogger.warning(TAG, "unexpected image format on display $displayId (#$n): img=${formatName(imgFmt)} hw=${formatName(hwFmt)} ps=${plane.pixelStride} rs=${plane.rowStride} ${img.width}x${img.height}")
                }
            }
            val rawSample = runCatching {
                sampleRawPlane(plane.buffer, img.width, img.height, plane.rowStride, plane.pixelStride)
            }.getOrNull()
            val allZero = !forceOpaque && runCatching {
                isAllZeroRgba(plane.buffer, img.width, img.height, plane.rowStride, plane.pixelStride)
            }.getOrDefault(false)
            val rowPx = plane.rowStride / plane.pixelStride
            val turn = bufferTurn
            val usedPreCopied = preCopied != null && !preCopied.isRecycled
            val exactRaw: Bitmap = if (rowPx == img.width && turn == 0 && !usedPreCopied) {
                Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888).also {
                    val buf = plane.buffer
                    buf.rewind()
                    it.copyPixelsFromBuffer(buf)
                }
            } else {
                val src = if (usedPreCopied) preCopied!! else copyToScratch(img)
                if (turn == 0) {
                    Bitmap.createBitmap(src, 0, 0, img.width, img.height)
                } else {
                    val m = android.graphics.Matrix().apply { postRotate(turn.toFloat()) }
                    Bitmap.createBitmap(src, 0, 0, img.width, img.height, m, false)
                }
            }
            val exact: Bitmap = if (forceOpaque) forceBitmapOpaque(exactRaw).also { if (it !== exactRaw) exactRaw.recycle() } else exactRaw
            // The old bitmap is NOT recycled: a preview frame may still be
            // drawing it. Letting the GC reclaim it is the safe choice.
            val newVer: Long
            synchronized(frameLock) {
                if (released) return
                newVer = _frameVersion.value + 1
                latestRecord = FrameRecord(exact, newVer, capturedAt, turn)
                latestAllZero = allZero
                emptied = false
                if (allZero) suppressedSinceVersion = newVer
                fullConversions++
                _frameVersion.value = newVer
            }
            if (rawSample != null) {
                val exactFlat = allZero || VScreenActivity.uniform(exact)
                val probe = FrameProbe(
                    version = newVer,
                    imgFormat = imgFmt,
                    hwFormat = hwFmt,
                    pixelStride = plane.pixelStride,
                    rowStride = plane.rowStride,
                    width = img.width,
                    height = img.height,
                    preCopied = usedPreCopied,
                    allZero = allZero,
                    rawMinAlpha = rawSample.minAlpha,
                    rawMaxAlpha = rawSample.maxAlpha,
                    rawMinLum = rawSample.minLum,
                    rawMaxLum = rawSample.maxLum,
                    rawUniform = rawSample.uniform,
                    exactUniform = exactFlat,
                    hostPane = com.kilon.agentvscreen.ui.Surface.page.value?.name ?: "NONE",
                    hostSecure = com.kilon.agentvscreen.ui.Surface.anySecureHostVisible,
                    hostHideOverlays = com.kilon.agentvscreen.ui.Surface.hostHideOverlays,
                    previewLongSide = previewLongSide,
                )
                lastProbe = probe
                // Event-driven logging ONLY on all-zero or flat-state transitions (zero per-frame spam).
                if (allZero != wasAllZero || exactFlat != wasExactFlat) {
                    wasAllZero = allZero
                    wasExactFlat = exactFlat
                    AppLogger.info(TAG, "frame probe transition on display $displayId: ${probe.line()}")
                }
            }
            synchronized(frameSignal) { frameSignal.notifyAll() }
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "frame convert failed on display $displayId: ${t.message}")
        } finally {
            com.kilon.agentvscreen.host.quiet("VScreenDisplay:282") { img.close() }
        }
    }

    private val frameLock = Any()
    private val frameSignal = Object()

    // ── 1.2.0-beta2: the picture for the user's eyes (floating window, full-screen page) ─────────────
    //
    // The agent's frames are full-size copies made at most every 120 ms; the window used to show those, so it moved
    // at 8 pictures a second and every one was a full-screen texture upload. The viewer now has its own, light path:
    // while someone is looking, each incoming frame (at the viewer's rate) is copied into a reused scratch bitmap and
    // drawn, scaled to the size it is shown at, into one of three reused small bitmaps. No allocation per frame, and
    // the agent's frames and their timing are untouched.

    /** Milliseconds between viewer pictures; Long.MAX_VALUE = nobody is looking. */
    @Volatile var previewIntervalMs: Long = Long.MAX_VALUE
        private set
    @Volatile private var previewLongSide = 0
    private val previewRing = arrayOfNulls<Bitmap>(3)
    private var previewAt = 0
    @Volatile private var previewBitmap: Bitmap? = null
    @Volatile private var lastPreviewMs = 0L
    private var scratch: Bitmap? = null
    private val previewPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val _previewVersion = MutableStateFlow(0L)
    val previewVersion: StateFlow<Long> = _previewVersion.asStateFlow()

    private val viewers = mutableMapOf<Any, Pair<Long, Int>>()
    // Pump-owned. The UI/RenderThread may still hold a published bitmap, so drop references only.
    private fun dropPreviewBuffers() {
        previewBitmap = null
        previewRing.fill(null)
        scratch?.recycle() // Scratch never leaves the pump.
        scratch = null
    }
    private val refreshPreview = Runnable {
        if (!released && previewLongSide > 0) latest?.let { paintPreview(it, it.width, it.height, 0) }
    }
    private val trimPreview = Runnable { if (previewLongSide == 0) dropPreviewBuffers() }

    @Synchronized internal fun frameWork(): String =
        "${physWidth}x$physHeight, source_latest_ms=${lastFrameAtMs.takeIf { it != 0L }?.let { SystemClock.elapsedRealtime() - it } ?: -1}, " +
            "full_conversions=$fullConversions, preview_frames=${_previewVersion.value}, viewers=${viewers.size}, preview_px=$previewLongSide" +
            (if (formatMismatchCount > 0L) ", fmt_mismatch=$formatMismatchCount" else "") +
            (lastProbe?.let { ", probe=[${it.line()}]" } ?: "")

    @Synchronized fun setPreview(viewer: Any, intervalMs: Long, longSidePx: Int) {
        if (released) return
        val request = intervalMs to longSidePx
        if (viewers.put(viewer, request) != request) updatePreview()
    }

    @Synchronized fun clearPreview(viewer: Any) {
        if (viewers.remove(viewer) != null) updatePreview()
    }

    private fun updatePreview() {
        val longSidePx = viewers.values.maxOfOrNull { it.second } ?: 0
        val intervalMs = viewers.values.minOfOrNull { it.first } ?: Long.MAX_VALUE
        val resized = longSidePx != previewLongSide
        val first = previewIntervalMs == Long.MAX_VALUE
        previewLongSide = longSidePx
        previewIntervalMs = intervalMs.coerceAtLeast(16L)
        // A still screen sends no frames: paint the viewer's picture from the frame we already have.
        pumpHandler?.let { h ->
            h.removeCallbacks(trimPreview)
            if (resized || first) {
                h.removeCallbacks(refreshPreview)
                if (longSidePx > 0) h.post(refreshPreview)
            }
            if (longSidePx == 0) h.postDelayed(trimPreview, 750L)
        }
    }

    /** The viewer's picture (scaled to the size it is shown at); null before the first one. Do not recycle it. */
    fun previewFrame(): Bitmap? = previewBitmap

    /**
     * The one colour of the newest picture, when that is all it is; null = there is something on it. [previewFrame] keeps the
     * last picture with something on it: an app that leaves is followed by an empty frame, and a viewer that drew it at once
     * was a white window for the moment it takes to find out where the app went.
     */
    @Volatile internal var previewFlat: Int? = null
        private set

    /** The latest picture is the white one of [cleared]: no app is here. */
    @Volatile internal var emptied = false; private set

    /**
     * No app has been on this screen since [sinceMs] (elapsed realtime). An app that is moved away often leaves no new
     * frame behind, and its last page went on being shown and read as if it were there. Newer pictures are kept.
     */
    internal fun cleared(sinceMs: Long) {
        synchronized(frameLock) {
            val cur = latestRecord ?: return
            if (released || cur.capturedAtMs >= sinceMs || VScreenActivity.uniform(cur.bitmap)) return
            val empty = Bitmap.createBitmap(cur.bitmap.width, cur.bitmap.height, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }
            val v = _frameVersion.value + 1
            latestRecord = cur.copy(bitmap = empty, version = v, capturedAtMs = SystemClock.elapsedRealtime())
            latestAllZero = false
            emptied = true
            previewFlat = android.graphics.Color.WHITE
            _frameVersion.value = v
        }
        _previewVersion.value += 1
        synchronized(frameSignal) { frameSignal.notifyAll() }
    }

    /** Pump thread only. Returns the populated [scratch] bitmap so [convert] can reuse it without re-copying. */
    private fun drawPreview(img: android.media.Image): Bitmap? {
        return try {
            if (released) return null
            val sc = copyToScratch(img)
            paintPreview(sc, img.width, img.height, bufferTurn)
            sc
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "preview frame failed on display $displayId: ${t.message}")
            null
        }
    }

    /** [src]'s top-left [sw]×[sh] is all one colour (see [VScreenActivity.uniform]): which one, else null. */
    private fun flatColor(src: Bitmap, sw: Int, sh: Int): Int? {
        var lo = 255; var hi = 0; var c = 0
        for (j in 0 until 24) for (i in 0 until 24) {
            c = src.getPixel((sw - 1) * i / 23, (sh - 1) * j / 23)
            // Nothing drawn at all reads as white, as it is shown.
            if (c ushr 24 == 0) c = android.graphics.Color.WHITE
            val l = VScreenActivity.lum(c)
            if (l < lo) lo = l; if (l > hi) hi = l
            if (hi - lo > 12) return null
        }
        return c or (0xff shl 24)
    }

    /** Pump thread only: [src]'s top-left [sw]×[sh], turned by [turn], scaled to the viewer's size. */
    private fun paintPreview(src: Bitmap, sw: Int, sh: Int, turn: Int) {
        val want = previewLongSide
        if (want <= 0 || sw <= 0 || sh <= 0 || src.isRecycled) return
        previewFlat = flatColor(src, sw, sh)
        if (previewFlat != null && previewBitmap != null) {
            lastPreviewMs = SystemClock.elapsedRealtime()
            _previewVersion.value = _previewVersion.value + 1
            return
        }
        val k = minOf(1f, want.toFloat() / maxOf(sw, sh))
        val turned = turn % 180 != 0
        val ow = ((if (turned) sh else sw) * k).toInt().coerceAtLeast(2)
        val oh = ((if (turned) sw else sh) * k).toInt().coerceAtLeast(2)
        previewAt = (previewAt + 1) % previewRing.size
        var b = previewRing[previewAt]
        if (b == null || b.width != ow || b.height != oh) {
            b = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(false) }
            previewRing[previewAt] = b
        }
        val m = android.graphics.Matrix().apply { setScale(ow.toFloat() / (if (turned) sh else sw), oh.toFloat() / (if (turned) sw else sh)) }
        if (turn != 0) {
            m.setScale(k, k); m.postRotate(turn.toFloat())
            val r = android.graphics.RectF(0f, 0f, sw.toFloat(), sh.toFloat()); m.mapRect(r); m.postTranslate(-r.left, -r.top)
        }
        val c = android.graphics.Canvas(b!!)
        // Always clear reused opaque ring slots so a transparent source frame never leaves stale pixels behind.
        c.drawColor(android.graphics.Color.WHITE)
        c.concat(m)
        val box = android.graphics.Rect(0, 0, sw, sh)
        c.drawBitmap(src, box, box, previewPaint)
        previewBitmap = b
        lastPreviewMs = SystemClock.elapsedRealtime()
        _previewVersion.value = _previewVersion.value + 1
    }

    /** Pump thread only: scale [src]'s top-left [sw]×[sh] (rotated by [turn]) down to [VScreenRecorder.MAX_SIDE]. */
    private fun scaleForRecorder(src: Bitmap, sw: Int, sh: Int, turn: Int): Bitmap? {
        if (sw <= 0 || sh <= 0 || src.isRecycled) return null
        val k = minOf(1f, VScreenRecorder.MAX_SIDE.toFloat() / maxOf(sw, sh))
        val turned = turn % 180 != 0
        val ow = ((if (turned) sh else sw) * k).toInt().coerceAtLeast(2)
        val oh = ((if (turned) sw else sh) * k).toInt().coerceAtLeast(2)
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
        val m = android.graphics.Matrix().apply { setScale(ow.toFloat() / (if (turned) sh else sw), oh.toFloat() / (if (turned) sw else sh)) }
        if (turn != 0) {
            m.setScale(k, k); m.postRotate(turn.toFloat())
            val r = android.graphics.RectF(0f, 0f, sw.toFloat(), sh.toFloat()); m.mapRect(r); m.postTranslate(-r.left, -r.top)
        }
        val c = android.graphics.Canvas(out)
        c.concat(m)
        val box = android.graphics.Rect(0, 0, sw, sh)
        c.drawBitmap(src, box, box, previewPaint)
        return out
    }

    /**
     * 1.2: wait for a frame newer than [afterVersion], at most [timeoutMs]; true when one came. Waiters are woken by
     * the frame itself, so loops that watch the screen run when the picture changes instead of on a fixed clock, and a
     * static screen costs nothing.
     */
    fun awaitNewFrame(afterVersion: Long, timeoutMs: Long, urgent: Boolean = false): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        // The background watcher must not defeat the rate limit whenever it waits for the next frame.
        if (urgent && _frameVersion.value <= afterVersion) requestFreshFrame()
        synchronized(frameSignal) {
            while (!released && _frameVersion.value <= afterVersion) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0) return false
                frameSignal.wait(left)
            }
        }
        return !released
    }

    val version: Long get() = _frameVersion.value

    /** The most recent converted frame, or null before the first frame. Do not recycle it. */
    fun latestFrame(): Bitmap? = latest

    // ── v21: power saving ───────────────────────────────────────────────────

    /** The display has no surface: the system turns it off and stops the apps on it (pages are kept). */
    @Volatile var parked = false
        private set

    /** 2.0.4-beta6: park, unpark and [reattachSurface] change the surface one at a time. */
    private val surfaceLock = Any()

    /** Detach the surface. False when it could not be done (the screen keeps running). */
    fun park(): Boolean { synchronized(surfaceLock) {
        if (released || parked) return parked
        val ok = if (shellOwned) VScreenRemoteDisplay.park(displayId).isSuccess
        else runCatching { virtualDisplay?.surface = null; virtualDisplay != null }.getOrDefault(false)
        if (ok) parked = true
        return ok
    } }

    /**
     * 2.0.4-beta6 ([PictureFeed]): hand the same capture surface to the display again when the picture feed went dead,
     * without parking or rebuilding the screen (the app keeps its page). [hard] detaches it first, like a very short
     * park. An app-owned display ignores the same surface given again, so it always goes the hard way. False when
     * parked, released or the system refused.
     */
    fun reattachSurface(hard: Boolean): Boolean { synchronized(surfaceLock) {
        if (released || parked) return false
        val ok = if (shellOwned) {
            val detached = !hard || VScreenRemoteDisplay.park(displayId).isSuccess
            // Never leave the screen without its surface, also when the detach went wrong half way.
            VScreenRemoteDisplay.setSurface(displayId, reader.surface).isSuccess && detached
        } else runCatching {
            val vd = virtualDisplay ?: return false
            vd.surface = null
            vd.surface = reader.surface
            true
        }.getOrDefault(false)
        if (ok) { boost(3_000); requestFreshFrame() }
        AppLogger.warning(TAG, "picture feed reattach on display $displayId (hard=$hard): ${if (ok) "done" else "failed"}")
        return ok
    } }

    /**
     * Hand the display a brand-new ImageReader Surface WITHOUT ever passing null (so the virtual display stays
     * STATE_ON and apps on it never pause). A new BufferQueue producer forces SurfaceFlinger to re-composite even a
     * static display after a temporary compositor suppression (e.g. a main-display FLAG_SECURE window just cleared).
     */
    fun swapReaderSurface(): Boolean { synchronized(surfaceLock) {
        if (released || parked) return false
        if (!ensurePumpAlive()) return false
        val fresh = runCatching { ImageReader.newInstance(physWidth, physHeight, PixelFormat.RGBA_8888, 3) }
            .onFailure { AppLogger.warning(TAG, "swapReaderSurface($displayId): ImageReader failed: ${it.message}") }
            .getOrNull() ?: return false
        val candGen: Long
        synchronized(pumpLock) {
            if (released) { runCatching { fresh.close() }; return false }
            candGen = ++nextReaderGen
            swapCandidateGen = candGen
            attachPumpListenerLocked(fresh, gen = candGen, reuseHandler = true)
        }
        fun retireReaderOnPump(target: ImageReader, targetGen: Long) {
            runCatching { target.setOnImageAvailableListener(null, null) }
            val h = pumpHandler
            val queued = h != null && runCatching {
                h.post {
                    dropHeld(onlyGen = targetGen)
                    com.kilon.agentvscreen.host.quiet("VScreenDisplay:swap-close") { target.close() }
                }
            }.getOrDefault(false)
            if (!queued) runCatching { target.close() }
        }
        val ok = try {
            if (shellOwned) {
                VScreenRemoteDisplay.setSurface(displayId, fresh.surface).isSuccess
            } else runCatching {
                val vd = virtualDisplay ?: return false
                vd.surface = fresh.surface
                true
            }.getOrDefault(false)
        } catch (t: Throwable) {
            swapCandidateGen = -1L
            retireReaderOnPump(fresh, candGen)
            throw t
        }
        if (!ok) {
            swapCandidateGen = -1L
            retireReaderOnPump(fresh, candGen)
            AppLogger.warning(TAG, "swapReaderSurface($displayId): setSurface failed")
            return false
        }
        val old = reader
        val oldGen = activeReaderGen
        reader = fresh
        activeReaderGen = candGen
        swapCandidateGen = -1L
        retireReaderOnPump(old, oldGen)
        boost(3_000)
        requestFreshFrame()
        AppLogger.info(TAG, "swapped ImageReader surface on display $displayId without parking (gen=$candGen)")
        return true
    } }

    /**
     * Return a usable (non-all-zero) frame within a single absolute [timeoutMs] deadline.
     * Returns immediately when a usable frame is already current; when all-zero suppression occurred (e.g. while a
     * display-0 FLAG_SECURE window was visible), waits for a genuinely new usable frame and runs at most one
     * single-flight non-pausing [swapReaderSurface] if the screen is static and no secure host is still visible.
     * Returns null (fail-closed) if no usable frame arrives before the deadline.
     */
    fun awaitUsableFrame(timeoutMs: Long = 700L): Bitmap? {
        if (released) return null
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(1L)
        val leftBeforeCatchUp = deadline - SystemClock.elapsedRealtime()
        if (leftBeforeCatchUp > 0L) catchUp(minOf(CATCH_UP_MS, leftBeforeCatchUp))
        if (!needsUsableRecovery()) return latest
        if (com.kilon.agentvscreen.ui.Surface.anySecureHostVisible) return null
        val waitNatural = minOf(maxOf(1L, (deadline - SystemClock.elapsedRealtime()) / 3L), 200L)
        val firstDeadline = minOf(deadline, SystemClock.elapsedRealtime() + waitNatural)
        requestFreshFrame()
        while (!released && SystemClock.elapsedRealtime() < firstDeadline) {
            if (!needsUsableRecovery()) return latest
            synchronized(frameSignal) {
                val left = firstDeadline - SystemClock.elapsedRealtime()
                if (left > 0L) frameSignal.wait(minOf(left, 25L))
            }
        }
        if (!needsUsableRecovery()) return latest
        if (released || parked || com.kilon.agentvscreen.ui.Surface.anySecureHostVisible) return null
        if (swapInFlight.compareAndSet(false, true)) {
            try {
                if (!released && !parked && needsUsableRecovery() && SystemClock.elapsedRealtime() < deadline) {
                    swapReaderSurface()
                }
            } finally {
                swapInFlight.set(false)
                synchronized(frameSignal) { frameSignal.notifyAll() }
            }
        }
        while (!released && SystemClock.elapsedRealtime() < deadline) {
            if (!needsUsableRecovery()) return latest
            synchronized(frameSignal) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left > 0L) frameSignal.wait(minOf(left, 25L))
            }
        }
        return if (!needsUsableRecovery()) latest else null
    }

    private val reviving = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var reviveAtMs = 0L
    @Volatile private var revives = 0

    /**
     * For whoever watches the screen all the time. A page change can end on an empty frame (seen on a MagicOS phone, in
     * its own Settings), and the page that then stands still sends no other: the watcher would keep the old picture for good. A
     * reader gets out of that with [awaitUsableFrame]; a watcher calls this for as long as [needsUsableRecovery] holds.
     * Never blocks. Tries are further and further apart: a page that forbids screenshots stays empty however often it is asked.
     */
    internal fun revive() {
        if (released || parked) return
        if (!needsUsableRecovery()) { revives = 0; reviveAtMs = 0L; return }
        val now = SystemClock.elapsedRealtime()
        if (now < reviveAtMs || !reviving.compareAndSet(false, true)) return
        reviveAtMs = now + reviveGapMs(revives++)
        Thread({
            try { com.kilon.agentvscreen.host.quiet("vscreen-revive") { awaitUsableFrame() } } finally { reviving.set(false) }
        }, "vscreen-revive").apply { isDaemon = true }.start()
    }

    /** Give the surface back and wait (max ~3 s) for the first new frame. Returns a short note. */
    fun unpark(): String = unparkResult().let { resumeText(it) }

    /** How a wake from the power-save pause went: kept as facts so the note is worded in the reader's language. */
    data class Resume(val kind: Int, val ms: Long)

    fun resumeText(r: Resume): String = when (r.kind) {
        RESUME_RUNNING -> tr(S.vscreen_display_screen_running)
        RESUME_WOKE -> tr(S.vscreen_display_the_screen_just_resumed_from, r.ms)
        RESUME_NO_FRAME -> tr(S.vscreen_display_the_screen_resumed_from_its)
        else -> tr(S.vscreen_display_resuming_the_screen_from_its)
    }

    /**
     * 2.0.0-beta12 (test: one SCREEN_RESUMED note in Chinese in an English reply): the wake can happen on a thread
     * that is not the agent's request (the turn starting), and the note was worded there, in the app's language.
     */
    fun unparkResult(): Resume {
        if (!parked || released) { parked = false; return Resume(RESUME_RUNNING, 0L) }
        val t0 = SystemClock.elapsedRealtime()
        fun attach(): Boolean = synchronized(surfaceLock) {
            if (shellOwned) VScreenRemoteDisplay.setSurface(displayId, reader.surface).isSuccess
            else runCatching { virtualDisplay?.surface = reader.surface; true }.getOrDefault(false)
        }
        var ok = synchronized(surfaceLock) { attach().also { parked = false } }
        boost(3_000)
        val deadline = t0 + 3_000
        var halfRetried = false
        while (SystemClock.elapsedRealtime() < deadline && lastFrameAtMs < t0) {
            if (!halfRetried && SystemClock.elapsedRealtime() - t0 > 1_500) { halfRetried = true; ok = attach() || ok }
            Thread.sleep(50)
        }
        val woke = lastFrameAtMs >= t0
        return when {
            woke -> Resume(RESUME_WOKE, SystemClock.elapsedRealtime() - t0)
            ok -> Resume(RESUME_NO_FRAME, 0L)
            else -> Resume(RESUME_FAILED, 0L)
        }
    }

    /** Latest frame together with its version number (for OCR caching and stale checks). */
    fun latestWithVersion(): Pair<Bitmap, Long>? {
        val b = latest ?: return null
        return synchronized(frameLock) {
            val rec = latestRecord ?: return@synchronized (b to _frameVersion.value)
            rec.bitmap to rec.version
        }
    }

    /** Atomically returns the latest usable (non-suppressed) frame and its version, or null if suppressed/unavailable. */
    fun latestUsableWithVersion(): Pair<Bitmap, Long>? {
        if (needsUsableRecovery()) return null
        val b = latest ?: return null
        return synchronized(frameLock) {
            if (latestAllZero) return@synchronized null
            val rec = latestRecord ?: return@synchronized null
            rec.bitmap to rec.version
        }
    }

    /** Make the pump convert the very next frame regardless of the throttle, and deliver a frame it holds back now. */
    fun requestFreshFrame() {
        ensurePumpAlive()
        throttle.request(SystemClock.elapsedRealtime())
        // 2.0.4-beta7: a frame the throttle put aside is the newest picture there is (the pump looks again after it
        // holds one, so a frame put aside while this runs is not missed either).
        if (heldAtMs >= 0L) pumpHandler?.let { h -> h.removeCallbacks(flushPending); h.post(flushPending) }
    }

    /**
     * 2.0.4-beta7: between commands the pump converts about one frame a second and holds the newest one back until
     * then. Deliver it now and wait (at most [timeoutMs]) until it, or a newer frame, is the latest one, so a command
     * or a closed-loop check starts from the picture the screen shows now, not from one up to a second old. Returns at
     * once when nothing is held back (a static screen). Not on the frame pump thread.
     */
    fun catchUp(timeoutMs: Long = CATCH_UP_MS) {
        val held = heldAtMs
        if (released || held < 0L || Thread.currentThread() === thread) return
        requestFreshFrame()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        synchronized(frameSignal) {
            while (!released && heldAtMs >= 0L && latestCaptureAtMs < held) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0L) break
                frameSignal.wait(minOf(left, 20L))
            }
        }
    }

    /**
     * A frame at least as new as [notOlderThanMs] (elapsed realtime), waiting
     * up to [timeoutMs] for one. Used by screenshots taken right after an
     * action, so the agent sees the result of what it just did.
     */
    fun awaitFrameAfter(notOlderThanMs: Long, timeoutMs: Long): Bitmap? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        // Force the next frame to be converted regardless of the throttle.
        requestFreshFrame()
        while (SystemClock.elapsedRealtime() < deadline) {
            if (latestCaptureAtMs >= notOlderThanMs && !latestAllZero) latest?.let { return it }
            synchronized(frameSignal) { frameSignal.wait((deadline - SystemClock.elapsedRealtime()).coerceIn(1L, 30L)) }
        }
        // A static screen produces no new frames; the last one is still correct when not suppressed.
        return if (!latestAllZero) latest else null
    }

    fun release() {
        val activeReader: ImageReader
        synchronized(surfaceLock) {
            if (released) return
            released = true
            activeReader = reader
            swapCandidateGen = -1L
        }
        pumpWatchdog?.markStopped()
        pumpWatchdog = null
        listener?.let { l -> runCatching { (watchContext?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(l) } }
        listener = null
        com.kilon.agentvscreen.host.quiet("VScreenDisplay:403") { activeReader.setOnImageAvailableListener(null, null) }
        val h = pumpHandler
        synchronized(this) { viewers.clear(); previewLongSide = 0; previewIntervalMs = Long.MAX_VALUE }
        colorWatches.clear()
        frameTap = null
        takeColorFastRecordFrame()?.first?.recycle()
        h?.removeCallbacks(flushPending)
        h?.removeCallbacks(showPending)
        h?.removeCallbacks(refreshPreview)
        h?.removeCallbacks(trimPreview)
        synchronized(frameSignal) { frameSignal.notifyAll() }
        synchronized(colorSignal) { colorSignal.notifyAll() }
        if (shellOwned) runCatching { VScreenRemoteDisplay.release(displayId) }
        else runCatching { virtualDisplay?.release() }
        // The reader is closed on the pump thread: convert() runs there and reads the image's
        // native buffer. Closing it from this thread while a frame was being copied crashed the
        // whole process (seen right after a rebuild), which took the screen and the chat down.
        val queued = h != null && runCatching {
            h.post {
                dropHeld()
                dropPreviewBuffers()
                com.kilon.agentvscreen.host.quiet("VScreenDisplay:414") { activeReader.close() }
            }
        }.getOrDefault(false)
        if (!queued) { dropHeld(); dropPreviewBuffers(); runCatching { activeReader.close() } }
        com.kilon.agentvscreen.host.quiet("VScreenDisplay:418") { thread.quitSafely() }
        synchronized(frameLock) { latestRecord = null }
    }

    companion object {
        const val RESUME_RUNNING = 0
        const val RESUME_WOKE = 1
        const val RESUME_NO_FRAME = 2
        const val RESUME_FAILED = 3
        private const val TAG = "VScreenDisplay"
        const val DEFAULT_FRAME_INTERVAL_MS = 120L

        /** 2.0.4-beta7: longest [catchUp] wait for a held-back frame (one conversion, normally a few ms). */
        const val CATCH_UP_MS = 300L

        /**
         * 2.0.4-beta5 (rainbow: a game on the background screen made the phone hot and stutter, seconds per frame, while
         * the agent was thinking): every converted frame is a new full-size bitmap (1264x2800 is about 14 MB), and a
         * screen that never stops moving delivered one every [DEFAULT_FRAME_INTERVAL_MS] whether anything used it or
         * not. Between commands nothing acts on the screen; the readers that run then (the background reading, the
         * recording track, watch rules) take at most about one frame a second. So the full rate is kept only while a
         * command runs, the user holds the screen or a lesson is recorded, and a boost always wins. A static screen
         * delivers no frames either way, and a caller that needs the picture now asks for it ([requestFreshFrame]).
         */
        const val IDLE_FRAME_INTERVAL_MS = 1_000L

        /** How long until a viewer that got a picture [sinceMs] ago and wants one every [intervalMs] takes the next; never without a viewer. */
        internal fun previewWaitMs(sinceMs: Long, intervalMs: Long): Long = if (intervalMs == Long.MAX_VALUE) Long.MAX_VALUE else (intervalMs - sinceMs).coerceAtLeast(0L)

        /** The shortest time between two full conversions. Pure, for tests. */
        internal fun frameIntervalFor(nowMs: Long, boostUntilMs: Long, minIntervalMs: Long, live: Boolean): Long = when {
            nowMs < boostUntilMs -> minOf(33L, minIntervalMs)
            live -> minIntervalMs
            else -> maxOf(minIntervalMs, IDLE_FRAME_INTERVAL_MS)
        }

        /** Something acts on or watches the screen live: a command, the user's takeover, a lesson being shown. */
        internal fun liveWanted(): Boolean = runCatching {
            BackgroundOperation.commandsInFlight > 0 ||
                BackgroundOperation.state.value.takeoverSessionId != null ||
                com.kilon.agentvscreen.cmd.Teach.lesson.value.let {
                    it is com.kilon.agentvscreen.cmd.Lesson.Ready || it is com.kilon.agentvscreen.cmd.Lesson.Recording ||
                        it is com.kilon.agentvscreen.cmd.Lesson.Ending
                }
        }.getOrDefault(true)
        private var generationCounter = 0L

        /**
         * Pure mean-color sampler over `(2*radius+1)^2` pixels around upright coordinate ([x], [y]) directly from
         * a raw RGBA_8888 [buf] of size [rawW]x[rawH] rotated clockwise by [turn] degrees. Does not mutate [buf]'s
         * position or limit. Returns null when ([x], [y]) is out of bounds.
         */
        internal fun sampleRgbaColor(
            buf: java.nio.ByteBuffer,
            rawW: Int,
            rawH: Int,
            rowStride: Int,
            pixelStride: Int,
            turn: Int,
            x: Int,
            y: Int,
            radius: Int = 2,
        ): Int? {
            if (rawW <= 0 || rawH <= 0 || pixelStride < 3 || rowStride < rawW * pixelStride) return null
            val t = ((turn % 360) + 360) % 360
            val fw = if (t == 90 || t == 270) rawH else rawW
            val fh = if (t == 90 || t == 270) rawW else rawH
            if (x !in 0 until fw || y !in 0 until fh) return null
            val lim = buf.limit()
            var sr = 0
            var sg = 0
            var sb = 0
            var n = 0
            for (dy in -radius..radius) {
                val py = (y + dy).coerceIn(0, fh - 1)
                for (dx in -radius..radius) {
                    val px = (x + dx).coerceIn(0, fw - 1)
                    val sx: Int
                    val sy: Int
                    when (t) {
                        90 -> { sx = py; sy = rawH - 1 - px }
                        180 -> { sx = rawW - 1 - px; sy = rawH - 1 - py }
                        270 -> { sx = rawW - 1 - py; sy = px }
                        else -> { sx = px; sy = py }
                    }
                    val off = sy * rowStride + sx * pixelStride
                    if (off < 0 || off + 2 >= lim) continue
                    sr += buf.get(off).toInt() and 0xFF
                    sg += buf.get(off + 1).toInt() and 0xFF
                    sb += buf.get(off + 2).toInt() and 0xFF
                    n++
                }
            }
            if (n == 0) return null
            return android.graphics.Color.rgb(sr / n, sg / n, sb / n)
        }

        /** 2.0.0-beta5 (5.7 #1): minimum preview & full-frame refresh cadence during colorFastMode (500ms). */
        const val COLOR_FAST_INTERVAL_MS = 500L

        internal data class RawPlaneSample(
            val centerHex: String,
            val minAlpha: Int,
            val maxAlpha: Int,
            val minLum: Int,
            val maxLum: Int,
            val uniform: Boolean,
        )

        /**
         * API 37 (Android 17) allows ImageReader to deliver buffers whose format differs from RGBA_8888 (e.g.
         * RGBX_8888, where the 4th byte is undefined/0x00). Force opaque alpha only when the reported format has no
         * alpha channel; never mask RGBA_8888 transparency blindly.
         */
        internal fun shouldForceOpaque(imgFormat: Int, hwFormat: Int): Boolean {
            if (imgFormat == PixelFormat.RGBX_8888) return true
            if (android.os.Build.VERSION.SDK_INT >= 28 && hwFormat == android.hardware.HardwareBuffer.RGBX_8888) return true
            return false
        }

        internal fun formatName(fmt: Int): String = when (fmt) {
            -1 -> "none"
            PixelFormat.RGBA_8888 -> "RGBA_8888"
            PixelFormat.RGBX_8888 -> "RGBX_8888"
            PixelFormat.RGB_888 -> "RGB_888"
            PixelFormat.RGB_565 -> "RGB_565"
            0x2B -> "RGBA_1010102"
            else -> "0x${fmt.toString(16)}"
        }

        /** Ensure an ARGB_8888 Bitmap backed by an RGBX_8888 plane has alpha 0xFF so white-canvas draws stay visible. */
        internal fun forceBitmapOpaque(bmp: Bitmap): Bitmap {
            val out = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
            val w = out.width; val h = out.height
            if (w <= 0 || h <= 0) return out
            val row = IntArray(w)
            for (y in 0 until h) {
                out.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) row[x] = row[x] or (0xFF shl 24)
                out.setPixels(row, 0, w, 0, y, w, 1)
            }
            out.setHasAlpha(false)
            return out
        }

        /** How long after try [n] (from 0) of [revive] the next one may come. */
        internal fun reviveGapMs(n: Int): Long = (1_000L shl n.coerceIn(0, 4)).coerceAtMost(10_000L)

        /**
         * Pure read-only 5x5 probe directly on [buf] (without mutating buffer position/limit).
         * Reports exact raw RGBA bytes (R,G,B,A) at center plus min/max alpha and luminance across the frame.
         */
        internal fun sampleRawPlane(
            buf: java.nio.ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int,
        ): RawPlaneSample? {
            if (width < 4 || height < 4 || pixelStride < 3 || rowStride < width * pixelStride) return null
            val lim = buf.limit()
            fun readRgba(px: Int, py: Int): IntArray? {
                val off = py * rowStride + px * pixelStride
                if (off < 0 || off + 2 >= lim) return null
                val r = buf.get(off).toInt() and 0xFF
                val g = buf.get(off + 1).toInt() and 0xFF
                val b = buf.get(off + 2).toInt() and 0xFF
                val a = if (pixelStride >= 4 && off + 3 < lim) (buf.get(off + 3).toInt() and 0xFF) else 0xFF
                return intArrayOf(r, g, b, a)
            }
            val mid = readRgba(width / 2, height / 2) ?: return null
            val midHex = String.format(java.util.Locale.ROOT, "rgba(%02X,%02X,%02X,%02X)", mid[0], mid[1], mid[2], mid[3])
            var minA = 255; var maxA = 0
            var minL = 255; var maxL = 0
            var count = 0
            for (j in 0 until 5) {
                val py = (height - 1) * j / 4
                for (i in 0 until 5) {
                    val px = (width - 1) * i / 4
                    val c = readRgba(px, py) ?: continue
                    val l = (c[0] * 3 + c[1] * 6 + c[2]) / 10
                    if (c[3] < minA) minA = c[3]
                    if (c[3] > maxA) maxA = c[3]
                    if (l < minL) minL = l
                    if (l > maxL) maxL = l
                    count++
                }
            }
            if (count == 0) return null
            return RawPlaneSample(midHex, minA, maxA, minL, maxL, (maxL - minL) <= 12 && (maxA - minA) <= 12)
        }

        /**
         * Stride-aware exact check for a completely zeroed RGBA buffer (every active pixel's R, G, B, and A == 0,
         * ignoring row-stride padding beyond [width] * [pixelStride]). Fast-fails on the first non-zero sample among
         * center + 5x5 grid (<5 us on any normal opaque frame, including solid opaque black alpha=255), and performs
         * an exact full active-pixel scan only when all 26 sample points are (0,0,0,0). Does not mutate [buf].
         */
        internal fun isAllZeroRgba(
            buf: java.nio.ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int,
        ): Boolean {
            if (width <= 0 || height <= 0 || pixelStride < 4 || rowStride < width * pixelStride) return false
            val lim = buf.limit()
            val lastNeeded = (height - 1) * rowStride + (width - 1) * pixelStride + 3
            if (lastNeeded >= lim) return false
            fun pixelNonZero(px: Int, py: Int): Boolean {
                val off = py * rowStride + px * pixelStride
                return (buf.get(off).toInt() or buf.get(off + 1).toInt() or buf.get(off + 2).toInt() or buf.get(off + 3).toInt()) != 0
            }
            if (pixelNonZero(width / 2, height / 2)) return false
            for (j in 0 until 5) {
                val py = if (height == 1) 0 else (height - 1) * j / 4
                for (i in 0 until 5) {
                    val px = if (width == 1) 0 else (width - 1) * i / 4
                    if (pixelNonZero(px, py)) return false
                }
            }
            // Fast 26-point probe was all zero: verify every active pixel (excluding row padding).
            val rowBytes = width * pixelStride
            if (pixelStride == 4) {
                val rowBuf = ByteArray(rowBytes)
                val dup = buf.duplicate()
                for (y in 0 until height) {
                    dup.position(y * rowStride)
                    dup.get(rowBuf, 0, rowBytes)
                    var i = 0
                    while (i < rowBytes) {
                        if (rowBuf[i].toInt() != 0) return false
                        i++
                    }
                }
                return true
            }
            for (y in 0 until height) {
                val rowBase = y * rowStride
                for (x in 0 until width) {
                    val off = rowBase + x * pixelStride
                    if ((buf.get(off).toInt() or buf.get(off + 1).toInt() or buf.get(off + 2).toInt() or buf.get(off + 3).toInt()) != 0) {
                        return false
                    }
                }
            }
            return true
        }

        /** Pure check for whether a preview + full-frame conversion is due during [colorFastMode]. */
        internal fun colorFastFrameDue(
            nowMs: Long,
            lastFrameMs: Long,
            intervalMs: Long = COLOR_FAST_INTERVAL_MS,
        ): Boolean = lastFrameMs <= 0L || nowMs - lastFrameMs >= intervalMs

        /** Why the last shell-display attempt failed (null = it worked). Shown in launch errors. */
        @Volatile var lastRemoteError: String? = null
            private set

        /**
         * Take over a display the Shizuku service still holds from a previous
         * app process: give it a fresh ImageReader surface. Null on failure.
         */
        internal fun adopt(e: VScreenRemoteDisplay.Existing): VScreenDisplay? {
            // 1.4.2-beta6: the reader first, the thread only once it exists (a reader that failed left a thread behind).
            val reader = runCatching { ImageReader.newInstance(e.width, e.height, PixelFormat.RGBA_8888, 3) }
                .onFailure { AppLogger.warning(TAG, "adopt ${e.displayId}: no image reader: ${it.message}") }.getOrNull() ?: return null
            val thread = HandlerThread("minis-vscreen-frames").apply { start() }
            val r = runCatching { VScreenRemoteDisplay.setSurface(e.displayId, reader.surface) }.getOrElse { Result.failure(it) }
            if (r.isFailure) {
                AppLogger.warning(TAG, "adopt ${e.displayId} failed: ${r.exceptionOrNull()?.message}")
                runCatching { reader.close() }; thread.quitSafely()
                return null
            }
            val gen = synchronized(this) { ++generationCounter }
            val d = VScreenDisplay(e.displayId, e.width, e.height, e.dpi, gen, true, null, reader, thread,
                shellOwned = true, trusted = VScreenDisplayService.isTrusted(e.flags), flags = e.flags)
            d.startPump()
            AppLogger.info(TAG, "adopted shell display ${e.displayId} gen=$gen")
            return d
        }

        /**
         * Create the display. Returns the display or an error string, never
         * throws. Runs on any thread.
         */
        fun create(context: Context, name: String, width: Int, height: Int, dpi: Int): Result<VScreenDisplay> {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                ?: return Result.failure(IllegalStateException("DisplayManager unavailable"))
            val reader = runCatching { ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3) }
                .getOrElse { return Result.failure(IllegalStateException("ImageReader ${width}x$height: ${it.message}", it)) }
            val thread = HandlerThread("minis-vscreen-frames").apply { start() }
            // Preferred: a shell-owned (and on Android 13+ trusted) display made by
            // the Shizuku UserService. An app-owned display is untrusted: the system
            // refuses `am start --display` from the shell uid and silently opens the
            // app on the main screen instead.
            val remote = VScreenRemoteDisplay.create(name, width, height, dpi, reader.surface)
            remote.onSuccess { r ->
                lastRemoteError = null
                val gen = synchronized(this) { ++generationCounter }
                val d = VScreenDisplay(r.displayId, width, height, dpi, gen, true, null, reader, thread,
                    shellOwned = true, trusted = r.trusted, flags = r.flags)
                d.startPump()
                AppLogger.info(TAG, "created shell display ${d.displayId} ${width}x$height@$dpi flags=${r.flags} trusted=${r.trusted} gen=$gen")
                return Result.success(d)
            }
            lastRemoteError = remote.exceptionOrNull()?.techMessage() ?: "unknown"
            AppLogger.warning(TAG, "shell display unavailable ($lastRemoteError); falling back to an app-owned display")
            fun attempt(flags: Int): VirtualDisplay? = runCatching {
                dm.createVirtualDisplay(name, width, height, dpi, reader.surface, flags, null, Handler(thread.looper))
            }.onFailure {
                AppLogger.warning(TAG, "createVirtualDisplay(flags=$flags) failed: ${it.message}")
            }.getOrNull()

            val publicFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            var isPublic = true
            val vd = attempt(publicFlags)
                ?: attempt(DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY).also { isPublic = false }
            if (vd == null) {
                com.kilon.agentvscreen.host.quiet("VScreenDisplay:489") { reader.close() }
                thread.quitSafely()
                return Result.failure(
                    IllegalStateException(tr(S.vscreen_display_the_system_refused_to_create)),
                )
            }
            val gen = synchronized(this) { ++generationCounter }
            val d = VScreenDisplay(vd.display.displayId, width, height, dpi, gen, isPublic, vd, reader, thread)
            d.startPump()
            AppLogger.info(TAG, "created display ${d.displayId} ${width}x$height@$dpi public=$isPublic gen=$gen")
            return Result.success(d)
        }
    }
}
