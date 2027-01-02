package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.S
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.verticalScroll
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.Icon
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.api.AgentGuide
import com.kilon.agentvscreen.api.AgentLedger
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.api.Policy
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.ManualScreen
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.ServiceControl
import com.kilon.agentvscreen.host.Tailnet
import com.kilon.agentvscreen.core.Net
import com.kilon.agentvscreen.host.Tailnet.Phase as TsPhase
import com.kilon.agentvscreen.host.label
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/*
 * 1.4 接入 agent: two questions (where the agent runs, how it connects), one button that copies the message,
 * then the raw pieces for people who want them. 远程连接 is its own page: the Tailscale phase, its one action,
 * and the advanced options in a sheet. No toasts: feedback goes through the snackbar (host.say).
 */

/** A way an agent on another device can take: what it is called, the address it uses, and the network when this phone itself listens in it. */
internal class RemoteWay(val name: String, val base: String, val net: Net?, val given: Boolean = false)

/** The ways that have an address now. One that is open stays through a short gap, so what the user copies does not change back. */
@Composable
private fun rememberRemoteWays(mode: Tailnet.Mode, nets: Set<Net>): List<RemoteWay> {
    val ts by Tailnet.status.collectAsState()
    var seen by remember { mutableStateOf<List<RemoteWay>>(emptyList()) }
    LaunchedEffect(nets) {
        while (true) {
            val now = withContext(Dispatchers.IO) { HostService.server?.listening().orEmpty() }.map { RemoteWay(it.net.label, it.url, it.net, it.given) }
            seen = now + seen.filter { old -> old.net in nets && now.none { it.net == old.net } }
            delay(1_000)
        }
    }
    val builtin = ts.ip?.takeIf { ts.loggedIn && mode == Tailnet.Mode.BUILTIN }?.let { "http://$it:${ApiConfig.port}" }
    var last by remember(mode) { mutableStateOf<String?>(null) }
    if (builtin != null && builtin != last) last = builtin
    return listOfNotNull((builtin ?: last)?.let { RemoteWay("Tailscale", it, null) }) + seen.filter { it.net in nets }
}

@Composable
fun ConnectPage(tab: Boolean = false, bottom: androidx.compose.ui.unit.Dp = 0.dp) {
    // 2.0.0-beta8 (F.1): connected agents + add button + 3 peer connection methods (this phone / Tailscale / Cloud MCP).
    val nav = LocalNav.current
    val agents by AgentLedger.agents.collectAsState()
    val tokens by com.kilon.agentvscreen.api.Tokens.list.collectAsState()
    val ctx = LocalContext.current
    val ts by Tailnet.status.collectAsState()
    val pubOn by com.kilon.agentvscreen.host.PublicAccess.enabledFlow.collectAsState()
    val svcState = ServiceControl.now(ctx)
    val pend by com.kilon.agentvscreen.host.StrongConfirm.pending.collectAsState()
    val pairings = remember(pend) { pend.filter { it.pairingCode != null } }
    // 2.0.0-beta9 (feedback 6): a lazy list; only the agents on screen are composed.
    // 2.0.0 (rainbow: 过长列表自动折叠): most recently active first, so the folded ones are the agents not used lately.
    val shown = remember(tokens, agents) { tokens.filter { t -> agents[t.id]?.used == true || t.id != com.kilon.agentvscreen.api.Tokens.MAIN }
        .sortedByDescending { t -> maxOf(t.lastUsedAt, t.createdAt, agents[t.id]?.lastCallAt ?: 0L) } }
    val fold = rememberFold(4)
    var editPort by remember { mutableStateOf(false) }
    var refreshed by remember { mutableIntStateOf(0) }
    var portShown by remember { mutableIntStateOf(ApiConfig.port) }
    val steps = rememberConnectionSteps(refreshed)
    MiuixLazyPage(tr(S.app_connect), back = !tab, bottom = bottom) {
        // 2.0.0-beta11 (rainbow: left the wizard while the agent was still connecting; nothing showed here). A cloud agent
        // exists only once its pairing is approved, so a pairing still waiting is listed here, above the connected ones.
        if (pairings.isNotEmpty()) item(key = "pairing") {
            Group(tr(S.connect_pending_approval, pairings.size)) {
                pairings.forEach { r ->
                    ArrowPreference(title = r.publicClientName ?: r.tokenName,
                        startAction = { SettingsIconBadge(Icons.Outlined.Link) },
                        summary = tr(S.connect_pairing_code, r.pairingCode),
                        onClick = { StrongConfirmActivity.open(ctx, r.id) })
                }
            }
        }
        if (shown.isEmpty()) item(key = "empty") { Column(Modifier.padding(horizontal = 12.dp)) { EmptyState(androidx.compose.material.icons.Icons.Outlined.AddLink, tr(S.connect_no_agent_connected_yet),
            tr(S.connect_once_connected_each_agent_s)) } }
        else cardItems(tr(S.connect_connected, shown.size), shown, key = { it.id }, fold = fold) { t ->
            AgentCard(t.id, agents[t.id] ?: AgentLedger.Snapshot()) { nav.go(Route.Agent(t.id)) }
        }
        item(key = "rest") { Column {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 14.dp)) {
            PrimaryButton(onClick = { nav.go(Route.NewAgent) }, modifier = Modifier.fillMaxWidth(), color = MiuixTheme.colorScheme.primary) {
                Text(tr(S.connect_connect_a_new_agent), color = MiuixTheme.colorScheme.onPrimary)
            }
        }
        Group(tr(S.connect_connection_methods)) {
            val localStatus = when (svcState) {
                ServiceControl.State.ON -> tr(S.connect_ready)
                ServiceControl.State.HIDDEN -> tr(S.connect_on_demand)
                ServiceControl.State.BLOCKED -> tr(S.automation_off)
            }
            // 2.0.4 (rainbow: 直接支持 app 内自定义端口): the row opens the port editor.
            ArrowPreference(
                title = tr(S.connect_on_this_phone),
                startAction = { SettingsIconBadge(Icons.Outlined.Smartphone) },
                summary = portShown.toString(),
                endActions = {
                    Value(localStatus, if (svcState == ServiceControl.State.BLOCKED) Palette.stopped else Palette.takeover)
                },
                onClick = { editPort = true },
            )
            ArrowPreference(
                title = tr(S.connect_other_devices),
                startAction = { SettingsIconBadge(Icons.Outlined.Hub) },
                summary = (listOfNotNull(if (ApiConfig.tailnetMode != Tailnet.Mode.BUILTIN) null else when (Tailnet.phase(ctx)) {
                    TsPhase.CONNECTED -> "Tailscale"
                    TsPhase.SERVICE_OFF -> if (svcState == ServiceControl.State.BLOCKED) tr(S.overview_service_off) else "Tailscale · " + tr(S.connect_on_demand)
                    else -> Tailnet.line(ctx)
                }) + ApiConfig.nets.map { it.label }).joinToString(" · ").ifEmpty { tr(S.connect_off) },
                onClick = { nav.go(Route.Remote) },
            )
            val pubChannel by com.kilon.agentvscreen.host.PublicAccess.channelFlow.collectAsState()
            val tunnel = pubChannel.tunnel
            val tunnelState = tunnel?.status?.collectAsState()?.value?.state
            val cf = tunnel != null
            val pubStatus = when {
                !pubOn -> tr(S.connect_off)
                cf && tunnelState == com.kilon.agentvscreen.host.TunnelState.CONNECTED -> tr(S.connect_on)
                cf && tunnelState == com.kilon.agentvscreen.host.TunnelState.ERROR -> tr(S.connect_failed)
                cf -> tr(S.connect_starting)
                ts.funnel == "on" -> tr(S.connect_on)
                ts.funnel == "cert" -> tr(S.connect_cert)
                ts.funnel == "error" -> tr(S.connect_failed_2)
                else -> tr(S.connect_starting)
            }
            ArrowPreference(
                title = tr(S.connect_cloud_public_mcp),
                startAction = { SettingsIconBadge(Icons.Outlined.Public) },
                summary = pubChannel.title,
                endActions = {
                    Value(
                        pubStatus,
                        when {
                            pubOn && cf && tunnelState == com.kilon.agentvscreen.host.TunnelState.CONNECTED -> Palette.takeover
                            pubOn && cf && tunnelState == com.kilon.agentvscreen.host.TunnelState.ERROR -> Palette.stopped
                            pubOn && !cf && ts.funnel == "on" -> Palette.takeover
                            pubOn && !cf && ts.funnel == "error" -> Palette.stopped
                            pubOn -> Palette.standby
                            else -> MiuixTheme.colorScheme.onSurfaceVariantActions
                        },
                    )
                },
                onClick = { nav.go(Route.PublicAccess) },
            )
        }
        Group {
            ArrowPreference(title = tr(S.connect_tokens), startAction = { SettingsIconBadge(Icons.Outlined.Key) },
                endActions = { Value(tokens.size.toString()) }, onClick = { nav.go(Route.Tokens) })
        }
        ConnectionSummary(steps) { editPort = true }
        } }
    }
    if (editPort) PortDialog(onDone = { editPort = false; portShown = ApiConfig.port; refreshed++ })
}

