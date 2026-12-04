package com.kilon.agentvscreen.core

import android.content.Context
import android.view.Display
import com.kilon.agentvscreen.I18n
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DisplayKeepAwakeTest {
    private val displayId = 23
    private val ownGroupFlags = (1 shl 10) or (1 shl 11) // TRUSTED | OWN_DISPLAY_GROUP
    private val plainFlags = 1 shl 0 // PUBLIC only
    private lateinit var ctx: Context
    private var now = 100_000L

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        VScreenAwake.resetWakeForTest(ctx)
        VScreenAwake.setScreenOffForTest(true)
        VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.WAKE_WHEN_NEEDED)
        VScreenAwake.monoClockMs = { now }
        VScreenAwake.sleepFn = { now += it }
        VScreenAwake.needsAwakeFn = { true }
        VScreenAwake.wakeDisplayFn = { false }
        VScreenAwake.keepDisplayAwakeFn = { false }
        VScreenAwake.keyWakeFn = { false }
    }

    @After
    fun tearDown() {
        VScreenAwake.resetWakeForTest()
        VScreenAwake.setScreenOffForTest(false)
        VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.ALLOW_SLEEP)
    }

    @Test
    fun ensureRefreshesActiveOwnGroupDisplayWhenOnWithoutLoggingWake() {
        val kept = mutableListOf<Int>()
        VScreenAwake.stateOfFn = { Display.STATE_ON }
        VScreenAwake.keepDisplayAwakeFn = { id -> kept += id; true }

        val note = VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false)

        assertNull(note)
        assertEquals(listOf(displayId), kept)
    }

    @Test
    fun passiveReadWhenScreenOffDoesNotWakeOrRefresh() {
        var wakeCalls = 0
        var keepCalls = 0
        VScreenAwake.needsAwakeFn = { false }
        VScreenAwake.wakeDisplayFn = { wakeCalls++; true }
        VScreenAwake.keepDisplayAwakeFn = { keepCalls++; true }

        VScreenAwake.stateOfFn = { Display.STATE_ON }
        assertNull(VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false))
        assertEquals(0, keepCalls)

        VScreenAwake.stateOfFn = { Display.STATE_OFF }
        val note = I18n.with("en") {
            VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false)
        }
        assertNotNull(note)
        assertTrue(note.orEmpty().contains("read-only command does not wake it"))
        assertEquals(0, wakeCalls)
        assertEquals(0, keepCalls)
    }

    @Test
    fun targetedWakeDoesNotSpendKeyWakeBudgetAcrossRepeatedSleeps() {
        var displayState = Display.STATE_OFF
        var targetedWakes = 0
        var keyWakes = 0
        var keepCalls = 0
        var freshFrames = 0
        VScreenAwake.stateOfFn = { displayState }
        VScreenAwake.wakeDisplayFn = { id ->
            assertEquals(displayId, id)
            targetedWakes++
            displayState = Display.STATE_ON
            true
        }
        VScreenAwake.keepDisplayAwakeFn = { keepCalls++; true }
        VScreenAwake.keyWakeFn = { keyWakes++; false }

        // Simulate 5 consecutive 10 s Keyguard-timeout sleeps within 60 s (far exceeding the 2/120 s key budget).
        for (i in 1..5) {
            displayState = Display.STATE_OFF
            now += 10_000L
            val note = I18n.with("en") {
                VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false) { freshFrames++ }
            }
            assertTrue("wake #$i should succeed without suppression, got: $note", note.orEmpty().contains("woken"))
        }

        assertEquals(5, targetedWakes)
        assertEquals(0, keyWakes)
        assertEquals(5, keepCalls)
        assertEquals(5, freshFrames)
    }

    @Test
    fun keyFallbackStillEnforcesWakeBudgetWhenTargetedWakeUnavailable() {
        var displayState = Display.STATE_OFF
        var keyWakes = 0
        VScreenAwake.stateOfFn = { displayState }
        VScreenAwake.wakeDisplayFn = { false }
        VScreenAwake.keyWakeFn = {
            keyWakes++
            displayState = Display.STATE_ON
            true
        }

        // First wake allowed.
        val r1 = I18n.with("en") { VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false) }
        assertTrue(r1.orEmpty().contains("woken"))

        // Second wake within 15 s is suppressed by WakeBudget.
        displayState = Display.STATE_OFF
        now += 10_000L
        val r2 = I18n.with("en") { VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false) }
        assertTrue("expected suppression within 15 s, got: $r2", r2.orEmpty().contains("suppressed"))
        assertEquals(1, keyWakes)

        // Second wake after 15 s allowed.
        now += 10_000L
        val r3 = I18n.with("en") { VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false) }
        assertTrue(r3.orEmpty().contains("woken"))
        assertEquals(2, keyWakes)

        // Third wake within 120 s is suppressed by WakeBudget.
        displayState = Display.STATE_OFF
        now += 20_000L
        val r4 = I18n.with("en") { VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false) }
        assertTrue("expected suppression after 2 wakes in 120 s, got: $r4", r4.orEmpty().contains("suppressed"))
        assertEquals(2, keyWakes)
    }

    @Test
    fun failedTargetedWakeAppliesCooldownAndFallsBackToKeyWakeWhenAllowed() {
        var displayState = Display.STATE_OFF
        var targetedCalls = 0
        var keyCalls = 0
        VScreenAwake.stateOfFn = { displayState }
        VScreenAwake.wakeDisplayFn = { targetedCalls++; true } // returns true, yet display never reaches STATE_ON
        VScreenAwake.keyWakeFn = {
            keyCalls++
            displayState = Display.STATE_ON
            true
        }

        // Targeted wake times out after 2 s, then falls back to key wake and succeeds.
        val r1 = I18n.with("en") { VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false) }
        assertTrue(r1.orEmpty().contains("woken"))
        assertEquals(1, targetedCalls)
        assertEquals(1, keyCalls)

        // Next call within 15 s cooldown skips targeted wake (and under ALLOW_SLEEP reports suppressed instead of spinning).
        VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.ALLOW_SLEEP)
        displayState = Display.STATE_OFF
        now += 5_000L
        val r2 = I18n.with("en") { VScreenAwake.ensureDisplay(displayId, ownGroupFlags, released = false, parked = false) }
        assertTrue("expected cooldown suppression, got: $r2", r2.orEmpty().contains("suppressed"))
        assertEquals(1, targetedCalls)
    }

    @Test
    fun ensureRefusesDefaultDisplayId() {
        VScreenAwake.stateOfFn = { Display.STATE_OFF }
        try {
            VScreenAwake.ensureDisplay(Display.DEFAULT_DISPLAY, ownGroupFlags, released = false, parked = false)
            fail("display 0 must throw IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun keeperStepUsesShortIntervalOnlyWhenPerDisplayKeepAwakeSucceeds() {
        var keepCalls = 0
        VScreenAwake.stateOfFn = { Display.STATE_ON }
        VScreenAwake.keepDisplayAwakeFn = { keepCalls++; true }

        // Own-group display + supported userActivity -> 5 s heartbeat (< 10 s Keyguard timeout).
        assertEquals(
            VScreenAwake.KEEP_AWAKE_MS,
            VScreenAwake.keeperStep(displayId, ownGroupFlags, released = false, parked = false),
        )
        assertEquals(1, keepCalls)

        // Unsupported userActivity -> falls back to 15 s check interval.
        VScreenAwake.keepDisplayAwakeFn = { keepCalls++; false }
        assertEquals(
            VScreenAwake.CHECK_MS,
            VScreenAwake.keeperStep(displayId, ownGroupFlags, released = false, parked = false),
        )

        // Display without OWN_DISPLAY_GROUP -> never calls keepDisplayAwake, uses 15 s check interval.
        val callsBefore = keepCalls
        assertEquals(
            VScreenAwake.CHECK_MS,
            VScreenAwake.keeperStep(displayId, plainFlags, released = false, parked = false),
        )
        assertEquals(callsBefore, keepCalls)

        // Released / parked / null -> 15 s check interval, no calls.
        assertEquals(VScreenAwake.CHECK_MS, VScreenAwake.keeperStep(null, ownGroupFlags, released = false, parked = false))
        assertEquals(VScreenAwake.CHECK_MS, VScreenAwake.keeperStep(displayId, ownGroupFlags, released = true, parked = false))
        assertEquals(VScreenAwake.CHECK_MS, VScreenAwake.keeperStep(displayId, ownGroupFlags, released = false, parked = true))
        assertEquals(callsBefore, keepCalls)
    }

    @Test
    fun keeperStepWakesSleepingDisplayAndStartsShortHeartbeatWithoutDoubleKeepCall() {
        var displayState = Display.STATE_OFF
        var keepCalls = 0
        VScreenAwake.stateOfFn = { displayState }
        VScreenAwake.wakeDisplayFn = { displayState = Display.STATE_ON; true }
        VScreenAwake.keepDisplayAwakeFn = { keepCalls++; true }

        val sleepMs = VScreenAwake.keeperStep(displayId, ownGroupFlags, released = false, parked = false)

        assertEquals(VScreenAwake.KEEP_AWAKE_MS, sleepMs)
        assertEquals(Display.STATE_ON, displayState)
        assertEquals("ensureDisplay calls keepDisplayAwake once; keeperStep must not duplicate it", 1, keepCalls)
    }
}
