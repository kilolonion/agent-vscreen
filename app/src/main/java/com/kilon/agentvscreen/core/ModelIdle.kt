package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.host.AppLogger
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 2.0.4 (issue #124): the reading models (PP-OCR, the element detector, ML Kit) hold tens to hundreds of MB of native
 * memory while loaded. Before, they were released only when the service stopped, so in Always running they stayed for
 * the life of the process, and the detector and ML Kit were never released at all. Now their lifetime follows use, in
 * every service mode: each model says since when it is unused, and a model unused for [IDLE_MS] is closed. The next
 * reading loads it again. A model in use (a reading running) is never closed.
 */
internal object ModelIdle {
    private const val TAG = "ModelIdle"
    const val IDLE_MS = 5 * 60_000L
    private const val TICK_MS = 30_000L

    /** One model. [idleSince]: elapsed-realtime of its last use, null when not loaded. [release]: false when in use. */
    class Model(val name: String, val idleSince: () -> Long?, val release: () -> Boolean)

    private val models: List<Model> by lazy {
        listOf(
            Model("pp-ocr", { VScreenPaddleOcr.idleSince() }) { VScreenPaddleOcr.releaseIfIdle() },
            Model("detector", { VScreenDetector.idleSince() }) { VScreenDetector.releaseIfIdle() },
            Model("mlkit", { VScreenOcr.mlIdleSince() }) { VScreenOcr.releaseMlIfIdle() },
        )
    }

    private val lock = Any()
    private var executor: ScheduledExecutorService? = null
    private var tick: ScheduledFuture<*>? = null

    private fun now() = android.os.SystemClock.elapsedRealtime()

    /** Names of the models released: those loaded and unused for at least [idleMs] at [now]. Pure apart from [list]. */
    internal fun sweep(list: List<Model>, now: Long, idleMs: Long = IDLE_MS): List<String> = list.mapNotNull { m ->
        val since = runCatching { m.idleSince() }.getOrNull() ?: return@mapNotNull null
        if (now - since < idleMs) return@mapNotNull null
        if (runCatching { m.release() }.getOrDefault(false)) m.name else null
    }

    /** True when any model is loaded. */
    internal fun anyLoaded(list: List<Model>): Boolean = list.any { runCatching { it.idleSince() }.getOrNull() != null }

    /** A model was just used: make sure the idle check runs. Cheap when it already does. */
    fun used() {
        synchronized(lock) {
            if (tick?.isDone == false) return
            val ex = executor ?: Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "vscreen-model-idle").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
            }.also { executor = it }
            tick = ex.scheduleWithFixedDelay(::check, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun check() {
        // A thrown exception would cancel the schedule for good: catch everything here.
        try {
            val released = sweep(models, now())
            if (released.isNotEmpty()) AppLogger.info(TAG, "released after ${IDLE_MS / 60_000} idle minutes: ${released.joinToString()}")
            if (!anyLoaded(models)) synchronized(lock) { tick?.cancel(false); tick = null }
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "idle check failed: ${t.javaClass.simpleName}: ${t.message?.take(160)}")
        }
    }

    /** Close every model not in use now (the service stops). Names of those closed. */
    fun releaseAll(): List<String> = sweep(models, Long.MAX_VALUE, 0L)
}
