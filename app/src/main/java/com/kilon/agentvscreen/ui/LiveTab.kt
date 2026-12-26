package com.kilon.agentvscreen.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.R
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.AppCatalog
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.host.Privileged
import com.kilon.agentvscreen.host.ShizukuManager
import com.kilon.agentvscreen.live.Live
import com.kilon.agentvscreen.live.LiveAccount
import com.kilon.agentvscreen.live.LiveAllowance
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveLog
import com.kilon.agentvscreen.live.LiveMark
import com.kilon.agentvscreen.live.LiveNet
import com.kilon.agentvscreen.live.LivePainter
import com.kilon.agentvscreen.live.LivePrefs
import com.kilon.agentvscreen.live.LiveProvider
import com.kilon.agentvscreen.live.LiveProviders
import com.kilon.agentvscreen.live.Shape
import com.kilon.agentvscreen.live.Spot
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The mark of the page (and of the one vendor there is so far). */
val LiveIcon: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.ic_skydive)

/** What the user is about to ask for: kept while they look at other pages, filled in from an earlier session. */
internal object LiveDesk {
    val text = MutableStateFlow("")
    /** The app to begin in; null: the background screen as it is, or its home. */
    val app = MutableStateFlow<AppCatalog.App?>(null)
}

/** Realtime control ([Live]): say what you want, watch the model do it on the background screen. */
@Composable
fun LiveTab(bottom: Dp) {
    val ctx = LocalContext.current
    var provider by remember { mutableStateOf(LivePrefs.provider(ctx)) }
    val who by provider.account.state.collectAsState()
    val live by Live.state.collectAsState()
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(provider) { provider.account.load(ctx); LiveLog.load(ctx) }
    val account = who as? LiveAccount.State.In
    fun change(p: LiveProvider) { provider = p; LivePrefs.setProvider(ctx, p) }
    if (live.on) SessionView(live, bottom, onOptions = { more = true })
    else MiuixPage(provider.title, back = false, bottom = bottom) {
        if (account == null) SignIn(provider, who)
        else {
            Task(provider)
            SessionTrouble(live, provider)
            LastSession()
            Response(provider, account.plan, ::change)
            Senses()
            Around(provider, account)
        }
    }
    OverlayBottomSheet(show = more && live.on, title = provider.title, onDismissRequest = { more = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { Senses(); Around(provider, account) }
    }
}

/** The three things a session needs, in order; the button always does the next one. */
@Composable
private fun SignIn(p: LiveProvider, who: LiveAccount.State) {
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val c = MiuixTheme.colorScheme
    val scope = rememberCoroutineScope()
    val net by LiveNet.state.collectAsState()
    val privileged by Privileged.snapshot.collectAsState()
    var address by remember { mutableStateOf("") }
    val ready = privileged.state == ShizukuManager.State.READY
    val waiting = who is LiveAccount.State.Waiting
    val checking = net == LiveNet.State.Checking
    val badNet = net as? LiveNet.State.Bad
    // A quick no keeps the user from signing in for nothing. A slow answer does not keep them waiting: it comes while they
    // are in the browser, and the token call tries again anyway.
    fun signIn() {
        scope.launch {
            val check = async(Dispatchers.IO) { runCatching { LiveNet.route(ctx, p) } }
            if (withTimeoutOrNull(1_500) { check.await() }?.isFailure != true) p.account.signIn(ctx)
        }
    }
    Card(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(LiveIcon, null, tint = c.primary, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp, bottom = 4.dp).size(72.dp))
            Column {
                StepRow(1, tr(S.live_step_background_screen), if (ready) StepState.DONE else StepState.TODO, if (ready) null else tr(S.live_step_not_authorized),
                    onClick = if (ready) null else { { nav.go(Route.Setup) } })
                StepRow(2, tr(S.live_step_network), when { checking -> StepState.BUSY; badNet != null -> StepState.BAD; net is LiveNet.State.Good -> StepState.DONE; else -> StepState.TODO }, netWord(net))
                StepRow(3, tr(S.live_step_account), when (who) { is LiveAccount.State.Waiting -> StepState.BUSY; is LiveAccount.State.Failed -> if (badNet == null) StepState.BAD else StepState.TODO; else -> StepState.TODO },
                    if (waiting) tr(S.live_waiting_for_browser) else null)
            }
            val fault = badNet?.fault ?: (who as? LiveAccount.State.Failed)?.fault
            when {
                waiting -> {
                    // The browser normally comes back by itself; when it cannot, the address it stopped at does the same.
                    AvsField(address, { address = it }, tr(S.live_paste_address))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SoftButton(onClick = { p.account.cancel(); address = "" }, modifier = Modifier.weight(1f)) { Text(tr(S.live_cancel), color = c.primary) }
                        PrimaryButton(onClick = { if (p.account.finishWith(ctx, address)) address = "" }, modifier = Modifier.weight(1f), enabled = address.isNotBlank()) {
                            Text(tr(S.live_done), color = c.onPrimary)
                        }
                    }
                }
                ready && !checking && fault != null -> Trouble(fault, remember(fault) { badNet?.vpn ?: LiveNet.vpn(ctx) }, p.title, tr(S.live_help_try_again) to { signIn() })
                else -> PrimaryButton(onClick = { if (ready) signIn() else nav.go(Route.Setup) }, modifier = Modifier.fillMaxWidth(), enabled = !checking) {
                    Text(tr(if (ready) S.live_sign_in else S.live_step_authorize), color = c.onPrimary)
                }
            }
            Text(tr(S.live_what_is_sent, p.title), fontSize = 12.sp, lineHeight = 17.sp, color = c.onSurfaceVariantSummary)
        }
    }
}

