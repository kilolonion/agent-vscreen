package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.S
import androidx.compose.foundation.layout.fillMaxHeight

import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.Icon
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.DeviceThermostat
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Preview
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.automirrored.outlined.ViewSidebar
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.ui.graphics.vector.ImageVector
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import top.yukonga.miuix.kmp.basic.Card
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.host.CloseBehavior
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.ServiceControl
import com.kilon.agentvscreen.host.UpdateFile
import com.kilon.agentvscreen.host.Updates
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Show
import top.yukonga.miuix.kmp.icon.extended.Hide
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/*
 * 1.4.0-beta3 设置 (rainbow approved the prototype). beta2 was five groups of equal rows, so the two things people
 * come here for (who can reach the phone, how much an agent may do on its own) looked like any toggle. Now those two
 * are big cards at the top, drawn rather than listed; the screen's own switches follow as one group, and everything
 * rare (recognition, language, updates, the raw log, diagnostics) is gathered at the bottom under 关于与诊断.
 */

/** Selection changes only the badge colours, never the leading icon or text inset. */
@Composable
internal fun SettingsIconBadge(icon: ImageVector, selected: Boolean = false) {
    val c = MiuixTheme.colorScheme
    val bg by animateColorAsState(if (selected) c.primary else c.secondaryContainer, tween(180), label = "badgeBg")
    val tint by animateColorAsState(if (selected) c.onPrimary else c.primary, tween(180), label = "badgeIcon")
    Box(
        Modifier.padding(end = 12.dp).size(28.dp).clip(RoundedCornerShape(8.dp)).background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
    }
}

