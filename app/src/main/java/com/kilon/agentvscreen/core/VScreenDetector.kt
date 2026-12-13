package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.kilon.agentvscreen.host.AppLogger
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * [vscreen] 2.0: the optional textless-element detector. It finds things a finger can tap that OCR cannot name
 * (icons, ×, switches, drawn buttons), so an agent gets a point for them instead of guessing coordinates.
 *
 * The weights are AGPL-3.0 (trained from Ultralytics YOLO / OmniParser icon_detect, tools/detector), the app is
 * MIT: the small model ships as a separate file in assets/vscreen-detector/ and a larger one can be downloaded
 * ([DetectorModels]). Nothing runs until the user has seen the model's license notice in Settings
 * ([licenseAccepted]). Notice not accepted, switched off, or failed to load = [detect] returns null and every caller
 * behaves exactly as without the feature.
 *
 * Model contract (tools/detector/README.md): input [1,3,H,W] float 0..1 RGB, the frame scaled to fit and anchored
 * top-left, the rest filled with 114/255; output [1,5,N] = cx, cy, w, h (input pixels), score. NMS happens here.
 *
 * A native crash inside the runtime would take the screen service down with it, so (like the OCR engines) a run is
 * marked in prefs before it starts and cleared after; a mark found on the next start means the last run died, and
 * the detector stays off until the user switches it on again.
 */
object VScreenDetector {
    private const val TAG = "VScreenDetector"
    private const val PREFS = "vscreen_detector"
    private const val K_ON = "on"
    private const val K_RUNNING = "running"
    private const val K_CRASHED = "crashed"
    private const val K_LICENSE = "license_ok"
    private const val K_DECLINED = "license_skipped"
    private const val K_VERIFIED_TAG = "verified_tag"
    private const val K_VERIFIED_COUNT = "verified_count"
    /** 2.0.0-beta8 (D): write synchronous crash-guard sentinel only for the first 3 runs of a model+versionCode. */
    internal const val VERIFY_RUNS = 3
    /** At most this many hits are kept per frame (the list is for tapping, not for counting). */
    const val MAX_HITS = 60

    data class Hit(val box: Rect, val score: Float)

    private class Engine(val env: OrtEnvironment, val session: OrtSession, val model: DetectorModels.Installed)

    @Volatile private var engine: Engine? = null
    @Volatile private var loadError: String? = null
    /** Runs using the engine now (taken inside [acquire], under the object lock), and when the last one ended. */
    private var inUse = 0
    @Volatile private var lastUse = 0L

    /** Since when the loaded engine is unused; null when not loaded. A run in progress counts as use now. */
    @Synchronized
    fun idleSince(): Long? = if (engine == null) null else if (inUse > 0) SystemClock.elapsedRealtime() else lastUse

    /** Close the engine when no run is using it ([ModelIdle], service stop). True when closed. */
    @Synchronized
    fun releaseIfIdle(): Boolean {
        if (engine == null || inUse > 0) return false
        close()
        AppLogger.info(TAG, "released the detector model")
        return true
    }

    @Synchronized
    private fun acquire(ctx: Context): Engine? = engine(ctx)?.also { inUse++ }

    @Synchronized
    private fun done() {
        inUse = (inUse - 1).coerceAtLeast(0)
        lastUse = SystemClock.elapsedRealtime()
    }
    @Volatile var lastMs = 0L; private set
    @Volatile private var checked = false
    @Volatile private var verifiedCacheTag: String? = null
    /** The last frame looked at, per display: a snapshot of an unchanged frame does not run the model again. */
    private val last = HashMap<Int, Pair<Long, List<Hit>?>>()

