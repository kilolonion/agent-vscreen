package com.kilon.agentvscreen.core

import android.graphics.Bitmap
import android.view.accessibility.AccessibilityEvent
import com.kilon.agentvscreen.cmd.Notes
import com.kilon.agentvscreen.cmd.VScreenOffloadHandler
import com.kilon.agentvscreen.cmd.fourBlocks
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.VScreenAccessibilityService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** What an agent may not look at is not kept for it to look back at either. */
@RunWith(RobolectricTestRunner::class)
class WithheldTest {
    private val source = VScreenShell.taskSource
    private var front = SHOP

    @Before fun setUp() {
        VScreenStore.init(RuntimeEnvironment.getApplication())
        VScreenShell.taskSource = { listOf(VScreenRemoteDisplay.DisplayTask(1, "$front/.Main", true, 1, null)) }
    }
    @After fun restore() { VScreenShell.taskSource = source; VScreenStore.setRule(BANK, null) }

    @Test fun nothingIsRecordedWhileTheUserHasTheScreenOrInAnAppTheyClosed() = withTestDisplay("main.default") { d ->
        BackgroundOperation.init(RuntimeEnvironment.getApplication())
        var version = 0L
        fun kept(): Int {
            VScreenRecorder.offerFresh(d, Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888), ++version, front)
            return VScreenRecorder.frames(d.displayId, 0L, Long.MAX_VALUE).size
        }
        assertEquals(1, kept())
        BackgroundOperation.updateStateForTest { it.copy(takeoverSessionId = "main.default") }
        assertEquals("the user has it", 1, kept())
        BackgroundOperation.updateStateForTest { it.copy(takeoverSessionId = null) }
        assertEquals(2, kept())
        VScreenStore.setRule(BANK, VScreenStore.Rule.BLOCK)
        assertEquals("another app", 3, kept())
        front = BANK
        assertTrue(VScreenRecorder.withheld(d.displayId))
        assertEquals("the closed one", 3, kept())
        VScreenRecorder.stop(d.displayId)
    }

    /** An app the agent may open can open one it may not. */
    @Test fun aReplyThatLandsInAClosedAppShowsNothingOfIt() = withTestDisplay("main.default") { d ->
        VScreenStore.setRule(BANK, VScreenStore.Rule.BLOCK)
        front = BANK
        val handler = VScreenOffloadHandler(RuntimeEnvironment.getApplication())
        for (command in listOf("launch", "handoff", "act")) {
            val reply = handler.fourBlocks("main.default", d, listOf("done"), Notes(), System.currentTimeMillis(), 0L, command, fullList = true)
            assertEquals(command, "APP_BLOCKED", reply.code)
            assertEquals(command, BANK, reply.data!!.getJSONObject("screen").getString("app"))
        }
    }

    /** They come from every app on the phone, and `diag` hands the log out. */
    @Test fun noticesOfAppsStayOutOfTheLog() {
        AppLogger.init(RuntimeEnvironment.getApplication())
        val now = System.currentTimeMillis()
        val e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED).apply {
            className = "android.widget.Toast"; packageName = SHOP; text.add("Your code is 482913")
        }
        Robolectric.buildService(VScreenAccessibilityService::class.java).get().onAccessibilityEvent(e)
        assertEquals("Your code is 482913", VScreenAccessibilityService.recentToasts(SHOP, now - 1_000, now + 60_000).last().text)
        assertFalse("482913" in AppLogger.tail(50))
    }

    private companion object { const val SHOP = "com.example.shop"; const val BANK = "com.example.bank" }
}
