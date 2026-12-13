package com.kilon.agentvscreen.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnDemandTest {
    private val t0 = 1_000_000_000L

    private fun idle(now: Long = t0) = OnDemand.Facts(
        now = now, wokeAt = t0 - 10 * 60_000L, lastCallAt = t0 - 10 * 60_000L,
        screen = false, takeover = false, turn = false, windowOpen = false, liveAsk = false,
        userPage = false, watches = false, tasks = false,
    )

    @Test fun nothingNeedsItStops() = assertNull(OnDemand.why(idle()))

    @Test fun recentCallKeepsItForTheGraceOnly() {
        val f = idle().copy(lastCallAt = t0 - OnDemand.SLEEP_GRACE_MS + 1)
        assertEquals(OnDemand.Keep.RECENT, OnDemand.why(f))
        assertNull(OnDemand.why(f.copy(now = t0 + 1)))
    }

    @Test fun freshWakeWaitsForTheCommand() {
        val f = idle().copy(wokeAt = t0 - 5_000L)
        assertEquals(OnDemand.Keep.RECENT, OnDemand.why(f))
        assertNull(OnDemand.why(f.copy(now = t0 - 5_000L + OnDemand.WAKE_GRACE_MS)))
    }

    @Test fun screenAndTurnKeepIt() {
        assertEquals(OnDemand.Keep.SCREEN, OnDemand.why(idle().copy(screen = true)))
        assertEquals(OnDemand.Keep.TURN, OnDemand.why(idle().copy(turn = true)))
    }

    @Test fun userTakeoverWinsOverEverything() {
        val all = idle().copy(screen = true, takeover = true, turn = true, liveAsk = true, watches = true, tasks = true,
            windowOpen = true, userPage = true)
        assertEquals(OnDemand.Keep.TAKEOVER, OnDemand.why(all))
    }

    @Test fun lastingReasonsAreNamed() {
        assertEquals(OnDemand.Keep.ASK, OnDemand.why(idle().copy(liveAsk = true)))
        assertEquals(OnDemand.Keep.WATCH, OnDemand.why(idle().copy(watches = true)))
        assertEquals(OnDemand.Keep.TASK, OnDemand.why(idle().copy(tasks = true)))
        assertEquals(OnDemand.Keep.WINDOW, OnDemand.why(idle().copy(windowOpen = true)))
        assertEquals(OnDemand.Keep.USER, OnDemand.why(idle().copy(userPage = true, screen = true)))
    }

    @Test fun screenClosesLongBeforeAlwaysOnWould() {
        assert(OnDemand.SCREEN_GRACE_MS < com.kilon.agentvscreen.core.BackgroundOperation.IDLE_TTL_MS)
    }

    @Test fun nothingInFactsLetsPublicAccessHoldTheService() {
        // 2.0.4: remote ways follow the service; there is no fact for them, so an idle on-demand service always sleeps.
        assert(OnDemand.Keep.entries.none { it.name == "PUBLIC" })
    }
}
