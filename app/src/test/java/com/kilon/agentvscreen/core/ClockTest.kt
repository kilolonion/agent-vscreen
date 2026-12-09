package com.kilon.agentvscreen.core

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class ClockTest {
    @Test fun wallJumpsDoNotChangeTheRemainingWaitButElapsedSuspendDoes() {
        var elapsed = 100_000L
        var wall = 1_800_000_000_000L
        Clock.withSourcesForTest({ elapsed }, { wall }) {
            val budget = Clock.Wait(60_000)
            wall += 86_400_000
            assertEquals(200L, budget.remainingMs(200))
            wall -= 172_800_000
            assertEquals(200L, budget.remainingMs(200))
            elapsed += 59_950
            assertEquals(50L, budget.remainingMs(200))
            elapsed += 50
            assertEquals(0L, budget.remainingMs())
        }
    }

    @Test fun aFrozenAndroidClockDoesNotMakeABlockingWaitInfinite() {
        Clock.withSourcesForTest({ 0L }, { 0L }) {
            val budget = Clock.Wait(25)
            val started = System.nanoTime()
            while (System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2) && budget.remainingMs() > 0L) Thread.sleep(1)
            assertEquals(0L, budget.remainingMs())
        }
    }

    @Test fun wallStampedDataFromTheFutureMustNotSurviveRollback() {
        val now = 1_800_000_000_000L
        val ttl = 600_000L
        assertTrue(Clock.recentWallStamp(now - ttl, now, ttl))
        assertFalse(Clock.recentWallStamp(now - ttl - 1, now, ttl))
        assertFalse(Clock.recentWallStamp(now + 24 * 60 * 60_000L, now, ttl))
        assertFalse(Clock.recentWallStamp(0L, now, ttl))
    }
}
