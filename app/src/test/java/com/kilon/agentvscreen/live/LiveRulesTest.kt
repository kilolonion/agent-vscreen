package com.kilon.agentvscreen.live

import android.graphics.Bitmap
import com.kilon.agentvscreen.cmd.Call
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.TaskLog
import com.kilon.agentvscreen.core.VScreenDisplay
import com.kilon.agentvscreen.core.VScreenRemoteDisplay
import com.kilon.agentvscreen.core.Delivery
import com.kilon.agentvscreen.core.InputReport
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.core.withTestDisplay
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.host.ShizukuManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

/** The user's rules hold for everything a realtime model does, and what it types stays out of the records. */
@RunWith(RobolectricTestRunner::class)
class LiveRulesTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val injector = VScreenShell.injector
    private val source = VScreenShell.taskSource
    private val runner = VScreenShell.runner
    /** What reached the screen. */
    private val sent = CopyOnWriteArrayList<String>()
    private var answer = Delivery.SENT

    @Before fun setUp() {
        VScreenStore.init(ctx); Audit.init(ctx); TaskLog.init(ctx)
        // Named like the app list, whose words are not read before a press: no recogniser has to start for these tests.
        VScreenShell.taskSource = { listOf(VScreenRemoteDisplay.DisplayTask(1, "$SHOP/.LiveHomeActivity", true, 1, null)) }
        fun note(what: String): InputReport { sent += what; return InputReport(answer) }
        VScreenShell.injector = object : VScreenShell.Injector {
            override fun gesture(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int) = note("tap $x1,$y1")
            override fun key(displayId: Int, code: Int) = note("key $code")
            override fun text(displayId: Int, text: String) = note("text $text")
            override fun pointer(displayId: Int, op: Int, pointerId: Int, x: Float, y: Float) = note("finger $op").let { Result.success(true to 1) }
        }
    }
    @After fun restore() {
        VScreenShell.injector = injector; VScreenShell.taskSource = source; VScreenShell.runner = runner
        VScreenStore.setRule(SHOP, null)
    }

    private fun page(d: VScreenDisplay, gray: Int, at: Long, covered: Boolean = false): LivePicture {
        val video = ByteBuffer.allocate(160 * 240).apply { while (hasRemaining()) put(gray.toByte()); rewind() }
        return LivePicture(160, 240, d.width, d.height, Control.epoch, d.generation, Luma.sample(video, 160, 160, 240, at), covered)
    }
    /** A screen counts as there once it has drawn something. */
    private fun VScreenDisplay.drew() {
        val frame = VScreenDisplay::class.java.declaredClasses.first { it.simpleName == "FrameRecord" }.declaredConstructors.first { it.parameterCount == 4 }
        frame.isAccessible = true
        VScreenDisplay::class.java.getDeclaredField("latestRecord").apply { isAccessible = true }
            .set(this, frame.newInstance(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888), 1L, Clock.monoMs(), 0))
    }
    private fun session(block: (VScreenDisplay, LiveScreen, LiveHands) -> Unit) = withTestDisplay(Live.SESSION) { d ->
        d.drew()
        LiveScreen().use { screen ->
            val hands = LiveHands(ctx, Call(Live.SESSION, "live:test", "test"), screen, { true }, LiveBoard(), { _, _, _, _ -> }, {}, { null })
            try { block(d, screen, hands) } finally { hands.close() }
        }
    }
    private fun LiveScreen.shows(stamp: Long, p: LivePicture) { book(stamp, p); latest = p }
    private fun step(stamp: Long, vararg c: LiveCommand) = LiveStep("s", stamp, c.toList())
    private val there = LiveCommand.Move(Axis.To(50.0), Axis.To(60.0))

    @Test fun aSecondTapOnSomethingNewIsCheckedLikeAnyOther() = session { d, screen, hands ->
        screen.shows(1, page(d, 240, at = 10))
        hands.perform(step(1, there, LiveCommand.Tap)).let { assertEquals(hands.why, LiveOutcome.DONE, it) }
        VScreenStore.setRule(SHOP, VScreenStore.Rule.READONLY)
        assertEquals("the other half of a double tap", LiveOutcome.DONE, hands.perform(step(1, LiveCommand.Tap)))
        assertEquals(LiveOutcome.FAILED, hands.perform(step(1, LiveCommand.Tap)))
        assertEquals("APP_READ_ONLY", hands.why)

        VScreenStore.setRule(SHOP, null)
        assertEquals(LiveOutcome.DONE, hands.perform(step(1, there, LiveCommand.Tap)))
        VScreenStore.setRule(SHOP, VScreenStore.Rule.READONLY)
        screen.shows(2, page(d, 30, at = 30)) // the first tap brought up a dialog
        assertEquals(LiveOutcome.FAILED, hands.perform(step(2, LiveCommand.Tap)))
        assertEquals(listOf("tap 100,120", "tap 100,120", "tap 100,120"), sent)
    }

    @Test fun nothingIsPressedOnThePictureThatStoodInForTheScreen() = session { d, screen, hands ->
        screen.shows(1, page(d, 240, at = 10, covered = true))
        for (press in listOf(LiveCommand.Tap, LiveCommand.LongPress, LiveCommand.Down)) {
            assertEquals("$press", LiveOutcome.STALE, hands.perform(step(1, there, press)))
            assertEquals("page moved on", hands.why)
        }
        assertTrue("$sent", sent.isEmpty())
    }

    @Test fun aScreenWithoutAPictureCanOnlyBeLeft() = session { d, screen, hands ->
        blanked(d, true)
        screen.shows(1, page(d, 240, at = 10))
        assertEquals("decided on what was there before", LiveOutcome.STALE, hands.perform(step(1, LiveCommand.Key("back"))))
        screen.shows(2, page(d, 30, at = 20, covered = true))
        for (c in listOf(LiveCommand.Type("4711"), LiveCommand.Key("enter"), LiveCommand.Scroll(0, 120), LiveCommand.Fling(0, 120)))
            assertEquals("$c", LiveOutcome.STALE, hands.perform(step(2, c)))
        assertTrue("$sent", sent.isEmpty())
        hands.perform(step(2, LiveCommand.Press("Escape", ""))).let { assertEquals(hands.why, LiveOutcome.DONE, it) }
        assertEquals(listOf("key 4"), sent)
    }
    private fun blanked(d: VScreenDisplay, now: Boolean) = VScreenDisplay::class.java.getDeclaredField("latestAllZero").apply { isAccessible = true }.setBoolean(d, now)

    /** Whether it did anything is for the model to see; told that it failed, it would do it again. */
    @Test fun anInputThatMayHaveWorkedIsNotCalledFailed() = session { d, screen, hands ->
        answer = Delivery.UNKNOWN
        screen.shows(1, page(d, 240, at = 10))
        assertEquals(LiveOutcome.DONE, hands.perform(step(1, there, LiveCommand.Tap)))
        assertEquals(LiveOutcome.DONE, hands.perform(step(1, LiveCommand.Type("abc"))))
        assertEquals("INPUT_UNKNOWN", hands.why)
        assertEquals("each of them once", listOf("tap 100,120", "text abc"), sent)
        answer = Delivery.NOT_SENT
        assertEquals(LiveOutcome.FAILED, hands.perform(step(1, LiveCommand.Fling(0, 120))))
    }

    @Test fun whatIsTypedStaysOutOfTheRecords() = session { d, screen, hands ->
        screen.shows(1, page(d, 240, at = 10))
        hands.perform(step(1, LiveCommand.Type("my pin; 4711\n"))).let { assertEquals(hands.why, LiveOutcome.DONE, it) }
        assertEquals(listOf("text my pin; 4711", "key 66"), sent)
        hands.close(); TaskLog.flushForTest()
        val kept = Audit.tail(5).joinToString() + ctx.filesDir.walk().filter { it.isFile && it.extension == "jsonl" }.joinToString { it.readText() }
        assertTrue(kept, "type <12 chars>" in kept)
        assertFalse("a record is a line of steps, and a semicolon ends one: $kept", "4711" in kept)
    }

    /** The app list may still be on the screen when its session is over and an agent has it. */
    @Test fun theAppListOpensAnAppForWhoeverHasTheScreen() = withTestDisplay("main.default") {
        val asked = CopyOnWriteArrayList<String>()
        VScreenShell.runner = { argv, _ -> asked += argv.joinToString(" "); ShizukuManager.ProcessResult(0, "", "") }
        VScreenStore.setRule(SHOP, VScreenStore.Rule.BLOCK)
        fun tried(): Boolean {
            asked.clear()
            Live.open(ctx, SHOP)
            Thread.getAllStackTraces().keys.filter { it.name == "vscreen-live-open" }.forEach { it.join(20_000) }
            return asked.any { SHOP in it }
        }
        assertFalse("an agent keeps to the rules", tried())
        BackgroundOperation.updateStateForTest { it.copy(takeoverSessionId = it.ownerSessionId) }
        assertTrue("the user may", tried())
    }

    private companion object { const val SHOP = "com.example.shop" }
}
