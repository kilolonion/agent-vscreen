package com.kilon.agentvscreen.host

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.0.5: "系统已冻结后台运行" showed for users who had allowed everything, and nothing in the app cleared it.
 * These are the two rules behind that warning.
 */
class LivenessFreezeTest {
    @Test fun onlyFreezesWhileTheServiceKeepsTheProcessCount() {
        // Screen on, service running as a foreground service before and after: the vendor froze a kept app.
        assertTrue(Liveness.countsAgainstSetup(screenOnBefore = true, screenOnAfter = true, keptBefore = true, keptAfter = true))
        // On demand, the service slept: the process was an ordinary cached app, freezing it is expected.
        assertFalse(Liveness.countsAgainstSetup(true, true, keptBefore = false, keptAfter = false))
        // The service woke up during the gap (a request came in): it was asleep when the freeze began.
        assertFalse(Liveness.countsAgainstSetup(true, true, keptBefore = false, keptAfter = true))
        // The service went to sleep during the gap.
        assertFalse(Liveness.countsAgainstSetup(true, true, keptBefore = true, keptAfter = false))
        // Screen off on either side: screen-off power saving, as before.
        assertFalse(Liveness.countsAgainstSetup(screenOnBefore = false, screenOnAfter = true, keptBefore = true, keptAfter = true))
        assertFalse(Liveness.countsAgainstSetup(screenOnBefore = true, screenOnAfter = false, keptBefore = true, keptAfter = true))
    }

    @Test fun warningClearsWhenHandledOrStaleAndComesBackOnANewFreeze() {
        val freezeAt = 1_000_000L
        val now = freezeAt + 60_000L
        // A counted freeze, never handled, a minute ago: warn.
        assertTrue(Liveness.unresolved(count = 1, lastFreezeWall = freezeAt, handledAt = 0L, nowWall = now))
        // No counted freeze: nothing to warn about.
        assertFalse(Liveness.unresolved(count = 0, lastFreezeWall = 0L, handledAt = 0L, nowWall = now))
        // The fix granted every exemption (or the user went to the settings page) after the freeze: cleared.
        assertFalse(Liveness.unresolved(1, freezeAt, handledAt = freezeAt + 10_000L, nowWall = now))
        // A new freeze after that brings it back.
        assertTrue(Liveness.unresolved(2, lastFreezeWall = freezeAt + 20_000L, handledAt = freezeAt + 10_000L, nowWall = now))
        // No new freeze for the fresh window: it clears by itself.
        assertTrue(Liveness.unresolved(1, freezeAt, 0L, nowWall = freezeAt + Liveness.FRESH_MS - 1))
        assertFalse(Liveness.unresolved(1, freezeAt, 0L, nowWall = freezeAt + Liveness.FRESH_MS))
    }
}
