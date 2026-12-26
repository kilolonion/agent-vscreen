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
        override fun again() {}
        override fun forget() { log += "forget" }
        override fun cover(picture: LivePicture, words: String) { assertTrue(picture.covered); log += if ("taken over" in words) "user" else "app" }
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

    private companion object { const val BANK = "com.example.bank" }
}
