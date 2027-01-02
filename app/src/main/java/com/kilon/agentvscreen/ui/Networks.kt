package com.kilon.agentvscreen.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import top.yukonga.miuix.kmp.preference.SwitchPreference
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.core.Net
import com.kilon.agentvscreen.core.Nets
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.ServiceControl
import com.kilon.agentvscreen.host.Tailnet
import com.kilon.agentvscreen.host.Tailnet.Phase as TsPhase
import com.kilon.agentvscreen.host.label
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The private networks other devices can use, side by side: each has a page of its own. [nets]: the ways that belong to it (null: our own Tailscale node). */
internal enum class Network(val key: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val nets: Set<Net?>) {
    TAILSCALE("tailscale", Icons.Outlined.Hub, setOf(null, Net.TAILSCALE)),
    EASYTIER("easytier", Icons.Outlined.Lan, setOf(Net.EASYTIER)),
    LAN("lan", Icons.Outlined.Wifi, setOf(Net.LAN));

    val label: String get() = nets.firstNotNullOf { it }.label
}

/** What a row says about [n]: in a word, whether it can be used now. */
@Composable
internal fun networkState(n: Network, mode: Tailnet.Mode, nets: Set<Net>, found: List<RemoteWay>): Pair<String, Color> {
    val ctx = LocalContext.current
    Tailnet.status.collectAsState().value
    val builtin = n == Network.TAILSCALE && mode == Tailnet.Mode.BUILTIN
    return when {
        !builtin && n.nets.none { it != null && it in nets } -> tr(S.connect_off) to MiuixTheme.colorScheme.onSurfaceVariantActions
        builtin && Tailnet.phase(ctx).let { it == TsPhase.NEEDS_LOGIN || it == TsPhase.EXPIRED } -> tr(S.connect_sign_in) to Palette.standby
        builtin && Tailnet.phase(ctx) == TsPhase.STARTING -> tr(S.connect_starting) to Palette.standby
        builtin && Tailnet.phase(ctx) != TsPhase.CONNECTED || found.isEmpty() -> tr(S.connect_not_connected) to Palette.standby
        found.all { it.given } -> tr(S.connect_on) to Palette.takeover
        else -> tr(S.connect_connected_3) to Palette.takeover
    }
}

/** What a local address of this phone is for: each link is of use only to those who are on it. */
internal enum class LinkKind { WIFI, WIRED, USB, HOTSPOT }

/**
 * [served]: this phone hands the network out itself. Recent Android (seen on 17) lists its own hotspot beside the networks it joined, as Wi-Fi
 * too; before, a network it hands out was not listed at all ([listed] false).
 */
internal fun linkKind(iface: String, listed: Boolean, served: Boolean, wifi: Boolean): LinkKind = when {
    listOf("usb", "rndis", "ncm").any { iface.startsWith(it) } -> LinkKind.USB
    iface.startsWith("eth") -> LinkKind.WIRED
    listed && !served -> if (wifi) LinkKind.WIFI else LinkKind.WIRED
    else -> LinkKind.HOTSPOT
}

private fun linkKind(ctx: android.content.Context, l: com.kilon.agentvscreen.api.ApiServer.Listening): LinkKind {
    val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
    @Suppress("DEPRECATION")
    val caps = runCatching { cm.allNetworks.firstOrNull { n -> cm.getLinkProperties(n)?.linkAddresses.orEmpty().any { it.address.hostAddress == l.host } }?.let(cm::getNetworkCapabilities) }.getOrNull()
    return linkKind(l.iface, caps != null, caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK) == true,
        caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true)
}

private fun nameOf(k: LinkKind) = when (k) {
    LinkKind.WIFI -> "Wi-Fi"
    LinkKind.WIRED -> tr(S.reach_wired)
    LinkKind.USB -> tr(S.reach_usb)
    LinkKind.HOTSPOT -> tr(S.reach_hotspot)
}

/** A way an agent on another device can take: what it is called, the address it uses, and the network when this phone itself listens in it. */
internal class RemoteWay(val name: String, val base: String, val net: Net?, val given: Boolean = false)

/** The way the user chose, or the first while nothing is chosen. One that is gone is not replaced by another: the setup message would name an address nobody picked. */
internal fun chosenWay(ways: List<RemoteWay>, base: String?): RemoteWay? = if (base == null) ways.firstOrNull() else ways.firstOrNull { it.base == base }

/** The ways that have an address now. One the phone no longer has goes at once. One it still
 * has stays while nobody listens there for a moment (the service starts again), so what the user copies does not change back. */
@Composable
internal fun rememberRemoteWays(mode: Tailnet.Mode, nets: Set<Net>): List<RemoteWay> {
    val ctx = LocalContext.current
    val ts by Tailnet.status.collectAsState()
    var seen by remember { mutableStateOf<List<RemoteWay>>(emptyList()) }
    LaunchedEffect(nets) {
        while (true) {
            val (now, has) = withContext(Dispatchers.IO) {
                val has = Nets.links().filter { it.up }.flatMapTo(HashSet()) { l -> l.addresses.map { it.first.hostAddress.orEmpty() } }
                // Most devices are on the same Wi-Fi; the phone's own hotspot is for those that joined it.
                HostService.server?.listening().orEmpty().filter { it.given || it.host in has }.map { it to if (it.net == Net.LAN) linkKind(ctx, it) else null }
                    .sortedBy { (_, k) -> k?.ordinal ?: -1 }
                    .map { (l, k) -> RemoteWay(listOfNotNull(l.net.label, k?.let(::nameOf)).joinToString(" · "), l.url, l.net, l.given) } to has
            }
            seen = now + seen.filter { old -> old.net in nets && now.none { it.base == old.base } && (old.given || old.base.substringAfter("://").substringBeforeLast(':') in has) }
            delay(1_000)
        }
    }
    val builtin = ts.ip?.takeIf { ts.loggedIn && mode == Tailnet.Mode.BUILTIN }?.let { "http://$it:${ApiConfig.port}" }
    var last by remember(mode) { mutableStateOf<String?>(null) }
    if (builtin != null && builtin != last) last = builtin
    return listOfNotNull((builtin ?: last)?.let { RemoteWay("Tailscale", it, null) }) + seen.filter { it.net in nets }
}

