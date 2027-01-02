package com.kilon.agentvscreen.host

import com.kilon.agentvscreen.S
import android.content.Context
import com.kilon.agentvscreen.api.Tokens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.tr
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.3: can an agent use the phone right now, and if not, why — in one place.
 *
 * Before 1.3 the answer was spread out: `status` had its `degraded` list, the CLI guessed from a 5 s silence, the app's
 * banner read [Liveness], and a command found out by failing somewhere deep down. An agent that runs on a timer (at
 * 07:00, with nobody looking at the phone) needs a plain yes or no it can read before it starts, and the same reasons
 * the user sees. [now] is that answer; `status` (ready / blocking), `/v2/ping` and the scheduled wake-up check all read
 * it, so they cannot disagree.
 *
 * Items are facts the app can see without running anything slow (no shell call): it is cheap enough for every ping.
 * [Item.blocking] = commands that touch the screen will fail until it is fixed; the others make failures likely
 * (the system may freeze the app, remote callers cannot reach it) but do not stop a command by themselves.
 */
object Readiness {
    data class Item(val code: String, val blocking: Boolean, val text: String) {
        fun json(): JSONObject = JSONObject().put("code", code).put("blocking", blocking).put("text", text)
    }

    /**
     * 1.4.0-beta2: the one answer to "is it healthy". `status` (ready, degraded, fixes), ping, the scheduled wake-up
     * check, `fix` and the app's banner all read it. Before, `status` had its own degraded() list with its own texts
     * for the same facts, and the remote item only looked at "logged in" while Tailscale could be stuck.
     */
    sealed class Health(val items: List<Item>) {
        class Ready : Health(emptyList())
        class Degraded(items: List<Item>) : Health(items)
        class Blocked(items: List<Item>) : Health(items)
        companion object {
            fun of(items: List<Item>): Health = when { items.any { it.blocking } -> Blocked(items); items.isEmpty() -> Ready(); else -> Degraded(items) }
        }
    }

    /** What [evaluate] looks at; a plain value so the rule table is testable without a phone. */
    data class Inputs(
        val serviceOn: Boolean,
        val serviceAlive: Boolean,
        val foreground: Boolean,
        val privilege: String,
        val connection: String,
        val needsReconnect: Boolean,
        val userStopped: Boolean,
        val frozen: Boolean,
        /** off / builtin / system */
        val remoteMode: String,
        val remoteUp: Boolean,
        /** Why remote is not up, in the user's words (Tailnet's phase line); null = no detail. */
        val remoteWhy: String? = null,
        /** 2.1.1-beta10 (#161): it is only just connecting, as after every start on demand: no fault yet. */
        val remoteSettling: Boolean = false,
        /** Words for the foreground / frozen problem (Liveness), null = the short default. */
        val liveWhy: String? = null,
        // The deeper facts (null = not looked at: ping and the wake-up check stay cheap; status looks).
        val a11yOn: Boolean? = null,
        val a11ySeesScreen: Boolean? = null,
        val powerProblems: List<String>? = null,
        val ownFocus: Boolean? = null,
        val shellOwned: Boolean? = null,
        /** 2.0.0-beta2: OCR engines that crashed during self-test and are disabled for this app versionCode. */
        val ocrCrashedEngines: Set<String> = emptySet(),
        /** Critical background loops (app or privileged service) that tripped or exited unexpectedly. */
        val unhealthyWatchdogs: List<String> = emptyList(),
        /** Root was authorized and intentionally stopped for on-demand sleep (restarts on wake/command). */
        val rootSleeping: Boolean = false,
        /**
         * 2.0.4-beta6: the picture stays flat while accessibility reads a page that does not forbid screenshots
         * (PictureFeed); the number is how many silent reconnects ran by themselves. null = the picture is fine.
         */
        val pictureStuckTries: Int? = null,
    )

    private fun noPrivilege(privilege: String, rootSleeping: Boolean): Boolean =
        privilege != "READY" && !rootSleeping