internal fun levelLabel(level: String): String = Policy.levelTitle(level)
internal fun levelHint(level: String): String = Policy.levelHint(level)

internal fun levelIcon(level: String): ImageVector = when (level) {
    Tokens.LOOK -> Icons.Outlined.Visibility
    Tokens.CAREFUL -> Icons.Outlined.Shield
    Tokens.FREE -> Icons.Outlined.VerifiedUser
    Tokens.FREE_SYSTEM -> Icons.Outlined.AdminPanelSettings
    Policy.CUSTOM -> Icons.Outlined.Tune
    else -> Icons.Outlined.Shield
}

internal fun policyIcon(key: String): ImageVector = when (key) {
    Policy.OPERATE -> Icons.Outlined.TouchApp
    Policy.CAUTION -> Icons.Outlined.WarningAmber
    Policy.DESTROY -> Icons.Outlined.DeleteForever
    Policy.MONEY -> Icons.Outlined.Payments
    Policy.SYSTEM -> Icons.Outlined.Settings
    Policy.RATE -> Icons.Outlined.Speed
    else -> Icons.Outlined.Tune
}

internal fun policySummary(level: String, changes: Int) = when {
    Policy.PRESETS[level] == null -> tr(S.connect_custom)
    changes == 0 -> tr(S.connect_same_as_the_level_preset)
    else -> tr(S.connect_changed_2, changes)
}

/**
 * 2.0.0-beta8 (rainbow 00:52): an agent's table, one row per class of action, three choices per row. Rows changed
 * from the level's preset carry a small mark. [onChange] decides whether a change needs a fingerprint.
 */
@Composable
internal fun PolicyForm(table: Map<String, Policy.Act>, preset: Map<String, Policy.Act>?,
                        publicOnly: Boolean, onChange: (String, Policy.Act) -> Unit) {
    val c = MiuixTheme.colorScheme
    Policy.ROWS.forEach { row ->
        if (publicOnly && row.key == Policy.SYSTEM) return@forEach
        val cur = table[row.key] ?: Policy.Act.ASK
        val changed = preset != null && preset[row.key] != cur
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsIconBadge(policyIcon(row.key))
                Text(row.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (changed) Text(tr(S.connect_changed), fontSize = 11.sp, color = c.primary,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(c.primary.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 2.dp))
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerHigh).padding(3.dp)) {
                listOf(Policy.Act.ALLOW, Policy.Act.ASK, Policy.Act.DENY).forEach { a ->
                    val offered = a in row.choices
                    val on = a == cur
                    val tint = when (a) { Policy.Act.ALLOW -> Palette.takeover; Policy.Act.ASK -> c.primary; Policy.Act.DENY -> Palette.stopped }
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (on) tint.copy(alpha = 0.18f) else Color.Transparent)
                        .clickable(enabled = offered && !on) { onChange(row.key, a) }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        Text(a.title, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            color = when { on -> tint; offered -> c.onSurface; else -> c.onSurfaceVariantSummary.copy(alpha = 0.4f) })
                    }
                }
            }
        }
    }
}

/**
 * 2.0.0-beta8: connecting one agent in 4 steps: name + level, where (local / Tailscale / cloud), how (or the cloud
 * checklist), then what to send it. Feedback 5: the agent's token is made exactly once, by the user's confirmation
 * when leaving step 3 (an action, never during composition), and the suggested name is fixed when the page opens.
 */
