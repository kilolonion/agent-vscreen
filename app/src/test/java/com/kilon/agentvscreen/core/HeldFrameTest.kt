package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The frame a screen stops on must not wait for the once-a-second conversion that suits a screen nobody watches. */
class HeldFrameTest {
    @Test fun aViewerGetsTheLastFrameWhenItsNextPictureIsDue() {
        assertEquals(30L, VScreenDisplay.previewWaitMs(sinceMs = 20, intervalMs = 50))
        assertEquals("overdue: now", 0L, VScreenDisplay.previewWaitMs(sinceMs = 900, intervalMs = 50))
        assertEquals("nobody looks", Long.MAX_VALUE, VScreenDisplay.previewWaitMs(sinceMs = 900, intervalMs = Long.MAX_VALUE))
        assertTrue(VScreenDisplay.previewWaitMs(20, 50) < VScreenDisplay.frameIntervalFor(nowMs = 10_000, boostUntilMs = 0, minIntervalMs = 120, live = false))
    }
}
