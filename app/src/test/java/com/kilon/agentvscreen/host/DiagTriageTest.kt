package com.kilon.agentvscreen.host

import com.kilon.agentvscreen.S
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests for local auto-triage (Issue #146), crash persistence, and structured feedback formatting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DiagTriageTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun issue146XiaomiShizukuTimeoutIsDetectedWithActionableHint() {
        val problems = LogDigest.problems(
            """
            12-21 16:51:57.000 W/VScreenRemoteDisplay: remote create failed: Timed out waiting for Shizuku to start the background screen service
            12-21 16:51:57.010 W/VScreenDisplay: shell display unavailable (Timed out waiting for Shizuku to start the background screen service); falling back to an app-owned display
            """.trimIndent(),
        )
        val findings = DiagTriage.diagnose(
            DiagTriage.Facts(
                vendor = "Xiaomi Xiaomi",
                os = "OS3.0.10.0",
                serviceAlive = true,
                foreground = true,
                privilegeVia = "shizuku",
                privilegeState = "READY",
                shellOwned = false,
                problems = problems,
            ),
            FeedbackTopic.ACTION,
        )
        val f = findings.firstOrNull { it.code == "SHIZUKU_USERSERVICE_TIMEOUT" }
        assertNotNull("Expected SHIZUKU_USERSERVICE_TIMEOUT finding", f)
        assertEquals(DiagTriage.Severity.ERROR, f!!.severity)
        assertEquals(S.triage_shizuku_timeout_xiaomi_hint, f.hintKey)
        assertTrue(f.setupAction)
        val brief = DiagTriage.formatBrief(findings)!!
        assertTrue(brief.contains("SHIZUKU_USERSERVICE_TIMEOUT"))
        assertTrue(brief.contains("Shell UID 2000"))
        assertFalse(brief.contains("USB debugging"))
    }

    @Test fun appOwnedScreenDoesNotProveShizukuTimedOut() {
        val facts = DiagTriage.Facts(vendor = "Xiaomi", os = "HyperOS", shellOwned = false,
            lastRemoteError = "CREATE refused; falling back to an app-owned display")
        assertTrue(DiagTriage.diagnose(facts).isEmpty())
        assertTrue(DiagTriage.diagnose(facts.copy(lastBindError = "Display service disconnected")).isEmpty())
        assertTrue(DiagTriage.diagnose(facts.copy(privilegeVia = "root",
            lastBindError = "Timed out waiting for Shizuku to start the background screen service")).isEmpty())
    }

    @Test fun healthyStateProducesZeroTriageNoise() {
        val findings = DiagTriage.diagnose(
            DiagTriage.Facts(
                vendor = "honor HONOR",
                os = "MagicOS_11.0.0",
                serviceAlive = true,
                foreground = true,
                privilegeVia = "shizuku",
                privilegeState = "READY",
                shellOwned = true,
                a11yConnected = true,
                previousExit = "12-21 18:58:54 reason 16 (killDueToPackageUpdate)",
            ),
        )
        assertTrue("Healthy state should have no findings: $findings", findings.isEmpty())
        assertNull(DiagTriage.formatBrief(findings))
    }

    @Test fun crashStorePersistsScrubbedFatalCrashAndTriageDetectsIt() {
        CrashStore.clear(app)
        val now = 1_800_000_000_000L
        CrashStore.recordFatal(
            threadName = "main",
            throwable = IllegalStateException("boom for 张三 in com.secret.bank"),
            ctx = app,
            nowMs = now,
        )
        val saved = CrashStore.latest(app)
        assertNotNull(saved)
        assertEquals("main", saved!!.thread)
        assertFalse(saved.summary.contains("张三"))
        assertFalse(saved.summary.contains("com.secret.bank"))
        assertTrue(saved.summary.contains("IllegalStateException"))
        assertTrue(saved.trace.contains("DiagTriageTest"))
        assertTrue(saved.ageRecent(now + 60_000L))
        assertFalse(saved.ageRecent(now + CrashStore.RECENT_MS + 1_000L))

        val findings = DiagTriage.diagnose(
            DiagTriage.Facts(
                serviceAlive = true,
                foreground = true,
                privilegeState = "READY",
                lastCrash = saved,
                nowMs = now + 60_000L,
            ),
            FeedbackTopic.CRASH,
        )
        assertTrue(findings.any { it.code == "RECENT_CRASH" })
        CrashStore.clear(app)
    }

    @Test fun structuredFeedbackValidatesStepsAndFormatsCleanMarkdown() {
        assertFalse(Feedback.isStepsSufficient(""))
        assertFalse(Feedback.isStepsSufficient("   "))
        assertFalse(Feedback.isStepsSufficient("点不了"))
        assertTrue(Feedback.isStepsSufficient("打开设置后点击副屏无反应"))

        val draft = Feedback.StructuredDraft(
            topic = FeedbackTopic.CRASH,
            topicLabel = "闪退、卡住或自行停止",
            oneLine = "开启从最近任务隐藏后手动开副屏闪退",
            steps = "1. 开启从最近任务隐藏\n2. 手动打开应用，全屏前上滑进最近任务",
            frequencyLabel = "每次必现",
            scene = "按需模式",
            triageSummary = "[RECENT_CRASH] Recent fatal crash recorded",
        )
        val intro = Feedback.formatIssueIntro(
            draft = draft,
            unspecifiedScene = "未填写",
            triageSection = { "### 本地自动初诊\n$it\n\n" },
            bodyTemplate = { ol, tl, sc, fr, st, trb ->
                "### 问题现象（$tl）\n$ol\n\n### 涉及应用或场景\n$sc\n\n### 复现频率\n$fr\n\n### 复现步骤\n$st\n\n${trb}### 摘要"
            },
        )
        assertTrue(intro.contains("### 问题现象（闪退、卡住或自行停止）"))
        assertTrue(intro.contains("开启从最近任务隐藏后手动开副屏闪退"))
        assertTrue(intro.contains("### 涉及应用或场景\n按需模式"))
        assertTrue(intro.contains("### 复现频率\n每次必现"))
        assertTrue(intro.contains("### 本地自动初诊\n[RECENT_CRASH]"))
    }
}
