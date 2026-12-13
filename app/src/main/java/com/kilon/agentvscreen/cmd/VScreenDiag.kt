package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.Vendor
import com.kilon.agentvscreen.core.VScreenDisplayService
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.DiagReport
import com.kilon.agentvscreen.host.DiagRequest
import com.kilon.agentvscreen.host.DiagSection
import com.kilon.agentvscreen.host.FeedbackTopic
import com.kilon.agentvscreen.host.LogDigest
import com.kilon.agentvscreen.host.ProcLoad
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.host.Swallowed
import com.kilon.agentvscreen.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.2 `diag`: one text a user or an agent can hand to the developer. Versions, device, connection state, the last
 * commands (codes and timings only: the audit log already redacts typed text), exceptions that were swallowed, and the
 * end of the app log. No screenshots, no typed text, no tokens.
 */
internal fun VScreenOffloadHandler.diagCmd(@Suppress("UNUSED_PARAMETER") sid: String?): NativeOffloadResult = NativeOffloadResult(0, diagText(context, DiagRequest(rerunOcr = true)) + "\n", "OK")

internal fun diagText(context: android.content.Context, request: DiagRequest = DiagRequest()): String = diagReport(context, request).full

/**
 * 2.0.4 (issue #100): the same facts as before, as [DiagReport] sections, plus what a power or "did nothing" report
 * needs: which processes use the CPU and who started them, the battery, warnings and errors merged, failed commands.
 * Commands are listed without their arguments and log text is scrubbed ([LogDigest.scrub]): the report is meant to
 * be pasted into a public issue.
 */
