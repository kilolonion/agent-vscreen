package com.kilon.agentvscreen.cmd

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.core.Change
import com.kilon.agentvscreen.core.InputReach
import com.kilon.agentvscreen.core.InputReport
import com.kilon.agentvscreen.core.InputRoute
import com.kilon.agentvscreen.core.VScreenAwake
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.host.ShizukuManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun missingTextOnBlockedBlankScreenDoesNotSuggestCoordinateTaps() {
        val blocked = buildNotFoundRefusal("7", emptyList(), InputReach.Reach.BLOCKED, wakeEnabled = false)
        assertEquals("INPUT_BLOCKED_SCREEN_OFF", blocked.code)
        assertEquals("NOT_FOUND", buildNotFoundRefusal("7", emptyList(), InputReach.Reach.OK).code)
        assertEquals("NOT_FOUND", buildNotFoundRefusal("7", emptyList(), InputReach.Reach.BLOCKED, wakeEnabled = true).code)
    }

    private fun screenOffNoDumpLine() {
        InputReach.resetForTest()
        VScreenAwake.setScreenOffForTest(true)
        InputReach.dumpsysRunner = noLine
        InputReach.interactiveProbe = { true }
    }

    @Test
    fun awakePowerGroupAloneIsUnknownAndTheSurestWayGoesFirst() {
        try {
            screenOffNoDumpLine()
            val r = InputReach.probeResult(40, force = true)
            assertEquals(InputReach.Reach.UNKNOWN, r.reach)
            assertEquals("isInteractive", r.via)
            // The control itself, then the phone lit where the user allows it, and only then a touch that may be lost.
            for (kind in InputRoute.Kind.entries) {
                val node = kind != InputRoute.Kind.POINT_OR_GESTURE
                assertEquals(if (node) InputRoute.Route.A11Y else InputRoute.Route.WAKE_THEN_TOUCH, InputRoute.choose(r.reach, kind, hasNode = true, wakeEnabled = true))
                assertEquals(InputRoute.Route.WAKE_THEN_TOUCH, InputRoute.choose(r.reach, kind, hasNode = false, wakeEnabled = true))
                assertEquals(InputRoute.Route.TOUCH, InputRoute.choose(r.reach, kind, hasNode = false, wakeEnabled = false))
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
            InputReach.noteReport(40, InputReport.counted(3, 3, 1L, dropped = false), touch = true)
            assertEquals("a delivered report alone proves nothing", InputReach.Reach.UNKNOWN, InputReach.probe(40))
            InputReach.noteReport(40, InputReport.counted(3, 3, 1L, dropped = true), touch = true)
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
            InputReach.noteReport(40, InputReport.counted(3, 3, 1L, dropped = true), touch = true)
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
            InputReach.noteReport(40, InputReport.counted(3, 3, 1L, dropped = true), touch = true)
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

    /** #164: a display's power group falls asleep with no word of it; a touch that got through just before says nothing about that. */
    @Test
    fun aTouchThatArrivedDoesNotHideThatTheDisplayFellAsleep() {
        try {
            screenOffNoDumpLine()
            var now = 2_000_000L
            InputReach.clock = { now }
            InputReach.noteObserved(40, reached = true, via = "screen")
            assertEquals(InputReach.Reach.OK, InputReach.probe(40))
            InputReach.interactiveProbe = { false }
            now += 1_000L
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))
            InputReach.interactiveProbe = { true }
            now += 1_000L
            assertEquals(InputReach.Reach.OK, InputReach.probe(40))
        } finally {
            VScreenAwake.setScreenOffForTest(false)
            InputReach.resetForTest()
        }
    }

    /** Before Android 13 the shell may not make a trusted display; whatever it gets, its tasks never go to the phone's screen. */
    @Test
    fun appsCanBeParkedWithoutATrustedDisplay() {
        val rungs = com.kilon.agentvscreen.core.VScreenDisplayService.parkingFlagLadder()
        assertEquals(listOf(true, false), rungs.map { com.kilon.agentvscreen.core.VScreenDisplayService.isTrusted(it) })
        for (f in rungs) assertEquals(listOf("OWN_CONTENT_ONLY", "DESTROY_CONTENT_ON_REMOVAL"), com.kilon.agentvscreen.core.VScreenDisplayService.flagNames(f) - "TRUSTED")
    }

    @Test
    fun cachedScreenObservationExpiresWithoutForce() {
        try {
            screenOffNoDumpLine()
            var now = 2_000_000L
            InputReach.clock = { now }
            InputReach.noteObserved(40, reached = true, via = "screen")
            // Populate cache using default force=false (the production path in VScreenAct).
            assertEquals(InputReach.Reach.OK, InputReach.probe(40))
            assertEquals(InputReach.Reach.OK, InputReach.probe(40))
            // Past OBSERVED_OK_MS, cached screen observation must expire even without force=true.
            now += InputReach.OBSERVED_OK_MS + 1
            assertEquals(InputReach.Reach.UNKNOWN, InputReach.probe(40))

            // System-reported injection drop still does not expire on cached probe().
            InputReach.noteReport(40, InputReport.counted(3, 3, 1L, dropped = true), touch = true)
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))
            now += 10 * InputReach.OBSERVED_OK_MS
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))
        } finally {
            VScreenAwake.setScreenOffForTest(false)
            InputReach.resetForTest()
        }
    }

    @Test
    fun forgetScreenOkClearsPositiveEvidenceButPreservesProvenBlockedAcrossLaunches() {
        try {
            screenOffNoDumpLine()
            // App 1 (e.g. Settings) visibly reacted to direct touch.
            InputReach.noteObserved(40, reached = true, via = "screen")
            assertEquals(InputReach.Reach.OK, InputReach.probe(40))

            // Launching App 2 (e.g. Chrome/momo) on the same display clears positive OK so it re-tests touch.
            InputReach.forgetScreenOk(40)
            assertEquals(InputReach.Reach.UNKNOWN, InputReach.probe(40))

            // Once an app proves screen-off touch is BLOCKED via screen observation, launching another app MUST keep BLOCKED.
            InputReach.noteObserved(40, reached = false, via = "screen")
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))
            InputReach.forgetScreenOk(40)
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))

            // Hard system-reported injection drop also survives app launches until the phone screen turns on.
            InputReach.noteReport(40, InputReport.counted(3, 3, 1L, dropped = true), touch = true)
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))
            InputReach.forgetScreenOk(40)
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))
        } finally {
            VScreenAwake.setScreenOffForTest(false)
            InputReach.resetForTest()
        }
    }

    /** Nothing is ever sent twice; what was seen only decides where the next input goes. */
    @Test
    fun behindALitLockScreenWhatWasSeenDecidesTheNextWay() {
        try {
            InputReach.resetForTest()
            VScreenAwake.setScreenOffForTest(false)
            VScreenAwake.keyguardLockedFn = { false }
            InputReach.noteObserved(40, reached = false, via = "screen")
            assertEquals("in use: a tap that changed nothing hit nothing", InputReach.Reach.OK, InputReach.probe(40))
            VScreenAwake.keyguardLockedFn = { true }
            assertEquals(InputReach.Reach.OK, InputReach.probe(40))
            InputReach.noteObserved(40, reached = false, via = "screen")
            assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(40))
            assertEquals(InputRoute.Route.A11Y, InputRoute.of(40, InputRoute.Kind.ELEMENT_TAP, hasNode = true))
            assertEquals("lit already: nothing to wake", InputRoute.Route.TOUCH, InputRoute.of(40, InputRoute.Kind.ELEMENT_TAP))
            VScreenAwake.keyguardLockedFn = { false }
            assertEquals(InputReach.Reach.OK, InputReach.probe(40))
        } finally {
            VScreenAwake.keyguardLockedFn = null
            InputReach.resetForTest()
        }
    }

    @Test
    fun slowKeysSendTextAndEnterToTheBoxItself() {
        try {
            InputReach.resetForTest()
            VScreenAwake.setScreenOffForTest(false)
            VScreenAwake.keyguardLockedFn = { true }
            var now = 5_000_000L
            InputReach.clock = { now }
            fun key(ms: Long) = InputReach.noteReport(40, InputReport.counted(2, 2, ms), touch = false)
            key(3L)
            assertFalse(InputReach.keysSlow(40))
            key(5_092L)
            assertTrue(InputReach.keysSlow(40))
            assertFalse("another display", InputReach.keysSlow(41))
            for (kind in listOf(InputRoute.Kind.TYPE, InputRoute.Kind.KEY)) {
                assertEquals(InputRoute.Route.A11Y, InputRoute.of(40, kind, hasNode = true))
                assertEquals(InputRoute.Route.TOUCH, InputRoute.of(40, kind))
            }
            assertEquals("touches are not concerned", InputRoute.Route.TOUCH, InputRoute.of(40, InputRoute.Kind.ELEMENT_TAP, hasNode = true))
            VScreenAwake.keyguardLockedFn = { false }
            assertFalse("the phone is in use", InputReach.keysSlow(40))
            VScreenAwake.keyguardLockedFn = { true }
            key(5_092L)
            key(2L)
            assertFalse("fast again", InputReach.keysSlow(40))
            key(5_092L); now += 11 * 60_000L
            assertFalse("tried again after a while", InputReach.keysSlow(40))
        } finally {
            VScreenAwake.keyguardLockedFn = null
            InputReach.resetForTest()
        }
    }

    private fun blankBitmap(w: Int, h: Int, fill: Int = Color.WHITE): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(fill) }

    private fun fillRect(b: Bitmap, l: Int, t: Int, r: Int, bt: Int, color: Int) {
        for (y in t until bt) for (x in l until r) b.setPixel(x, y, color)
    }

    @Test
    fun animatedCarouselOrCountdownFarFromTapDoesNotFoolTouchReaction() {
        val smallW = 162
        val smallH = 360
        val frameW = 1080
        val frameH = 2400
        val before = blankBitmap(smallW, smallH)

        // Tap / long-press on bottom-right tab ("我的" at 972, 2330).
        val local = touchLocalRegion(972, 2330, frameW, frameH, smallW, smallH)
        assertTrue(local.bottom == smallH && local.right == smallW)
        assertTrue("bottom tab local region must exclude top carousel area", local.top > 250)

        // Case 1: Flash-sale countdown timer ticks in the middle of the page (~0.4% of pixels).
        val afterCountdown = blankBitmap(smallW, smallH).also { fillRect(it, 60, 120, 80, 132, Color.BLACK) }
        assertFalse(
            touchEvidencesReaction(
                pageChanged = false,
                activityChanged = false,
                wholeRatio = Change.ratio(before, afterCountdown),
                localRatio = Change.ratio(before, afterCountdown, local),
                targetInMovingMask = false,
                hasTargetPoint = true,
            ),
        )

        // Case 2: Large top promo banner carousel slides (~15% of screen) while HyperOS dropped the bottom-right tap.
        val afterCarousel = blankBitmap(smallW, smallH).also { fillRect(it, 0, 30, smallW, 84, Color.RED) }
        val carouselRatio = Change.ratio(before, afterCarousel)
        assertTrue("carousel banner changes >10% of screen", carouselRatio > 0.10)
        assertFalse(
            "distant carousel slide must NOT count as touch reaction",
            touchEvidencesReaction(
                pageChanged = false,
                activityChanged = false,
                wholeRatio = carouselRatio,
                localRatio = Change.ratio(before, afterCarousel, local),
                targetInMovingMask = false,
                hasTargetPoint = true,
            ),
        )
        // Same 15% banner also must not fool a scroll/swipe/drag gesture check.
        assertFalse(
            touchEvidencesReaction(
                pageChanged = false,
                activityChanged = false,
                wholeRatio = carouselRatio,
                localRatio = null,
                targetInMovingMask = false,
                hasTargetPoint = false,
            ),
        )

        // Case 3: Genuine local reaction right at the tapped tab (ripple / active icon highlight).
        val afterLocal = blankBitmap(smallW, smallH).also { fillRect(it, 130, 336, 158, 356, Color.BLUE) }
        assertTrue(
            touchEvidencesReaction(
                pageChanged = false,
                activityChanged = false,
                wholeRatio = Change.ratio(before, afterLocal),
                localRatio = Change.ratio(before, afterLocal, local),
                targetInMovingMask = false,
                hasTargetPoint = true,
            ),
        )
        // Unless the tapped spot itself lies inside a known moving mask.
        assertFalse(
            touchEvidencesReaction(
                pageChanged = false,
                activityChanged = false,
                wholeRatio = Change.ratio(before, afterLocal),
                localRatio = Change.ratio(before, afterLocal, local),
                targetInMovingMask = true,
                hasTargetPoint = true,
            ),
        )

        // Case 4: Full page/tab transition (>=25%), window change, or top-activity change always counts as reached.
        assertTrue(touchEvidencesReaction(true, false, 0.0, 0.0, targetInMovingMask = true, hasTargetPoint = true))
        assertTrue(touchEvidencesReaction(false, true, 0.0, 0.0, targetInMovingMask = true, hasTargetPoint = true))
        assertTrue(touchEvidencesReaction(false, false, 0.30, 0.0, targetInMovingMask = true, hasTargetPoint = true))
        assertTrue(touchEvidencesReaction(false, false, 0.22, null, targetInMovingMask = false, hasTargetPoint = false))

        before.recycle()
        afterCountdown.recycle()
        afterCarousel.recycle()
        afterLocal.recycle()
    }

    @Test
    fun blockedPressAndCoordinateOrNonClickableTapsFallBackToWake() {
        // Coordinate tap/press (`tap 972 2330`, `press 972 2330 800ms`) with screen off + blocked -> WAKE_THEN_TOUCH.
        assertEquals(
            InputRoute.Route.WAKE_THEN_TOUCH,
            InputRoute.choose(InputReach.Reach.BLOCKED, InputRoute.Kind.POINT_OR_GESTURE, hasNode = false, wakeEnabled = true),
        )
        // Element tap/press whose React Native / custom view has no clickable/long-clickable a11y node -> WAKE_THEN_TOUCH.
        assertEquals(
            InputRoute.Route.WAKE_THEN_TOUCH,
            InputRoute.choose(InputReach.Reach.BLOCKED, InputRoute.Kind.ELEMENT_TAP, hasNode = false, wakeEnabled = true),
        )
        assertEquals(
            InputRoute.Route.WAKE_THEN_TOUCH,
            InputRoute.choose(InputReach.Reach.BLOCKED, InputRoute.Kind.ELEMENT_PRESS, hasNode = false, wakeEnabled = true),
        )
        // Without wake_when_needed, cleanly refuses instead of silently missing.
        assertEquals(
            InputRoute.Route.REFUSE,
            InputRoute.choose(InputReach.Reach.BLOCKED, InputRoute.Kind.POINT_OR_GESTURE, hasNode = false, wakeEnabled = false),
        )
    }
}
