package com.kilon.agentvscreen.host

import android.app.Application
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.VScreenShell
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class A11yTest {
    private val ctx = RuntimeEnvironment.getApplication()
    private val p = ctx.getSharedPreferences("agent_vscreen", 0)
    @After fun end() { p.edit().clear().commit(); A11y.resetForTest() }

    @Test fun theListIsReadAsItIsOrNotAtAll() {
        assertEquals(emptyList<String>(), A11y.entries("null\n"))
        assertEquals(emptyList<String>(), A11y.entries(""))
        assertEquals(listOf("a.b/.C", "d.e/d.e.F"), A11y.entries("a.b/.C:d.e/d.e.F\n"))
        // An error text must never become the new list, nor cost another app its service.
        for (bad in listOf("Security exception: no", "cmd: Can't find service: settings", "a.b/.C\nwarning", "a.b/", "nonsense")) assertNull(bad, A11y.entries(bad))
    }

    @Test fun ourOwnEntryIsKnownInBothForms() {
        val pkg = "com.kilon.agentvscreen"
        assertTrue(A11y.isOurs("$pkg/com.kilon.agentvscreen.host.VScreenAccessibilityService", pkg))
        assertTrue(A11y.isOurs("$pkg/.host.VScreenAccessibilityService", pkg))
        assertFalse(A11y.isOurs("$pkg.other/.host.VScreenAccessibilityService", pkg))
    }

    @Test fun whoSetItUpBeforeKeepsItAlwaysOn() {
        assertEquals(A11y.Mode.OFF, A11y.mode(ctx))
        A11y.resetForTest()
        p.edit().putBoolean("a11y_wanted", true).commit()
        assertEquals(A11y.Mode.ALWAYS, A11y.mode(ctx))
        assertTrue(A11y.needed(ctx))
    }

    @Test fun inUseItIsNeededFromACommandToHalfAMinuteAfterTheLast() {
        p.edit().putString("a11y_mode", "IN_USE").commit()
        assertFalse(A11y.needed(ctx))
        A11y.use(ctx)
        assertTrue(A11y.needed(ctx))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(31))
        assertFalse(A11y.needed(ctx))
    }

    @Test fun anAgentDoesNotGetPastAUserWhoSaidNo() {
        val ran = ArrayList<String>()
        val was = VScreenShell.runner; val via = Privileged.via
        VScreenShell.runner = { argv, _ -> ran += argv.joinToString(" "); ShizukuManager.ProcessResult(255, "", "no") }
        RootBackend.onBinder(android.os.Binder(), 2000, com.kilon.agentvscreen.core.VScreenDisplayService.PROTOCOL); Privileged.setViaForTest(Privileged.Via.ROOT)
        try {
            p.edit().putString("a11y_mode", "OFF").commit()
            assertFalse(A11y.repair(ctx, byUser = false).first)
            assertEquals("the system was not even asked", emptyList<String>(), ran)
            assertEquals(A11y.Mode.OFF, A11y.mode(ctx))
            A11y.repair(ctx, byUser = true)
            assertEquals("the user may change their mind", A11y.Mode.ALWAYS, A11y.mode(ctx))
            assertEquals(1, ran.size)
        } finally { VScreenShell.runner = was; RootBackend.resetForTest(); Privileged.setViaForTest(via) }
    }

    @Test fun repairWritesTheOthersBackAndNothingWhenTheListCannotBeRead() {
        val ran = ArrayList<String>()
        val was = VScreenShell.runner
        var list = ShizukuManager.ProcessResult(0, "x.y/.Z\n", "")
        VScreenShell.runner = { argv, _ -> ran += argv.joinToString(" "); if (argv[1] == "get") list else ShizukuManager.ProcessResult(0, "", "") }
        try {
            assertFalse("nothing connects in a test", A11y.turnOnForTest(ctx))
            assertEquals("read, written, and read again as nothing came of it", listOf("get", "put", "get"), ran.map { it.split(' ')[1] })
            assertEquals("settings put secure enabled_accessibility_services x.y/.Z:com.kilon.agentvscreen/${VScreenAccessibilityService::class.java.name}", ran[1])
            ran.clear(); list = ShizukuManager.ProcessResult(255, "", "error")
            assertFalse(A11y.turnOnForTest(ctx))
            assertEquals(1, ran.size)
        } finally { VScreenShell.runner = was }
    }
}