@Composable
fun SettingsTab(bottom: Dp) {
    val ctx = LocalContext.current
    val app = LocalApp.current
    val nav = LocalNav.current
    val host = LocalHost.current
    val scope = rememberCoroutineScope()
    val s by BackgroundOperation.state.collectAsState()
    val rules by com.kilon.agentvscreen.core.VScreenStore.rules.collectAsState()
    val closeSnap by CloseBehavior.snapshot.collectAsState()
    androidx.compose.runtime.LaunchedEffect(ctx) { CloseBehavior.load(ctx) }
    var eventDialog by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<Updates.Outcome?>(null) }

    MiuixPage(tr(S.app_settings), back = false, bottom = bottom) {
        SmallTitle(tr(S.settings_permissions))
        Card(Modifier.padding(horizontal = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            ArrowPreference(
                title = tr(S.settings_permission_levels),
                startAction = { SettingsIconBadge(Icons.Outlined.AdminPanelSettings) },
                onClick = { nav.go(Route.Security) },
            )
            ArrowPreference(
                title = tr(S.settings_app_rules),
                startAction = { SettingsIconBadge(Icons.Outlined.Apps) },
                endActions = { Value(if (rules.isEmpty()) tr(S.settings_none) else tr(S.settings_rule_count, rules.size)) },
                onClick = { nav.go(Route.Rules) },
            )
        }

        Group(tr(S.settings_background_screen)) {
            ArrowPreference(
                title = tr(S.settings_floating_window),
                startAction = { SettingsIconBadge(Icons.Outlined.PictureInPictureAlt) },
                endActions = { Value(if (s.showPreview) tr(S.connect_on) else tr(S.automation_off)) },
                onClick = { nav.go(Route.FloatingWindow) },
            )
            ArrowPreference(
                title = tr(S.settings_app_sound),
                startAction = { SettingsIconBadge(Icons.Outlined.VolumeUp) },
                endActions = { Value(if (com.kilon.agentvscreen.core.VScreenMute.enabled) tr(S.connect_on) else tr(S.automation_off)) },
                onClick = { nav.go(Route.Sound) },
            )
            val idleSave by com.kilon.agentvscreen.core.VScreenStore.idlePowerSave.collectAsState()
            SwitchPreference(
                checked = idleSave,
                onCheckedChange = { BackgroundOperation.setIdlePowerSave(it) },
                title = tr(S.settings_idle_power_saving),
                startAction = { SettingsIconBadge(Icons.Outlined.BatterySaver) },
            )
            val screenMode by com.kilon.agentvscreen.core.VScreenStore.phoneScreenMode.collectAsState()
            val sleepsWithPhone = BackgroundOperation.currentDisplay()?.let { !com.kilon.agentvscreen.core.VScreenAwake.canWakeAlone(it) } == true
            val inputBlocked = com.kilon.agentvscreen.core.InputReach.lastBlocked()
            val keepOnMayBlank = remember { com.kilon.agentvscreen.core.Vendor.keepOnMayBlankHere() }
            val modeItems = listOf(
                tr(S.settings_allow_sleep),
                tr(S.settings_keep_on_during_tasks) + if (sleepsWithPhone && !inputBlocked && !keepOnMayBlank) tr(S.settings_recommended) else "",
                tr(S.settings_wake_when_needed) + if (inputBlocked || keepOnMayBlank) tr(S.settings_recommended) else "",
            )
            val modeSummary = when {
                inputBlocked && screenMode != com.kilon.agentvscreen.core.VScreenStore.PhoneScreenMode.WAKE_WHEN_NEEDED ->
                    tr(S.settings_the_system_blocks_background_screen)
                keepOnMayBlank && screenMode == com.kilon.agentvscreen.core.VScreenStore.PhoneScreenMode.KEEP_ON ->
                    tr(S.settings_samsung_keep_on_may_turn)
                sleepsWithPhone && screenMode == com.kilon.agentvscreen.core.VScreenStore.PhoneScreenMode.ALLOW_SLEEP ->
                    tr(S.settings_the_background_screen_pauses_when)
                else -> null
            }
            OverlayDropdownPreference(
                items = modeItems,
                selectedIndex = screenMode.ordinal,
                title = tr(S.settings_when_screen_is_off),
                summary = modeSummary,
                startAction = { SettingsIconBadge(Icons.Outlined.ScreenLockPortrait) },
                onSelectedIndexChange = { i ->
                    com.kilon.agentvscreen.core.VScreenStore.setPhoneScreenMode(com.kilon.agentvscreen.core.VScreenStore.PhoneScreenMode.entries[i])
                    com.kilon.agentvscreen.core.VScreenAwake.syncScreenLock()
                },
            )
            val heatMode by com.kilon.agentvscreen.host.ThermalGuard.mode.collectAsState()
            ArrowPreference(
                title = tr(S.settings_thermal_protection),
                startAction = { SettingsIconBadge(Icons.Outlined.DeviceThermostat) },
                endActions = {
                    Value(
                        com.kilon.agentvscreen.host.ThermalGuard.modeName(heatMode),
                        if (heatMode == com.kilon.agentvscreen.host.HeatPolicy.Mode.OFF) Palette.stopped else MiuixTheme.colorScheme.onSurfaceVariantActions,
                    )
                },
                onClick = { nav.go(Route.Thermal) },
            )
            val opts = listOf(1, 3, 5, 10, 30)
            var quiet by remember { mutableIntStateOf(ApiConfig.quietMinutes) }
            OverlayDropdownPreference(
                items = opts.map { tr(S.settings_min, it) },
                selectedIndex = opts.indexOf(quiet).coerceAtLeast(0),
                title = tr(S.settings_turn_idle_timeout),
                startAction = { SettingsIconBadge(Icons.Outlined.Timer) },
                onSelectedIndexChange = { i -> ApiConfig.quietMinutes = opts[i]; quiet = opts[i] },
            )
        }

        Group(tr(S.settings_general)) {
            ArrowPreference(
                title = tr(S.settings_setup),
                startAction = { SettingsIconBadge(Icons.Outlined.CheckCircle) },
                endActions = {
                    Value(if (app.items.isEmpty()) "…" else if (app.allOk) tr(S.settings_ready) else tr(S.settings_left, app.left),
                        if (app.items.isNotEmpty() && !app.allOk) Palette.stopped else MiuixTheme.colorScheme.onSurfaceVariantActions)
                },
                onClick = { nav.go(Route.Setup) },
            )
            val pv by com.kilon.agentvscreen.host.Privileged.snapshot.collectAsState()
            val pvSummary = when (pv.state) {
                com.kilon.agentvscreen.host.ShizukuManager.State.READY -> null
                com.kilon.agentvscreen.host.ShizukuManager.State.NOT_RUNNING ->
                    if (com.kilon.agentvscreen.host.Privileged.isRootSleeping()) null else tr(S.public_guide_not_running)
                com.kilon.agentvscreen.host.ShizukuManager.State.NOT_INSTALLED ->
                    tr(if (pv.via == com.kilon.agentvscreen.host.Privileged.Via.ROOT) S.connection_status_privilege_failed else S.connection_status_provider_missing)
                com.kilon.agentvscreen.host.ShizukuManager.State.NEED_PERMISSION -> tr(S.connection_status_permission_missing)
            }
            OverlayDropdownPreference(
                items = listOf(tr(S.settings_shizuku_forks), "Root"),
                selectedIndex = pv.via.ordinal,
                title = tr(S.settings_permission_source),
                summary = pvSummary,
                startAction = { SettingsIconBadge(Icons.Outlined.Key) },
                onSelectedIndexChange = { i -> val v = com.kilon.agentvscreen.host.Privileged.Via.entries[i]
                    if (v != pv.via) scope.launch(Dispatchers.IO) { com.kilon.agentvscreen.host.Privileged.choose(ctx, v) } },
            )
            val a11yMode by com.kilon.agentvscreen.host.A11y.modeState.collectAsState()
            OverlayDropdownPreference(
                items = listOf(tr(S.settings_a11y_off), tr(S.settings_a11y_in_use), tr(S.settings_a11y_always)),
                selectedIndex = (a11yMode ?: com.kilon.agentvscreen.host.A11y.mode(ctx)).ordinal,
                title = tr(S.settings_a11y),
                startAction = { SettingsIconBadge(Icons.Outlined.AccessibilityNew) },
                onSelectedIndexChange = { i -> com.kilon.agentvscreen.host.A11y.choose(ctx, com.kilon.agentvscreen.host.A11y.Mode.entries[i]) },
            )
            ArrowPreference(
                title = LANGUAGE,
                startAction = { SettingsIconBadge(Icons.Outlined.Language) },
                endActions = { Value(I18n.choice.label.ifEmpty { tr(S.settings_system) }) },
                onClick = { nav.go(Route.Language) },
            )
            ArrowPreference(
                title = tr(S.settings_lifecycle_and_close),
                startAction = { SettingsIconBadge(Icons.Outlined.PowerSettingsNew) },
                endActions = {
                    if (closeSnap.excludeFromRecents) Value(tr(S.close_behavior_preview_hidden))
                },
                onClick = { nav.go(Route.Lifecycle) },
            )
            ArrowPreference(
                title = tr(S.storage_title),
                startAction = { SettingsIconBadge(Icons.Outlined.Storage) },
                onClick = { nav.go(Route.Storage) },
            )
        }

        Group(tr(S.settings_recognition_and_recording)) {
            SwitchPreference(
                checked = s.accurateOcr,
                onCheckedChange = { BackgroundOperation.setAccurateOcr(it) },
                title = tr(S.settings_accurate_text_recognition),
                startAction = { SettingsIconBadge(Icons.Outlined.DocumentScanner) },
            )
            val pace by com.kilon.agentvscreen.core.VScreenStore.readingPace.collectAsState()
            OverlayDropdownPreference(
                items = listOf(tr(S.settings_reading_auto), tr(S.settings_reading_often), tr(S.settings_reading_sparing)),
                selectedIndex = pace.ordinal,
                title = tr(S.settings_reading_pace),
                startAction = { SettingsIconBadge(Icons.Outlined.Speed) },
                onSelectedIndexChange = { i -> com.kilon.agentvscreen.core.VScreenStore.setReadingPace(com.kilon.agentvscreen.core.ReadingPace.Mode.entries[i]) },
            )
            DetectorPreference()
            SwitchPreference(
                checked = s.recording,
                onCheckedChange = { BackgroundOperation.setRecording(it) },
                title = tr(S.settings_background_recording),
                startAction = { SettingsIconBadge(Icons.Outlined.Videocam) },
            )
        }

        Group(tr(S.settings_experimental)) {
            val live by com.kilon.agentvscreen.live.LivePrefs.enabled.collectAsState()
            SwitchPreference(
                checked = live,
                onCheckedChange = { com.kilon.agentvscreen.live.LivePrefs.setEnabled(ctx, it) },
                title = remember { com.kilon.agentvscreen.live.LivePrefs.provider(ctx).title },
                startAction = { SettingsIconBadge(LiveIcon) },
            )
        }

        Group(tr(S.settings_updates)) {
            val newer by Updates.newer.collectAsState()
            val checking by Updates.checking.collectAsState()
            val loading = downloadState(newer?.let(UpdateFile::idOf))?.running == true
            ArrowPreference(
                title = tr(S.settings_check_for_updates),
                startAction = { SettingsIconBadge(Icons.Outlined.SystemUpdate) },
                endActions = {
                    Value(when { checking -> tr(S.settings_checking); newer != null -> tr(S.settings_new, newer!!.version); else -> BuildConfig.VERSION_NAME },
                        if (newer != null) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantActions)
                },
                onClick = {
                    // Also with a version found already: it may not be the newest any more.
                    if (loading) UpdateSheetHost.open.value = true
                    else if (!checking) scope.launch { update = withContext(Dispatchers.IO) { Updates.check(ctx) } }
                },
            )
            ArrowPreference(
                title = tr(S.settings_what_s_new),
                startAction = { SettingsIconBadge(Icons.Outlined.NewReleases) },
                endActions = { Value(BuildConfig.VERSION_NAME) },
                onClick = { ChangesSheetHost.show(com.kilon.agentvscreen.Changes.allUserReleases()) },
            )
            var channel by remember { mutableStateOf(Updates.channel(ctx)) }
            OverlayDropdownPreference(
                items = listOf(tr(S.settings_releases), tr(S.settings_betas_and_releases)),
                selectedIndex = channel.ordinal,
                title = tr(S.settings_update_channel),
                startAction = { SettingsIconBadge(Icons.Outlined.Tune) },
                onSelectedIndexChange = { i -> val c = Updates.Channel.entries[i]; if (c != channel) { channel = c; Updates.setChannel(ctx, c)
                    scope.launch { update = withContext(Dispatchers.IO) { Updates.check(ctx) } } } },
            )
        }

        Group(tr(S.settings_records_and_diagnostics)) {
            ArrowPreference(
                title = tr(S.settings_event_broadcast),
                startAction = { SettingsIconBadge(Icons.Outlined.Campaign) },
                endActions = { Value(ApiConfig.eventTarget ?: tr(S.settings_off)) },
                onClick = { eventDialog = true },
            )
            ArrowPreference(
                title = tr(S.kept_share_settings_title),
                startAction = { SettingsIconBadge(Icons.Outlined.Inventory2) },
                onClick = { nav.go(Route.KeptShare) },
            )
            ArrowPreference(
                title = tr(S.records_activity_log),
                startAction = { SettingsIconBadge(Icons.Outlined.Description) },
                onClick = { nav.go(Route.Log) },
            )
            ArrowPreference(
                title = tr(S.records_diagnostics_and_feedback),
                startAction = { SettingsIconBadge(Icons.Outlined.BugReport) },
                onClick = { nav.go(Route.Diag) },
            )
            ArrowPreference(
                title = tr(S.settings_help),
                startAction = { SettingsIconBadge(Icons.Outlined.HelpOutline) },
                onClick = { nav.go(Route.Help) },
            )
            ArrowPreference(
                title = tr(S.settings_about),
                startAction = { SettingsIconBadge(Icons.Outlined.Info) },
                endActions = { Value(BuildConfig.VERSION_NAME) },
                onClick = { runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(com.kilon.agentvscreen.host.Feedback.REPO)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } },
            )
        }
        Text("Agent-VScreen ${BuildConfig.VERSION_NAME}", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
    }

    if (eventDialog) {
        var target by remember { mutableStateOf(ApiConfig.eventTarget.orEmpty()) }
        GlassDialog(
            onDismissRequest = { eventDialog = false },
            title = { DialogTitle(tr(S.settings_event_broadcast)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(tr(S.settings_when_a_watch_sees_its),
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    AvsField(value = target, onValueChange = { target = it.trim() }, placeholder = tr(S.settings_package))
                }
            },
            confirmButton = { LinkButton(onClick = { ApiConfig.eventTarget = target.ifEmpty { null }; eventDialog = false; app.bump() }) { Text(tr(S.automation_save)) } },
            dismissButton = { LinkButton(onClick = { eventDialog = false }) { Text(tr(S.app_picker_cancel)) } },
        )
    }
    update?.let { u -> UpdateDialog(u) { update = null } }
}

/** What a check found: the new version with its notes and a download, already the newest, or why it failed. */
/** A level to choose: lit and ringed when chosen. */
@Composable
private fun LevelCard(title: String, sub: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = MiuixTheme.colorScheme
    val bg by animateColorAsState(if (on) c.primary.copy(alpha = 0.14f) else c.surfaceContainerHigh, tween(240), label = "lvl")
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(bg)
        .border(1.5.dp, if (on) c.primary else Color.Transparent, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (on) c.primary else c.onSurface)
        Text(sub, fontSize = 12.5.sp, lineHeight = 17.sp, color = c.onSurfaceVariantSummary)
    }
}