    fun evaluate(i: Inputs): List<Item> = buildList {
        if (!i.serviceOn) add(Item("service_off", true, tr(S.readiness_the_user_turned_agent_vscreen)))
        when {
            // 1.3: with Shizuku there, the next command reconnects by itself: a warning, not a block.
            // 1.4.0-beta4: only a channel that failed is reported. A connection that is merely not open (the service
            // was hidden or stopped, nothing has run yet) is the normal resting state: the next command opens it. It
            // was reported as "down … fix not_connected", and agents asked users to repair a service that was only off.
            i.privilege == "READY" -> if (i.connection == "ERROR")
                add(Item("not_connected", false, tr(S.readiness_the_screen_service_did_not)))
            // A deliberately sleeping Root provider is not a blocker; it starts on explicit use.
            noPrivilege(i.privilege, i.rootSleeping) -> add(Item("no_privilege", true, Privileged.notReadyHint()))
        }
        if (i.userStopped) add(Item("user_stopped", true, tr(S.vscreen_screen_commands_the_user_pressed_stop_ai)))
        if (i.serviceOn && i.serviceAlive && !i.foreground)
            add(Item("not_foreground_service", false, i.liveWhy ?: tr(S.readiness_the_service_is_not_a)))
        else if (i.frozen)
            add(Item("frozen_in_background", false, i.liveWhy ?: tr(S.readiness_the_system_recently_froze_agent)))
        if (i.remoteMode != "off" && !i.remoteUp && !i.remoteSettling)
            add(Item("remote_down", false, tr(S.readiness_access_from_other_devices_is) +
                (i.remoteWhy?.let { tr(S.public_guide_text, it) } ?: "")))
        if (i.a11yOn == false)
            add(Item("no_accessibility", false, tr(S.readiness_the_accessibility_service_is_not)))
        else if (i.a11ySeesScreen == false)
            add(Item("accessibility_cannot_see_display", false, tr(S.readiness_accessibility_is_on_but_the)))
        if (!i.powerProblems.isNullOrEmpty()) {
            val p = i.powerProblems.joinToString(tr(S.automation_list_sep))
            val srcName = Privileged.name()
            add(Item("background_network", false, tr(S.readiness_the_system_may_cut_agent, p) +
                (if (i.privilege == "READY") tr(S.readiness_fix_background_network_can_add, srcName)
                 else tr(S.readiness_ask_the_user_to_set, com.kilon.agentvscreen.core.VScreenPower.manualSteps()))))
        }
        if (i.ownFocus == false)
            add(Item("no_display_focus", false, tr(S.readiness_the_screen_has_no_input)))
        // 2.0.4-beta7: worded as what is known. A flat picture may be the page itself; only `fix picture_stuck` detaches.
        i.pictureStuckTries?.let { tries ->
            add(Item("picture_stuck", false,
                if (tries > 0) tr(S.readiness_picture_flat_reconnected, tries) else tr(S.readiness_picture_flat)))
        }
        if (i.shellOwned == false) {
            val srcName = Privileged.name()
            add(Item("app_owned_display", false, tr(S.readiness_the_screen_service_is_unavailable, srcName)))
        }
        val mlCrashed = com.kilon.agentvscreen.core.VScreenOcr.ENGINE_MLKIT in i.ocrCrashedEngines
        val pdCrashed = com.kilon.agentvscreen.core.VScreenOcr.ENGINE_PADDLE in i.ocrCrashedEngines
        if (mlCrashed && pdCrashed) {
            add(Item("ocr_unavailable", false, tr(S.readiness_ocr_is_unavailable_both_pp)))
        } else if (mlCrashed) {
            add(Item("ocr_degraded", false, tr(S.readiness_ml_kit_crashed_during_self)))
        } else if (pdCrashed) {
            add(Item("ocr_degraded", false, tr(S.readiness_pp_ocrv6_crashed_during_self)))
        }
        if (i.unhealthyWatchdogs.isNotEmpty()) {
            val names = i.unhealthyWatchdogs.joinToString(", ")
            add(Item(
                "watchdog_unhealthy",
                false,
                tr(S.readiness_background_loop_stopped_or_tripped, names),
            ))
        }
    }

