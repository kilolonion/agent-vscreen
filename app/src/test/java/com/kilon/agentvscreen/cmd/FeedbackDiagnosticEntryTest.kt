package com.kilon.agentvscreen.cmd

import android.app.Application
import android.content.Context
import com.kilon.agentvscreen.core.VScreenOcr
import com.kilon.agentvscreen.host.DiagRequest
import com.kilon.agentvscreen.host.FeedbackTopic
import com.kilon.agentvscreen.host.ThermalGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class FeedbackDiagnosticEntryTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val calls = AtomicInteger(0)

    @Before
    fun prepare() {
        ctx.getSharedPreferences("thermal_safety_v1", Context.MODE_PRIVATE).edit().clear().commit()
        ThermalGuard.init(ctx)
        VScreenOcr.resetSelfTestForTests(ctx)
        VScreenOcr.versionCodeProvider = { 200 }
        VScreenOcr.mlkitSelfTestRunner = { calls.incrementAndGet(); "ok" to "ML Kit: fixture pass" }
        VScreenOcr.paddleSelfTestRunner = { calls.incrementAndGet(); "ok" to "PP-OCRv6: fixture pass" }
    }

    @After fun reset() { VScreenOcr.resetSelfTestForTests(ctx) }

    @Test
    fun feedbackAndCopyStayPassiveWhileExplicitCommandStillTestsBoth() {
        val connect = Diag.report(ctx, DiagRequest(topic = FeedbackTopic.CONNECT))
        assertTrue(connect.sections.any { it.key == "privileged" })
        assertFalse(connect.sections.any { it.key == "load" || it.key == "recognition" })
        val power = Diag.report(ctx, DiagRequest(topic = FeedbackTopic.POWER))
        assertTrue(power.sections.any { it.key == "load" })
        assertFalse(power.sections.any { it.key == "recognition" })
        assertTrue(Diag.report(ctx).full.contains("cached build 200: no result"))
        assertEquals(0, calls.get())

        // Command dispatch uses this explicit handler. The sample engine readers are fixture-only.
        val reply = VScreenOffloadHandler(ctx).diagCmd("diagnostic-test")
        assertEquals(0, reply.exitCode)
        assertTrue(reply.output.contains("ML Kit: fixture pass"))
        assertEquals(2, calls.get())

        val action = Diag.report(ctx, DiagRequest(topic = FeedbackTopic.ACTION)).full
        assertTrue(action.contains("cached build 200: saved"))
        assertTrue(action.contains(Regex("ML Kit: fixture pass \\[\\d{4}-\\d{2}-\\d{2}T")))
        assertEquals(2, calls.get())
        VScreenOcr.versionCodeProvider = { 201 }
        assertTrue(Diag.report(ctx).full.contains("cached build 201: no result"))
        assertEquals(2, calls.get())
    }

    /** What the command prints ends up in public issues, like the app's own feedback. */
    @Test
    fun theCommandPrintsNoAddressesOrHosts() {
        VScreenOcr.mlkitSelfTestRunner = { "ok" to "someone@example.org from 203.0.113.7 at https://phone.tail1234.ts.net/mcp" }
        val out = VScreenOffloadHandler(ctx).diagCmd(null).output
        assertTrue(out, "<email> from <ip> at https://<host>/mcp" in out)
    }
}