@Composable
fun NewAgentPage() {
    val host = LocalHost.current
    val nav = LocalNav.current
    val actx = LocalContext.current.applicationContext
    var where by rememberSaveable { mutableIntStateOf(com.kilon.agentvscreen.host.Access.lastWay()) }
    var how by rememberSaveable { mutableIntStateOf(0) }
    var level by rememberSaveable { mutableStateOf(Tokens.FREE) }
    // Rows changed on top of the level (kept as JSON so it survives rotation).
    var customJson by rememberSaveable { mutableStateOf("{}") }
    val custom = remember(customJson) { com.kilon.agentvscreen.api.Policy.fromJson(runCatching { org.json.JSONObject(customJson) }.getOrNull()) }
    var showTable by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    // Never save credentials/onboarding codes into savedInstanceState Bundle.
    var made by remember { mutableStateOf<String?>(null) }
    var madeIsCode by remember { mutableStateOf(false) }
    var madeId by rememberSaveable { mutableStateOf<String?>(null) }
    // Token lifetime: permanent (default), 30 / 7 / 1 days, or (shell / HTTP only) a 10-minute one-time code.
    var lifetime by rememberSaveable { mutableIntStateOf(0) }
    val oneTime = how != 1 && lifetime == ONE_TIME_CHOICE
    val staticToken = !oneTime
    fun expiryNow(): Long = com.kilon.agentvscreen.api.Tokens.LIFETIMES_MS.getOrNull(lifetime)?.takeIf { it > 0L }?.let { System.currentTimeMillis() + it } ?: 0L
    // Fixed once: a name computed from the live token list moved every time a token was made (feedback 5).
    val suggested = rememberSaveable {
        val used = com.kilon.agentvscreen.api.Tokens.list.value.map { it.name }.toSet()
        val base = tr(S.connect_default_agent)
        "$base ${generateSequence(1) { it + 1 }.first { "$base $it" !in used }}"
    }
    val want = name.trim().ifEmpty { suggested }

    val ts by Tailnet.status.collectAsState()
    val pubEnabled by com.kilon.agentvscreen.host.PublicAccess.enabledFlow.collectAsState()
    var mode by remember { mutableStateOf(ApiConfig.tailnetMode) }
    var nets by remember { mutableStateOf(ApiConfig.nets) }
    LaunchedEffect(Unit) { while (true) { mode = ApiConfig.tailnetMode; nets = ApiConfig.nets; delay(1_000) } }
    val ways = rememberRemoteWays(mode, nets)
    var wayBase by rememberSaveable { mutableStateOf<String?>(null) }
    val way = ways.firstOrNull { it.base == wayBase } ?: ways.firstOrNull()
    val remoteReady = where == 1 && way != null
    // Nothing that sends a token as it is goes over a network that does not encrypt: no MCP, and a code only where the CLI locks it.
    val open = where == 1 && way?.net?.encrypted == false
    if (open && how == 1) how = 0
    val pubChannel by com.kilon.agentvscreen.host.PublicAccess.channelFlow.collectAsState()
    val cfCfg by com.kilon.agentvscreen.host.Cloudflared.config.collectAsState()
    val ngCfg by com.kilon.agentvscreen.host.Ngrok.config.collectAsState()
    val cloudUrl = remember(ts.dnsName, pubChannel, cfCfg, ngCfg) { com.kilon.agentvscreen.host.PublicAccess.mcpUrl() }
    val base = if (where == 1 && way != null) way.base else ApiConfig.baseUrl
    val canCopyLocal = where == 0 || remoteReady
    val canAdvanceWhere = where == 0 || remoteReady || where == 2
    val canAdvanceHow = if (where == 2) (pubEnabled && !cloudUrl.isNullOrBlank()) else canCopyLocal

    /** When this wizard opened: a cloud agent that pairs or calls after this moment is the one being connected. */
    val openedAt = rememberSaveable { System.currentTimeMillis() }
    var step by rememberSaveable { mutableIntStateOf(0) }
    val steps = listOf(tr(S.connect_name), tr(S.connect_location), tr(S.connect_method), tr(S.ask_activity_send))

    /** Leaving step 3 for a local / tailnet agent: make (or update) its onboarding code or static MCP token, confirmed once with a fingerprint. */
    fun confirmAgent() {
        val T = com.kilon.agentvscreen.api.Tokens
        val OC = com.kilon.agentvscreen.api.OnboardingCodes
        val existing = madeId?.let { T.byId(it) }
        fun ensureCredentialForExisting(tok: com.kilon.agentvscreen.api.Tokens.Token) {
            if (staticToken) {
                if (tok.isPending) {
                    val activated = T.activateWithSecret(tok.id)
                    if (activated != null) {
                        OC.revokeForToken(tok.id)
                        made = activated.second
                        madeIsCode = false
                    }
                }
            } else if (tok.isPending && (made == null || !madeIsCode || !OC.hasActive(tok.id))) {
                made = OC.issue(tok.id)
                madeIsCode = true
            }
        }
        if (existing != null && (made != null || existing.isPending)) {
            if (existing.name != want) T.rename(existing.id, want)
            val next = com.kilon.agentvscreen.api.Policy.table(level, custom)
            if (com.kilon.agentvscreen.api.Policy.widened(existing.policy, next).isEmpty()) {
                T.setLevel(existing.id, level, custom)
                ensureCredentialForExisting(T.byId(existing.id) ?: existing)
                step = 3
                return
            }
            val req = com.kilon.agentvscreen.host.StrongConfirm.createUiMultiRiskRequest(actx, listOf(com.kilon.agentvscreen.host.Risk.LEVEL_UP), existing,
                tr(S.connect_raise_to, want, levelLabel(level)), levelHint(level),
                onApprove = {
                    T.setLevel(existing.id, level, custom)
                    com.kilon.agentvscreen.host.Audit.security("level_up", "$want ${existing.level}->$level")
                    ensureCredentialForExisting(T.byId(existing.id) ?: existing)
                    step = 3
                })
            StrongConfirmActivity.open(actx, req.id)
            return
        }
        val draft = com.kilon.agentvscreen.api.Tokens.Token("new", want, "", T.scopeOfLevel(level), System.currentTimeMillis(), level = level)
        val req = com.kilon.agentvscreen.host.StrongConfirm.createUiMultiRiskRequest(actx, listOf(com.kilon.agentvscreen.host.Risk.NEW_CLIENT), draft,
            tr(S.connect_connect, want, levelLabel(level)), levelHint(level),
            onApprove = {
                if (staticToken) {
                    val (t, text) = T.createLevel(want, level, custom, expiryNow())
                    com.kilon.agentvscreen.host.StrongConfirm.grantAgent(t.id)
                    com.kilon.agentvscreen.host.Audit.security("token_created", "${t.name} ${t.level}")
                    made = text; madeIsCode = false; madeId = t.id; step = 3
                } else {
                    val t = T.createPending(want, level, custom)
                    val code = OC.issue(t.id)
                    com.kilon.agentvscreen.host.StrongConfirm.grantAgent(t.id)
                    com.kilon.agentvscreen.host.Audit.security("onboard_code_issued", "${t.name} ${t.level}")
                    made = code; madeIsCode = true; madeId = t.id; step = 3
                }
            })
        StrongConfirmActivity.open(actx, req.id)
    }

    MiuixPage(tr(S.connect_connect_a_new_agent), resetScrollKey = step) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            steps.forEachIndexed { i, label ->
                val on = i <= step
                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(enabled = i < step) { step = i }.padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.surfaceContainerHigh))
                    Text("${i + 1} · $label", fontSize = 12.sp, fontWeight = if (i == step) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
        }

        if (step == 0) {
            Group(tr(S.connect_name)) {
                AvsField(value = name, onValueChange = { name = it.take(24) }, placeholder = tr(S.connect_e_g_general_assistant, suggested),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp))
            }
            Group(tr(S.connect_permission_level)) {
                Tokens.LEVELS.forEach { lv ->
                    SelectRow(title = levelLabel(lv), icon = levelIcon(lv),
                        summary = levelHint(lv), selected = level == lv, onClick = {
                            // Custom starts from what is on screen now; a preset starts clean.
                            customJson = if (lv == Policy.CUSTOM) Policy.toJson(Policy.table(level, custom)).toString() else "{}"
                            level = lv
                            if (lv == Policy.CUSTOM) showTable = true
                        })
                }
                ArrowPreference(title = tr(S.connect_per_action_permissions),
                    startAction = { SettingsIconBadge(Icons.Outlined.Tune) },
                    summary = policySummary(level, custom.size),
                    endActions = { Value(if (showTable) tr(S.connect_hide) else tr(S.connect_show)) }, onClick = { showTable = !showTable })
                AnimatedVisibility(showTable) {
                    Column {
                        PolicyForm(com.kilon.agentvscreen.api.Policy.table(level, custom), com.kilon.agentvscreen.api.Policy.PRESETS[level], false) { k, a ->
                            val base = com.kilon.agentvscreen.api.Policy.PRESETS[level]
                            val next = if (base != null && base[k] == a) custom - k else custom + (k to a)
                            customJson = com.kilon.agentvscreen.api.Policy.toJson(next).toString()
                        }
                    }
                }
                if (level != Policy.CUSTOM && custom.isNotEmpty()) BasicComponent(
                    title = tr(S.connect_restore_the_preset, levelLabel(level)),
                    startAction = { SettingsIconBadge(Icons.Outlined.Restore) }, onClick = { customJson = "{}" })
            }
        }

        if (step == 1) Group(tr(S.connect_where_the_agent_runs)) {
            SelectRow(
                title = tr(S.connect_on_this_phone),
                icon = Icons.Outlined.Smartphone,
                summary = tr(S.connect_termux_operit_direct_to_127, ApiConfig.port),
                selected = where == 0,
                onClick = { where = 0 },
            )
            SelectRow(
                title = tr(S.connect_other_devices),
                icon = Icons.Outlined.Devices,
                summary = tr(S.connect_computer_or_another_phone_over),
                selected = where == 1,
                onClick = { where = 1 },
            )
            if (where == 1 && way == null) ArrowPreference(title = tr(S.connect_remote_access),
                startAction = { SettingsIconBadge(Icons.Outlined.Hub) },
                endActions = { Value(tr(S.connect_off), Palette.stopped) },
                onClick = { nav.go(Route.Remote) })
            SelectRow(
                title = tr(S.connect_cloud_public_mcp),
                icon = Icons.Outlined.Public,
                summary = tr(S.connect_a_cloud_client_s_level),
                selected = where == 2,
                onClick = { where = 2 },
            )
        }
        if (step == 1 && where == 1 && way != null) Group(tr(S.connect_network)) {
            ways.forEach { w ->
                SelectRow(title = w.name, icon = netIcon(w.net), summary = w.base.removePrefix("http://"), selected = w === way, onClick = { wayBase = w.base })
            }
            ArrowPreference(title = tr(S.connect_remote_access), startAction = { SettingsIconBadge(Icons.Outlined.Tune) }, onClick = { nav.go(Route.Remote) })
        }

        if (step == 2) {
            if (where == 2) {
                PublicChannelPicker()
                if (pubEnabled) {
                    PublicRunningSection(ts = ts, mcpUrl = cloudUrl, onDisable = null)
                } else {
                    PublicChecklistSection(showEnableButton = true)
                }
            } else {
                Group(tr(S.connect_how_it_connects)) {
                    listOf(
                        Triple(tr(S.connect_shell), tr(S.connect_terminal_agents_installs_vscreen_and), Icons.Outlined.Terminal),
                        Triple("MCP", tr(S.connect_mcp_agents_config_and_ability), Icons.Outlined.Extension),
                        Triple("HTTP", tr(S.connect_custom_http_clients_address_token), Icons.Outlined.Http),
                    ).forEachIndexed { i, (t, sub, icon) ->
                        if (i != 1 || !open) SelectRow(title = t, icon = icon, summary = sub, selected = how == i, onClick = { how = i })
                    }
                }
                Group(tr(S.connect_token)) {
                    val choices = listOf(tr(S.connect_permanent), tr(S.connect_30_days), tr(S.connect_7_days), tr(S.connect_1_day)) +
                        (if (how != 1 && !(open && how == 2)) listOf(tr(S.connect_setup_code_one_time)) else emptyList())
                    if (lifetime >= choices.size) lifetime = 0
                    OverlayDropdownPreference(
                        items = choices,
                        selectedIndex = lifetime,
                        title = tr(S.connect_valid_for),
                        startAction = { SettingsIconBadge(Icons.Outlined.Timer) },
                        summary = if (oneTime) tr(S.connect_the_agent_must_exchange_it) else null,
                        onSelectedIndexChange = { lifetime = it },
                    )
                }
            }
        }

        if (step < 3) Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
            val nextEnabled = when (step) {
                0 -> true
                1 -> canAdvanceWhere
                else -> canAdvanceHow
            }
            PrimaryButton(
                onClick = {
                    when (step) {
                        0 -> step = 1
                        1 -> step = 2
                        else -> if (where == 2) step = 3 else confirmAgent()
                    }
                },
                enabled = nextEnabled,
                modifier = Modifier.fillMaxWidth(),
                color = MiuixTheme.colorScheme.primary,
            ) {
                Text(if (step == 2 && where != 2 && made == null) tr(S.connect_confirm) else tr(S.connect_next), color = MiuixTheme.colorScheme.onPrimary)
            }
        }

        if (step == 3) {
            val cloud = where == 2
            val url = cloudUrl.orEmpty()
            val tok = made.orEmpty()
            if ((cloud && url.isBlank()) || (!cloud && tok.isBlank())) {
                Footnote(tr(S.connect_not_confirmed_yet_go_back))
                return@MiuixPage
            }
            val useCode = !cloud && madeIsCode && !staticToken
            val canCopy = if (cloud) pubEnabled else canCopyLocal
            val message = remember(cloud, url, how, base, tok, useCode) {
                when {
                    cloud -> AgentGuide.onboardPublic(url)
                    how == 1 -> AgentGuide.onboardMcp(base, tok)
                    useCode && how == 2 -> AgentGuide.onboardHttpWithCode(base, tok)
                    useCode -> AgentGuide.onboardWithCode(base, tok)
                    how == 2 -> AgentGuide.onboardHttp(base, tok)
                    else -> AgentGuide.onboard(base, tok)
                }
            }
            fun copyMessage() = host.copy(tr(S.connect_setup_message), message, sensitive = !cloud)
            Group {
                val method = listOf(tr(S.connect_shell), "MCP", "HTTP")[how]
                val location = if (where == 0) tr(S.connect_on_this_phone) else way?.name.orEmpty()
                BasicComponent(title = if (cloud) tr(S.connect_cloud_public_mcp) else tr(S.connect_send_to, want),
                    startAction = { SettingsIconBadge(Icons.Outlined.Link) },
                    summary = if (cloud) pubChannel.title else "$location · $method · ${levelLabel(level)}")
                if (useCode) {
                    val tokens by Tokens.list.collectAsState()
                    val pending = tokens.firstOrNull { it.id == madeId && it.isPending }
                    if (pending != null) BasicComponent(title = tr(S.connect_setup_code_valid_10_minutes),
                        startAction = { SettingsIconBadge(Icons.Outlined.Refresh) },
                        endActions = { LinkButton(onClick = {
                            made = com.kilon.agentvscreen.api.OnboardingCodes.issue(pending.id)
                            com.kilon.agentvscreen.host.Audit.security("onboard_code_reissued", pending.name)
                            host.say(tr(S.connect_new_setup_code_generated_valid))
                        }) { Text(tr(S.connect_regenerate)) } })
                }
            }
            CardAction(tr(S.connect_copy_setup_message), enabled = canCopy) { copyMessage() }
            if (!cloud && !useCode) Footnote(tr(S.connect_the_token_is_shown_only))
            WizardStatus(where, if (cloud) null else madeId, openedAt)
            Group {
                var raw by remember { mutableStateOf(false) }
                ArrowPreference(title = tr(S.connect_preview_pieces), startAction = { SettingsIconBadge(Icons.Outlined.Preview) },
                    endActions = { Value(if (raw) tr(S.connect_hide) else tr(S.connect_show)) },
                    enabled = canCopy, onClick = { raw = !raw })
                if (raw && canCopy) {
                    Box(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                        Code(message) { copyMessage() }
                    }
                    val address = if (cloud) url else base
                    BasicComponent(title = tr(S.connect_copy_address), summary = address,
                        startAction = { SettingsIconBadge(Icons.Outlined.Link) },
                        onClick = { host.copy(tr(if (cloud) S.connect_public_mcp_url else S.connect_address), address) })
                    if (cloud || how != 2) {
                        val label = tr(if (cloud || how == 1) S.connect_mcp_config else S.connect_install_command)
                        BasicComponent(title = label, startAction = { SettingsIconBadge(Icons.Outlined.Code) },
                            endActions = { Icon(MiuixIcons.Copy, tr(S.connect_copy)) }, onClick = {
                                val piece = when {
                                    cloud -> ApiConfig.mcpJsonPublic(url)
                                    how == 1 -> ApiConfig.mcpJson(base, tok)
                                    useCode -> ApiConfig.installLineForCode(base, tok)
                                    else -> ApiConfig.installLine(base, tok)
                                }
                                host.copy(label, piece, sensitive = !cloud)
                            })
                    }
                    BasicComponent(title = tr(S.connect_ability_note), startAction = { SettingsIconBadge(Icons.Outlined.Description) },
                        endActions = { Icon(MiuixIcons.Copy, tr(S.connect_copy)) }, onClick = {
                            val note = when {
                                cloud -> AgentGuide.memoryMcp()
                                how == 1 -> AgentGuide.memoryMcp(base)
                                how == 2 -> AgentGuide.memoryHttp(base)
                                else -> AgentGuide.memory(base)
                            }
                            host.copy(tr(S.connect_ability_note), note)
                        })
                }
            }
        }
    }
}