    fun inputs(ctx: Context): Inputs {
        val s = BackgroundOperation.state.value
        val mode = runCatching { com.kilon.agentvscreen.api.ApiConfig.tailnetMode }.getOrDefault(Tailnet.Mode.OFF)
        // 1.4.0-beta2: built-in Tailscale is up only in its CONNECTED phase (logged in but stuck behind a proxy VPN is not up).
        val phase = if (mode == Tailnet.Mode.BUILTIN) runCatching { Tailnet.phase(ctx) }.getOrNull() else null
        val remoteUp = when (mode) {
            Tailnet.Mode.BUILTIN -> phase == Tailnet.Phase.CONNECTED
            Tailnet.Mode.SYSTEM -> HostService.server?.listening().orEmpty().any { it.net == com.kilon.agentvscreen.core.Net.TAILSCALE }
            else -> true
        }
        val unhealthy = buildList {
            addAll(com.kilon.agentvscreen.core.LoopWatchdog.process.unhealthyCriticalNames())
            val remote = Liveness.gateJson()?.optJSONArray("watchdogs")
            addAll(com.kilon.agentvscreen.core.LoopWatchdog.unhealthyFromJson(remote, prefix = "service/"))
        }.distinct()
        return Inputs(
            serviceOn = !Prefs.blocked(ctx), serviceAlive = HostService.isAlive, foreground = Liveness.foreground,
            privilege = s.privilege.name, connection = s.connection.name, needsReconnect = s.needsExplicitReconnect,
            userStopped = s.userStopped, frozen = Liveness.frozenUnresolved(), remoteMode = mode.key, remoteUp = remoteUp,
            remoteWhy = if (!remoteUp && phase != null) runCatching { Tailnet.line(ctx) }.getOrNull() else null,
            remoteSettling = !remoteUp && runCatching { Tailnet.settling(ctx) }.getOrDefault(false),
            liveWhy = Liveness.problem(),
            ocrCrashedEngines = com.kilon.agentvscreen.core.VScreenOcr.crashedEngines(ctx),
            unhealthyWatchdogs = unhealthy,
            rootSleeping = Privileged.isRootSleeping(),
        )
    }

    /** The cheap answer (no shell call): ping, the wake-up check. */
    fun now(ctx: Context): List<Item> = evaluate(inputs(ctx))

    /** Same passive result in the authenticated endpoint and in the phone checklist. Never evaluates a command. */
    internal data class Passive(val blocking: List<String>) {
        val ready: Boolean get() = blocking.isEmpty()
        fun json(): JSONObject = JSONObject().put("ok", true).put("ready", ready)
            .put("blocking", JSONArray(blocking))
    }

    private data class PassiveFacts(val serviceOn: Boolean, val privilege: String, val rootSleeping: Boolean,
                                    val userStopped: Boolean, val hot: Boolean) {
        fun readiness() = Passive(buildList {
            if (!serviceOn) add("service_off")
            if (noPrivilege(privilege, rootSleeping)) add("no_privilege")
            if (userStopped) add("user_stopped")
            if (hot) add("thermal_stop")
        })
    }

    // No listener connection, Gate IPC, shell call or OCR. The caller of /v2/ready has already made its own request.
    private fun passiveFacts(ctx: Context): PassiveFacts {
        val s = BackgroundOperation.state.value
        return PassiveFacts(!Prefs.blocked(ctx), s.privilege.name, Privileged.isRootSleeping(), s.userStopped, ThermalGuard.locked)
    }

    internal fun passive(ctx: Context): Passive = passiveFacts(ctx).readiness()

    // Retain only a reference to a still-current token record, never another copy of a credential. A revision
    // clears on process death; replacing or revoking a record makes any earlier observation ineligible.
    private val proofs = MutableStateFlow<Set<Tokens.Token>>(emptySet())
    internal val pairingChanges = proofs.asStateFlow()

    internal fun noteAuthenticatedCheck(token: Tokens.Token) {
        if (token.publicOnly || token.revoked || token.expired) return
        proofs.update { old ->
            val live = Tokens.list.value.toSet()
            if (token in live) old.intersect(live) + token else old.intersect(live)
        }
    }