@Composable
private fun UpdateDialog(u: Updates.Outcome, close: () -> Unit) {
    val ctx = LocalContext.current
    fun view(url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }; close() }
    when (u) {
        is Updates.Outcome.Newer -> LaunchedEffect(u) { UpdateSheetHost.open.value = true; close() }
        is Updates.Outcome.Latest -> GlassDialog(
            onDismissRequest = close,
            title = { DialogTitle(tr(S.settings_up_to_date)) },
            text = { Text(tr(S.settings_current_version, BuildConfig.VERSION_NAME) + (u.newest?.let { tr(S.settings_the_newest_release_on_github, it) } ?: "")) },
            confirmButton = { LinkButton(onClick = close) { Text(tr(S.settings_ok)) } },
        )
        is Updates.Outcome.Failed -> GlassDialog(
            onDismissRequest = close,
            title = { DialogTitle(tr(S.settings_check_failed)) },
            text = { Text(u.why) },
            confirmButton = { LinkButton(onClick = { view(Updates.PAGE) }) { Text(tr(S.settings_open_releases)) } },
            dismissButton = { LinkButton(onClick = close) { Text(tr(S.ask_activity_close)) } },
        )
    }
}

/** Per-app limits: blocked, read-only, ask every time. */
@Composable
fun RulesPage() {
    MiuixPage(tr(S.settings_app_rules), actions = { Help(tr(S.settings_app_rules), H.rules) }) {
        Group { VScreenAppRules() }
    }
}

/**
 * The main token (show, copy, renew) and one token per agent. 2.0.0-beta9 (feedback 5, 6): a lazy list (hundreds of
 * tokens cost what a dozen did), and one action that removes every token no request ever used.
 */