/**
 * 2.0.0-beta11 (rainbow: the agent needed a while to connect; with no finish button they left unsure, and the result
 * did not show). The last step says what is happening with this agent, seen not guessed, and always offers 完成:
 * leaving early loses nothing, because a local agent's entry already exists and a cloud pairing waits in 接入 and 等你处理.
 */
@Composable
private fun WizardStatus(where: Int, madeId: String?, openedAt: Long) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val agents by AgentLedger.agents.collectAsState()
    val tokens by com.kilon.agentvscreen.api.Tokens.list.collectAsState()
    val pend by com.kilon.agentvscreen.host.StrongConfirm.pending.collectAsState()
    val pairing = pend.firstOrNull { it.pairingCode != null && it.at >= openedAt }
    val joined: String? = if (where == 2) {
        tokens.filter { it.publicOnly && !it.revoked && (it.createdAt >= openedAt || (agents[it.id]?.lastCallAt ?: 0L) >= openedAt) }
            .maxByOrNull { it.createdAt }?.id
    } else madeId?.takeIf { (agents[it]?.lastCallAt ?: 0L) > 0L }
    val (text, color) = when {
        joined != null -> tr(S.connect_connected_2, com.kilon.agentvscreen.api.Agents.name(joined)) to Palette.takeover
        pairing != null -> tr(S.connect_pairing_request_received_waiting_for) to Palette.standby
        else -> tr(S.connect_waiting_for_the_agent_to) to MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Group {
        DotLine(color, Modifier.fillMaxWidth().padding(16.dp)) { Text(text, fontSize = 15.sp, lineHeight = 22.sp) }
        if (pairing != null && joined == null) ArrowPreference(title = tr(S.connect_check_the_pairing_code_and),
            startAction = { SettingsIconBadge(Icons.Outlined.Link) },
            summary = tr(S.connect_pairing_code, pairing.pairingCode),
            onClick = { StrongConfirmActivity.open(ctx, pairing.id) })
    }
    CardAction(tr(S.connect_done), primary = false) { nav.back() }
}

/**
 * An agent's own page: state, its level (lower at once, higher with a fingerprint), payments for a while, the allows
 * it holds, name, forget. 2.0.0-beta8 (feedback 2): the level is the one setting per agent.
 */