    internal enum class Pairing { NONE, PENDING, ISSUED, CONFIRMED }
    // Neither creation of the default token nor an unauthenticated CLI download proves an agent paired.
    internal fun pairing(tokens: List<Tokens.Token>, verified: Set<Tokens.Token>): Pairing {
        val active = tokens.filter { !it.publicOnly && !it.revoked && !it.expired }
        return when {
            active.any { !it.isPending && (it.lastUsedAt > 0L || it in verified) } -> Pairing.CONFIRMED
            active.any { it.id != Tokens.MAIN && !it.isPending } -> Pairing.ISSUED
            active.any { it.isPending } -> Pairing.PENDING
            else -> Pairing.NONE
        }
    }

    internal enum class Next(val label: Int) {
        SERVICE(S.connection_status_open_service),
        THERMAL(S.connection_status_open_thermal),
        PORT(S.connection_status_open_port),
        ADD_AGENT(S.connection_status_add_agent),
        PAIRING(S.connection_status_open_pairing),
        PRIVILEGE(S.connection_status_open_privilege),
    }

    /**
     * How a row reads on the connect page. Only [PROBLEM] rows are shown there; the rest fold into one summary line
     * and live on the status page. [IDLE] is a state that needs nothing (not checked yet, screen opens on demand).
     */
    internal enum class Level { OK, IDLE, WAITING, PROBLEM }

    internal data class Step(val title: Int, val status: Int, val level: Level, val next: Next? = null)
    internal enum class Port { NOT_BOUND, LISTENING }
    internal enum class Capture { NO_DISPLAY, WAITING, AVAILABLE }
    internal data class ConnectionFacts(
        val passive: Passive,
        val foregroundAlive: Boolean,
        val onDemand: Boolean,
        val port: Port,
        val pairing: Pairing,
        val privilege: String,
        val rootSleeping: Boolean,
        val capture: Capture,
    )

    internal fun steps(f: ConnectionFacts): List<Step> {
        val hot = "thermal_stop" in f.passive.blocking
        val off = "service_off" in f.passive.blocking
        val ok = Level.OK
        val bad = Level.PROBLEM
        val service = when {
            hot -> Step(S.connection_status_service, S.connection_status_thermal, bad, Next.THERMAL)
            off -> Step(S.connection_status_service, S.connection_status_off, bad, Next.SERVICE)
            f.foregroundAlive -> Step(S.connection_status_service, S.connection_status_running, ok)
            f.onDemand && f.port != Port.NOT_BOUND -> Step(S.connection_status_service, S.connection_status_standby, ok)
            else -> Step(S.connection_status_service, S.connection_status_not_running, bad, Next.SERVICE)
        }
        val port = when {
            off || hot -> Step(S.connection_status_port, S.connection_status_not_checked, Level.IDLE)
            f.port == Port.LISTENING -> Step(S.connection_status_port, S.connection_status_local_listener, ok)
            else -> Step(S.connection_status_port, S.connection_status_not_listening, bad, Next.PORT)
        }
        val pairing = when (f.pairing) {
            Pairing.NONE -> Step(S.connection_status_pairing, S.connection_status_not_paired, Level.WAITING, Next.ADD_AGENT)
            Pairing.PENDING -> Step(S.connection_status_pairing, S.connection_status_code_pending, Level.WAITING, Next.PAIRING)
            Pairing.ISSUED -> Step(S.connection_status_pairing, S.connection_status_token_issued, Level.WAITING, Next.PAIRING)
            Pairing.CONFIRMED -> Step(S.connection_status_pairing, S.connection_status_auth_seen, ok)
        }
        val privilege = when {
            f.rootSleeping -> Step(S.connection_status_privilege, S.connection_status_root_standby, ok)
            "no_privilege" !in f.passive.blocking -> Step(S.connection_status_privilege, S.connection_status_privilege_ready, ok)
            else -> Step(S.connection_status_privilege, when (f.privilege) {
                "NOT_INSTALLED" -> S.connection_status_provider_missing
                "NOT_RUNNING" -> S.connection_status_provider_stopped
                "NOT_AUTHORIZED" -> S.connection_status_permission_missing
                else -> S.connection_status_privilege_failed
            }, bad, Next.PRIVILEGE)
        }
        val screen = when {
            "user_stopped" in f.passive.blocking -> Step(S.connection_status_screen, S.connection_status_agent_stopped, bad, Next.SERVICE)
            !f.passive.ready || f.port != Port.LISTENING || f.pairing != Pairing.CONFIRMED ->
                Step(S.connection_status_screen, S.connection_status_not_checked, Level.IDLE)
            f.capture == Capture.AVAILABLE -> Step(S.connection_status_screen, S.connection_status_frame_seen, ok)
            f.capture == Capture.WAITING -> Step(S.connection_status_screen, S.connection_status_no_frame, Level.IDLE)
            else -> Step(S.connection_status_screen, S.connection_status_no_display, Level.IDLE)
        }
        return listOf(service, port, pairing, privilege, screen)
    }