    /** [detect] for frame [version] of [displayId], reusing the answer for the same frame. */
    fun detectFrame(displayId: Int, frame: Bitmap, version: Long): List<Hit>? {
        synchronized(last) { last[displayId]?.let { if (it.first == version) return it.second } }
        val r = detect(frame)
        synchronized(last) { last[displayId] = version to r }
        return r
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal fun verifyTag(sha256: String, versionCode: Int = com.kilon.agentvscreen.BuildConfig.VERSION_CODE): String =
        "$sha256@$versionCode"

    internal fun isVerified(ctx: Context, sha256: String, versionCode: Int = com.kilon.agentvscreen.BuildConfig.VERSION_CODE): Boolean {
        val want = verifyTag(sha256, versionCode)
        if (verifiedCacheTag == want) return true
        val p = prefs(ctx)
        val ok = p.getString(K_VERIFIED_TAG, null) == want && p.getInt(K_VERIFIED_COUNT, 0) >= VERIFY_RUNS
        if (ok) verifiedCacheTag = want
        return ok
    }

    internal fun noteVerifiedRun(ctx: Context, sha256: String, versionCode: Int = com.kilon.agentvscreen.BuildConfig.VERSION_CODE): Int {
        val want = verifyTag(sha256, versionCode)
        val p = prefs(ctx)
        val prevTag = p.getString(K_VERIFIED_TAG, null)
        val next = (if (prevTag == want) p.getInt(K_VERIFIED_COUNT, 0) else 0) + 1
        p.edit()
            .putBoolean(K_RUNNING, false)
            .putString(K_VERIFIED_TAG, want)
            .putInt(K_VERIFIED_COUNT, next.coerceAtMost(VERIFY_RUNS))
            .apply()
        if (next >= VERIFY_RUNS) verifiedCacheTag = want
        return next
    }

    /** The user has seen the model's license notice (AGPL-3.0, separate from the app) and turned the feature on. */
    fun licenseAccepted(ctx: Context): Boolean = prefs(ctx).getBoolean(K_LICENSE, false)
    fun acceptLicense(ctx: Context) { prefs(ctx).edit().putBoolean(K_LICENSE, true).putBoolean(K_ON, true).apply(); reset(ctx) }
    /** The user skipped the first-run step: it stops asking there; Settings can still turn it on. */
    fun declined(ctx: Context): Boolean = prefs(ctx).getBoolean(K_DECLINED, false)
    fun decline(ctx: Context) { prefs(ctx).edit().putBoolean(K_DECLINED, true).apply() }

    /** The license notice, word for word the same in first-run setup and Settings. */
    fun licenseNote(): String = tr(S.vscreen_detector_the_model_is_a_separate, DetectorModels.LICENSE)

    /** The user's switch (on once the license notice is accepted). */
    fun switchedOn(ctx: Context): Boolean = prefs(ctx).getBoolean(K_ON, true)
    /** Switching on also clears a crash mark or load error: the user asked to try again. */
    fun setSwitchedOn(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean(K_ON, on).apply(); if (on) reset(ctx) else close() }

    /** Why the detector is not running even though a model is installed (a crash, a load error), or null. */
    fun problem(ctx: Context): String? = prefs(ctx).getString(K_CRASHED, null) ?: loadError

    /** License notice accepted, switched on, a model present, and not disabled by a crash. */
    fun active(ctx: Context? = BackgroundOperation.appContextOrNull()): Boolean =
        ctx != null && licenseAccepted(ctx) && switchedOn(ctx) && prefs(ctx).getString(K_CRASHED, null) == null && loadError == null && DetectorModels.installed(ctx) != null

    /** Called once when the service process starts: a run mark left behind means that run killed the process. */
    fun checkLastRun(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean(K_RUNNING, false)) {
            AppLogger.warning(TAG, "the last detector run did not finish (native crash?): detector disabled until reinstalled")
            p.edit().putBoolean(K_RUNNING, false).putString(K_CRASHED, "last run crashed the service; switch it on again in Settings to retry").apply()
        }
    }

    /** A new model was installed (or removed): forget the old session and any crash mark. */
    @Synchronized
    fun reset(ctx: Context) {
        close()
        loadError = null
        verifiedCacheTag = null
        prefs(ctx).edit()
            .remove(K_CRASHED)
            .remove(K_VERIFIED_TAG)
            .remove(K_VERIFIED_COUNT)
            .putBoolean(K_RUNNING, false)
            .apply()
    }

    @Synchronized
    fun close() {
        engine?.let { runCatching { it.session.close() } }
        engine = null
        synchronized(last) { last.clear() }
    }

    @Synchronized
    private fun engine(ctx: Context): Engine? {
        val m = DetectorModels.installed(ctx) ?: return null
        engine?.let { if (it.model.sha256 == m.sha256) return it; close() }
        if (loadError != null) return null
        return try {
            val appCtx = ctx.applicationContext
            val env = OnnxRuntime.environment(appCtx)
            val s = OnnxRuntime.sessionOptions(appCtx, OrtSession.SessionOptions.OptLevel.ALL_OPT)
                .use { env.createSession(DetectorModels.ensureFile(appCtx, m).absolutePath, it) }
            lastUse = SystemClock.elapsedRealtime()
            ModelIdle.used()
            Engine(env, s, m).also { engine = it }
        } catch (t: Throwable) {
            loadError = "${t.javaClass.simpleName}: ${t.message?.take(160)}"
            AppLogger.warning(TAG, "load failed: $loadError")
            null
        }
    }

    /**
     * Tappable things on [frame] (frame pixels), best first; null = the detector is not available (not installed,
     * off, failed). Takes tens to a few hundred ms; call it off the main thread.
     */
    fun detect(frame: Bitmap, ctx: Context? = BackgroundOperation.appContextOrNull()): List<Hit>? {
        if (com.kilon.agentvscreen.host.ThermalGuard.limited) return null
        if (ctx == null) return null
        if (!checked) { checked = true; checkLastRun(ctx) }
        if (!active(ctx)) return null
        val e = acquire(ctx) ?: return null
        try { return detectWith(e, ctx, frame) } finally { done() }
    }