@Composable
fun TokensPage() {
    val host = LocalHost.current
    val nav = LocalNav.current
    val actx = LocalContext.current.applicationContext
    var token by remember { mutableStateOf(ApiConfig.token) }
    var show by remember { mutableStateOf(false) }
    var askRenew by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var askUnused by remember { mutableStateOf<List<Tokens.Token>?>(null) }
    var askRemove by remember { mutableStateOf<Tokens.Token?>(null) }
    val list by Tokens.list.collectAsState()
    val agents by com.kilon.agentvscreen.api.AgentLedger.agents.collectAsState()
    val others = remember(list) { list.filter { it.id != Tokens.MAIN }.sortedByDescending { maxOf(it.lastUsedAt, it.createdAt) } }
    val tokenFold = rememberFold(4)
    val unused = remember(list, agents) { Tokens.neverUsed { id -> agents[id]?.used == true } }
    val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT) }
    MiuixLazyPage(tr(S.connect_tokens), actions = {
        LinkButton(onClick = { adding = true }, modifier = Modifier.padding(end = 12.dp)) { Text(tr(S.settings_new_2)) }
    }) {
        item(key = "main") {
            Group(tr(S.settings_main_token)) {
                BasicComponent(
                    title = if (show) token else "•".repeat(12) + token.takeLast(4),
                    startAction = { SettingsIconBadge(Icons.Outlined.Key) },
                    summary = tr(S.settings_only_for_agents_you_trust),
                    endActions = {
                        IconButton(onClick = { show = !show }) { Icon(if (show) MiuixIcons.Hide else MiuixIcons.Show, tr(S.settings_show_token)) }
                        IconButton(onClick = { host.copy(tr(S.connect_token), token, sensitive = true) }) { Icon(MiuixIcons.Copy, tr(S.settings_copy_token)) }
                        IconButton(onClick = { askRenew = true }) { Icon(MiuixIcons.Refresh, tr(S.settings_regenerate_token)) }
                    },
                )
            }
        }
        if (unused.isNotEmpty()) item(key = "unused") {
            Group {
                BasicComponent(title = tr(S.settings_remove_never_used_tokens, unused.size),
                    startAction = { SettingsIconBadge(Icons.Outlined.DeleteSweep) },
                    onClick = { askUnused = unused })
            }
        }
        cardItems(tr(S.settings_one_token_per_agent, others.size), others, key = { it.id }, fold = tokenFold) { t ->
            TokenRow(t, fmt, open = { nav.go(Route.Agent(t.id)) }, remove = { askRemove = t })
        }
    }
    if (adding) NewTokenDialog(ApiConfig.baseUrl, { l, t -> host.copy(l, t, sensitive = true) }) { adding = false }
    askUnused?.let { drop ->
        GlassDialog(
            onDismissRequest = { askUnused = null },
            title = { DialogTitle(tr(S.settings_remove_never_used_tokens_2, drop.size)) },
            text = { Text(tr(S.settings_these_tokens_were_never_used)) },
            confirmButton = { LinkButton(onClick = {
                val ids = drop.map { it.id }.toSet()
                Thread { com.kilon.agentvscreen.api.Agents.forgetMany(ids) }.start()
                Audit.security("token_cleanup", "removed ${ids.size} never-used tokens by hand")
                host.say(tr(S.settings_removed, ids.size))
                askUnused = null
            }) { Text(tr(S.security_remove), color = Palette.stopped) } },
            dismissButton = { LinkButton(onClick = { askUnused = null }) { Text(tr(S.app_picker_cancel)) } },
        )
    }
    askRemove?.let { t ->
        GlassDialog(
            onDismissRequest = { askRemove = null },
            title = { DialogTitle(tr(S.settings_remove, t.name)) },
            text = { Text(tr(S.settings_the_agent_s_token_stops)) },
            confirmButton = { LinkButton(onClick = {
                val id = t.id
                Thread { com.kilon.agentvscreen.api.Agents.forget(actx, id) }.start()
                Audit.security("revoke", t.name)
                askRemove = null
            }) { Text(tr(S.security_remove), color = Palette.stopped) } },
            dismissButton = { LinkButton(onClick = { askRemove = null }) { Text(tr(S.app_picker_cancel)) } },
        )
    }
    if (askRenew) GlassDialog(
        onDismissRequest = { askRenew = false },
        title = { DialogTitle(tr(S.settings_regenerate_the_main_token)) },
        text = { Text(tr(S.settings_the_old_token_stops_working)) },
        confirmButton = { LinkButton(onClick = { ApiConfig.resetToken(); token = ApiConfig.token; askRenew = false; host.say(tr(S.settings_token_regenerated)) }) { Text(tr(S.connect_regenerate)) } },
        dismissButton = { LinkButton(onClick = { askRenew = false }) { Text(tr(S.app_picker_cancel)) } },
    )
}

private data class HelpBlock(val heading: String?, val body: String)