@Composable
fun AgentPage(id: String) {
    val nav = LocalNav.current
    val host = LocalHost.current
    val actx = LocalContext.current.applicationContext
    val main = id == com.kilon.agentvscreen.api.Tokens.MAIN
    val agents by AgentLedger.agents.collectAsState()
    val tokens by com.kilon.agentvscreen.api.Tokens.list.collectAsState()
    val approvals by com.kilon.agentvscreen.host.StrongConfirm.approvals.collectAsState()
    val token = remember(tokens, id) { tokens.firstOrNull { it.id == id } }
    val l = agents[id] ?: AgentLedger.Snapshot()
    val name = com.kilon.agentvscreen.api.Agents.name(id)
    var n by remember(id) { mutableStateOf(name) }
    var sure by remember(id) { mutableStateOf(false) }
    var details by remember(id) { mutableStateOf(false) }
    var rename by remember(id) { mutableStateOf(false) }
    var freshCode by remember(id) { mutableStateOf<String?>(null) }
    MiuixPage(name) {
        Group { AgentCard(id, l, showName = false) { details = true } }
        if (token != null && token.isPending) {
            Group(tr(S.connect_setup_code_not_used_yet)) {
                BasicComponent(
                    title = tr(S.connect_regenerate_setup_code_10_min),
                    startAction = { SettingsIconBadge(Icons.Outlined.Refresh) },
                    summary = tr(S.connect_the_earlier_code_stops_working),
                    onClick = {
                        freshCode = com.kilon.agentvscreen.api.OnboardingCodes.issue(token.id)
                        com.kilon.agentvscreen.host.Audit.security("onboard_code_reissued", token.name)
                        host.say(tr(S.connect_new_setup_code_generated_valid))
                    },
                )
                freshCode?.let { code ->
                    BasicComponent(
                        title = tr(S.connect_copy_setup_message_shell),
                        startAction = { SettingsIconBadge(Icons.Outlined.Terminal) },
                        onClick = { host.copy(tr(S.connect_setup_message), AgentGuide.onboardWithCode(ApiConfig.baseUrl, code), sensitive = true) },
                    )
                    BasicComponent(
                        title = tr(S.connect_copy_setup_message_http),
                        startAction = { SettingsIconBadge(Icons.Outlined.Http) },
                        onClick = { host.copy(tr(S.connect_setup_message), AgentGuide.onboardHttpWithCode(ApiConfig.baseUrl, code), sensitive = true) },
                    )
                    BasicComponent(
                        title = tr(S.connect_copy_setup_code_only),
                        startAction = { SettingsIconBadge(Icons.Outlined.Key) },
                        onClick = { host.copy(tr(S.connect_setup_code), code, sensitive = true) },
                    )
                }
            }
        }
        AgentNow(id)
        if (token != null) {
            val T = com.kilon.agentvscreen.api.Tokens
            val allowed = if (token.publicOnly) T.PUBLIC_LEVELS else T.LEVELS
            /** Apply a new table: narrower or equal at once, anything wider with a fingerprint. */
            fun apply(level: String, custom: Map<String, com.kilon.agentvscreen.api.Policy.Act>, what: String) {
                val next = com.kilon.agentvscreen.api.Policy.table(level, custom, token.publicOnly)
                val wider = com.kilon.agentvscreen.api.Policy.widened(token.policy, next)
                if (wider.isEmpty()) {
                    T.setLevel(id, level, custom)
                    com.kilon.agentvscreen.host.Audit.security("policy_narrow", "${token.name} $what")
                    host.say(tr(S.connect_changed_3, what))
                } else {
                    val rows = wider.mapNotNull { com.kilon.agentvscreen.api.Policy.row(it)?.title }.joinToString(tr(S.automation_list_sep))
                    val req = com.kilon.agentvscreen.host.StrongConfirm.createUiMultiRiskRequest(actx, listOf(com.kilon.agentvscreen.host.Risk.LEVEL_UP), token,
                        tr(S.connect_name_value, token.name, what), tr(S.connect_wider, rows),
                        onApprove = {
                            T.setLevel(id, level, custom)
                            com.kilon.agentvscreen.host.Audit.security("policy_widen", "${token.name} $what")
                        })
                    StrongConfirmActivity.open(actx, req.id)
                }
            }
            Group(tr(S.connect_permission_level)) {
                allowed.forEach { lv ->
                    SelectRow(
                        title = levelLabel(lv),
                        icon = levelIcon(lv),
                        summary = levelHint(lv),
                        selected = token.level == lv,
                        onClick = {
                            if (lv == token.level) return@SelectRow
                            apply(lv, if (lv == com.kilon.agentvscreen.api.Policy.CUSTOM) token.policy else emptyMap(), levelLabel(lv))
                        },
                    )
                }
            }
            val preset = com.kilon.agentvscreen.api.Policy.PRESETS[token.level]
            // rainbow: the per-action table is folded by default; the level above is the usual choice.
            var showTable by rememberSaveable(id) { mutableStateOf(false) }
            Group {
                ArrowPreference(title = tr(S.connect_per_action_permissions),
                    startAction = { SettingsIconBadge(Icons.Outlined.Tune) },
                    summary = policySummary(token.level, token.custom.size),
                    endActions = { Value(if (showTable) tr(S.connect_hide) else tr(S.connect_show)) }, onClick = { showTable = !showTable })
                AnimatedVisibility(showTable) { Column {
                PolicyForm(token.policy, preset, token.publicOnly) { k, a ->
                    val next = if (preset != null && preset[k] == a) token.custom - k else token.custom + (k to a)
                    apply(token.level, next, "${com.kilon.agentvscreen.api.Policy.row(k)?.title ?: k} → ${a.title}")
                }
                } }
                if (preset != null && token.custom.isNotEmpty()) BasicComponent(title = tr(S.connect_restore_the_preset, levelLabel(token.level)),
                    startAction = { SettingsIconBadge(Icons.Outlined.Restore) },
                    onClick = { apply(token.level, emptyMap(), tr(S.connect_restore_preset)) })
            }
            // Feedback 2: "no confirmations for 30 minutes" is a temporary action here, not a setting.
            if (token.trusted || token.act(Policy.OPERATE) != Policy.Act.DENY) Group {
                run {
                    val fmt = remember { java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT) }
                    if (token.trusted) BasicComponent(title = tr(S.connect_payments_without_confirmation_until, fmt.format(java.util.Date(token.trustUntil))),
                        startAction = { SettingsIconBadge(Icons.Outlined.Payments) },
                        endActions = { LinkButton(onClick = { T.trust(id, 0); com.kilon.agentvscreen.host.Audit.security("trust_end", token.name) }) { Text(tr(S.connect_end_now)) } })
                    else ArrowPreference(title = tr(S.connect_no_confirmation_for_payments_30),
                        startAction = { SettingsIconBadge(Icons.Outlined.Payments) },
                        onClick = {
                            val req = com.kilon.agentvscreen.host.StrongConfirm.createUiRequest(actx, com.kilon.agentvscreen.host.Risk.TRUST_SET, token,
                                tr(S.connect_payments_without_confirmation_for_30, token.name)) {
                                T.trust(id, 30)
                                com.kilon.agentvscreen.host.Audit.security("trust", "${token.name} 30min")
                            }
                            StrongConfirmActivity.open(actx, req.id)
                        })
                }
            }
            val grants = remember(approvals, id) { approvals.filter { it.token == id && it.risk.startsWith(com.kilon.agentvscreen.host.StrongConfirm.GRANT_PREFIX) } }
            if (grants.isNotEmpty()) Group(tr(S.connect_active_temporary_allowances)) {
                FoldedRows(grants) { g ->
                    BasicComponent(title = grantTitle(g.risk), summary = grantRange(g),
                        startAction = { SettingsIconBadge(Icons.Outlined.Timer) },
                        endActions = { LinkButton(onClick = { com.kilon.agentvscreen.host.StrongConfirm.revoke(g) }) { Text(tr(S.connect_revoke), color = MiuixTheme.colorScheme.error) } })
                }
            }
        }
        Group {
            ArrowPreference(title = tr(S.connect_rename), startAction = { SettingsIconBadge(Icons.Outlined.Edit) },
                onClick = { n = name; rename = true; sure = false })
            if (!main) BasicComponent(
                title = if (sure) tr(S.connect_tap_again_to_confirm) else tr(S.connect_remove_this_agent),
                startAction = { SettingsIconBadge(Icons.Outlined.PersonRemove) },
                summary = if (sure) tr(S.connect_its_token_stops_working_at) else null,
                onClick = {
                    if (!sure) sure = true else {
                        Thread { com.kilon.agentvscreen.api.Agents.forget(actx, id) }.start()
                        com.kilon.agentvscreen.host.Audit.security("revoke", name); nav.back()
                    }
                })
        }
    }
    if (rename) GlassDialog(onDismissRequest = { rename = false }, title = { DialogTitle(tr(S.connect_rename)) },
        text = { AvsField(value = n, onValueChange = { n = it.take(24) }, placeholder = tr(S.connect_name)) },
        confirmButton = { LinkButton(enabled = n.isNotBlank() && n.trim() != name,
            onClick = { Tokens.rename(id, n.trim()); rename = false }) { Text(tr(S.connect_save_name)) } },
        dismissButton = { LinkButton(onClick = { rename = false }) { Text(tr(S.app_picker_cancel)) } })
    OverlayBottomSheet(show = details, title = tr(S.connect_status), onDismissRequest = { details = false }) {
        val ack = AgentLedger.ackVersion(id)
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            BasicComponent(title = tr(S.connect_last_connection), summary = connectionSource(l))
            BasicComponent(title = tr(S.connect_last_reuse), summary = if (l.cameBack) agentFmt.format(java.util.Date(l.lastComebackAt)) else "—",
                endActions = { Value("×${l.comebacks}") })
            SelectionContainer {
                BasicComponent(title = tr(S.connect_note_location), summary = l.rememberedWhere?.takeIf { l.remembered } ?: tr(S.connect_save_location_not_confirmed))
            }
            BasicComponent(title = tr(S.connect_ack_version), summary = if (ack > 0) com.kilon.agentvscreen.api.AgentNews.nameOf(ack) else tr(S.settings_unknown))
            BasicComponent(title = tr(S.settings_current_version, BuildConfig.VERSION_NAME))
            if (token != null && !token.expired && !token.revoked && !token.isPending && (!l.remembered || ack < BuildConfig.VERSION_CODE)) {
                // A private token cannot be recovered. Refresh the note using the agent's own saved connection.
                CardAction(tr(S.connect_recopy_message)) {
                    val url = if (token.publicOnly) com.kilon.agentvscreen.host.PublicAccess.mcpUrl() else null
                    host.copy(tr(S.connect_setup_message), if (!url.isNullOrBlank()) AgentGuide.onboardPublic(url) else tr(S.connect_refresh_note))
                }
            }
        }
    }
}

/** "GRANT:<kind>:<pkg>" as the user reads it. */
internal fun grantTitle(key: String): String {
    val rest = key.removePrefix(com.kilon.agentvscreen.host.StrongConfirm.GRANT_PREFIX)
    val kind = rest.substringBefore(':'); val pkg = rest.substringAfter(':', "*")
    val elevation = kind == com.kilon.agentvscreen.host.StrongConfirm.ROW_GRANT || kind == com.kilon.agentvscreen.host.StrongConfirm.LEVEL_GRANT
    val app = if (pkg == "*" || elevation) "" else (com.kilon.agentvscreen.core.VScreenKnowledge.label(pkg) ?: pkg)
    val what = when (kind) {
        com.kilon.agentvscreen.host.Consent.DESTROY -> tr(S.connect_irreversible_actions)
        com.kilon.agentvscreen.host.Consent.CAUTION -> tr(S.connect_sensitive_actions)
        com.kilon.agentvscreen.host.Consent.APP -> tr(S.connect_actions_in_a_confirm_every)
        "rate" -> tr(S.connect_high_action_rate)
        // 2.0.0-beta11: temporary elevations the agent asked for.
        com.kilon.agentvscreen.host.StrongConfirm.ROW_GRANT -> tr(S.connect_temporarily_allowed) + (com.kilon.agentvscreen.api.Policy.row(pkg)?.title ?: pkg)
        com.kilon.agentvscreen.host.StrongConfirm.LEVEL_GRANT -> tr(S.connect_temporarily_raised_to) + com.kilon.agentvscreen.api.Policy.levelTitle(pkg)
        else -> kind
    }
    return if (app.isEmpty()) what else "$what · $app"
}

