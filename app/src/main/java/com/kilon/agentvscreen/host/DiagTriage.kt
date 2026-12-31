package com.kilon.agentvscreen.host

import android.content.Context
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.trEn
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.LoopWatchdog
import com.kilon.agentvscreen.core.VScreenDisplay
import com.kilon.agentvscreen.core.VScreenPerception
import com.kilon.agentvscreen.core.VScreenRemoteDisplay
import com.kilon.agentvscreen.core.Vendor

/**
 * Passive, pure JVM-testable local auto-triage engine for diagnostics and in-app feedback.
 *
 * Surfaces high-confidence root causes (such as Issue #146's Shizuku UserService timeout -> touchless app-owned
 * display fallback on Xiaomi/HyperOS, missing privilege, recent fatal crashes, OS background freeze, thermal lock)
 * both:
 *  1) directly in the in-app feedback page before the user files a blank GitHub issue; and
 *  2) at the very top of the redacted diagnostics summary (`auto-triage:`) so maintainers see the signal immediately.
 *
 * Strictly passive: never triggers OCR self-tests, shell probes, or screen creation.
 */
object DiagTriage {
    enum class Severity { ERROR, WARN }

    data class Finding(
        val code: String,
        val severity: Severity,
        /** Concise English summary placed into the `auto-triage` section of GitHub issues / `vscreen diag`. */
        val enSummary: String,
        val titleKey: Int,
        val hintKey: Int,
        val setupAction: Boolean = false,
    )

    data class Facts(
        val vendor: String = "",
        val os: String = "",
        val serviceAlive: Boolean = false,
        val foreground: Boolean = false,
        val foregroundError: String? = null,
        val privilegeVia: String = "shizuku",
        val privilegeState: String = "READY",
        val rootSleeping: Boolean = false,
        val shellOwned: Boolean? = null,
        val lastRemoteError: String? = null,
        val lastBindError: String? = null,
        val displayConnected: Boolean = false,
        val a11yConnected: Boolean = true,
        val frozenUnresolved: Boolean = false,
        val screenOnFreezes: Int = 0,
        val thermalLocked: Boolean = false,
        val thermalLimited: Boolean = false,
        val pictureStuck: Boolean = false,
        val pictureSecure: Boolean = false,
        val unhealthyWatchdogs: List<String> = emptyList(),
        val gateWakeFail: Int = 0,
        val gateNotReady: Int = 0,
        val lastCrash: CrashStore.CrashRecord? = null,
        val previousExit: String? = null,
        val problems: List<LogDigest.Problem> = emptyList(),
        val nowMs: Long = System.currentTimeMillis(),
    )

    private fun isXiaomiFamily(vendor: String, os: String): Boolean {
        val v = vendor.lowercase()
        val o = os.lowercase()
        return v.contains("xiaomi") || v.contains("redmi") || v.contains("poco") || o.contains("hyperos") || o.contains("miui") || o.startsWith("os2") || o.startsWith("os3")
    }

