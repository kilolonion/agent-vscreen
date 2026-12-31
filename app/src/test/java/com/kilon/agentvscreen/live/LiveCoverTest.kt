package com.kilon.agentvscreen.live

import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.VScreenDisplay
import com.kilon.agentvscreen.core.VScreenRemoteDisplay
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.core.withTestDisplay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowSystemClock
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** What the user does while they have the screen, and apps they closed to background operation, never leave the phone. */
@RunWith(RobolectricTestRunner::class)
class LiveCoverTest {
    private val source = VScreenShell.taskSource
    @Volatile private var front = "com.example.shop"

    /** Everything that would have gone to the vendor, in order. */
    private class Sent : LiveScreen.Sink {
        val log = CopyOnWriteArrayList<String>()
        override fun frame(rgba: ByteBuffer, width: Int, height: Int, rowStride: Int, turn: Int, picture: LivePicture, at: Long) { log += "frame" }
        @Volatile var stills = 0
        override fun again() { stills++ }
        override fun forget() { log += "forget" }
        override fun cover(picture: LivePicture, words: String) { assertTrue(picture.covered); log += if ("taken over" in words) "user" else if ("no picture" in words) "none" else "app" }
    }

    @Before fun setUp() {
        VScreenStore.init(RuntimeEnvironment.getApplication())
        VScreenShell.taskSource = { listOf(VScreenRemoteDisplay.DisplayTask(1, "$front/.Main", true, 1, null)) }
    }
    @After fun restore() {
        VScreenShell.taskSource = source
        VScreenStore.setRule(BANK, null)
    }

    private fun pass(ms: Long) { repeat((ms / 50).toInt().coerceAtLeast(1)) { ShadowSystemClock.advanceBy(Duration.ofMillis(50)); Thread.sleep(8) } }
    private var stamp = 0L
    private fun VScreenDisplay.draw() { frameTap!!.frame(ByteBuffer.allocate(16), 2, 2, 8, 0, ++stamp, true) }
    private fun held(by: String?) = BackgroundOperation.updateStateForTest { it.copy(takeoverSessionId = by) }

    @Test fun whatTheUserDoesOnTheScreenIsCoveredUntilTheyHandItBack() = withTestDisplay(Live.SESSION) { d ->
        val sent = Sent()
        LiveScreen().use { screen ->
            screen.start(sent); pass(100)
            d.draw()
            assertEquals("frame", sent.log.last())
            held(Live.SESSION)
            sent.log.clear()
            d.draw() // before the next look: the frame itself is held back
            assertTrue(sent.log.isEmpty())
            pass(100); d.draw(); pass(300); d.draw()
            assertEquals(listOf("user"), sent.log)

            val again = Sent()
            screen.start(again); pass(100) // the connection was taken up again meanwhile
            assertEquals(listOf("user"), again.log)

            held(null); pass(100); d.draw()
            assertEquals(listOf("user", "forget", "frame"), again.log)
        }
    }

    @Test fun anAppTheUserClosedToItIsCoveredFromTheFirstPictureUntilItIsGone() = withTestDisplay(Live.SESSION) { d ->
        VScreenStore.setRule(BANK, VScreenStore.Rule.BLOCK)
        front = BANK
        val sent = Sent()
        LiveScreen().use { screen ->
            screen.start(sent); pass(100); d.draw()
            assertEquals(listOf("app"), sent.log.filter { it != "forget" })
            front = "com.example.shop"
            pass(250); d.draw()
            assertEquals("still on its way out", listOf("app"), sent.log.filter { it != "forget" })
            pass(800); d.draw()
            assertEquals("frame", sent.log.last())
            front = BANK
            pass(250); d.draw()
            assertEquals("app", sent.log.last())
        }
    }

    /** A page change can end on an empty frame, and the still page behind it sends no other. The stream used to end there. */
    @Test fun aScreenThatGivesNoPictureIsToldAndTheStreamGoesOn() = withTestDisplay(Live.SESSION) { d ->
        drew(d)
        val sent = Sent()
        LiveScreen().use { screen ->
            screen.start(sent); pass(300)
            assertEquals("frame", sent.log.last())
            sent.log.clear()
            blank(d, true); pass(500)
            assertTrue("a page change passes over it: ${sent.log}", sent.log.isEmpty())
            blank(d, false); pass(1_500)
            assertTrue("${sent.log}", sent.log.isEmpty())

            blank(d, true); pass(1_300)
            assertEquals(listOf("none"), sent.log)
            val before = sent.stills
            pass(2_000)
            assertTrue("the model waits for pictures: ${sent.stills - before}", sent.stills - before >= 4)
            assertEquals(listOf("none"), sent.log)

            blank(d, false); pass(300)
            assertEquals(listOf("none", "forget", "frame"), sent.log)
            assertTrue(screen.blankFacts, screen.blankFacts.startsWith("2/") && screen.blankFacts.substringAfter('/').toLong() >= 3_000)
        }
    }

    @Test fun aScreenWithoutAnAppIsToldToo() = withTestDisplay(Live.SESSION) { d ->
        drew(d)
        val sent = Sent()
        LiveScreen().use { screen ->
            screen.start(sent); pass(300); sent.log.clear()
            d.cleared(android.os.SystemClock.elapsedRealtime() + 1)
            pass(1_500)
            assertEquals(listOf("none"), sent.log)
        }
    }

    @Test fun triesForThePictureGrowApart() =
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 10_000L, 10_000L), (0..5).map(VScreenDisplay::reviveGapMs))

    private fun field(name: String) = VScreenDisplay::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun blank(d: VScreenDisplay, now: Boolean) = field("latestAllZero").setBoolean(d, now)
    private fun drew(d: VScreenDisplay) {
        val make = field("latestRecord").type.declaredConstructors.first { it.parameterCount == 4 }.apply { isAccessible = true }
        val b = android.graphics.Bitmap.createBitmap(d.width, d.height, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until b.height) for (x in 0 until b.width) b.setPixel(x, y, if (y % 2 == 0) 0xff000000.toInt() else 0xffffffff.toInt())
        field("latestRecord").set(d, make.newInstance(b, 1L, android.os.SystemClock.elapsedRealtime(), 0))
    }

    private companion object { const val BANK = "com.example.bank" }
}