/** 其他设备: the networks side by side, and what holds for all of them. */
@Composable
fun RemotePage() {
    val nav = LocalNav.current
    var mode by remember { mutableStateOf(ApiConfig.tailnetMode) }
    var nets by remember { mutableStateOf(ApiConfig.nets) }
    LaunchedEffect(Unit) { while (true) { mode = ApiConfig.tailnetMode; nets = ApiConfig.nets; delay(500) } }
    val ways = rememberRemoteWays(mode, nets)
    MiuixPage(tr(S.connect_other_devices)) {
        HoldServiceWhileShown("remote")
        Group(tr(S.connect_network)) {
            Network.entries.forEach { n ->
                val found = ways.filter { it.net in n.nets }
                val (state, color) = networkState(n, mode, nets, found)
                ArrowPreference(title = n.label, startAction = { SettingsIconBadge(n.icon) },
                    summary = found.joinToString("\n") { it.base.removePrefix("http://") }.ifEmpty { null },
                    endActions = { Value(state, color) }, onClick = { nav.go(Route.Networks(n.key)) })
            }
        }
        if (mode != Tailnet.Mode.OFF || nets.isNotEmpty()) Group(tr(S.connect_safety)) { RemoteSafety() }
    }
}

/** One network's own page. */
@Composable
internal fun NetworkPage(key: String) = when (Network.entries.firstOrNull { it.key == key } ?: Network.TAILSCALE) {
    Network.TAILSCALE -> TailscalePage()
    Network.EASYTIER -> OwnNetPage(Network.EASYTIER, Net.EASYTIER)
    Network.LAN -> OwnNetPage(Network.LAN, Net.LAN)
}

/** EasyTier or the local network: one switch, the addresses it gives, and what to know about it. */
@Composable
private fun OwnNetPage(n: Network, net: Net) {
    val host = LocalHost.current
    var nets by remember { mutableStateOf(ApiConfig.nets) }
    val nav = LocalNav.current
    val on = net in nets
    val found = rememberRemoteWays(Tailnet.Mode.OFF, nets).filter { it.net == net }
    MiuixPage(n.label) {
        HoldServiceWhileShown("remote")
        Group {
            SwitchPreference(checked = on, title = tr(S.connect_allow_connections), startAction = { SettingsIconBadge(n.icon) }, onCheckedChange = {
                ApiConfig.openNet(net, it)
                nets = ApiConfig.nets
                com.kilon.agentvscreen.host.Audit.security("net_${net.key}", it.toString())
                HostService.server?.start(ApiConfig.port)
            })
        }
        Footnote(tr(if (net == Net.LAN) S.connect_local_network_help else S.connect_easytier_help))
        if (on) Group(tr(S.connect_address)) {
            found.forEach { w ->
                BasicComponent(title = w.base, summary = w.name.substringAfter(" · ", "").ifEmpty { null }, startAction = { Box(Modifier.width(24.dp)) { Dot(if (w.given) Palette.standby else Palette.takeover, 8.dp) } },
                    endActions = { IconButton(onClick = { host.copy(tr(S.connect_address), w.base) }) { Icon(MiuixIcons.Copy, tr(S.connect_copy)) } })
            }
            if (found.isEmpty()) BasicComponent(title = tr(if (net == Net.LAN) S.connect_no_local_network_yet else S.connect_no_easytier_address_yet),
                startAction = { Box(Modifier.width(24.dp)) { Dot(Palette.standby, 8.dp) } })
        }
        Group {
            ArrowPreference(title = tr(S.public_guide_setup_guide), startAction = { SettingsIconBadge(Icons.AutoMirrored.Outlined.MenuBook) }, onClick = { nav.go(Route.NetworkGuide(n.key)) })
            if (net == Net.EASYTIER && found.none { !it.given }) ArrowPreference(title = tr(S.connect_easytier_beside_a_vpn),
                startAction = { SettingsIconBadge(Icons.Outlined.VpnLock) }, onClick = { nav.go(Route.NetworkGuide(n.key, besideVpn = true)) })
        }
    }
}

/** Tailscale: off, our own node, or the app on this phone, and what state it is in. */
@Composable
private fun TailscalePage() {
    val ctx = LocalContext.current
    val host = LocalHost.current
    val ts by Tailnet.status.collectAsState()
    var mode by remember { mutableStateOf(ApiConfig.tailnetMode) }
    var advanced by remember { mutableStateOf(false) }
    val remoteBase = rememberRemoteWays(mode, if (mode == Tailnet.Mode.SYSTEM) setOf(Net.TAILSCALE) else emptySet()).firstOrNull { it.net == Net.TAILSCALE }?.base
    fun switchTo(next: Tailnet.Mode) {
        if (mode == next) return
        mode = next
        ApiConfig.tailnetMode = next
        HostService.server?.start(ApiConfig.port)
        Tailnet.sync(ctx.applicationContext)
    }
    fun open(url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

    MiuixPage("Tailscale") {
        HoldServiceWhileShown("remote")
        Group {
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
