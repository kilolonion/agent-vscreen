package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.S
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.api.AgentGuide
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.tr
import java.text.SimpleDateFormat
import java.util.Date

// 1.2: what the user decides about agents, in the app: answer a confirmation, give each agent its own token and
// permission, see what was done (audit), and the safety settings of remote access.

@Composable
private fun Small(t: String) = Text(t, fontSize = 12.sp, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)

/**
 * 2.0.0-beta9 (feedback 5, 6): one row per token, composed lazily by [TokensPage]. What an agent may do is set on its
 * own page (tap the row); here: its level, when it was last used, remove.
 */
@Composable
internal fun TokenRow(t: Tokens.Token, fmt: SimpleDateFormat, open: () -> Unit, remove: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingsIconBadge(Icons.Outlined.Key)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(t.name, fontWeight = FontWeight.Medium, fontSize = 15.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                Small(levelLabel(t.level))
                if (t.custom.isNotEmpty() && t.level != com.kilon.agentvscreen.api.Policy.CUSTOM) {
                    StatusChip(tr(S.connect_changed), MiuixTheme.colorScheme.primary)
                }
                when {
                    t.revoked -> StatusChip(tr(S.security_revoked), Palette.stopped)
                    t.expired -> StatusChip(tr(S.security_expired), Palette.stopped)
                    t.isPending -> StatusChip(tr(S.security_pending), Palette.standby)
                    else -> StatusChip(tr(S.connect_ready), Palette.takeover)
                }
            }
            if (t.expiresAt > 0) Small(tr(S.security_expires, fmt.format(Date(t.expiresAt))))
            else Small(if (t.lastUsedAt > 0) tr(S.security_last_used, fmt.format(Date(t.lastUsedAt))) else tr(S.security_never_used))
            if (t.trusted) Small(tr(S.connect_payments_without_confirmation_until, fmt.format(Date(t.trustUntil))))
        }
        if (t.id != Tokens.MAIN) LinkButton(onClick = remove) { Text(tr(S.security_remove), color = MiuixTheme.colorScheme.error) }
    }
}

/** New token (an agent made by hand, outside the connect flow): name and level, confirmed with a fingerprint. */
@Composable
internal fun NewTokenDialog(base: String, copy: (String, String) -> Unit, close: () -> Unit) {
    val actx = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var name by remember { mutableStateOf("") }
    var level by remember { mutableStateOf(Tokens.FREE) }
    var made by remember { mutableStateOf<Pair<Tokens.Token, String>?>(null) }
    val m = made
    if (m == null) GlassDialog(onDismissRequest = close, title = { Text(tr(S.security_new_token)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AvsField(value = name, onValueChange = { name = it.take(24) }, placeholder = tr(S.security_who_it_is_for_e))
                Tokens.LEVELS.filter { it != com.kilon.agentvscreen.api.Policy.CUSTOM }.forEach { lv ->
                    SelectRow(
                        title = levelLabel(lv), selected = level == lv,
                        icon = levelIcon(lv), summary = levelHint(lv),
                        onClick = { level = lv },
                    )
                }
            }
        },
        confirmButton = { LinkButton(onClick = {
            val want = name.trim().ifEmpty { tr(S.security_new_agent) }
            val draft = Tokens.Token("new", want, "", Tokens.scopeOfLevel(level), System.currentTimeMillis(), level = level)
            val req = com.kilon.agentvscreen.host.StrongConfirm.createUiMultiRiskRequest(actx, listOf(com.kilon.agentvscreen.host.Risk.NEW_CLIENT), draft,
                tr(S.connect_connect, want, com.kilon.agentvscreen.api.Policy.levelTitle(level)), com.kilon.agentvscreen.api.Policy.levelHint(level),
                onApprove = {
                    val r = Tokens.createLevel(want, level)
                    com.kilon.agentvscreen.host.StrongConfirm.grantAgent(r.first.id)
                    Audit.security("token_created", "${r.first.name} ${r.first.level}")
                    made = r
                })
            StrongConfirmActivity.open(actx, req.id)
        }) { Text(tr(S.security_create)) } },
        dismissButton = { LinkButton(onClick = close) { Text(tr(S.app_picker_cancel)) } })
    else GlassDialog(onDismissRequest = close, title = { Text(tr(S.security_token, m.first.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Small(tr(S.security_the_token_is_shown_only))
                Text(m.second, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                PrimaryButton(onClick = { copy(tr(S.connect_setup_message), AgentGuide.onboard(base, m.second)) }, modifier = Modifier.fillMaxWidth()) { Text(tr(S.connect_copy_setup_message_shell)) }
                SoftButton(onClick = { copy(tr(S.connect_setup_message), AgentGuide.onboardMcp(base, m.second)) }, modifier = Modifier.fillMaxWidth()) { Text(tr(S.security_copy_setup_message_mcp)) }
                SoftButton(onClick = { copy(tr(S.connect_setup_message), AgentGuide.onboardHttp(base, m.second)) }, modifier = Modifier.fillMaxWidth()) { Text(tr(S.connect_copy_setup_message_http)) }
                SoftButton(onClick = { copy(tr(S.connect_token), m.second) }, modifier = Modifier.fillMaxWidth()) { Text(tr(S.security_copy_the_token_only)) }
            }
        },
        confirmButton = { LinkButton(onClick = close) { Text(tr(S.security_i_copied_it)) } })
}

/** Safety of access from other devices: signed requests only, the allowed devices, a self-hosted name suffix. */
@Composable
fun RemoteSafety() {
    var signed by remember { mutableStateOf(ApiConfig.remoteSigned) }
    var peers by remember { mutableStateOf(ApiConfig.tailnetPeers.joinToString(", ")) }
    var suffix by remember { mutableStateOf(ApiConfig.tailnetSuffix.orEmpty()) }
    var editPeers by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    val signedOnly = tr(S.security_signed_requests_only); val why = tr(S.security_requests_via_the_external_app)
    top.yukonga.miuix.kmp.preference.SwitchPreference(checked = signed, title = signedOnly, startAction = { SettingsIconBadge(Icons.Outlined.VerifiedUser) },
        endActions = { Help(signedOnly, why) },
        onCheckedChange = { signed = it; ApiConfig.remoteSigned = it; Audit.security("remote_signed", it.toString()) })
    val count = remember(peers) { ApiConfig.tailnetPeers.size }
    ArrowPreference(title = tr(S.security_only_these_devices),
        startAction = { SettingsIconBadge(Icons.Outlined.Devices) },
        endActions = { Value(if (count == 0) tr(S.security_every_device) else tr(S.security_device_count, count)) },
        onClick = { editPeers = !editPeers })
    if (editPeers) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AvsField(value = peers, onValueChange = {
            peers = it
            ApiConfig.tailnetPeers = it.split(',', '\n', ' ').map { p -> p.trim().lowercase() }.filter { p -> p.isNotEmpty() }.toSet()
        }, placeholder = tr(S.security_blank_every_device))
        Small(tr(S.security_device_names_logins_or_100))
    }
    ArrowPreference(title = tr(S.security_self_hosted_control_server_suffix),
        startAction = { SettingsIconBadge(Icons.Outlined.Dns) }, onClick = { advanced = !advanced })
    if (advanced) AvsField(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), value = suffix, onValueChange = { suffix = it; ApiConfig.tailnetSuffix = it },
        placeholder = tr(S.security_optional_e_g_tail_example))
}

