package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.VScreenDisplayService
import com.kilon.agentvscreen.core.VScreenTyping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 2.0.2-beta2: text input on the screen (field report: an agent stuck pasting Chinese). */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class V202Beta2InputTest {
    @Test fun typeTakesAWayInOnlyAfterQuotedText() {
        assertEquals(VScreenTyping.Via.PASTE, Steps.parse("type \"评语很好\" paste").via)
        assertEquals("评语很好", Steps.parse("type \"评语很好\" paste").text)
        assertEquals(VScreenTyping.Via.KEYS, Steps.parse("type \"abc 123\" keys").via)
        assertEquals(VScreenTyping.Via.A11Y, Steps.parse("type+ \"你好\" A11Y").via)
        assertTrue(Steps.parse("type+ \"你好\" a11y").append)
        // Unquoted words ending in paste / keys are the text itself.
        val plain = Steps.parse("type copy and paste")
        assertEquals("copy and paste", plain.text); assertNull(plain.via)
        assertNull(Steps.parse("type \"x\" slow").via)
    }

    @Test fun keysRefusesTextAKeyboardCannotType() {
        assertTrue(runCatching { Steps.parse("type \"中文\" keys") }.isFailure)
    }

    @Test fun theServiceServesTheClipboardAsItsLastCall() {
        assertEquals(24, VScreenDisplayService.PROTOCOL)
        assertEquals(VScreenDisplayService.KEEP_DISPLAY_AWAKE, VScreenDisplayService.LAST_CALL)
    }

    @Test fun agentsAreToldHowTypingWorks() {
        val act = CommandSpec.helpFor("act").orEmpty()
        assertTrue(act, act.contains("paste") && act.contains("keys") && act.contains("a11y"))
        val guide = com.kilon.agentvscreen.api.AgentGuide.prompt()
        assertTrue(guide.contains("type"))
    }
}