    /** The one line the connect page shows for all of [steps]: the problems count, else waiting for an agent, else normal. */
    internal fun summary(steps: List<Step>): Pair<Level, Int> {
        val problems = steps.count { it.level == Level.PROBLEM }
        return when {
            problems > 0 -> Level.PROBLEM to problems
            steps.any { it.level == Level.WAITING } -> Level.WAITING to 0
            else -> Level.OK to 0
        }
    }

    /** Observes the registered listener and an existing frame timestamp. Never opens a socket or reads pixels. */
    internal fun connectionSteps(ctx: Context): List<Step> {
        val facts = passiveFacts(ctx)
        val result = facts.readiness()
        val server = HostService.server
        val port = if (facts.serviceOn && !facts.hot && server?.running == true && server.boundPort > 0)
            Port.LISTENING else Port.NOT_BOUND
        val pair = pairing(Tokens.list.value, proofs.value)
        val d = if (result.ready && port == Port.LISTENING && pair == Pairing.CONFIRMED)
            BackgroundOperation.currentDisplay() else null
        val capture = when {
            d == null -> Capture.NO_DISPLAY
            d.parked || d.latestCaptureAtMs < 0L -> Capture.WAITING
            else -> Capture.AVAILABLE
        }
        return steps(ConnectionFacts(result, HostService.isAlive, !Prefs.serviceOn(ctx), port,
            pair, facts.privilege, facts.rootSleeping, capture))
    }

    internal fun connectionDiagnostic(ctx: Context): DiagSection {
        val steps = connectionSteps(ctx)
        return DiagSection(
            "connection_setup", tr(S.connection_status_title),
            full = steps.joinToString("\n") { tr(S.connection_status_line, tr(it.title), tr(it.status)) },
            brief = steps.filter { it.level == Level.PROBLEM || it.level == Level.WAITING }.joinToString("\n") { tr(S.connection_status_line, tr(it.title), tr(it.status)) }
                .ifEmpty { null },
            topics = setOf(FeedbackTopic.CONNECT),
        )
    }

    /** The full answer, with the facts that need the screen and the system (status, fix). */
    fun full(ctx: Context, d: com.kilon.agentvscreen.core.VScreenDisplay?): List<Item> {
        val a11y = VScreenAccessibilityService.getInstance() != null
        return evaluate(inputs(ctx).copy(
            a11yOn = a11y.takeIf { it || !A11y.resting(ctx) },
            a11ySeesScreen = if (a11y && d != null) BackgroundOperation.nodeRoots(d.displayId).isNotEmpty() || runCatching { com.kilon.agentvscreen.core.VScreenShell.topActivity(d.displayId) }.getOrNull() == null else null,
            powerProblems = runCatching { com.kilon.agentvscreen.core.VScreenPower.check(ctx).let { if (it.ok) emptyList() else it.problems() } }.getOrNull(),
            ownFocus = d?.ownFocus, shellOwned = d?.shellOwned,
            pictureStuckTries = d?.let { com.kilon.agentvscreen.core.VScreenPerception.pictureStuck(it.displayId)?.tries },
        ))
    }

    fun health(ctx: Context): Health = Health.of(now(ctx))

    fun ready(items: List<Item>): Boolean = items.none { it.blocking }

    /** `ready`, `blocking` (codes) and `warnings` (codes), as status and ping give them. */
    fun json(items: List<Item>, withText: Boolean = true): JSONObject = JSONObject()
        .put("ready", ready(items))
        .put("blocking", JSONArray(items.filter { it.blocking }.map { if (withText) it.json() else it.code }))
        .put("warnings", JSONArray(items.filter { !it.blocking }.map { if (withText) it.json() else it.code }))
}
