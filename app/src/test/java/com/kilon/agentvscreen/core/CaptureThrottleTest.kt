package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureThrottleTest {
    @Test fun pollingDoesNotSkipTheFullSizeFrameBudget() {
        val c = CaptureThrottle()
        assertEquals(0L, c.delayMs(0, 120))
        c.onConvert(0)
        assertEquals(104L, c.delayMs(16, 120))
        assertEquals(20L, c.delayMs(100, 120))
        assertEquals(0L, c.delayMs(120, 120))
    }

    @Test fun explicitRefreshBypassesTheLimitOnceAndCoalesces() {
        val c = CaptureThrottle()
        c.onConvert(100)
        assertFalse(c.isUrgent())
        c.request()
        c.request()
        assertTrue(c.isUrgent())
        assertEquals(0L, c.delayMs(110, 120))
        c.onConvert(110)
        assertFalse(c.isUrgent())
        assertEquals(119L, c.delayMs(111, 120))
        assertEquals(0L, c.delayMs(230, 120))
    }

    @Test fun anExplicitFastCaptureStillUsesItsRequestedInterval() {
        val c = CaptureThrottle()
        c.onConvert(100)
        assertEquals(17L, c.delayMs(116, 33))
        assertEquals(0L, c.delayMs(133, 33))
    }

    @Test fun idleScreenConvertsAboutOnceASecond() {
        val idle = VScreenDisplay.IDLE_FRAME_INTERVAL_MS
        assertEquals(idle, VScreenDisplay.frameIntervalFor(nowMs = 10_000, boostUntilMs = 0, minIntervalMs = 120, live = false))
        // A caller that set a slower rate keeps it.
        assertEquals(2_000L, VScreenDisplay.frameIntervalFor(nowMs = 10_000, boostUntilMs = 0, minIntervalMs = 2_000, live = false))
    }

    @Test fun liveWorkKeepsTheFullRateAndBoostWins() {
        assertEquals(120L, VScreenDisplay.frameIntervalFor(nowMs = 10_000, boostUntilMs = 0, minIntervalMs = 120, live = true))
        assertEquals(33L, VScreenDisplay.frameIntervalFor(nowMs = 10_000, boostUntilMs = 10_001, minIntervalMs = 120, live = false))
        assertEquals(33L, VScreenDisplay.frameIntervalFor(nowMs = 10_000, boostUntilMs = 10_001, minIntervalMs = 120, live = true))
        assertEquals(VScreenDisplay.IDLE_FRAME_INTERVAL_MS, VScreenDisplay.frameIntervalFor(nowMs = 10_001, boostUntilMs = 10_001, minIntervalMs = 120, live = false))
    }

    @Test fun anIdleRateStillTakesAnUrgentFrameAtOnce() {
        val c = CaptureThrottle()
        c.onConvert(0)
        val idle = VScreenDisplay.frameIntervalFor(nowMs = 200, boostUntilMs = 0, minIntervalMs = 120, live = false)
        assertTrue(c.delayMs(200, idle) > 0)
        c.request()
        assertEquals(0L, c.delayMs(200, idle))
    }
}
