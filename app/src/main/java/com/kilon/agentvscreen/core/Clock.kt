package com.kilon.agentvscreen.core

import android.os.SystemClock

/** Wall dates go on the wire and disk. Use the suspend-inclusive elapsed clock for in-process budgets. */
internal object Clock {
    private data class Sources(val mono: () -> Long, val wall: () -> Long)
    private val system = Sources(SystemClock::elapsedRealtime, System::currentTimeMillis)
    @Volatile private var sources = system

    fun monoMs(): Long = sources.mono()
    fun wallMs(): Long = sources.wall()

    internal fun <T> withSourcesForTest(mono: () -> Long, wall: () -> Long, block: () -> T): T {
        val before = sources
        sources = Sources(mono, wall)
        return try { block() } finally { sources = before }
    }

    /** A persisted time in the future cannot safely establish age after a wall-clock rollback. */
    fun recentWallStamp(at: Long, now: Long, ttlMs: Long): Boolean =
        at in 1L..now && now - at <= ttlMs

    /**
     * Blocking JVM waits have a second, real monotonic bound. Android elapsed time can be frozen by a
     * test runner; an interrupt, early signal, or spurious wake must not extend the original budget.
     * On a device elapsedRealtime also counts time asleep, unlike the JVM waiter.
     */
    class Wait(ms: Long) {
        private val budgetMs = ms.coerceAtLeast(0L)
        private val started = monoMs()
        private val realStarted = System.nanoTime()

        fun remainingMs(maxSliceMs: Long = Long.MAX_VALUE): Long {
            val elapsed = (monoMs() - started).coerceAtLeast(0L)
            val realElapsed = (System.nanoTime() - realStarted).coerceAtLeast(0L) / 1_000_000L
            return minOf(maxSliceMs, budgetMs - maxOf(realElapsed, elapsed)).coerceAtLeast(0L)
        }
    }
}
