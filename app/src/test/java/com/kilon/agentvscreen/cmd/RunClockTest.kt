package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.Clock
import org.junit.Assert.*
import org.junit.Test

class RunClockTest {
    @Test fun runVisibilityIgnoresWallJumpsButKeepsWallDatesInStatus() {
        var tick = 42L
        var wall = 1_800_000_000_000L
        Clock.withSourcesForTest({ tick }, { wall }) {
            val run = RunBook.Run("fixture", "fixture", "s", "status", true)
            run.finish("OK", true, null)
            val at = run.view().updatedAt
            wall += 86_400_000
            assertTrue(run.visible(tick))
            wall -= 172_800_000
            assertTrue(run.visible(tick))
            assertEquals(at, run.json().getLong("updated_at"))
            tick += 30 * 60_000L + 1
            assertFalse(run.visible(tick))
        }
    }
}