internal fun grantRange(g: com.kilon.agentvscreen.host.StrongConfirm.Approval): String {
    val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT)
    return if (g.by.endsWith(":" + com.kilon.agentvscreen.host.StrongConfirm.Range.ROUND.key)) tr(S.connect_this_turn_ends_after_the)
    else tr(S.connect_today_until, fmt.format(java.util.Date(g.until)))
}

/** Idle displays keep their last owner. Only an active, agent-controlled turn can be handed over. */
internal fun activeAgentOwner(id: String, s: BackgroundOperation.State, turns: Set<String>): String? =
    s.ownerSessionId?.takeIf { owner ->
        s.displayId != null && owner in turns && !ManualScreen.isManual(owner) &&
            s.takeoverSessionId == null && !s.userStopped && com.kilon.agentvscreen.api.Agents.ofSession(owner) == id
    }

/**
 * 1.4.0-beta11 (rainbow: with several agents, can the user manage them quickly?). What this agent has going on the
 * phone now, each with the tap that ends it: its bookings, its watches, what it waits on from the user, and its records.
 */
@Composable
private fun AgentNow(id: String) {
    val ctx = LocalContext.current
    val nav = LocalNav.current
    fun mine(session: String?) = com.kilon.agentvscreen.api.Agents.ofSession(session) == id
    var tick by remember { mutableIntStateOf(0) }
    var books by remember { mutableStateOf(emptyList<com.kilon.agentvscreen.host.Wake.Entry>()) }
    LaunchedEffect(tick) { while (true) { books = withContext(Dispatchers.IO) { runCatching { com.kilon.agentvscreen.host.Wake.list(ctx).filter { it.agentId == id } }.getOrDefault(emptyList()) }; delay(3_000) } }
    val watches = remember(tick, books) { com.kilon.agentvscreen.core.VScreenRules.list().filter { !it.stopped && it.spec.agentId == id } }
    val open by com.kilon.agentvscreen.host.UserAsk.open.collectAsState()
    val given by com.kilon.agentvscreen.core.VScreenOwnership.given.collectAsState()
    val waits = open.count { mine(it.session) } + given.values.count { mine(it.session) }
    val s by BackgroundOperation.state.collectAsState()
    val turns by BackgroundOperation.activeTurns.collectAsState()
    val owner = activeAgentOwner(id, s, turns)
    Group(if (owner == null && waits == 0 && books.isEmpty() && watches.isEmpty()) null else tr(S.connect_now)) {
        if (owner != null) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            DotLine(Palette.brand, Modifier.weight(1f)) {
                Text(tr(S.connect_using_the_screen_now), fontSize = 15.sp, lineHeight = 22.sp)
            }
            LinkButton(onClick = {
                Thread({
                    if (activeAgentOwner(id, BackgroundOperation.state.value, BackgroundOperation.activeTurns.value) == owner) {
                        BackgroundOperation.releaseOwnerForHandover(owner)
                    }
                }, "vscreen-handover").apply { isDaemon = true }.start()
            }) { Text(tr(S.connect_end_turn), color = MiuixTheme.colorScheme.error) }
        }
        if (waits > 0) ArrowPreference(title = tr(S.connect_waiting_for_you, waits),
            startAction = { SettingsIconBadge(Icons.Outlined.QuestionAnswer) }, onClick = { nav.tab(0) })
        FoldedRows(books) { e ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                SettingsIconBadge(Icons.Outlined.Alarm)
                Column(Modifier.weight(1f)) {
                    Text(tr(S.connect_schedule, e.name), fontSize = 15.sp)
                    Text(e.spec.describe(), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                Text(tr(S.app_picker_cancel), color = MiuixTheme.colorScheme.error, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable { Thread { com.kilon.agentvscreen.host.Wake.remove(ctx.applicationContext, e.name, id); tick++ }.start() }.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
        FoldedRows(watches) { l ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                SettingsIconBadge(Icons.Outlined.Visibility)
                Column(Modifier.weight(1f)) {
                    Text(tr(S.connect_watch, l.spec.name), fontSize = 15.sp)
                    Text(l.status, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 2)
                }
                Text(tr(S.connect_stop), color = MiuixTheme.colorScheme.error, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable { com.kilon.agentvscreen.core.VScreenRules.stop(l.spec.agentId, l.spec.name, tr(S.connect_stopped_by_the_user_in)); tick++ }.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
        ArrowPreference(title = tr(S.connect_its_records), startAction = { SettingsIconBadge(Icons.Outlined.History) },
            onClick = { RecordsWho.value = id; nav.tab(TAB_RECORDS) })
    }
}

/** Code in a dark monospace box with its own copy button. */
@Composable
fun Code(text: String, onCopy: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF16131F))) {
        SelectionContainer {
            Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 17.sp, color = Color(0xFFE8E4F2), softWrap = false,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 52.dp))
        }
        IconButton(onClick = onCopy, modifier = Modifier.align(Alignment.TopEnd)) { Icon(MiuixIcons.Copy, tr(S.connect_copy), tint = Color(0xFFE8E4F2)) }
    }
}

