package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.ExecAllowlist
import com.kilon.agentvscreen.host.DiagReport
import com.kilon.agentvscreen.host.DiagSection
import com.kilon.agentvscreen.host.FeedbackTopic
import com.kilon.agentvscreen.host.LogDigest
import com.kilon.agentvscreen.host.ProcLoad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.0.4 (issue #100): diagnostics that place a problem, by topic, without leaking what the user does. */
class V204DiagTest {
    private val own = "com.kilon.agentvscreen"
    private val ps = """
        PID  PPID USER     ELAPSED     TIME NAME
          1     0 root   3-01:00:00 00:01:10 init
          2     0 root   3-01:00:00 00:00:00 kthreadd
         90     2 root   3-01:00:00 00:20:00 kworker/u16:1
        700     1 root   3-01:00:00 00:00:40 surfaceflinger
        800   690 shell    02:00:00 00:00:03 shizuku_server
        810   800 shell    01:00:00 00:55:00 screencap
        811   800 shell    01:00:00 00:54:00 screencap
        820   800 shell    01:00:00 00:00:00 sh
        900   650 u0_a345  02:00:00 00:01:00 com.kilon.agentvscreen
        901   800 shell    02:00:00 00:02:00 com.kilon.agentvscreen:vscreen
        950   650 u0_a77   01:00:00 00:40:00 com.secret.bank
        960   650 u0_a78   01:00:00 00:00:01 com.quiet.app
    """.trimIndent()

    @Test fun timeFormats() {
        assertEquals(59L, ProcLoad.seconds("00:59"))
        assertEquals(3_723L, ProcLoad.seconds("01:02:03"))
        assertEquals(86_400L + 3_600L, ProcLoad.seconds("1-01:00:00"))
        assertNull(ProcLoad.seconds("abc"))
    }

    @Test fun namesWhoBurnsTheCpuAndWhereItCameFrom() {
        val procs = ProcLoad.parse(ps)
        assertEquals(12, procs.size)
        val rows = ProcLoad.rows(procs, own, "u0_a345")
        val text = ProcLoad.format(rows)
        // The two hot screencaps are named, not ours, with their parent.
        val cap = rows.filter { it.label == "screencap" }
        assertEquals(2, cap.size)
        assertTrue(cap.all { !it.ours && it.chain.firstOrNull() == "shizuku_server" })
        assertTrue(text, text.contains("screencap pid 810 shell: 91% of a core"))
        // Ours are listed and marked.
        assertTrue(rows.any { it.label == "com.kilon.agentvscreen:vscreen" && it.ours })
        assertTrue(rows.any { it.label == "com.kilon.agentvscreen" && it.ours })
        // Another app's hot process is listed without its name; a quiet one not at all; kernel threads never.
        assertFalse(text, text.contains("com.secret.bank"))
        assertTrue(text, text.contains("app process (u0_a77)"))
        assertFalse(text.contains("com.quiet.app") || text.contains("u0_a78"))
        assertFalse(text.contains("kworker"))
        // An idle spawned shell is noise.
        assertFalse(rows.any { it.proc.pid == 820 })
    }

    @Test fun psFormIsAllowed() {
        assertNull(ExecAllowlist.check(ProcLoad.PS_ARGV, null, null, own))
    }

    @Test fun selfStatCpu() {
        val stat = "900 (gent.vscreen) S 650 650 0 0 -1 4194624 1 0 0 0 1500 500 0 0 20 0 40 0 100 0 0"
        assertEquals(20L, ProcLoad.selfCpuSeconds(stat, 100))
    }

    @Test fun logKeepsProblemsMergedAndScrubbed() {
        val log = """
            12-08 19:00:00.001 I/HostService: started
            12-08 19:00:01.000 W/Liveness: process was frozen for 22s (screen on)
            12-08 19:05:01.000 W/Liveness: process was frozen for 9s (screen on)
            12-08 19:06:00.000 E/Act: tap 张三 failed in com.tencent.mm at 120,300
            12-08 19:07:00.000 W/Crash: java.lang.IllegalStateException in com.kilon.agentvscreen.core.X
        """.trimIndent()
        val p = LogDigest.problems(log)
        assertEquals(3, p.size)
        assertEquals(2, p.first { it.tag == "Liveness" }.count)
        val text = LogDigest.formatProblems(p, 10)
        assertFalse(text.contains("张三"))
        assertFalse(text.contains("com.tencent.mm"))
        assertTrue(text.contains("<text 2>"))
        assertTrue(text.contains("java.lang.IllegalStateException") && text.contains("com.kilon.agentvscreen.core.X"))
        assertFalse(text.contains("started"))
        assertTrue(text.contains("×2"))
    }

    @Test fun logScrubPreservesKnownInternalChineseErrorsInsteadOfTextPlaceholders() {
        // Issue #146 regression: localized internal errors like "等待 Shizuku 启动副屏服务超时" used to be mangled into
        // "<text 2> Shizuku <text 8>". Known verbatim app strings from strings.tsv now translate cleanly to English
        // while user screen text and third-party package names remain masked.
        val line = "12-21 16:51:57.000 W/ApiServer: gateStart failed: 等待 Shizuku 启动副屏服务超时"
        val p = LogDigest.problems(line)
        assertEquals(1, p.size)
        val formatted = LogDigest.formatProblems(p, 5)
        assertTrue(formatted, formatted.contains("Timed out waiting for Shizuku to start the background screen service"))
        assertFalse(formatted, formatted.contains("<text "))

        val userLine = LogDigest.scrub("tap 张三 failed in com.tencent.mm")
        assertTrue(userLine, userLine.contains("<text 2>"))
        assertTrue(userLine, userLine.contains("<package>"))
        assertFalse(userLine, userLine.contains("张三") || userLine.contains("tencent"))
    }

    @Test fun commandsWithoutArguments() {
        val now = 10_000_000L
        val cmds = listOf(
            LogDigest.Cmd(now - 60_000, LogDigest.verb("act \"tap 张三; type <5 chars>\""), "OK", 900, false),
            LogDigest.Cmd(now - 30_000, LogDigest.verb("launch com.tencent.mm"), "NOT_READ", 4_000, true),
            LogDigest.Cmd(now - 10_000, LogDigest.verb("\"look\""), "OK", 300, false),
        )
        val s = LogDigest.commandSummary(cmds, now, { "t$it" })
        assertTrue(s, s.startsWith("3 commands in the last 30 min"))
        assertTrue(s, s.contains("1 of the last 3 failed"))
        assertTrue(s, s.contains("launch → NOT_READ 4000ms (remote)"))
        assertFalse(s.contains("张三") || s.contains("tencent"))
    }

    @Test fun summaryFollowsTheTopic() {
        val r = DiagReport(listOf(
            DiagSection("head", "", "Agent-VScreen 2.0.4-beta1"),
            DiagSection("load", "load", "screencap pid 810", topics = setOf(FeedbackTopic.POWER)),
            DiagSection("screen", "screen", "input reach: ok", topics = setOf(FeedbackTopic.ACTION)),
            DiagSection("watchdogs", "watchdogs", "a=up, b=up", brief = null),
            DiagSection("log", "app log", "line1\nline2", brief = null),
        ))
        val power = r.summary(FeedbackTopic.POWER)
        assertTrue(power.contains("screencap") && !power.contains("input reach"))
        assertFalse(power.contains("a=up") || power.contains("line1"))
        assertTrue(r.summary(FeedbackTopic.ACTION).contains("input reach"))
        assertTrue(r.full.contains("app log:\nline1") && r.full.contains("a=up"))
        assertTrue(r.summary(FeedbackTopic.POWER, max = 30).length <= 30)
    }
}