internal fun diagReport(context: android.content.Context, request: DiagRequest = DiagRequest()): DiagReport {
    val st = BackgroundOperation.state.value
    val dev = Vendor.device
    val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)
    val out = ArrayList<DiagSection>()

    out += DiagSection("head", "", buildString {
        appendLine("Agent-VScreen ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), service protocol ${VScreenDisplayService.PROTOCOL}")
        appendLine("device: ${dev.vendor} ${dev.brand} ${dev.model}, sdk ${dev.sdk}, vendor layer ${Vendor.current.javaClass.simpleName}, os ${dev.os}")
        appendLine("connection: ${st.connection.name}" + (st.connectionError?.let { " ($it)" } ?: "") + ", screen: " + (st.displayId?.let { "display $it" } ?: "none") + ", tasks running: ${Tasks.running()}")
        append("queue: " + (VScreenOffloadHandler.queueHolder ?: "idle"))
    })

    // What uses the CPU and the battery: the first thing a power report needs.
    val loadTopics = setOf(FeedbackTopic.POWER, FeedbackTopic.OTHER)
    if (request.includes(loadTopics)) {
        val load = buildString {
            val ownPkg = context.packageName
            val ps = runCatching { com.kilon.agentvscreen.core.VScreenShell.run(ProcLoad.PS_ARGV, 3_000L) }.getOrNull()
            val procs = ps?.takeIf { it.exitCode == 0 }?.let { ProcLoad.parse(it.stdout) }.orEmpty()
            if (procs.isNotEmpty()) {
                val ownUser = procs.firstOrNull { it.pid == android.os.Process.myPid() }?.user
                appendLine("processes (ours, busy, or started by shell/root):")
                appendLine(ProcLoad.format(ProcLoad.rows(procs, ownPkg, ownUser)).prependIndent("  "))
            } else {
                val cpu = runCatching { ProcLoad.selfCpuSeconds(java.io.File("/proc/self/stat").readText(), android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK)) }.getOrNull()
                val age = (android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()) / 1000
                appendLine("processes: not readable (${ps?.stderr?.trim()?.take(80) ?: "no privileged service"}); app process cpu ${cpu ?: "?"} s over $age s")
            }
            appendLine("battery: " + batteryLine(context))
            appendLine("thermal: ${com.kilon.agentvscreen.host.ThermalGuard.thermalJson()}")
            BackgroundOperation.currentDisplay()?.let { appendLine("frame pump: ${it.frameWork()}") }
            com.kilon.agentvscreen.api.WireStats.summary().takeIf { it.isNotEmpty() }?.let {
                appendLine("replies sent (since the app started):")
                appendLine(it.prependIndent("  "))
            }
            val screenMode = com.kilon.agentvscreen.core.VScreenStore.phoneScreenMode.value
            appendLine("keep screen on: mode=${screenMode.key}, enabled=${com.kilon.agentvscreen.core.VScreenStore.keepScreenOnEnabled}, held=${com.kilon.agentvscreen.core.VScreenAwake.screenLockHeld}, woke=${com.kilon.agentvscreen.core.VScreenAwake.screenWokeCount}")
            append("app heap: managed_used_kib=${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024}, " +
                "native_allocated_kib=${android.os.Debug.getNativeHeapAllocatedSize() / 1024}")
        }
        out += DiagSection("load", "load", load, topics = loadTopics)
    }

    // 2.0.0 (issue #48): which display flags the screen got, which were refused and why, and whether it stays awake alone.
    val screenTopics = setOf(FeedbackTopic.ACTION, FeedbackTopic.POWER, FeedbackTopic.OTHER)
    if (request.includes(screenTopics)) {
        out += DiagSection("screen", "screen", buildString {
            BackgroundOperation.currentDisplay()?.let { d ->
                appendLine("display flags: ${VScreenDisplayService.flagNames(d.flags).joinToString("|")}, shell_owned=${d.shellOwned}, own_power_group=${com.kilon.agentvscreen.core.VScreenAwake.canWakeAlone(d)}")
            }
            com.kilon.agentvscreen.core.VScreenDisplay.lastRemoteError?.let { appendLine("screen service error: $it") }
            com.kilon.agentvscreen.core.VScreenRemoteDisplay.rejectedFlags.forEach { appendLine("display flags refused: $it") }
            appendLine("input reach: ${com.kilon.agentvscreen.core.InputReach.diagSummary(st.displayId)}")
            // 2.0.4-beta6: dead picture feed (flat picture while accessibility reads a page), reconnects and recoveries.
            com.kilon.agentvscreen.core.PictureFeed.let { pf ->
                val shown = BackgroundOperation.currentDisplay()
                val now = shown?.let { com.kilon.agentvscreen.core.VScreenPerception.pictureStuck(it.displayId) }
                val secure = shown?.let { com.kilon.agentvscreen.core.VScreenPerception.secureShown(it.displayId) } == true
                val state = when {
                    secure -> "flat, the page forbids screenshots"
                    now != null -> "flat over a readable page, ${now.tries} silent reconnect(s) this time"
                    else -> "ok"
                }
                appendLine("picture feed: $state; reconnects ${pf.reattaches}, came back ${pf.recoveries}")
            }
            append("hold: ${ActHold.diagSummary()}")
        }, topics = screenTopics)
    }

    val privilegedTopics = setOf(FeedbackTopic.CONNECT, FeedbackTopic.ACTION, FeedbackTopic.CRASH, FeedbackTopic.OTHER)
    if (request.includes(privilegedTopics)) {
        val gate = com.kilon.agentvscreen.host.Liveness.gateJson()
        val privileged = com.kilon.agentvscreen.host.Privileged.diagnostics(context).trimEnd()
        out += DiagSection("privileged", "privileged", "$privileged\ngate: ${gate?.toString() ?: "off"}",
            brief = "$privileged\ngate: " + gateBrief(gate), topics = privilegedTopics)
    }

    val watchdogTopics = setOf(FeedbackTopic.CONNECT, FeedbackTopic.CRASH, FeedbackTopic.OTHER)
    if (request.includes(watchdogTopics)) {
        val wd = com.kilon.agentvscreen.core.LoopWatchdog.process
        val bad = wd.unhealthyCriticalNames()
        out += DiagSection("watchdogs", "watchdogs", wd.summary(),
            brief = if (bad.isEmpty()) null else "unhealthy: " + bad.joinToString(", "), topics = watchdogTopics)
    }

    val ocr = request.ocr(
        cached = { com.kilon.agentvscreen.core.VScreenOcr.cachedSelfTestReport(context) },
        rerun = {
            runCatching { com.kilon.agentvscreen.core.VScreenOcr.selfTest(context) }
                .getOrElse { "self-test crashed: ${it.javaClass.simpleName}: ${it.message}" }
        },
    )
    if (ocr != null) {
        val detector = com.kilon.agentvscreen.core.VScreenDetector.status(context)
        out += DiagSection("recognition", "recognition", buildString {
            appendLine("detector: $detector")
            appendLine("onnx: ${com.kilon.agentvscreen.core.OnnxRuntime.summary(context)}")
            appendLine(tr(S.vscreen_diag_text_recognition_self_test_a) + ":")
            appendLine(ocr.prependIndent("  "))
            appendLine(tr(S.vscreen_diag_recent_onnx_inferences_up_to) + ":")
            append(com.kilon.agentvscreen.core.OnnxRuntime.formatRecent(com.kilon.agentvscreen.core.OnnxRuntime.MAX_RECORDS))
        }, brief = "detector: $detector\nocr self-test: " + ocr.trim().replace("\n", "; ").take(380),
            topics = DiagRequest.RECOGNITION)
    }

    val cmds = Audit.tail(80).filter { it.optString("kind") == "command" }.map { o ->
        LogDigest.Cmd(o.optLong("at"), LogDigest.verb(o.optString("cmd")), o.optString("code"), o.optLong("ms"), o.optString("source").let { it.isNotEmpty() && it != "local" })
    }
    out += DiagSection("commands", tr(S.vscreen_diag_recent_commands_typed_text_not),
        full = LogDigest.commandSummary(cmds, System.currentTimeMillis(), { fmt.format(Date(it)) }) + "\n" +
            cmds.take(40).joinToString("\n") { c -> "  ${fmt.format(Date(c.at))} ${c.verb} → ${c.code.ifEmpty { "-" }} ${c.ms}ms" + if (c.remote) " (remote)" else "" },
        brief = LogDigest.commandSummary(cmds, System.currentTimeMillis(), { fmt.format(Date(it)) }))

    val log = AppLogger.tail(600)
    val problems = LogDigest.problems(log)
    out += DiagSection("problems", "warnings and errors", LogDigest.formatProblems(problems, 40), brief = LogDigest.formatProblems(problems, 15))

    if (request.includes(watchdogTopics)) {
        val sw = Swallowed.snapshot().sortedByDescending { it.second.count }
        fun swLine(tag: String, e: Swallowed.Entry) = "$tag ×${e.count}  ${fmt.format(Date(e.at))}  ${LogDigest.scrub(e.last).take(160)}"
        out += DiagSection("swallowed", tr(S.vscreen_diag_swallowed_exceptions_count_per_site),
            full = if (sw.isEmpty()) tr(S.vscreen_diag_none) else sw.take(30).joinToString("\n") { (t, e) -> "  " + swLine(t, e) },
            brief = sw.take(5).joinToString("\n") { (t, e) -> swLine(t, e) }.ifEmpty { null },
            topics = watchdogTopics)
    }
    if (request.topic == null) {
        val last = log.lines().takeLast(150).joinToString("\n")
        out += DiagSection("log", tr(S.vscreen_diag_app_log_last_150_lines), LogDigest.scrub(last), brief = null)
    }
    return DiagReport(out)
}