/** A tinted note inside a group: a state in a word plus what it means. */
@Composable
fun InfoCard(color: Color, title: String, body: String = "") {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).clip(RoundedCornerShape(16.dp))
            .background(color.copy(alpha = 0.12f).compositeOver(MiuixTheme.colorScheme.surfaceContainer)).padding(14.dp),
    ) {
        DotLine(color) {
            Text(title, fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
            if (body.isNotEmpty()) SelectionContainer { Text(body, fontSize = 13.sp, lineHeight = 19.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

/** One action under a card: a full-width button, primary or plain. */
@Composable
private fun CardAction(text: String, primary: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) =
    PrimaryButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), color = if (primary) MiuixTheme.colorScheme.primary else null) {
        Text(text, color = if (primary) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface)
    }

private val agentFmt get() = java.text.SimpleDateFormat(tr(S.connect_mmm_d_hh_mm), if (I18n.en) java.util.Locale.US else java.util.Locale.CHINA)

private fun connectionSource(l: AgentLedger.Snapshot): String {
    val at = maxOf(l.lastCallAt, l.installAt)
    if (at == 0L) return tr(S.connect_never_connected)
    return tr(if (l.lastRemoteAt > l.lastLocalAt) S.connect_another_device_last else S.connect_this_phone_last, agentFmt.format(java.util.Date(at)))
}

@Composable
internal fun StatusChip(text: String, color: Color) {
    Text(text, fontSize = 12.sp, color = color, modifier = Modifier.clip(RoundedCornerShape(50))
        .background(color.copy(alpha = 0.12f)).padding(horizontal = 9.dp, vertical = 3.dp))
}

@Composable
private fun AgentCard(id: String, l: AgentLedger.Snapshot, showName: Boolean = true, edit: () -> Unit) {
    val way = connectionSource(l)
    Column(Modifier.fillMaxWidth().clickable(onClick = edit).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (showName) Text(com.kilon.agentvscreen.api.Agents.name(id), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false, modifier = Modifier.scrollIfLong())
                Text(way, fontSize = if (showName) 13.sp else 15.sp, color = if (showName) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurface)
            }
            Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        if (l.used) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StatusChip(tr(S.connect_connected_3), Palette.takeover)
            if (l.remembered) StatusChip(tr(S.public_guide_saved), MiuixTheme.colorScheme.primary)
            if (l.cameBack) StatusChip("×${l.comebacks}", MiuixTheme.colorScheme.primary)
            if (AgentLedger.ackVersion(id) < BuildConfig.VERSION_CODE) StatusChip(tr(S.connect_update), Palette.standby)
        }
    }
}

private fun netIcon(net: Net?) = when (net) { Net.LAN -> Icons.Outlined.Wifi; Net.EASYTIER -> Icons.Outlined.Lan; else -> Icons.Outlined.Hub }

/** 远程连接: how other devices reach this phone: Tailscale (built in, or the system's), EasyTier, the local network. */
@Composable
fun RemotePage() {
    val ctx = LocalContext.current
    val host = LocalHost.current
    val ts by Tailnet.status.collectAsState()
    var mode by remember { mutableStateOf(ApiConfig.tailnetMode) }
    var advanced by remember { mutableStateOf(false) }
    var nets by remember { mutableStateOf(ApiConfig.nets) }
    var besideVpn by remember { mutableStateOf(false) }
    val ways = rememberRemoteWays(mode, nets)
    val remoteBase = ways.firstOrNull { it.net == Net.TAILSCALE }?.base
    fun switchTo(next: Tailnet.Mode) {
        if (mode == next) return
        mode = next
        ApiConfig.tailnetMode = next
        nets = ApiConfig.nets
        HostService.server?.start(ApiConfig.port)
        Tailnet.sync(ctx.applicationContext)
    }
    fun openNet(net: Net, on: Boolean) {
        ApiConfig.openNet(net, on)
        nets = ApiConfig.nets
        com.kilon.agentvscreen.host.Audit.security("net_${net.key}", on.toString())
        HostService.server?.start(ApiConfig.port)
    }
    fun open(url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

    MiuixPage(tr(S.connect_remote_access)) {
        HoldServiceWhileShown("remote")
        Group("Tailscale") {
            Tailnet.Mode.entries.forEach { option ->
                val (title, hint, icon) = when (option) {
                    Tailnet.Mode.OFF -> Triple(S.connect_off_2, null, Icons.Outlined.LinkOff)
                    Tailnet.Mode.BUILTIN -> Triple(S.connect_built_in_tailscale, S.connect_no_tailscale_app_needed, Icons.Outlined.Hub)
                    Tailnet.Mode.SYSTEM -> Triple(S.connect_external_tailscale_app, S.connect_uses_the_tailscale_app_already, Icons.Outlined.OpenInNew)
                }
                SelectRow(title = tr(title), summary = hint?.let { tr(it) }, icon = icon,
                    selected = mode == option, onClick = { switchTo(option) })
            }
        }
        when (mode) {
            Tailnet.Mode.BUILTIN -> Group { BuiltinState(ts, host, ::open, ::switchTo) }
            Tailnet.Mode.SYSTEM -> Group {
                if (remoteBase == null) ArrowPreference(title = tr(S.connect_no_tailscale_address_yet),
                    startAction = { SettingsIconBadge(Icons.Outlined.OpenInNew) },
                    onClick = {
                        val launch = ctx.packageManager.getLaunchIntentForPackage("com.tailscale.ipn")
                        if (launch != null) ctx.startActivity(launch) else open("https://tailscale.com/download/android")
                    })
                else BasicComponent(title = tr(S.connect_connected_through_the_tailscale_app), summary = remoteBase,
                    startAction = { Dot(Palette.takeover, 8.dp) },
                    endActions = { IconButton(onClick = { host.copy(tr(S.connect_address), remoteBase) }) { Icon(MiuixIcons.Copy, tr(S.connect_copy)) } })
            }
            else -> {}
        }
        if (mode == Tailnet.Mode.BUILTIN && Tailnet.available(ctx)) {
            Group {
                ArrowPreference(title = tr(S.connect_advanced), startAction = { SettingsIconBadge(Icons.Outlined.Tune) }, onClick = { advanced = true })
            }
        }
        Group(tr(S.connect_other_networks)) {
            listOf(Net.EASYTIER to S.connect_easytier_help, Net.LAN to S.connect_local_network_help).forEach { (net, help) ->
                val found = if (net in nets) ways.filter { it.net == net } else emptyList()
                val none = tr(if (net == Net.LAN) S.connect_no_local_network_yet else S.connect_no_easytier_address_yet)
                Column(Modifier.padding(horizontal = 16.dp)) {
                    SwitchRow(net.label, sub = none.takeIf { net in nets && found.isEmpty() }, checked = net in nets, help = tr(help), icon = netIcon(net)) { openNet(net, it) }
                }
                found.forEach { w ->
                    BasicComponent(title = w.base, startAction = { Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) { Dot(if (w.given) Palette.standby else Palette.takeover, 8.dp) } },
                        endActions = { IconButton(onClick = { host.copy(tr(S.connect_address), w.base) }) { Icon(MiuixIcons.Copy, tr(S.connect_copy)) } })
                }
                if (net == Net.EASYTIER && net in nets && found.none { !it.given }) ArrowPreference(title = tr(S.connect_easytier_beside_a_vpn),
                    startAction = { SettingsIconBadge(Icons.Outlined.VpnLock) }, onClick = { besideVpn = true })
            }
        }
        if (mode != Tailnet.Mode.OFF || nets.isNotEmpty()) Group(tr(S.connect_safety), padded = true) { RemoteSafety() }
    }

    OverlayBottomSheet(show = besideVpn, title = tr(S.connect_easytier_beside_a_vpn), onDismissRequest = { besideVpn = false }) {
        var ip by remember { mutableStateOf(ApiConfig.easytierIp.orEmpty()) }
        val ok = ip.isBlank() || com.kilon.agentvscreen.core.Nets.privateIp(ip) != null
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(S.connect_easytier_step_no_tun, S.connect_easytier_step_exclude, S.connect_easytier_step_ip).forEachIndexed { i, t ->
                Text("${i + 1}. ${tr(t)}", fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(horizontal = 12.dp))
            }
            AvsField(value = ip, onValueChange = { v -> ip = v.filter { it.isDigit() || it == '.' }.take(15) }, placeholder = "10.126.126.2", singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
            Text(tr(if (ok) S.connect_easytier_beside_a_vpn_note else S.connect_easytier_ip_problem), fontSize = 12.sp, lineHeight = 17.sp,
                color = if (ok) MiuixTheme.colorScheme.onSurfaceVariantSummary else Palette.stopped, modifier = Modifier.padding(horizontal = 12.dp))
            PrimaryButton(onClick = { ApiConfig.easytierIp = ip.ifBlank { null }; besideVpn = false }, enabled = ok, modifier = Modifier.fillMaxWidth(), color = MiuixTheme.colorScheme.primary) {
                Text(tr(S.connect_port_save), color = MiuixTheme.colorScheme.onPrimary)
            }
        }
    }

    OverlayBottomSheet(show = advanced, title = tr(S.connect_advanced), onDismissRequest = { advanced = false }) {
        var key by remember { mutableStateOf("") }
        var ctl by remember { mutableStateOf(ApiConfig.tailnetControlUrl ?: "") }
        val problem = ApiConfig.controlUrlProblem(ctl)
        Column(Modifier.padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsIconBadge(Icons.Outlined.Dns)
                AvsField(value = ctl, onValueChange = { ctl = it }, title = tr(S.connect_control_server), placeholder = tr(S.connect_blank_tailscale_s_own))
            }
            Text(problem ?: ApiConfig.normalizeControlUrl(ctl)?.let { tr(S.connect_will_use, it) } ?: tr(S.connect_using_tailscale_s_own_server),
                fontSize = 12.sp, color = if (problem != null) Palette.stopped else MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(horizontal = 12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsIconBadge(Icons.Outlined.Key)
                AvsField(value = key, onValueChange = { key = it }, title = tr(S.connect_auth_key_optional), placeholder = tr(S.connect_instead_of_the_web_login))
            }
            Text(tr(S.connect_each_server_keeps_its_own),
                fontSize = 12.sp, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(horizontal = 12.dp))
            PrimaryButton(onClick = {
                if (problem != null) { host.say(problem); return@PrimaryButton }
                val k = key.trim(); val c = ctl
                Thread { Tailnet.configure(ctx.applicationContext, c, k) }.start()
                advanced = false
                host.say(tr(S.connect_saved_built_in_tailscale_is))
            }, modifier = Modifier.fillMaxWidth(), color = MiuixTheme.colorScheme.primary) { Text(tr(S.connect_save_and_reconnect), color = MiuixTheme.colorScheme.onPrimary) }
        }
    }
}

/** 1.4.0-beta10: another VPN is on: what it means and the three ways out, the easiest first. */
@Composable
private fun VpnGuide(host: AppHost, switchTo: (Tailnet.Mode) -> Unit) {
    val ctx = LocalContext.current
    val hasApp = remember { runCatching { ctx.packageManager.getPackageInfo("com.tailscale.ipn", 0); true }.getOrDefault(false) }
    var how by remember { mutableStateOf(false) }
    ArrowPreference(title = tr(S.connect_another_vpn_is_active_on), startAction = { SettingsIconBadge(Icons.Outlined.VpnLock) },
        endActions = { Value(tr(S.connect_how_to)) }, onClick = { how = true })
    if (hasApp) CardAction(tr(S.connect_external_tailscale_app)) { switchTo(Tailnet.Mode.SYSTEM) }
    OverlayBottomSheet(show = how, title = tr(S.connect_how_to), onDismissRequest = { how = false }) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            if (hasApp) ArrowPreference(title = tr(S.connect_use_the_tailscale_app_on),
                startAction = { SettingsIconBadge(Icons.Outlined.OpenInNew) }, summary = tr(S.connect_it_is_installed_open_it),
                onClick = { how = false; switchTo(Tailnet.Mode.SYSTEM) })
            BasicComponent(title = tr(S.connect_let_the_vpn_skip_this, if (hasApp) "②" else "①"))
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(tr(S.connect_open_your_vpn_or_proxy), tr(S.connect_find_per_app_proxy_app),
                    tr(S.connect_set_agent_vscreen_to_direct), tr(S.connect_return_here_it_connects_automatically)).forEachIndexed { i, t ->
                    Text("${i + 1}. $t", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                LinkButton(onClick = { host.copy(tr(S.connect_package_name), ctx.packageName) }) { Text(tr(S.connect_copy_package_name)) }
            }
            BasicComponent(title = tr(S.connect_turn_that_vpn_off_for, if (hasApp) "③" else "②"),
                summary = tr(S.connect_it_connects_by_itself_turning))
        }
    }
}