private data class HelpEntry(
    val icon: ImageVector,
    val title: String,
    val blocks: List<HelpBlock>,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

/**
 * Action-first native Miuix Help hub:
 * Let the layout do the explaining — quick-action tiles + 4 categorized topic lists with zero subtitle clutter;
 * tapping any topic opens a structured Miuix bottom sheet with direct navigation to the matching setting.
 */
@Composable
fun HelpPage() {
    val nav = LocalNav.current
    val c = MiuixTheme.colorScheme
    var active by remember { mutableStateOf<HelpEntry?>(null) }

    val runConnect = listOf(
        HelpEntry(
            Icons.Outlined.PowerSettingsNew,
            tr(S.help_topic_modes_and_close),
            listOf(HelpBlock(tr(S.settings_always_running_on_demand_and), ServiceControl.help())),
            tr(S.help_action_open_settings),
        ) { nav.go(Route.Lifecycle) },
        HelpEntry(
            Icons.Outlined.Hub,
            tr(S.help_topic_connect_and_remote),
            listOf(
                HelpBlock(tr(S.connect_where_the_agent_runs), H.where),
                HelpBlock(tr(S.settings_how_it_connects), H.how),
            ),
            tr(S.help_action_open_connect),
        ) { nav.tab(TAB_CONNECT) },
        HelpEntry(
            Icons.Outlined.Key,
            tr(S.connect_tokens),
            listOf(
                HelpBlock(null, H.token),
                HelpBlock(null, H.tokens),
            ),
            tr(S.help_action_manage_tokens),
        ) { nav.go(Route.Tokens) },
    )
    val security = listOf(
        HelpEntry(
            Icons.Outlined.AdminPanelSettings,
            tr(S.settings_confirmations),
            listOf(HelpBlock(null, H.autonomy)),
            tr(S.help_action_view_permissions),
        ) { nav.go(Route.Security) },
        HelpEntry(
            Icons.Outlined.Apps,
            tr(S.settings_app_rules),
            listOf(HelpBlock(null, H.rules)),
            tr(S.help_action_manage_rules),
        ) { nav.go(Route.Rules) },
    )
    val screenPower = listOf(
        HelpEntry(
            Icons.Outlined.PictureInPictureAlt,
            tr(S.help_topic_window_and_sound),
            listOf(
                HelpBlock(tr(S.settings_floating_window), H.window),
                HelpBlock(tr(S.settings_mute_the_screen), H.mute),
            ),
            tr(S.help_action_open_settings),
        ) { nav.go(Route.FloatingWindow) },
        HelpEntry(
            Icons.Outlined.DeviceThermostat,
            tr(S.help_topic_power_and_thermal),
            listOf(
                HelpBlock(tr(S.settings_idle_power_saving), H.idle),
                HelpBlock(tr(S.settings_when_screen_is_off), H.keepOn),
                HelpBlock(tr(S.settings_thermal_protection), H.thermal),
                HelpBlock(tr(S.settings_turn_idle_timeout), H.turn),
            ),
            tr(S.settings_thermal_protection),
        ) { nav.go(Route.Thermal) },
    )
    val autoDiag = listOf(
        HelpEntry(
            Icons.Outlined.Timer,
            tr(S.help_topic_routines_and_schedules),
            listOf(
                HelpBlock(tr(S.records_routines), H.lessons),
                HelpBlock(tr(S.records_schedules), H.schedule),
            ),
            tr(S.help_action_open_records),
        ) { nav.tab(TAB_RECORDS) },
        HelpEntry(
            Icons.Outlined.Description,
            tr(S.help_topic_logs_and_diag),
            listOf(
                HelpBlock(tr(S.records_activity_log), H.audit),
                HelpBlock(tr(S.settings_event_broadcast), H.events),
                HelpBlock(tr(S.settings_setup), H.setup),
                HelpBlock(tr(S.settings_diagnostics), H.diag),
            ),
            tr(S.records_diagnostics_and_feedback),
        ) { nav.go(Route.Diag) },
    )

    MiuixPage(tr(S.settings_help)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Edge.card, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf(
                Triple(Icons.Outlined.CheckCircle, tr(S.settings_setup)) { nav.go(Route.Setup) },
                Triple(Icons.Outlined.Key, tr(S.app_connect)) { nav.go(Route.NewAgent) },
                Triple(Icons.Outlined.BugReport, tr(S.records_report_a_problem)) { nav.go(Route.Feedback) },
            ).forEach { (icon, label, go) ->
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.surfaceContainer)
                        .clickable(onClick = go)
                        .padding(vertical = 14.dp, horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SettingsIconBadge(icon)
                    Text(
                        label,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = c.onSurface,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
        }

        listOf(
            tr(S.help_group_run_connect) to runConnect,
            tr(S.help_group_security) to security,
            tr(S.help_group_screen_power) to screenPower,
            tr(S.help_group_auto_diag) to autoDiag,
        ).forEach { (groupTitle, items) ->
            Group(groupTitle) {
                items.forEach { item ->
                    ArrowPreference(
                        title = item.title,
                        startAction = { SettingsIconBadge(item.icon) },
                        onClick = { active = item },
                    )
                }
            }
        }
    }

    val entry = active
    OverlayBottomSheet(
        show = entry != null,
        title = entry?.title ?: "",
        onDismissRequest = { active = null },
    ) {
        if (entry != null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        entry.blocks.forEach { b ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (b.heading != null) {
                                    Text(b.heading, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = c.primary)
                                }
                                Text(b.body, fontSize = 14.sp, lineHeight = 22.sp, color = c.onSurface)
                            }
                        }
                    }
                }
                val label = entry.actionLabel
                val go = entry.onAction
                if (label != null && go != null) {
                    SoftButton(
                        onClick = { active = null; go() },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 20.dp),
                    ) {
                        Text(label, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Spacer(Modifier.height(20.dp))
                }
            }
        }
    }
}

/** A grey note under a group. */
@Composable
fun Footnote(t: String) = Text(t, fontSize = 12.sp, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp))

/** The long words. 1.4: all of them on the Help page (and nowhere else), one paragraph per setting. */
internal object H {
    val where get() = tr(S.settings_agents_on_this_phone_termux, ApiConfig.port)
    val how get() = tr(S.settings_shell_agents_with_a_terminal)
    val token get() = tr(S.settings_a_token_is_an_agent)
    val autonomy get() = tr(S.settings_confirmations_come_in_two_strengths)
    val rules get() = tr(S.settings_blocked_the_ai_cannot_open)
    val tokens get() = tr(S.settings_each_agent_uses_its_own)
    val window get() = tr(S.settings_shown_above_all_apps_while)
    val idle get() = tr(S.settings_pauses_background_screen_rendering_after)
    val keepOn get() = tr(S.settings_controls_main_screen_wake_and)
    val thermal get() = tr(S.settings_thermal_protection_works_in_three)
    val mute get() = tr(S.settings_apps_on_the_background_screen)
    val turn get() = tr(S.settings_a_turn_ends_when_the)
    val lessons get() = tr(S.settings_a_routine_is_a_procedure)
    val schedule get() = tr(S.settings_an_agent_whose_timed_task)
    val audit get() = tr(S.settings_records_each_command_s_source)
    val events get() = tr(S.settings_events_from_watches_are_queued)
    val privilege get() = tr(S.settings_agent_vscreen_needs_shell_level)
    val setup get() = tr(S.settings_uses_only_shizuku_or_root)
    val diag get() = tr(S.settings_collects_version_setup_state_and)
}

/**
 * 2.0.0-beta8 (feedback 2, rainbow 00:52): the levels side by side, one row per class of action, as a table the user
 * reads once. Each agent picks a level (or its own table) on its own page; nothing here is a setting.
 */