    private fun detectWith(e: Engine, ctx: Context, frame: Bitmap): List<Hit>? {
        val m = e.model
        val p = prefs(ctx)
        val t0 = SystemClock.elapsedRealtime()
        val needSentinel = !isVerified(ctx, m.sha256)
        if (needSentinel) p.edit().putBoolean(K_RUNNING, true).commit()
        var succeeded = false
        try {
            val lb = DetectorMath.letterbox(frame.width, frame.height, m.inW, m.inH)
            val scaled = Bitmap.createScaledBitmap(frame, lb.w, lb.h, true)
            val px = IntArray(lb.w * lb.h)
            scaled.getPixels(px, 0, lb.w, 0, 0, lb.w, lb.h)
            if (scaled !== frame) scaled.recycle()
            val plane = m.inW * m.inH
            val buf = FloatArray(3 * plane) { 114f / 255f }
            for (y in 0 until lb.h) for (x in 0 until lb.w) {
                val c = px[y * lb.w + x]; val i = y * m.inW + x
                buf[i] = ((c shr 16) and 255) / 255f; buf[plane + i] = ((c shr 8) and 255) / 255f; buf[2 * plane + i] = (c and 255) / 255f
            }
            val detShape = longArrayOf(1, 3, m.inH.toLong(), m.inW.toLong())
            val out = OnnxTensor.createTensor(e.env, FloatBuffer.wrap(buf), detShape).use { input ->
                OnnxRuntime.runInference(ctx, "detector:${m.id}", detShape) {
                    e.session.run(mapOf(e.session.inputNames.first() to input)).use { r ->
                        val t = r[0] as OnnxTensor
                        val shape = t.info.shape
                        val fb = t.floatBuffer
                        val arr = FloatArray(fb.remaining()); fb.get(arr)
                        DetectorMath.decode(arr, shape[1].toInt(), shape[2].toInt(), m.threshold, lb.scale, frame.width, frame.height)
                    }
                }
            }
            lastMs = SystemClock.elapsedRealtime() - t0
            succeeded = true
            return out.take(MAX_HITS)
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "detect failed: ${t.javaClass.simpleName}: ${t.message?.take(160)}")
            return null
        } finally {
            if (needSentinel) {
                if (succeeded) noteVerifiedRun(ctx, m.sha256)
                else p.edit().putBoolean(K_RUNNING, false).apply()
            }
        }
    }

    /** One line for `diag` and the settings page. */
    fun status(ctx: Context): String {
        val m = DetectorModels.installed(ctx) ?: return "no model in this build"
        val prob = problem(ctx)
        return "${m.id} ${m.inW}x${m.inH} thr ${m.threshold} (${m.source}) " + when {
            !licenseAccepted(ctx) -> "off: license notice not accepted yet (Settings)"
            prob != null -> "OFF: $prob"
            !switchedOn(ctx) -> "switched off"
            else -> "on" + if (lastMs > 0) ", last run ${lastMs} ms" else ""
        }
    }
}

/** Pure parts of the detector (unit-tested on the JVM). */
internal object DetectorMath {
    class Letterbox(val w: Int, val h: Int, val scale: Double)

    /** The frame scaled to fit [inW]x[inH] keeping its shape (anchored top-left; the rest is padding). */
    fun letterbox(fw: Int, fh: Int, inW: Int, inH: Int): Letterbox {
        val s = min(inW.toDouble() / fw, inH.toDouble() / fh)
        return Letterbox(max(1, min(inW, (fw * s).roundToInt())), max(1, min(inH, (fh * s).roundToInt())), s)
    }

    /**
     * Raw head output [1, rows, n] (rows = 4 box + 1 score) -> hits in frame pixels: score >= [thr], greedy NMS at
     * IoU [iou], boxes clipped to the frame, best first.
     */
    fun decode(out: FloatArray, rows: Int, n: Int, thr: Float, scale: Double, fw: Int, fh: Int, iou: Float = 0.5f): List<VScreenDetector.Hit> {
        require(rows >= 5 && out.size >= rows * n)
        val cand = ArrayList<Int>()
        for (j in 0 until n) if (out[4 * n + j] >= thr) cand += j
        cand.sortByDescending { out[4 * n + it] }
        val boxes = ArrayList<FloatArray>(); val scores = ArrayList<Float>()
        for (j in cand) {
            val cx = out[j]; val cy = out[n + j]; val w = out[2 * n + j]; val h = out[3 * n + j]
            val b = floatArrayOf(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
            if (boxes.any { iou(it, b) >= iou }) continue
            boxes += b; scores += out[4 * n + j]
            if (boxes.size >= VScreenDetector.MAX_HITS) break
        }
        return boxes.mapIndexedNotNull { i, b ->
            val r = Rect((b[0] / scale).roundToInt().coerceIn(0, fw), (b[1] / scale).roundToInt().coerceIn(0, fh),
                (b[2] / scale).roundToInt().coerceIn(0, fw), (b[3] / scale).roundToInt().coerceIn(0, fh))
            if (r.width() < 4 || r.height() < 4) null else VScreenDetector.Hit(r, scores[i])
        }
    }

    fun iou(a: FloatArray, b: FloatArray): Float {
        val ix = max(0f, min(a[2], b[2]) - max(a[0], b[0])); val iy = max(0f, min(a[3], b[3]) - max(a[1], b[1]))
        val inter = ix * iy
        val u = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
        return if (u > 0) inter / u else 0f
    }
}