/** The task: written, picked from examples, or left empty to say it. */
@Composable
private fun Task(provider: LiveProvider) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val c = MiuixTheme.colorScheme
    val text by LiveDesk.text.collectAsState()
    val app by LiveDesk.app.collectAsState()
    var picking by remember { mutableStateOf(false) }
    val seen = LocalUiVisible.current
    LaunchedEffect(provider, seen) { if (seen) LiveNet.prepare(ctx, provider) }
    fun begin(t: String?) {
        Live.start(ctx, t, voice = t == null, on = app?.pkg)
        LiveDesk.text.value = ""; LiveDesk.app.value = null
        focus.clearFocus()
    }
    val talk = rememberTalk { begin(null) }
    if (picking) AppPickerDialog(onDismiss = { picking = false }) { a -> picking = false; LiveDesk.app.value = AppCatalog.App(a.label, a.pkg, true) }
    Card(Modifier.padding(horizontal = Edge.card, vertical = 6.dp).fillMaxWidth(), insideMargin = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AvsField(text, { LiveDesk.text.value = it }, tr(S.live_what_to_do), singleLine = false, minLines = 3)
            if (text.isBlank()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(tr(S.live_example_1), tr(S.live_example_2), tr(S.live_example_3)).forEach { e ->
                    Text(e, fontSize = 13.sp, color = c.primary, maxLines = 1, modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.primary.copy(alpha = 0.28f), RoundedCornerShape(50))
                        .clickable { LiveDesk.text.value = e }.padding(horizontal = 13.dp, vertical = 7.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StartIn(app, Modifier.weight(1f), onClear = { LiveDesk.app.value = null }) { picking = true }
                if (text.isNotBlank() && provider.voice) RoundButton(Icons.Filled.Mic, tr(S.live_talk), c.primary) { talk() }
                PrimaryButton(onClick = { if (text.isNotBlank()) begin(text.trim()) else talk() }, enabled = text.isNotBlank() || provider.voice) {
                    Icon(if (text.isBlank()) Icons.Filled.Mic else Icons.Filled.ArrowUpward, null, tint = c.onPrimary, modifier = Modifier.size(18.dp))
                    Text(tr(if (text.isBlank()) S.live_talk else S.live_start), color = c.onPrimary, modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

/** The app the task begins in. */
@Composable
private fun StartIn(app: AppCatalog.App?, modifier: Modifier, onClear: () -> Unit, onPick: () -> Unit) {
    val c = MiuixTheme.colorScheme
    val icon by produceState<ImageBitmap?>(null, app?.pkg) { value = app?.let { withContext(Dispatchers.IO) { AppCatalog.icon(it.pkg)?.asImageBitmap() } } }
    Box(modifier) {
        Row(Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onPick).padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Image(it, null, Modifier.size(24.dp).clip(RoundedCornerShape(7.dp))) } ?: Icon(Icons.Outlined.Apps, null, tint = c.primary, modifier = Modifier.size(22.dp))
            Text(app?.label ?: tr(S.live_start_in), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (app == null) c.primary else c.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).weight(1f, fill = false))
            if (app != null) Box(Modifier.padding(start = 4.dp).size(28.dp).clip(CircleShape).clickable(onClickLabel = tr(S.automation_clear), onClick = onClear), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, tr(S.automation_clear), tint = c.onSurfaceVariantSummary, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** Runs [then] once the microphone may be used, asking for it when it has not been allowed. */
@Composable
internal fun rememberTalk(then: () -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val host = LocalHost.current
    val now by rememberUpdatedState(then)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) now() else host.say(tr(S.live_microphone_not_allowed)) }
    return { if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) now() else ask.launch(Manifest.permission.RECORD_AUDIO) }
}

/** What came of the last one, and the way to all of them. */
@Composable
private fun LastSession() {
    val nav = LocalNav.current
    val all by LiveLog.entries.collectAsState()
    val last = all?.firstOrNull() ?: return
    SectionHeader(tr(S.live_last), tr(S.live_history)) { nav.go(Route.LiveHistory) }
    Card(Modifier.padding(horizontal = Edge.card).padding(bottom = 6.dp).fillMaxWidth()) { EntryRow(last) { nav.go(Route.LiveHistory) } }
}

/** How quick and how thorough: the vendor's own choices. They count from the next session on. */
@Composable
private fun Response(p: LiveProvider, plan: String?, onProvider: (LiveProvider) -> Unit) {
    val ctx = LocalContext.current
    val c = MiuixTheme.colorScheme
    var seen by remember { mutableIntStateOf(0) }
    Group(tr(S.live_response)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val all = LiveProviders.all
            if (all.size > 1) Segmented(all.map { it.title }, all.indexOf(p)) { onProvider(all[it]) }
            p.options.forEach { o ->
                val choices = o.choicesFor(plan)
                if (choices.size < 2) return@forEach
                val now = remember(seen, o, plan) { LivePrefs.option(ctx, p, o) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(o.title(), fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(72.dp))
                    Box(Modifier.weight(1f)) { Segmented(choices.map { it.label() }, choices.indexOfFirst { it.value == now }) { i -> LivePrefs.setOption(ctx, p, o, choices[i].value); seen++ } }
                }
                choices.firstOrNull { it.value == now }?.note?.let { Text(it(), fontSize = 12.5.sp, color = c.onSurfaceVariantSummary, modifier = Modifier.padding(start = 72.dp)) }
            }
        }
    }
}

/** What the user sees and hears of a session, shown on a small screen as it is switched. */
@Composable
internal fun Senses() {
    val ctx = LocalContext.current
    val on by LivePrefs.senses.collectAsState()
    val s by BackgroundOperation.state.collectAsState()
    Group(tr(S.live_while_it_works)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Sketch(on)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fun flip(x: LivePrefs.Sense) = LivePrefs.set(ctx, x, x !in on)
                SenseTile(Icons.Outlined.Draw, tr(S.live_marks), LivePrefs.Sense.MARKS in on, Modifier.weight(1f)) { flip(LivePrefs.Sense.MARKS) }
                SenseTile(Icons.Outlined.TouchApp, tr(S.live_pointer), LivePrefs.Sense.POINTER in on, Modifier.weight(1f)) { flip(LivePrefs.Sense.POINTER) }
                SenseTile(Icons.Outlined.PictureInPictureAlt, tr(S.live_window), s.showPreview, Modifier.weight(1f)) { BackgroundOperation.setShowPreview(!s.showPreview) }
                SenseTile(Icons.AutoMirrored.Outlined.VolumeUp, tr(S.live_voice_reply), LivePrefs.Sense.VOICE in on, Modifier.weight(1f)) { flip(LivePrefs.Sense.VOICE) }
            }
        }
    }
}

@Composable
private fun SenseTile(icon: ImageVector, label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = MiuixTheme.colorScheme
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(if (on) c.secondaryContainer else c.surface.copy(alpha = 0.55f))
        .toggleable(on, role = Role.Switch) { onClick() }.padding(vertical = 12.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, tint = if (on) c.primary else c.onSurfaceVariantActions, modifier = Modifier.size(22.dp))
        Text(label, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = if (on) c.primary else c.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A page in outline, with the very marks and pointer a session draws. */
@Composable
private fun Sketch(on: Set<LivePrefs.Sense>) {
    val c = MiuixTheme.colorScheme
    val card = c.surface; val line = c.onSurface.copy(alpha = 0.13f)
    val said = tr(S.live_sketch)
    val marks = remember(said) { listOf(LiveMark("ring", Shape.Box(Spot(0.60f, 0.16f), Spot(0.92f, 0.45f)), LivePainter.colorOf("violet")), LiveMark("words", Shape.Words(said, Spot(0.12f, 0.70f)))) }
    Box(Modifier.fillMaxWidth().height(132.dp).clip(RoundedCornerShape(14.dp)).background(c.secondaryContainer.copy(alpha = 0.55f)).drawBehind {
        fun bar(x: Float, y: Float, w: Float, color: Color = line) = drawRoundRect(color, Offset(x * size.width, y * size.height), Size(w * size.width, 7.dp.toPx()), CornerRadius(4.dp.toPx()))
        for (y in listOf(0.12f, 0.55f)) drawRoundRect(card, Offset(0.05f * size.width, y * size.height), Size(0.9f * size.width, 0.37f * size.height), CornerRadius(12.dp.toPx()))
        bar(0.11f, 0.22f, 0.22f); bar(0.11f, 0.33f, 0.36f); bar(0.66f, 0.27f, 0.20f, c.primary.copy(alpha = 0.55f))
        bar(0.11f, 0.70f, 0.30f); bar(0.72f, 0.70f, 0.14f)
    }) { LiveLayer(if (LivePrefs.Sense.MARKS in on) marks else emptyList(), if (LivePrefs.Sense.POINTER in on) Live.Pointer(0.80f, 0.36f, false) else null, subtitles = true) }
}

/** What a session stands on: the user's rules, the way out, the account and what is left of it. */
@Composable
internal fun Around(p: LiveProvider, who: LiveAccount.State.In?) {
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val c = MiuixTheme.colorScheme
    val scope = rememberCoroutineScope()
    val rules by VScreenStore.rules.collectAsState()
    val net by LiveNet.state.collectAsState()
    var leaving by remember { mutableStateOf(false) }
    Group(tr(S.live_account)) {
        if (who != null) ArrowPreference(title = who.name ?: tr(S.live_signed_in), startAction = { SettingsIconBadge(Icons.Outlined.AccountCircle) },
            endActions = { who.planName?.let { Value(it) } }, onClick = { leaving = true })
        val left by produceState<List<LiveAllowance>?>(null, p, who) { if (who != null) value = withContext(Dispatchers.IO) { runCatching { p.allowance(ctx) }.getOrNull() } }
        left?.forEach { Allowance(it) }
        val rtt by produceState<Int?>(null) { while (true) { value = Live.rttMs; delay(2_000) } }
        ArrowPreference(title = tr(S.live_step_network), startAction = { SettingsIconBadge(Icons.Outlined.Public) },
            endActions = { Value(listOfNotNull(netWord(net), rtt?.let { "$it ms" }).joinToString(" · ").ifEmpty { tr(S.live_net_check) }, if (net is LiveNet.State.Bad) Palette.stopped else c.onSurfaceVariantActions) },
            enabled = net != LiveNet.State.Checking, onClick = { scope.launch(Dispatchers.IO) { runCatching { LiveNet.route(ctx, p, again = true) } } })
        (net as? LiveNet.State.Bad)?.let { Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { Trouble(it.fault, it.vpn, p.title, null) } }
        ArrowPreference(title = tr(S.settings_app_rules), startAction = { SettingsIconBadge(Icons.Outlined.Apps) },
            endActions = { Value(if (rules.isEmpty()) tr(S.settings_none) else tr(S.settings_rule_count, rules.size)) }, onClick = { nav.go(Route.Rules) })
    }
    Note(tr(S.live_what_is_sent, p.title), modifier = Modifier.padding(horizontal = Edge.text, vertical = 6.dp))
    if (leaving) GlassDialog(onDismissRequest = { leaving = false }, title = { DialogTitle(who?.name ?: tr(S.live_signed_in)) },
        confirmButton = { LinkButton(onClick = { leaving = false; Live.end(); p.account.signOut(ctx) }) { Text(tr(S.live_sign_out), color = Palette.stopped) } },
        dismissButton = { LinkButton(onClick = { leaving = false }) { Text(tr(S.app_picker_cancel)) } })
}

/** One limit of the account: how much of it is left, and when it starts over. */
@Composable
internal fun Allowance(a: LiveAllowance) {
    val c = MiuixTheme.colorScheme
    val low = a.left < 10
    Column(Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, top = 4.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(allowanceWord(a), fontSize = 12.5.sp, color = if (low) Palette.stopped else c.onSurfaceVariantSummary)
        Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(c.secondaryContainer)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth((a.left / 100).toFloat().coerceIn(0f, 1f)).clip(RoundedCornerShape(50)).background(if (low) Palette.stopped else c.primary))
        }
    }
}

/** Why the last session ended when it should not have, until the next one. */
@Composable
private fun SessionTrouble(live: Live.State, p: LiveProvider) {
    val fault = live.fault?.takeIf { !live.on } ?: return
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val privileged by Privileged.snapshot.collectAsState()
    val action: Pair<String, () -> Unit>? = when {
        fault.kind == LiveFault.Kind.SCREEN && privileged.state != ShizukuManager.State.READY -> tr(S.live_step_authorize) to { nav.go(Route.Setup) }
        fault.kind == LiveFault.Kind.NO_ACCESS -> tr(S.live_help_change_account) to { Live.clearFault(); p.account.signOut(ctx) }
        fault.kind == LiveFault.Kind.SAFETY || fault.kind == LiveFault.Kind.PROTOCOL -> null
        else -> {
            val asked = live.lines.lastOrNull { it.who == Live.Who.USER }?.text?.takeIf { it.isNotEmpty() }
            if (asked == null && !live.voice) null else tr(S.live_help_try_again) to { Live.start(ctx, asked, live.voice) }
        }
    }
    Card(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        val left by produceState<List<LiveAllowance>?>(null, fault) {
            if (fault.kind == LiveFault.Kind.BUSY_ACCOUNT) value = withContext(Dispatchers.IO) { runCatching { p.allowance(ctx) }.getOrNull() }
        }
        Trouble(fault, remember(fault) { LiveNet.vpn(ctx) }, p.title, action, left)
    }
}