/** The built-in node: one phase decides the card (Tailnet.phase), the same word the settings row and agents see. */
@Composable
private fun BuiltinState(ts: Tailnet.Status, host: AppHost, open: (String) -> Unit, switchTo: (Tailnet.Mode) -> Unit) {
    val ctx = LocalContext.current
    if (!Tailnet.available(ctx)) {
        BasicComponent(title = tr(S.connect_this_package_has_no_built), summary = tr(S.connect_only_arm64_phones_are_supported))
        CardAction(tr(S.connect_external_tailscale_app)) { switchTo(Tailnet.Mode.SYSTEM) }
        return
    }
    val phase = Tailnet.phase(ctx)
    // VPN troubleshooting is relevant only after a failed or stalled connection.
    var vpnOn by remember { mutableStateOf(Tailnet.throughVpn(ctx)) }
    LaunchedEffect(Unit) { while (true) { vpnOn = Tailnet.throughVpn(ctx); delay(2_000) } }
    val loginStalled = (phase == TsPhase.NEEDS_LOGIN || phase == TsPhase.EXPIRED) &&
        ts.authUrl.isNullOrBlank() && (ts.waitingS >= 15 || !ts.loginError.isNullOrBlank())
    val vpnTrouble = vpnOn && (loginStalled || phase == TsPhase.UNSTABLE || phase == TsPhase.ERROR)
    var details by remember { mutableStateOf(false) }
    var wasOut by remember { mutableStateOf(false) }
    LaunchedEffect(phase) {
        if (phase == TsPhase.NEEDS_LOGIN || phase == TsPhase.EXPIRED || phase == TsPhase.NEEDS_APPROVAL) wasOut = true
        if (phase == TsPhase.CONNECTED && wasOut) { wasOut = false; host.say(tr(S.connect_connected_to_tailscale)) }
    }
    val waited = Tailnet.waitedMs()
    val reason = when {
        phase == TsPhase.ERROR -> ts.error ?: ts.problem ?: ts.state
        phase == TsPhase.UNSTABLE -> tr(if (!ts.controlOk) S.connect_control_unreachable else S.connect_relay_unreachable, ts.downS)
        loginStalled -> if (ts.loginError != null) tr(S.connect_cannot_reach_the_control_server, ts.serverName)
            else tr(S.connect_no_login_link_yet_waited, ts.waitingS)
        phase == TsPhase.STARTING && waited > Tailnet.SLOW_MS -> tr(if (ts.loggedIn) S.connect_relay_unreachable else S.connect_control_unreachable, waited / 1000)
        else -> null
    }
    fun retry() {
        if (loginStalled) Tailnet.login() else Thread { Tailnet.restart(ctx.applicationContext) }.start()
    }
    when {
        vpnTrouble -> VpnGuide(host, switchTo)
        reason != null -> {
            BasicComponent(title = tr(S.connect_failed), summary = reason.take(160))
            CardAction(tr(if (loginStalled) S.connect_get_a_login_link_again else S.public_access_retry), onClick = ::retry)
        }
        phase == TsPhase.SERVICE_OFF -> {
            BasicComponent(title = tr(if (ServiceControl.now(ctx) == ServiceControl.State.BLOCKED) S.overview_service_off else S.tailnet_on_demand_standby))
            CardAction(tr(S.connect_switch_to_always_running)) { ServiceControl.turnOn(ctx, "tailnet card") }
        }
        phase == TsPhase.CONNECTED -> {
            val address = "http://${ts.dnsName ?: ts.ip ?: ApiConfig.tailnetHostname}:${ApiConfig.port}"
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                DotLine(Palette.takeover, Modifier.weight(1f)) {
                    Text(tr(S.connect_connected_to_tailscale), fontSize = 15.sp, lineHeight = 22.sp)
                    Note(address)
                }
                IconButton(onClick = { host.copy(tr(S.connect_address), address) }) { Icon(MiuixIcons.Copy, tr(S.connect_copy)) }
            }
            val days = if (ts.keyExpiry > 0) ((ts.keyExpiry - System.currentTimeMillis()) / 86_400_000L).toInt() else -1
            if (days in 0..14) Footnote(tr(S.connect_the_login_expires_in_days, days))
        }
        phase == TsPhase.NEEDS_APPROVAL -> BasicComponent(title = tr(S.connect_waiting_for_this_device_to),
            summary = tr(S.connect_approve_device, ApiConfig.tailnetHostname, if (ts.ownServer) ts.serverName else "login.tailscale.com/admin/machines"))
        phase == TsPhase.NEEDS_LOGIN || phase == TsPhase.EXPIRED -> {
            val url = ts.authUrl
            if (url == null) BasicComponent(title = tr(S.connect_requesting_a_login_link_from, ts.serverName))
            else {
                if (phase == TsPhase.EXPIRED) BasicComponent(title = tr(S.connect_tailscale_login_expired_log_in))
                CardAction(tr(if (ts.ownServer) S.connect_open_the_registration_page else S.connect_log_in_in_the_browser)) { open(url) }
                CardAction(tr(S.connect_copy_login_link), primary = false) { host.copy(tr(S.connect_login_link), url, sensitive = true) }
            }
        }
        else -> BasicComponent(title = tr(S.connect_connecting_to_tailscale))
    }
    ArrowPreference(title = tr(S.connect_connection_details), startAction = { SettingsIconBadge(Icons.Outlined.Hub) },
        endActions = { if (phase == TsPhase.CONNECTED) Value(tr(S.connect_devices_online, ts.online)) }, onClick = { details = true })
    OverlayBottomSheet(show = details, title = tr(S.connect_connection_details), onDismissRequest = { details = false }) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            if (reason != null) {
                BasicComponent(title = reason, summary = ts.loginError ?: ts.health ?: ts.problem)
                CardAction(tr(S.public_access_retry), primary = false) { details = false; retry() }
            }
            BasicComponent(title = tr(S.connect_name), summary = ts.dnsName ?: ApiConfig.tailnetHostname)
            ts.ip?.let { BasicComponent(title = "IP", summary = it) }
            ts.user?.let { BasicComponent(title = tr(S.connect_account), summary = it) }
            BasicComponent(title = tr(S.connect_server), summary = ts.serverName)
            ts.relay?.let { BasicComponent(title = tr(S.connect_relay), summary = it) }
            BasicComponent(title = tr(S.connect_dropped_times_in_10_minutes, ts.flaps))
            ts.lastPeer?.let { BasicComponent(title = tr(S.connect_last_access), summary = it) }
            if (loginStalled) Note(if (ts.ownServer) tr(S.connect_check_that_the_address_and, ts.control) else tr(S.connect_this_happens_when_the_phone))
            if (ts.authUrl != null) Note(if (ts.ownServer) tr(S.connect_open_the_registration_page_of, ts.serverName) else tr(S.connect_log_in_with_the_same))
            if (ts.loggedIn) CardAction(tr(S.connect_log_out_of_tailscale), primary = false) { details = false; Tailnet.logout(ctx) }
        }
    }
}

/** Index of the "one-time code" entry in the new-agent lifetime picker (after the [com.kilon.agentvscreen.api.Tokens.LIFETIMES_MS] entries). */
private const val ONE_TIME_CHOICE = 4


/**
 * 2.0.4: the port agents on this phone use. The service listens on the first free port of the span starting there, the
 * built-in Tailscale node listens on it too, and agents already connected keep the old address until they copy the
 * connect message again.
 */
@Composable
internal fun PortDialog(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(ApiConfig.port.toString()) }
    val wanted = text.toIntOrNull()
    val problem = when {
        text.isEmpty() -> null
        wanted == null -> tr(S.api_config_port_out_of_range, 1024, ApiConfig.MAX_PORT)
        else -> ApiConfig.portProblem(wanted)
    }
    val canSave = wanted != null && problem == null
    GlassDialog(
        onDismissRequest = onDone,
        title = { DialogTitle(tr(S.connect_port_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ApiConfig.baseUrl, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                AvsField(
                    value = text,
                    onValueChange = { v -> text = v.filter { it.isDigit() }.take(5) },
                    placeholder = ApiConfig.DEFAULT_PORT.toString(),
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
                Text(problem ?: tr(S.connect_port_note, ApiConfig.PORT_SPAN), fontSize = 13.sp, lineHeight = 18.sp,
                    color = if (problem != null) Palette.stopped else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                if (wanted != ApiConfig.DEFAULT_PORT) LinkButton(onClick = { text = ApiConfig.DEFAULT_PORT.toString() }) {
                    Text(tr(S.connect_port_default, ApiConfig.DEFAULT_PORT))
                }
            }
        },
        confirmButton = {
            LinkButton(enabled = canSave, onClick = {
                val p = wanted ?: return@LinkButton
                if (p != ApiConfig.port) {
                    ApiConfig.setPort(p)
                    HostService.server?.changePort(p) ?: Tailnet.portChanged(ctx.applicationContext)
                }
                onDone()
            }) { Text(tr(S.connect_port_save)) }
        },
        dismissButton = { LinkButton(onClick = onDone) { Text(tr(S.app_picker_cancel)) } },
    )
}