    /** Pure rule evaluation from [facts], optionally filtered/prioritized for [topic]. */
    fun diagnose(facts: Facts, topic: FeedbackTopic? = null): List<Finding> {
        val out = ArrayList<Finding>()
        val remoteText = listOfNotNull(facts.lastRemoteError, facts.lastBindError).joinToString(" | ")
        val problemText = facts.problems.joinToString("\n") { "${it.tag}: ${it.message}" }
        val combined = "$remoteText\n$problemText".lowercase()

        // A refused CREATE can also produce an app-owned screen. It says nothing about bind latency.
        if (!facts.displayConnected && facts.privilegeVia == "shizuku" &&
            combined.contains(trEn(S.vscreen_remote_display_timed_out_waiting_for_shizuku).lowercase())) {
            val xiaomi = isXiaomiFamily(facts.vendor, facts.os)
            val detail = "Shizuku UserService bind timed out. Shell UID 2000 does not confirm a display service connection."
            out += Finding(
                code = "SHIZUKU_USERSERVICE_TIMEOUT",
                severity = Severity.ERROR,
                enSummary = detail,
                titleKey = S.triage_shizuku_timeout_title,
                hintKey = if (xiaomi) S.triage_shizuku_timeout_xiaomi_hint else S.triage_shizuku_timeout_generic_hint,
                setupAction = true,
            )
        }

        if (facts.privilegeState != "READY" && !facts.rootSleeping) {
            out += Finding(
                code = "PRIVILEGE_NOT_READY",
                severity = Severity.ERROR,
                enSummary = "Privileged backend not ready (via=${facts.privilegeVia}, state=${facts.privilegeState})",
                titleKey = S.triage_privilege_title,
                hintKey = S.triage_privilege_hint,
                setupAction = true,
            )
        }

        val recentCrash = facts.lastCrash?.takeIf { it.ageRecent(facts.nowMs) }
        val exitCrash = facts.previousExit?.let { ex ->
            val l = ex.lowercase()
            l.contains("crash") || l.contains("anr")
        } == true
        if (recentCrash != null || exitCrash) {
            val summary = recentCrash?.let { "Recent fatal crash recorded: ${it.oneLine()}" }
                ?: "Previous process ended abnormally: ${facts.previousExit}"
            out += Finding(
                code = "RECENT_CRASH",
                severity = Severity.ERROR,
                enSummary = summary,
                titleKey = S.triage_crash_title,
                hintKey = S.triage_crash_hint,
            )
        }

        if (facts.thermalLocked || facts.thermalLimited) {
            out += Finding(
                code = "THERMAL_PROTECTION",
                severity = if (facts.thermalLocked) Severity.ERROR else Severity.WARN,
                enSummary = if (facts.thermalLocked) "Thermal guard hard-locked service" else "Thermal guard currently throttling",
                titleKey = S.triage_thermal_title,
                hintKey = S.triage_thermal_hint,
            )
        }

        if ((facts.serviceAlive && !facts.foreground) || facts.frozenUnresolved) {
            val why = if (facts.serviceAlive && !facts.foreground) {
                "Foreground service missing (${facts.foregroundError ?: "unknown"})"
            } else {
                "OS froze process with screen on (${facts.screenOnFreezes}x unresolved)"
            }
            out += Finding(
                code = "BACKGROUND_RESTRICTED",
                severity = Severity.WARN,
                enSummary = why,
                titleKey = S.triage_frozen_title,
                hintKey = S.triage_frozen_hint,
                setupAction = true,
            )
        }

        if (!facts.a11yConnected && (topic == null || topic == FeedbackTopic.ACTION || topic == FeedbackTopic.OTHER)) {
            out += Finding(
                code = "ACCESSIBILITY_OFF",
                severity = Severity.WARN,
                enSummary = "Accessibility service disconnected (widget tree & targeting degraded)",
                titleKey = S.triage_a11y_title,
                hintKey = S.triage_a11y_hint,
                setupAction = true,
            )
        }

        if ((facts.pictureStuck || facts.pictureSecure) && (topic == null || topic == FeedbackTopic.ACTION || topic == FeedbackTopic.OTHER)) {
            val detail = if (facts.pictureSecure) "Active page sets FLAG_SECURE (screenshots blocked)"
            else "Picture feed flat/stalled over readable page"
            out += Finding(
                code = "PICTURE_FEED_ISSUE",
                severity = Severity.WARN,
                enSummary = detail,
                titleKey = S.triage_picture_stuck_title,
                hintKey = S.triage_picture_stuck_hint,
            )
        }

        if (facts.unhealthyWatchdogs.isNotEmpty()) {
            out += Finding(
                code = "UNHEALTHY_WATCHDOG",
                severity = Severity.ERROR,
                enSummary = "Critical background loops unhealthy: ${facts.unhealthyWatchdogs.joinToString(", ")}",
                titleKey = S.triage_watchdog_title,
                hintKey = S.triage_watchdog_hint,
            )
        }

        if (facts.gateWakeFail > 0 || facts.gateNotReady > 0) {
            out += Finding(
                code = "GATE_WAKE_FAILING",
                severity = Severity.WARN,
                enSummary = "Gate wake issues (wake_fail=${facts.gateWakeFail}, not_ready=${facts.gateNotReady})",
                titleKey = S.triage_gate_wake_title,
                hintKey = S.triage_gate_wake_hint,
            )
        }

        return out
    }

    fun formatBrief(findings: List<Finding>): String? =
        if (findings.isEmpty()) null
        else findings.joinToString("\n") { "[${it.code}] ${it.enSummary}" }

    /** Collect passive runtime facts from the running process without running OCR or shell commands. */
    fun collect(ctx: Context, problems: List<LogDigest.Problem>? = null): Facts {
        val dev = Vendor.device
        val priv = Privileged.snapshot.value
        val display = BackgroundOperation.currentDisplay()
        val gate = Liveness.gateJson()
        val probs = problems ?: LogDigest.problems(AppLogger.tail(400))
        val stuck = display?.let { VScreenPerception.pictureStuck(it.displayId) != null } == true
        val secure = display?.let { VScreenPerception.secureShown(it.displayId) } == true
        return Facts(
            vendor = "${dev.vendor} ${dev.brand}",
            os = dev.os,
            serviceAlive = HostService.isAlive,
            foreground = Liveness.foreground,
            foregroundError = Liveness.foregroundError,
            privilegeVia = priv.via.key,
            privilegeState = priv.state.name,
            rootSleeping = Privileged.isRootSleeping(),
            shellOwned = display?.shellOwned,
            lastRemoteError = VScreenDisplay.lastRemoteError,
            lastBindError = VScreenRemoteDisplay.lastBindError,
            displayConnected = VScreenRemoteDisplay.isConnected(),
            a11yConnected = VScreenAccessibilityService.connected.value || A11y.resting(ctx),
            frozenUnresolved = Liveness.frozenUnresolved(),
            screenOnFreezes = Liveness.screenOnFreezes,
            thermalLocked = ThermalGuard.locked,
            thermalLimited = ThermalGuard.limitedOrFalse(),
            pictureStuck = stuck,
            pictureSecure = secure,
            unhealthyWatchdogs = LoopWatchdog.process.unhealthyCriticalNames(),
            gateWakeFail = gate?.optInt("wake_fail", 0) ?: 0,
            gateNotReady = gate?.optInt("not_ready", 0) ?: 0,
            lastCrash = CrashStore.latest(ctx),
            previousExit = ExitInfo.last,
            problems = probs,
        )
    }
}
