package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.live.LiveAllowance
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveNet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveHelpTest {
    private fun steps(k: LiveFault.Kind, v: LiveNet.Vpn) = stepsFor(LiveFault(k), v, "Skydive")

    @Test fun theShellIsNamedOnlyToThoseWhoseVpnLeavesThisAppOut() {
        for (k in listOf(LiveFault.Kind.EXIT, LiveFault.Kind.NETWORK)) for (v in LiveNet.Vpn.entries)
            assertEquals("$k $v", v == LiveNet.Vpn.OUT, steps(k, v).any { SHELL_PACKAGE in it })
    }

    @Test fun nobodyIsToldToPutThisAppBackIntoTheVpn() {
        val s = steps(LiveFault.Kind.EXIT, LiveNet.Vpn.OUT).single { SHELL_PACKAGE in it }
        assertTrue(s, "Agent-VScreen 保持绕过" in s)
    }

    @Test fun aLimitThatIsUsedUpSaysWhenItStartsOver() {
        val left = listOf(LiveAllowance(18_000, 0.0, 1_790_000_000_000L), LiveAllowance(604_800, 60.0, null))
        val s = stepsFor(LiveFault(LiveFault.Kind.BUSY_ACCOUNT), LiveNet.Vpn.NONE, "Skydive", left).single()
        assertTrue(s, s.startsWith("5 小时 · 剩余 0% · ") && s.endsWith(" 恢复"))
        assertEquals("7 天 · 剩余 60%", allowanceWord(left[1]))
    }

    @Test fun eachWayOutOfTheAppItselfHasSteps() {
        for (k in listOf(LiveFault.Kind.EXIT, LiveFault.Kind.NETWORK, LiveFault.Kind.MEDIA, LiveFault.Kind.NO_ACCESS, LiveFault.Kind.BUSY_ACCOUNT))
            assertTrue("$k", steps(k, LiveNet.Vpn.NONE).isNotEmpty())
    }
}
