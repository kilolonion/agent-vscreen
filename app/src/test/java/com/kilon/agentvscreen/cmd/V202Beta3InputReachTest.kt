package com.kilon.agentvscreen.cmd

import android.app.Application
import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.core.InputReach
import com.kilon.agentvscreen.core.InputRoute
import com.kilon.agentvscreen.core.VScreenAwake
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.host.ShizukuManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 2.0.2-beta3 (#48, POCO F5 / HyperOS 3.0): with the phone screen off every injected touch was dropped, while the
 * display's power group said interactive and `dumpsys input` had no readable line, so input reach read "ok" and Wake
 * when needed never woke. Reach now rests on evidence: only InputDispatcher's list can say reachable up front, what our
 * own input showed fills the gap, and an awake power group alone is "unknown".
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class V202Beta3InputReachTest {

    private val noLine: (Long) -> ShizukuManager.ProcessResult = { ShizukuManager.ProcessResult(0, "INPUT MANAGER (dumpsys input)\n", "") }

    private fun screenOffNoDumpLine() {
        InputReach.resetForTest()
        VScreenAwake.setScreenOffForTest(true)
        InputReach.dumpsysRunner = noLine
        InputReach.interactiveProbe = { true }
    }

    @Test
    fun awakePowerGroupAloneIsUnknownAndTouchesStillGoFirst() {
        try {
            screenOffNoDumpLine()
            val r = InputReach.probeResult(40, force = true)
            assertEquals(InputReach.Reach.UNKNOWN, r.reach)
            assertEquals("isInteractive", r.via)
            // Unknown still tries the touch first: most phones pass it on with the screen off.
            for (kind in InputRoute.Kind.entries) {
                assertEquals(InputRoute.Route.TOUCH, InputRoute.choose(InputReach.Reach.UNKNOWN, kind, hasNode = true, wakeEnabled = true))
            }
        } finally {
            VScreenAwake.setScreenOffForTest(false)
            InputReach.resetForTest()
        }
    }

    @Test
    fun droppedInjectionMarksBlockedUntilTheScreenComesOn() {
        try {
            screenOffNoDumpLine()
            InputReach.noteInjection(40, dropped = false)
            assertEquals("a delivered report alone proves nothing", InputReach.Reach.UNKNOWN, InputReach.probe(40))
            InputReach.noteInjection(40, dropped = true)
            val r = InputReach.probeResult(40)
            assertEquals(InputReach.Reach.BLOCKED, r.reach)
            assertEquals("injection", r.via)
            assertTrue(InputReach.lastBlocked())
            // Other displays are not affected.
            assertEquals(InputReach.Reach.UNKNOWN, InputReach.probe(41, force = true))
            // Screen on, then off again: start over.
            VScreenAwake.setScreenOffForTest(false)
            assertEquals(InputReach.Reach.OK, InputReach.probe(40))
            VScreenAwake.setScreenOffForTest(true)
            assertEquals(InputReach.Reach.UNKNOWN, InputReach.probe(40, force = true))
        } finally {
            VScreenAwake.setScreenOffForTest(false)
            InputReach.resetForTest()
        }
    }

    @Test
    fun aVisibleReactionVouchesForAMinuteAndTheSystemListStillWins() {
        try {
            screenOffNoDumpLine()
            var now = 1_000_000L
            InputReach.clock = { now }
            InputReach.noteObserved(40, reached = true, via = "screen")
            assertEquals(InputReach.Reach.OK, InputReach.probe(40, force = true))
            now += InputReach.OBSERVED_OK_MS + 1
            assertEquals(InputReach.Reach.UNKNOWN, InputReach.probe(40, force = true))

            // A sleeping power group beats an old "reached".
            InputReach.noteObserved(40, reached = true, via = "screen")
            InputReach.interactiveProbe = { false }
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40, force = true))

            // "Nothing changed" is tested again after a while (a tap on a dead spot changes nothing too).
            InputReach.interactiveProbe = { true }
            InputReach.noteObserved(40, reached = false, via = "screen")
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40, force = true))
            now += InputReach.OBSERVED_OK_MS + 1
            assertEquals(InputReach.Reach.UNKNOWN, InputReach.probe(40, force = true))
            // A drop the system reported does not expire.
            InputReach.noteInjection(40, dropped = true)
            now += 10 * InputReach.OBSERVED_OK_MS
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40, force = true))

            // InputDispatcher's own list beats what we observed.
            InputReach.interactiveProbe = { true }
            InputReach.noteObserved(40, reached = false, via = "screen")
            InputReach.dumpsysRunner = { ShizukuManager.ProcessResult(0, "  Display not interactive: {0}\n", "") }
            assertEquals(InputReach.Reach.OK, InputReach.probe(40, force = true))
        } finally {
            VScreenAwake.setScreenOffForTest(false)
            InputReach.resetForTest()
        }
    }

    @Test
    fun observationsWithTheScreenOnAreIgnored() {
        try {
            InputReach.resetForTest()
            VScreenAwake.setScreenOffForTest(false)
            InputReach.dumpsysRunner = noLine
            InputReach.noteObserved(40, reached = false, via = "screen")
            VScreenAwake.setScreenOffForTest(true)
            InputReach.dumpsysRunner = noLine
            InputReach.interactiveProbe = { true }
            assertEquals(InputReach.Reach.UNKNOWN, InputReach.probe(40, force = true))
        } finally {
            VScreenAwake.setScreenOffForTest(false)
            InputReach.resetForTest()
        }
    }

    @Test
    fun wakeIsReadyOnceTheMainScreenIsLitAndNothingSaysBlocked() {
        val ctx = RuntimeEnvironment.getApplication()
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)!!
        try {
            assertEquals(5_000L, VScreenAwake.WAKE_TIMEOUT_MS)
            VScreenAwake.resetWakeForTest(ctx)
            screenOffNoDumpLine()
            VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.WAKE_WHEN_NEEDED)
            // The first touch was dropped: the display probes blocked.
            InputReach.noteInjection(40, dropped = true)
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))
            var now = 500_000L
            VScreenAwake.monoClockMs = { now }
            VScreenAwake.sleepFn = { step -> now += step }
            VScreenAwake.wakeLockFactory = { _, flags, tag -> pm.newWakeLock(flags, tag) }
            // HyperOS: the main screen lights at once, the display's power group catches up after 3 s.
            var lit = false
            VScreenAwake.isInteractiveFn = { lit = true; true }
            val t0 = now
            InputReach.interactiveProbe = { now - t0 >= 3_000L }
            val err = VScreenAwake.wakeForInput(40).error
            assertNull("must wait past 2 s for the display, then go: $err", err)
            assertTrue(lit)
            assertTrue("waited for the power group", now - t0 >= 3_000L)
        } finally {
            VScreenAwake.resetWakeForTest()
            VScreenAwake.setScreenOffForTest(false)
            InputReach.resetForTest()
            VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.ALLOW_SLEEP)
        }
    }

    @Test
    fun lastWakeIsWordedInTheReadersLanguage() {
        val w = VScreenAwake.LastWake("12:35:10", woken = true, was = "OFF", phoneOff = true)
        assertEquals("12:35:10 woken (was OFF, phone screen off)", I18n.with("en") { w.describe() })
        assertEquals("12:35:10 已唤醒（原状态 OFF，主屏熄屏中）", I18n.with("zh") { w.describe() })
        val f = VScreenAwake.LastWake("08:00:00", woken = false, was = "DOZE", phoneOff = false)
        assertEquals("08:00:00 wake failed (was DOZE)", I18n.with("en") { f.describe() })
    }
}