private fun batteryLine(context: android.content.Context): String = runCatching {
    val i = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)) ?: return@runCatching "unknown"
    val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
    val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
    val temp = i.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }?.let { "${it / 10.0}°C" } ?: "?"
    val saver = (context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager)?.isPowerSaveMode == true
    "$level%, ${if (plugged) "charging" else "on battery"}, $temp" + if (saver) ", battery saver on" else ""
}.getOrElse { "unknown (${it.javaClass.simpleName})" }

/** The gate in one line: how often it had to wake the app, and only the loops that are not well. */
internal fun gateBrief(g: org.json.JSONObject?): String {
    if (g == null) return "off"
    val bad = (0 until (g.optJSONArray("watchdogs")?.length() ?: 0)).mapNotNull { i ->
        g.optJSONArray("watchdogs")?.optJSONObject(i)?.takeIf { it.optBoolean("tripped") || (it.optBoolean("expected") && !it.optBoolean("alive")) }?.optString("name")
    }
    val held = g.optJSONArray("held")?.length() ?: 0
    return "woke the app ${g.optInt("wake_ok")}× (failed ${g.optInt("wake_fail")}, not ready ${g.optInt("not_ready")}, stale ${g.optInt("stale_count")})" +
        (if (held > 0) ", holding $held process(es)" else "") +
        (if (g.optInt("service_thread_deaths") > 0) ", service thread deaths ${g.optInt("service_thread_deaths")}" else "") +
        (if (bad.isEmpty()) "" else ", unhealthy: " + bad.joinToString(", "))
}

/** For the app's own "copy diagnostics" button. */
object Diag {
    fun text(context: android.content.Context): String = diagText(context)
    fun report(context: android.content.Context, request: DiagRequest = DiagRequest()): DiagReport = diagReport(context, request)
}