@Composable
fun SecurityPage() {
    val c = MiuixTheme.colorScheme
    val levels = Tokens.LEVELS.filter { it != com.kilon.agentvscreen.api.Policy.CUSTOM }
    var confirmations by remember { mutableStateOf(false) }
    MiuixPage(title = tr(S.settings_permission_levels)) {
        Card(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Spacer(Modifier.weight(1.4f))
                levels.forEach { lv -> Text(com.kilon.agentvscreen.api.Policy.levelTitle(lv), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
            com.kilon.agentvscreen.api.Policy.ROWS.forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(row.title, fontSize = 13.sp, modifier = Modifier.weight(1.4f))
                    levels.forEach { lv ->
                        val a = com.kilon.agentvscreen.api.Policy.PRESETS.getValue(lv).getValue(row.key)
                        val tint = when (a) { com.kilon.agentvscreen.api.Policy.Act.ALLOW -> Palette.takeover; com.kilon.agentvscreen.api.Policy.Act.ASK -> c.primary; else -> c.onSurfaceVariantSummary }
                        Text(a.title, fontSize = 12.sp, color = tint, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
        Group {
            ArrowPreference(title = tr(S.settings_confirmations), startAction = { SettingsIconBadge(Icons.Outlined.Shield) },
                onClick = { confirmations = true })
        }
    }
    OverlayBottomSheet(show = confirmations, title = tr(S.settings_confirmations), onDismissRequest = { confirmations = false }) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Note(tr(S.settings_pick_a_level_for_each))
            Text(H.autonomy, fontSize = 14.sp, lineHeight = 22.sp)
        }
    }
}

/** 2.0.0-beta8 (K.5): Settings › Floating window — main toggle + mini-window behavior switches with "?" help. */
@Composable
fun FloatingWindowPage() {
    val nav = LocalNav.current
    val s by BackgroundOperation.state.collectAsState()
    val closeSnap by com.kilon.agentvscreen.host.CloseBehavior.snapshot.collectAsState()
    var help by remember { mutableStateOf(false) }

    MiuixPage(
        title = tr(S.settings_floating_window),
        actions = {
            LinkButton(onClick = { help = true }) { Text("?") }
        },
    ) {
        Group {
            SwitchPreference(
                checked = s.showPreview,
                onCheckedChange = { BackgroundOperation.setShowPreview(it); if (it) Overlay.refresh() },
                title = tr(S.settings_show_floating_window),
                startAction = { SettingsIconBadge(Icons.Outlined.PictureInPictureAlt) },
            )
            OverlayDropdownPreference(
                items = listOf(tr(S.settings_opens_as_mini), tr(S.settings_opens_as_tab), tr(S.settings_opens_as_last)),
                selectedIndex = s.windowOpensAs.ordinal,
                title = tr(S.settings_opens_as),
                startAction = { SettingsIconBadge(Icons.AutoMirrored.Outlined.ViewSidebar) },
                onSelectedIndexChange = { BackgroundOperation.setWindowOpensAs(BackgroundOperation.WindowForm.entries[it]) },
            )
            SwitchPreference(
                checked = s.miniShowControls,
                onCheckedChange = { BackgroundOperation.setMiniShowControls(it) },
                title = tr(S.settings_show_buttons_on_mini_window),
                startAction = { SettingsIconBadge(Icons.Outlined.TouchApp) },
            )
            SwitchPreference(
                checked = s.miniTapToExpand,
                onCheckedChange = { BackgroundOperation.setMiniTapToExpand(it) },
                title = tr(S.settings_tap_mini_window_to_expand),
                startAction = { SettingsIconBadge(Icons.Outlined.OpenInFull) },
            )
            ArrowPreference(
                title = tr(S.close_behavior_window_title),
                startAction = { SettingsIconBadge(Icons.Outlined.Close) },
                endActions = { Value(CloseBehavior.windowShortLabel(closeSnap.window)) },
                onClick = { nav.go(Route.Lifecycle) },
            )
        }
    }

    if (help) {
        GlassDialog(
            onDismissRequest = { help = false },
            title = { DialogTitle(tr(S.settings_about_floating_window)) },
            text = {
                Text(
                    tr(S.settings_how_it_opens_each_new),
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
            },
            confirmButton = { LinkButton(onClick = { help = false }) { Text(tr(S.connect_done)) } },
        )
    }
}

private data class CloseOption(
    val icon: ImageVector,
    val title: String,
    val sub: String,
    val selected: Boolean,
    val danger: Boolean = false,
    val onSelect: () -> Unit,
)

@Composable
private fun CloseChoiceSheet(
    show: Boolean,
    title: String,
    options: List<CloseOption>,
    onDismiss: () -> Unit,
) {
    OverlayBottomSheet(show = show, title = title, onDismissRequest = onDismiss) {
        val c = MiuixTheme.colorScheme
        Column(Modifier.padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            options.forEach { opt ->
                val tint = if (opt.danger) Palette.stopped else c.primary
                Row(
                    Modifier
                        .padding(horizontal = 12.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (opt.selected) tint.copy(alpha = 0.12f) else c.surfaceContainer)
                        .border(1.5.dp, if (opt.selected) tint else Color.Transparent, RoundedCornerShape(16.dp))
                        .clickable { opt.onSelect(); onDismiss() }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SettingsIconBadge(opt.icon)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(opt.title, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = if (opt.selected) tint else c.onSurface)
                        Text(opt.sub, fontSize = 12.5.sp, lineHeight = 17.sp, color = c.onSurfaceVariantSummary)
                    }
                    if (opt.selected) {
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Filled.Check, null, tint = tint, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/**
 * Settings › Lifecycle & close behavior:
 * Clean spatial-icon rows + progressive-disclosure Miuix bottom sheets (zero text walls, zero wrapping dropdowns).
 */
@Composable
fun LifecyclePage() {
    val ctx = LocalContext.current
    val snap by CloseBehavior.snapshot.collectAsState()
    val svcMode by ServiceControl.state.collectAsState()
    androidx.compose.runtime.LaunchedEffect(ctx) {
        CloseBehavior.load(ctx)
        ServiceControl.now(ctx)
    }

    var sheet by remember { mutableStateOf<String?>(null) }

    MiuixPage(title = tr(S.settings_lifecycle_and_close)) {
        Group(tr(S.close_behavior_section_recents)) {
            SwitchPreference(
                checked = snap.excludeFromRecents,
                onCheckedChange = { CloseBehavior.setExcludeFromRecents(ctx, it) },
                title = tr(S.close_behavior_exclude_recents_title),
                startAction = { SettingsIconBadge(Icons.Outlined.VisibilityOff) },
            )
            ArrowPreference(
                title = tr(S.close_behavior_recents_title),
                startAction = { SettingsIconBadge(Icons.Outlined.ViewCarousel) },
                endActions = {
                    Value(
                        if (snap.excludeFromRecents) tr(S.close_behavior_preview_hidden)
                        else CloseBehavior.recentsShortLabel(snap.recents),
                    )
                },
                onClick = { sheet = "recents" },
            )
        }

        Group(tr(S.close_behavior_section_actions)) {
            ArrowPreference(
                title = tr(S.close_behavior_note_title),
                startAction = { SettingsIconBadge(Icons.Outlined.NotificationsActive) },
                endActions = { Value(CloseBehavior.notificationShortLabel(snap.notification)) },
                onClick = { sheet = "notification" },
            )
            ArrowPreference(
                title = tr(S.close_behavior_window_title),
                startAction = { SettingsIconBadge(Icons.Outlined.PictureInPictureAlt) },
                endActions = { Value(CloseBehavior.windowShortLabel(snap.window)) },
                onClick = { sheet = "window" },
            )
        }

        Group(tr(S.close_behavior_section_ondemand_wake)) {
            SwitchPreference(
                checked = snap.onDemandKeepTailnet,
                onCheckedChange = { CloseBehavior.setOnDemandKeepTailnet(ctx, it) },
                title = tr(S.close_behavior_ondemand_tailnet_title),
                startAction = { SettingsIconBadge(Icons.Outlined.Hub) },
            )
            SwitchPreference(
                checked = snap.onDemandKeepPublicMcp,
                onCheckedChange = { CloseBehavior.setOnDemandKeepPublicMcp(ctx, it) },
                title = tr(S.close_behavior_ondemand_public_title),
                startAction = { SettingsIconBadge(Icons.Outlined.Public) },
            )
        }
        if (snap.onDemandKeepTailnet || snap.onDemandKeepPublicMcp) {
            Row(Modifier.padding(horizontal = Edge.text), verticalAlignment = Alignment.CenterVertically) {
                Note(tr(S.close_behavior_ondemand_gate_security_note), modifier = Modifier.weight(1f))
                Help(tr(S.close_behavior_section_ondemand_wake), tr(S.close_behavior_ondemand_gate_details))
            }
        }

        var preview by remember { mutableStateOf(false) }
        Group {
            BasicComponent(title = tr(S.close_behavior_section_preview, ServiceControl.title(ctx)),
                startAction = { SettingsIconBadge(Icons.Outlined.Preview) },
                endActions = { Value(tr(if (preview) S.connect_hide else S.connect_show)) }, onClick = { preview = !preview })
            if (!preview) return@Group
            BasicComponent(
                title = tr(S.close_behavior_recents_title),
                endActions = {
                    Value(
                        if (snap.excludeFromRecents) tr(S.close_behavior_preview_hidden)
                        else CloseBehavior.verbShortLabel(CloseBehavior.resolveRecents(svcMode, snap.recents)),
                    )
                },
            )
            BasicComponent(
                title = tr(S.close_behavior_note_title),
                endActions = { Value(CloseBehavior.verbShortLabel(CloseBehavior.resolveNotification(svcMode, snap.notification))) },
            )
            BasicComponent(
                title = tr(S.close_behavior_window_title),
                endActions = { Value(CloseBehavior.verbShortLabel(CloseBehavior.resolveWindow(snap.window))) },
            )
        }
    }

    CloseChoiceSheet(
        show = sheet == "recents",
        title = tr(S.close_behavior_recents_title),
        options = listOf(
            CloseOption(
                Icons.Outlined.AutoFixHigh,
                tr(S.close_behavior_recents_auto),
                tr(S.close_behavior_recents_opt_auto_sub),
                snap.recents == CloseBehavior.RecentsClose.AUTO,
            ) { CloseBehavior.setRecentsClose(ctx, CloseBehavior.RecentsClose.AUTO) },
            CloseOption(
                Icons.Outlined.PlayCircle,
                tr(S.close_behavior_short_keep),
                tr(S.close_behavior_recents_opt_keep_sub),
                snap.recents == CloseBehavior.RecentsClose.KEEP_RUNNING,
            ) { CloseBehavior.setRecentsClose(ctx, CloseBehavior.RecentsClose.KEEP_RUNNING) },
            CloseOption(
                Icons.Outlined.Bedtime,
                tr(S.close_behavior_short_end_run),
                tr(S.close_behavior_opt_end_run_sub),
                snap.recents == CloseBehavior.RecentsClose.END_RUN,
            ) { CloseBehavior.setRecentsClose(ctx, CloseBehavior.RecentsClose.END_RUN) },
            CloseOption(
                Icons.Outlined.Block,
                tr(S.close_behavior_short_shutdown),
                tr(S.close_behavior_opt_shutdown_sub),
                snap.recents == CloseBehavior.RecentsClose.SHUTDOWN,
                danger = true,
            ) { CloseBehavior.setRecentsClose(ctx, CloseBehavior.RecentsClose.SHUTDOWN) },
        ),
        onDismiss = { sheet = null },
    )

    CloseChoiceSheet(
        show = sheet == "notification",
        title = tr(S.close_behavior_note_title),
        options = listOf(
            CloseOption(
                Icons.Outlined.AutoFixHigh,
                tr(S.close_behavior_note_auto),
                tr(S.close_behavior_note_opt_auto_sub),
                snap.notification == CloseBehavior.NotificationClose.AUTO,
            ) { CloseBehavior.setNotificationClose(ctx, CloseBehavior.NotificationClose.AUTO) },
            CloseOption(
                Icons.Outlined.Close,
                tr(S.close_behavior_short_end_run),
                tr(S.close_behavior_opt_end_run_sub),
                snap.notification == CloseBehavior.NotificationClose.END_RUN,
            ) { CloseBehavior.setNotificationClose(ctx, CloseBehavior.NotificationClose.END_RUN) },
            CloseOption(
                Icons.Outlined.Bedtime,
                tr(S.close_behavior_short_sleep),
                tr(S.close_behavior_opt_sleep_sub),
                snap.notification == CloseBehavior.NotificationClose.SLEEP_ON_DEMAND,
            ) { CloseBehavior.setNotificationClose(ctx, CloseBehavior.NotificationClose.SLEEP_ON_DEMAND) },
            CloseOption(
                Icons.Outlined.Block,
                tr(S.close_behavior_short_shutdown),
                tr(S.close_behavior_opt_shutdown_sub),
                snap.notification == CloseBehavior.NotificationClose.SHUTDOWN,
                danger = true,
            ) { CloseBehavior.setNotificationClose(ctx, CloseBehavior.NotificationClose.SHUTDOWN) },
        ),
        onDismiss = { sheet = null },
    )

    CloseChoiceSheet(
        show = sheet == "window",
        title = tr(S.close_behavior_window_title),
        options = listOf(
            CloseOption(
                Icons.Outlined.Bedtime,
                tr(S.close_behavior_window_opt_end_run),
                tr(S.close_behavior_window_opt_end_run_sub),
                snap.window == CloseBehavior.WindowClose.END_RUN,
            ) { CloseBehavior.setWindowClose(ctx, CloseBehavior.WindowClose.END_RUN) },
            CloseOption(
                Icons.Outlined.VisibilityOff,
                tr(S.close_behavior_short_hide),
                tr(S.close_behavior_window_opt_hide_sub),
                snap.window == CloseBehavior.WindowClose.HIDE_WINDOW,
            ) { CloseBehavior.setWindowClose(ctx, CloseBehavior.WindowClose.HIDE_WINDOW) },
            CloseOption(
                Icons.Outlined.Block,
                tr(S.close_behavior_short_shutdown),
                tr(S.close_behavior_opt_shutdown_sub),
                snap.window == CloseBehavior.WindowClose.SHUTDOWN,
                danger = true,
            ) { CloseBehavior.setWindowClose(ctx, CloseBehavior.WindowClose.SHUTDOWN) },
        ),
        onDismiss = { sheet = null },
    )
}

/** Settings › Thermal protection — live readings/phase and the protection level (Off asks for confirmation). */
@Composable
fun ThermalPage() {
    val heatMode by com.kilon.agentvscreen.host.ThermalGuard.mode.collectAsState()
    var snap by remember { mutableStateOf(com.kilon.agentvscreen.host.ThermalGuard.snapshot()) }
    var confirmOff by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(heatMode) {
        while (true) {
            try {
                snap = withContext(Dispatchers.IO) { com.kilon.agentvscreen.host.ThermalGuard.snapshot() }
                kotlinx.coroutines.delay(2_000L)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                kotlinx.coroutines.delay(2_000L)
            }
        }
    }

    val tempText = snap.tempTenths?.let { String.format(java.util.Locale.ROOT, "%.1f°C", it / 10.0) } ?: tr(S.settings_unknown)
    val statusText = com.kilon.agentvscreen.host.ThermalGuard.thermalStatusName(snap.status)
    val phaseText = when (snap.phase) {
        com.kilon.agentvscreen.host.HeatPolicy.Phase.NORMAL -> tr(S.settings_normal)
        com.kilon.agentvscreen.host.HeatPolicy.Phase.LOCKED_HOT -> tr(S.settings_locked_hot)
        com.kilon.agentvscreen.host.HeatPolicy.Phase.COOLING -> tr(S.settings_cooling)
        com.kilon.agentvscreen.host.HeatPolicy.Phase.READY -> tr(S.settings_ready_to_resume)
    }

    MiuixPage(
        title = tr(S.settings_thermal_protection),
        actions = {
            LinkButton(onClick = { help = true }) { Text("?") }
        },
    ) {
        Group(tr(S.settings_current_status)) {
            BasicComponent(
                title = tr(S.settings_battery_temperature),
                startAction = { SettingsIconBadge(Icons.Outlined.Thermostat) },
                endActions = { Value(tempText) },
            )
            BasicComponent(
                title = tr(S.settings_thermal_status),
                startAction = { SettingsIconBadge(Icons.Outlined.DeviceThermostat) },
                endActions = { Value(statusText) },
            )
            BasicComponent(
                title = tr(S.settings_thermal_load),
                startAction = { SettingsIconBadge(Icons.Outlined.Speed) },
                endActions = {
                    Value(snap.headroom?.let { "${Math.round(it * 100f)}%" } ?: tr(S.settings_thermal_load_unsupported))
                },
            )
            BasicComponent(
                title = tr(S.settings_protection_state),
                startAction = { SettingsIconBadge(Icons.Outlined.Shield) },
                summary = if (snap.phase != com.kilon.agentvscreen.host.HeatPolicy.Phase.NORMAL) {
                    com.kilon.agentvscreen.host.ThermalGuard.formatReason(snap)
                } else null,
                endActions = {
                    Value(
                        phaseText,
                        if (snap.phase == com.kilon.agentvscreen.host.HeatPolicy.Phase.LOCKED_HOT) Palette.stopped
                        else MiuixTheme.colorScheme.onSurfaceVariantActions,
                    )
                },
            )
        }

        Group(tr(S.settings_control)) {
            val modes = com.kilon.agentvscreen.host.HeatPolicy.Mode.entries
            OverlayDropdownPreference(
                items = modes.map { com.kilon.agentvscreen.host.ThermalGuard.modeName(it) },
                selectedIndex = modes.indexOf(heatMode),
                title = tr(S.settings_protection_level),
                startAction = { SettingsIconBadge(Icons.Outlined.DeviceThermostat) },
                onSelectedIndexChange = { i ->
                    val want = modes[i]
                    if (want == com.kilon.agentvscreen.host.HeatPolicy.Mode.OFF) {
                        confirmOff = true
                    } else {
                        com.kilon.agentvscreen.host.ThermalGuard.setMode(want)
                        snap = com.kilon.agentvscreen.host.ThermalGuard.snapshot()
                    }
                },
            )
        }
    }

    if (confirmOff) {
        GlassDialog(
            onDismissRequest = { confirmOff = false },
            title = { DialogTitle(tr(S.settings_turn_off_overheat_auto_stop)) },
            text = {
                Text(
                    tr(S.settings_when_turned_off_long_running),
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
            },
            confirmButton = {
                LinkButton(onClick = {
                    com.kilon.agentvscreen.host.ThermalGuard.setMode(com.kilon.agentvscreen.host.HeatPolicy.Mode.OFF)
                    snap = com.kilon.agentvscreen.host.ThermalGuard.snapshot()
                    confirmOff = false
                }) { Text(tr(S.settings_turn_off), color = Palette.stopped) }
            },
            dismissButton = {
                LinkButton(onClick = { confirmOff = false }) { Text(tr(S.app_picker_cancel)) }
            },
        )
    }

    if (help) {
        GlassDialog(
            onDismissRequest = { help = false },
            title = { DialogTitle(tr(S.settings_about_thermal_protection)) },
            text = { Text(H.thermal, fontSize = 13.5.sp, lineHeight = 20.sp) },
            confirmButton = { LinkButton(onClick = { help = false }) { Text(tr(S.connect_done)) } },
        )
    }
}


