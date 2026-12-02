package com.kilon.agentvscreen.core

import android.content.Context
import android.os.PowerManager
import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.host.ShizukuManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TargetedInputWakeTest {
    private val displayId = 37
    private lateinit var ctx: Context
    private var now = 100_000L
    private val mainWakeTimes = mutableListOf<Long>()

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        VScreenAwake.resetWakeForTest(ctx)
        VScreenAwake.setScreenOffForTest(true)
        VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.WAKE_WHEN_NEEDED)
        VScreenAwake.monoClockMs = { now }
        VScreenAwake.sleepFn = { now += it }
        VScreenAwake.isInteractiveFn = { mainWakeTimes.isNotEmpty() }
        VScreenAwake.wakeLockFactory = { _, flags, tag ->
            if (tag == "agentvscreen:wake-for-input") mainWakeTimes += now
            ctx.getSystemService(PowerManager::class.java)!!.newWakeLock(flags, tag)
        }
        InputReach.resetForTest()
        InputReach.clock = { now }
    }

    @After
    fun tearDown() {
        VScreenAwake.resetWakeForTest()
        VScreenAwake.setScreenOffForTest(false)
        VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.ALLOW_SLEEP)
        InputReach.resetForTest()
    }

    @Test
    fun awaitsDispatcherAfterTargetedWakeWithoutAcquiringMainWakeLock() {
        val binderDelayMs = 900L
        VScreenAwake.wakeDisplayFn = { id ->
            assertEquals(displayId, id)
            now += binderDelayMs
            true
        }
        var blocked = true
        val probeTimeouts = mutableListOf<Long>()
        InputReach.dumpsysRunner = { timeoutMs ->
            probeTimeouts += timeoutMs
            when (probeTimeouts.size) {
                2 -> dispatcher(blocked = false, window = "NOT_TOUCHABLE (0x8)", region = "[0,0][1240,2772]")
                3 -> dispatcher(blocked = false, window = "0", region = "<empty>")
                4 -> {
                    blocked = false
                    dispatcher(blocked = false, window = "0", region = "[0,0][1240,2772]")
                }
                else -> dispatcher(blocked)
            }
        }
        val start = now
        val result = VScreenAwake.wakeForInput(displayId)
        assertEquals("wake_display", result.via)
        assertNull(result.error)
        assertEquals(4, probeTimeouts.size)
        assertEquals(VScreenAwake.TARGET_WAKE_TIMEOUT_MS, probeTimeouts.first())
        assertEquals(binderDelayMs + 300L, now - start)
        assertTrue(mainWakeTimes.isEmpty())
        assertTrue(VScreenAwake.screenOff)

        // The group can become non-interactive again while display 0 stays off.
        blocked = true
        now += 1_000L
        assertEquals(InputReach.Reach.BLOCKED, InputReach.probe(displayId))
    }

    @Test
    fun unsupportedApiUsesMainWakeImmediately() {
        VScreenAwake.wakeDisplayFn = { false }
        InputReach.dumpsysRunner = { dispatcher(blocked = false) }
        val start = now
        val result = VScreenAwake.wakeForInput(displayId)
        assertEquals("wake", result.via)
        assertNull(result.error)
        assertEquals(listOf(start), mainWakeTimes)
    }

    @Test
    fun targetedWakeTimeoutFallsBackEvenWhenThePowerGroupReportsInteractive() {
        VScreenAwake.wakeDisplayFn = { true }
        InputReach.interactiveProbe = { true }
        InputReach.dumpsysRunner = {
            if (mainWakeTimes.isEmpty()) ShizukuManager.ProcessResult(0, "no dispatcher status", "")
            else dispatcher(blocked = false)
        }
        val start = now
        val result = VScreenAwake.wakeForInput(displayId)
        assertEquals("wake", result.via)
        assertNull(result.error)
        assertEquals(listOf(start + VScreenAwake.TARGET_WAKE_TIMEOUT_MS), mainWakeTimes)
    }

    @Test
    fun fallbackReleasesKeeperWakeLockWhenItDetectsTheMainScreenIsOn() {
        val keeperLock = ctx.getSystemService(PowerManager::class.java)!!
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "minis:vscreen-awake")
        keeperLock.acquire()
        ReflectionHelpers.setField(VScreenAwake, "wakeLock", keeperLock)
        try {
            VScreenAwake.wakeDisplayFn = { false }
            InputReach.dumpsysRunner = { dispatcher(blocked = false) }

            assertEquals("wake", VScreenAwake.wakeForInput(displayId).via)
            assertFalse(VScreenAwake.screenOff)
            assertFalse(keeperLock.isHeld)
        } finally {
            if (keeperLock.isHeld) keeperLock.release()
            ReflectionHelpers.setField(VScreenAwake, "wakeLock", null)
        }
    }

    @Test
    fun fallbackTimeoutMessageUsesConfiguredDuration() {
        VScreenAwake.wakeDisplayFn = { false }
        VScreenAwake.wakeTimeoutMs = 2_000L
        InputReach.dumpsysRunner = { dispatcher(blocked = true) }

        val result = I18n.with("en") { VScreenAwake.wakeForInput(displayId) }

        assertNull(result.via)
        assertTrue(result.error.orEmpty().endsWith("within 2 s"))
    }

    private fun dispatcher(blocked: Boolean, window: String? = null, region: String = "<empty>"): ShizukuManager.ProcessResult {
        val input = "Display not interactive: {0${if (blocked) ", $displayId" else ""}}"
        val windows = window?.let { "\n  0: name=Settings, id=4, displayId=$displayId, inputConfig=$it, touchableRegion=$region," }.orEmpty()
        return ShizukuManager.ProcessResult(0, input + windows, "")
    }
}
