package com.kilon.agentvscreen.host

import com.kilon.agentvscreen.host.Reach.State
import com.kilon.agentvscreen.host.Reach.Way
import com.kilon.agentvscreen.host.ServiceControl.State.BLOCKED
import com.kilon.agentvscreen.host.ServiceControl.State.HIDDEN
import com.kilon.agentvscreen.host.ServiceControl.State.ON
import org.junit.Assert.assertEquals
import org.junit.Test

class ReachTest {
    private fun s(level: ServiceControl.State, way: Way, open: Boolean = true, alive: Boolean) = Reach.state(level, way, open, alive)

    @Test fun offClosesEveryWay() {
        Way.entries.forEach { w -> listOf(true, false).forEach { a -> assertEquals(State.OFF, s(BLOCKED, w, alive = a)) } }
    }

    @Test fun localWakesTheServiceSoItIsAlwaysOnline() {
        assertEquals(State.ONLINE, s(HIDDEN, Way.LOCAL, alive = false))
        assertEquals(State.ONLINE, s(ON, Way.LOCAL, alive = false))
    }

    @Test fun remoteWaysFollowTheServiceOnDemand() {
        listOf(Way.PUBLIC, Way.TAILSCALE_BUILTIN, Way.TAILSCALE_APP).forEach { w ->
            assertEquals(State.STANDBY, s(HIDDEN, w, alive = false))
            assertEquals(State.ONLINE, s(HIDDEN, w, alive = true))
            assertEquals(State.ONLINE, s(ON, w, alive = true))
        }
    }

    @Test fun aWayNotOpenedIsClosedWhateverTheLevel() {
        assertEquals(State.CLOSED, s(ON, Way.PUBLIC, open = false, alive = true))
        assertEquals(State.CLOSED, s(HIDDEN, Way.PUBLIC, open = false, alive = true))
    }
}
