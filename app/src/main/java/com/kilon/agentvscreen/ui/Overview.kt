package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.S
import androidx.compose.foundation.border

import androidx.compose.material.icons.filled.Check

import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Close

import androidx.compose.material.icons.filled.Fullscreen

import androidx.compose.material.icons.filled.PowerSettingsNew

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.TaskLog
import com.kilon.agentvscreen.core.VScreenRules
import com.kilon.agentvscreen.api.AgentLedger
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.Liveness
import com.kilon.agentvscreen.host.Privileged
import com.kilon.agentvscreen.host.Tailnet
import com.kilon.agentvscreen.host.Readiness
import com.kilon.agentvscreen.host.ServiceControl
import com.kilon.agentvscreen.host.Wake
import com.kilon.agentvscreen.tr
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/*
 * 1.4.0-beta3 首页 = 现在 (rainbow approved the prototype). beta2 was a status card and two buttons over an empty half
 * screen. Now the page is built around the background screen, top to bottom in the order the user needs it:
 *  - the title is the state as a sentence ("正在天气里操作", "待命中", "需要你处理"), its line above says who and where;
 *  - questions waiting (only when there are any), sliding in from the top;
 *  - the stage: the live screen with a breathing frame, what the agent does now, take over / stop. It turns into a
 *    fix card when something is broken, and into a three-step guide before any agent was ever connected;
 *  - 接下来: bookings and watches as a row of small cards; 刚才: the last three tasks.
 * The service switch and "block agents" left the page: they sit behind the shield in the top bar.
 */

private var lastFlip = 0L

private enum class Home { ACTING, IDLE, BROKEN, FIRST }

@Composable
fun OverviewTab(bottom: Dp) {
    val ctx = LocalContext.current
    val app = LocalApp.current
    val nav = LocalNav.current
    val s by BackgroundOperation.state.collectWhileVisible()
    var health by remember { mutableStateOf<List<Readiness.Item>>(emptyList()) }
    var tasks by remember { mutableStateOf<List<TaskLog.Card>>(emptyList()) }
    var taskSeen by remember { mutableStateOf(true) }
    val seenLedger by remember {
        AgentLedger.snap.map { it.rememberedAt > 0 || it.lastLocalAt > 0 || it.lastRemoteAt > 0 }.distinctUntilChanged()
    }.collectWhileVisible(false)
    val seenToken by remember {
        Tokens.list.map { tokens -> tokens.any { it.lastUsedAt > 0 } }.distinctUntilChanged()
    }.collectWhileVisible(false)
    val used = taskSeen || seenLedger || seenToken
    ObserveUiUpdates(sources = listOf(TaskLog.revision)) {
        val snapshot = withContext(Dispatchers.IO) { TaskLog.cards(3) to TaskLog.everUsed() }
        tasks = snapshot.first
        taskSeen = snapshot.second
    }
    val apiPrefs = remember(ctx) { ctx.getSharedPreferences("agent_vscreen_api", android.content.Context.MODE_PRIVATE) }
    val readinessInputs = remember {
        BackgroundOperation.state.map { Triple(it.privilege, it.connection, it.userStopped) }.distinctUntilChanged()
    }
    val tailnetPhase = remember {
        Tailnet.status.map { listOf(it.state, it.loggedIn, it.connecting, it.linkUp) }.distinctUntilChanged()
    }
    ObserveUiUpdates(ctx, sources = listOf(
        readinessInputs, HostService.alive, Liveness.revision, ServiceControl.state, Privileged.snapshot,
        tailnetPhase, preferenceChanges(apiPrefs, "tailnet_mode", "tailnet"),
    )) {
        val snapshot = withContext(Dispatchers.IO) { runCatching { Readiness.now(ctx) }.getOrNull() }
        if (snapshot != null) health = snapshot
    }
    var shield by remember { mutableStateOf(false) }
    val with = withUser(s)
    val mode = modeOf(s, with)
    // What only the user can fix. A stop the user pressed is not "broken": the stage says it and offers to resume.
    // 1.4.0-beta4: a service the user turned off is their choice, not a fault: the stage says so (no fix card).
    val svc by ServiceControl.state.collectWhileVisible()
    val off = svc == ServiceControl.State.BLOCKED
    val problems = health.filter { it.code != "user_stopped" && it.code != "service_off" && (it.blocking || it.code in setOf("no_accessibility", "accessibility_cannot_see_display", "frozen_in_background")) }
    val setupLeft = app.items.isNotEmpty() && !app.allOk
    val home = when {
        problems.isNotEmpty() || setupLeft || app.liveProblem != null -> if (!used && setupLeft) Home.FIRST else Home.BROKEN
        !used && s.displayId == null -> Home.FIRST
        s.displayId != null && !s.idle -> Home.ACTING
        else -> Home.IDLE
    }
    val lastApp = appOf(tasks.firstOrNull()?.pkg).first
    val title = when (home) {
        Home.ACTING -> with?.let { tr(S.overlay_is_on_your_main_screen, it.app) } ?: s.agentTitle ?: (lastApp?.let { tr(S.overview_working_in, it) } ?: Palette.word(mode))
        Home.IDLE -> if (off) tr(S.overview_service_off) else if (s.userStopped) tr(S.look_agent_stopped) else tr(S.overview_standby)
        Home.BROKEN -> tr(S.overview_needs_you)
        Home.FIRST -> tr(S.overview_connect_an_agent)
    }
    val eyebrow = when (home) {
        Home.ACTING -> Palette.word(mode) + (s.ownerSessionId?.let { " · " + com.kilon.agentvscreen.api.Agents.nameOfSession(it) } ?: "")
        Home.IDLE -> if (app.serviceOn) tr(S.overview_agents_can_connect_any_time) else ServiceControl.title(ctx)
        // 2.0.5: a warning (frozen in the background, accessibility off…) does not stop commands: say so.
        Home.BROKEN -> if (problems.any { it.blocking }) tr(S.overview_agents_cannot_use_the_background)
            else tr(S.overview_agents_can_still_use_the_background)
        Home.FIRST -> tr(S.overview_no_agent_has_used_it)
    }

    MiuixPage(title, back = false, bottom = bottom, lead = { folded -> StatusPill(eyebrow, mode, home, folded) }, marqueeTitle = home == Home.ACTING, actions = {
        IconButton(onClick = { shield = true }, modifier = Modifier.padding(end = 12.dp)) { Icon(Icons.Filled.PowerSettingsNew, tr(S.overview_service)) }
    }) {
        NeedsGroup(staged = home == Home.ACTING)
        UpdateRow()
        val stage = @Composable { m: Modifier ->
            AnimatedContent(home, modifier = m, transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(200)) }, label = "stage") { h ->
                Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    when (h) {
                        Home.ACTING, Home.IDLE -> Stage(s, mode, tasks.firstOrNull(), off, svc == ServiceControl.State.HIDDEN, with) { shield = true }
                        Home.BROKEN -> FixCard(problems, setupLeft)
                        Home.FIRST -> FirstUse(setupLeft)
                    }
                }
            }
        }
        val rest = @Composable {
            // 1.4.0-beta10: after the first call the guide is not over until some agent saved the note; one line of
            // what is left, until then.
            val agentsNow by com.kilon.agentvscreen.api.AgentLedger.agents.collectAsState()
            if (home != Home.FIRST && agentsNow.values.any { it.lastCallAt > 0 } && agentsNow.values.none { it.remembered }) {
                Text(tr(S.overview_next_have_the_agent_save), fontSize = 14.sp, color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth().clickable { nav.tab(TAB_CONNECT) }.padding(horizontal = Edge.text, vertical = 12.dp))
            }
            if (home != Home.FIRST) {
                NextUp()
                if (tasks.isNotEmpty()) {
                    SectionHeader(tr(S.overview_just_now), tr(S.overview_all_records)) { nav.tab(TAB_RECORDS) }
                    Card(Modifier.padding(horizontal = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        tasks.forEach { t -> TaskRow(t) { nav.go(Route.Task(t.id)) } }
                    }
                }
            }
        }
        // 1.4.0-beta4: a wide window (the phone turned, a tablet, a foldable) puts the stage and the rest side by
        // side instead of stretching one column across the screen.
        if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                stage(Modifier.weight(1.1f))
                Column(Modifier.weight(1f)) { rest() }
            }
        } else { stage(Modifier); rest() }
    }
    ShieldSheet(shield) { shield = false }
}

/**
 * The stage: the screen with its breathing frame, what is happening, and the things the user may do.
 * 1.4.0-beta4: take over and stop are always there (greyed while nothing runs), so the card keeps its shape; a
 * landscape screen gets the card's full width with the words under it instead of a sliver beside them.
 */
@Composable
internal fun Stage(s: BackgroundOperation.State, mode: Mode, last: TaskLog.Card?, off: Boolean = false, onDemand: Boolean = false, with: WithUser? = null, power: () -> Unit = {}) {
    val ctx = LocalContext.current
    val live = s.displayId != null && !s.idle
    val ratio = if (s.screenHeight > 0) s.screenWidth.toFloat() / s.screenHeight else 0.45f
    val (app, icon) = appOf(last?.takeIf { it.running }?.pkg)
    val appCtx = ctx.applicationContext
    val open = { Surface.openLive(appCtx) }
    val picture = @Composable { m: Modifier ->
        Box(m.aspectRatio(ratio).glowBorder(if (live) mode else Mode.IDLE, 16.dp, pad = 5.dp).clickable(enabled = s.displayId != null) { open() }) {
            val empty by com.kilon.agentvscreen.core.VScreenOwnership.empty.collectAsState()
            if (with != null) WithUserCover(with, 1.35f, Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)), brief = true, named = false)
            else if (s.displayId != null && empty) EmptyScreenCover(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)))
            else if (s.displayId != null) ScreenThumb(s.ownerSessionId ?: "default", Modifier.fillMaxSize(), 16.dp)
            else TaskFrame(last?.frames?.lastOrNull(), Modifier.fillMaxSize(), 16.dp)
            if (!live) Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.35f)))
        }
    }
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        if (ratio >= 1f) {
            picture(Modifier.fillMaxWidth())
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { StageWords(s, mode, last, live, app, icon, off, onDemand, with) }
                Spacer(Modifier.width(8.dp))
                StageActions(s, live, open, off, widest = 60.dp, with, power)
            }
        } else Row {
            picture(Modifier.width(112.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f).height(112.dp / ratio), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StageWords(s, mode, last, live, app, icon, off, onDemand, with)
                Spacer(Modifier.weight(1f))
                StageActions(s, live, open, off, widest = 84.dp, with, power)
            }
        }
    }
}

@Composable
private fun StageWords(s: BackgroundOperation.State, mode: Mode, last: TaskLog.Card?, live: Boolean, app: String?, icon: androidx.compose.ui.graphics.ImageBitmap?, off: Boolean, onDemand: Boolean = false, with: WithUser? = null) {
    val c = MiuixTheme.colorScheme
    val serviceAlive by HostService.alive.collectWhileVisible()
    val statusLine = when {
        live && with != null -> with.app
        live -> (app ?: tr(S.overview_screen)) + " · ${s.screenWidth}×${s.screenHeight}"
        s.displayId != null && s.powerSaving -> tr(S.overview_background_screen_paused_power_saving)
        off -> tr(S.overview_service_off)
        onDemand && !serviceAlive -> tr(S.connect_on_demand)
        else -> tr(S.overview_standby)
    }
    val mainLine = when {
        live -> if (with != null) tr(S.with_user_on_your_main_screen) else humanAction(LocalContext.current, s.action ?: Palette.word(mode))
        off -> tr(S.overview_the_service_is_off_agents)
        onDemand && !serviceAlive -> tr(S.overview_on_demand_ready_to_open)
        else -> tr(S.overview_standby_created_when_an_agent)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (live && (with?.icon ?: icon) != null) { AppBadge(with?.icon ?: icon, 22.dp); Spacer(Modifier.width(8.dp)) }
        Text(statusLine, fontSize = 13.sp, color = c.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    AnimatedContent(mainLine,
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "step") { t ->
        Text(t, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    val line = when {
        live && last?.running == true -> tr(S.overview_step, last.commands, taskDuration(last, 2_000L))
        last != null -> tr(S.overview_last) + taskTitle(last, appOf(last.pkg).first) + " · " + taskOutcome(last).first
        else -> ""
    }
    if (line.isNotEmpty()) Text(line, fontSize = 12.sp, color = c.onSurfaceVariantSummary, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun StageActions(s: BackgroundOperation.State, live: Boolean, open: () -> Unit, off: Boolean, widest: Dp, with: WithUser?, power: () -> Unit) {
    val c = MiuixTheme.colorScheme
    val ctx = LocalContext.current
    val host = LocalHost.current
    var picking by remember { mutableStateOf(false) }
    if (picking) AppPickerDialog(onDismiss = { picking = false }) { a ->
        picking = false
        host.say(tr(S.overview_opening_on_the_background_screen, a.label))
        val appCtx = ctx.applicationContext
        Thread({
            com.kilon.agentvscreen.core.ManualScreen.open(appCtx, a.pkg)
                .onSuccess { msg ->
                    host.say(msg)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (BackgroundOperation.state.value.displayId != null) Surface.openLive(appCtx)
                    }
                }
                .onFailure { host.say(it.message ?: tr(S.overview_could_not_open_it)) }
        }, "vscreen-manual-open").apply { isDaemon = true }.start()
    }
    val appCtx = ctx.applicationContext
    ActionRow(if (off) listOf(StageAction(Icons.Filled.PowerSettingsNew, tr(S.overview_turn_on), c.primary, onClick = power)) else buildList {
        // 1.4.2: the user opens an app on the screen themselves (no agent needed) when nothing runs on it.
        if (!live) add(StageAction(Icons.Filled.Apps, tr(S.overview_open_app), c.primary) { picking = true })
        // The app is on the main screen: there is nothing here to take over, and this card is where it is handed back.
        if (live && with != null) {
            add(StageAction(with.mark, with.handBack, Palette.takeover, enabled = !with.busy) { giveBack(ctx, "home") })
            add(StageAction(Icons.AutoMirrored.Filled.OpenInNew, tr(S.overview_open), c.primary) { openOnMain(ctx, with) })
        } else if (live) add(StageAction(Icons.Filled.PanTool, tr(S.fullscreen_activity_take_over), c.primary, enabled = !s.userStopped) {
            s.ownerSessionId?.let { BackgroundOperation.beginTakeover(it) }; open()
        })
        if (s.userStopped) { if (with == null) add(StageAction(Icons.Filled.PlayArrow, tr(S.overview_resume_agent), c.primary) { BackgroundOperation.userResume() }) }
        else if (live && with == null) add(StageAction(Icons.Filled.Stop, tr(S.connect_stop), Palette.stopped) { BackgroundOperation.userStop() })
        if (s.displayId != null && !live) add(StageAction(Icons.Filled.Fullscreen, tr(S.overview_view), c.primary, onClick = open))
        if (s.displayId != null) add(StageAction(Icons.Filled.Close, tr(S.overview_release), c.onSurfaceVariantSummary) {
            Thread({
                ServiceControl.endRun(appCtx, "home release")
                host.say(tr(S.overview_screen_released))
            }, "vscreen-home-release").apply { isDaemon = true }.start()
        })
    }, widest)
}

internal class StageAction(val icon: ImageVector, val label: String, val tint: Color, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * The stage's buttons, all equally wide, so that neither a longer word nor another state of the screen moves or squeezes
 * one of them. (2.1.1-beta8: each took what its word needed and the last one the rest; in languages with longer words its
 * circle became an oval.) The words go on a second line, and all get smaller together until they fit there.
 */
@Composable
internal fun ActionRow(actions: List<StageAction>, widest: Dp) = androidx.compose.foundation.layout.BoxWithConstraints {
    // Room for three also when there are fewer: a button stays where it is when another one comes.
    val slot = minOf(maxWidth / maxOf(actions.size, 3), widest)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val room = with(androidx.compose.ui.platform.LocalDensity.current) { (slot - 6.dp).toPx() }
    // Korean is broken between words, not inside them.
    val labels = actions.map { it.label.replace(IN_KOREAN_WORD, "\u2060") }
    val size = remember(labels, room, measurer) {
        fun fits(label: String, sp: Float) = measurer.measure(label, androidx.compose.ui.text.TextStyle(fontSize = sp.sp), maxLines = 2,
            constraints = androidx.compose.ui.unit.Constraints(maxWidth = room.toInt())).let { it.multiParagraph.minIntrinsicWidth <= room && !it.didOverflowHeight }
        LABEL_SIZES.firstOrNull { sp -> labels.all { fits(it, sp) } } ?: LABEL_SIZES.last()
    }
    Row { actions.forEachIndexed { i, a -> RoundAction(a, labels[i], size.sp, Modifier.width(slot)) } }
}

private val IN_KOREAN_WORD = Regex("(?<=[가-힣])(?=[가-힣])")
/** The last ones are for phones with large text, where they come out as large as the first. */
private val LABEL_SIZES = listOf(11.5f, 11f, 10.5f, 10f, 9.5f, 9f, 8.5f, 8f, 7.5f, 7f)

/** "启动 com.android.settings" → "启动 设置": package names in a step read as the app's name. */
internal fun humanAction(ctx: android.content.Context, t: String): String = PKG.replace(t) { m ->
    runCatching { ctx.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(m.value, 0)).toString() } }.getOrDefault(m.value)
}
private val PKG = Regex("\\b[a-z][a-z0-9_]*(\\.[a-z0-9_]+){2,}\\b")

/** The line above the title, as a small pill with the state's colour (it used to float alone under the big title). */
@Composable
private fun StatusPill(text: String, mode: Mode, home: Home, folded: () -> Float = { 0f }) {
    val c = MiuixTheme.colorScheme
    val dot = when (home) { Home.ACTING -> Palette.of(mode); Home.BROKEN -> Palette.stopped; else -> c.onSurfaceVariantSummary.copy(alpha = 0.6f) }
    // 2.0.1-beta2 (rainbow: scrolled down, the pill squeezed the folded title to "待…"): once the title folds into
    // the bar, the pill steps down to its dot and the title gets the room.
    val small by remember { androidx.compose.runtime.derivedStateOf { folded() > 0.5f } }
    if (small) {
        Box(Modifier.padding(start = Edge.text - Edge.slot + 12.dp).size(8.dp).clip(CircleShape).background(dot))
        return
    }
    // 2.0.1-beta2 (rainbow: the pill sat indented from the big title): its edge is on the title's line (Edge).
    // The bar gives it no limit of its own: a long word ran under the button at the other end.
    val room = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - 88.dp
    Row(Modifier.padding(start = Edge.text - Edge.slot).widthIn(max = room).clip(RoundedCornerShape(50)).background(c.surfaceContainer).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            fontSize = 13.sp,
            lineHeight = 15.sp,
            color = c.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = androidx.compose.ui.text.TextStyle(
                platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                    alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                    trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
                ),
            ),
        )
    }
}

/** A round button with its word under it; it shrinks a little under the finger. */
@Composable
private fun RoundAction(a: StageAction, label: String, size: androidx.compose.ui.unit.TextUnit, modifier: Modifier) {
    val tint = if (a.enabled) a.tint else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f)
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val down by press.collectIsPressedAsState()
    val k by androidx.compose.animation.core.animateFloatAsState(if (down) 0.88f else 1f, label = "press")
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier.clip(RoundedCornerShape(12.dp)).clickable(press, null, enabled = a.enabled) { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); a.onClick() }.padding(vertical = 4.dp)) {
        // Required: a circle, whatever room it is given.
        Box(Modifier.requiredSize(44.dp).graphicsLayer { scaleX = k; scaleY = k }
            .clip(CircleShape).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(a.icon, a.label, tint = tint, modifier = Modifier.size(20.dp))
        }
        Text(label, fontSize = size, lineHeight = size * 1.25f, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (a.enabled) MiuixTheme.colorScheme.onSurfaceVariantSummary else tint)
    }
}

/** Something is broken: one sentence on what, one button that fixes it (or opens the place where it is fixed). */
@Composable
private fun FixCard(problems: List<Readiness.Item>, setupLeft: Boolean) {
    val ctx = LocalContext.current
    val app = LocalApp.current
    val nav = LocalNav.current
    val host = LocalHost.current
    val first = problems.firstOrNull()
    val (title, body) = when {
        app.liveProblem != null && first == null && !setupLeft -> tr(S.overview_background_running_is_restricted) to app.liveProblem!!
        first != null -> when (first.code) {
            "no_accessibility" -> tr(S.overview_accessibility_is_off)
            "accessibility_cannot_see_display" -> tr(S.overview_accessibility_cannot_read_the_background)
            "no_privilege" -> tr(S.overview_is_not_ready, com.kilon.agentvscreen.host.Privileged.name())
            "service_off" -> tr(S.overview_the_service_is_off)
            "frozen_in_background" -> tr(S.overview_background_running_frozen_by_the)
            else -> tr(S.overview_something_needs_you)
        } to first.text
        else -> (if (app.left == 1) tr(S.overview_setup_step_left_one, app.left) else tr(S.overview_setup_steps_left, app.left)) to tr(S.overview_agents_can_use_the_background)
    }
    var busy by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.stopped)
                Help(title, body)
            }
            PrimaryButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                when (first?.code) {
                    "no_accessibility", "accessibility_cannot_see_display" -> {
                        busy = true
                        Thread { val (ok, msg) = com.kilon.agentvscreen.host.A11y.repair(ctx, restart = first.code != "no_accessibility", byUser = true); host.say(msg); if (ok) app.bump(); busy = false }.start()
                    }
                    // 2.0.5: off the main thread (five shell calls), and the card clears once every exemption is in
                    // effect. When they cannot all be granted, the vendor's own page is the user's part: open it.
                    "frozen_in_background" -> {
                        busy = true
                        Thread {
                            val (ok, msg) = com.kilon.agentvscreen.host.Heal.frozen(ctx)
                            if (ok) host.say(msg) else {
                                val opened = com.kilon.agentvscreen.host.Liveness.openBackgroundSettings(ctx)
                                host.say(msg + "\n" + tr(S.overview_opened_allow_auto_start_start, opened))
                            }
                            app.bump(); busy = false
                        }.start()
                    }
                    "remote_down", "not_foreground_service" -> {
                        busy = true
                        Thread { val (ok, msg) = if (first.code == "remote_down") com.kilon.agentvscreen.host.Heal.remote(ctx) else com.kilon.agentvscreen.host.Heal.foreground(ctx)
                            host.say(msg); if (ok) app.bump(); busy = false }.start()
                    }
                    "service_off" -> { ServiceControl.turnOn(ctx, "home fix"); app.serviceOn = true; app.bump() }
                    null -> if (app.liveProblem != null && !setupLeft) {
                        val opened = com.kilon.agentvscreen.host.Liveness.openBackgroundSettings(ctx)
                        host.say(tr(S.overview_opened_allow_auto_start_start, opened))
                    } else nav.go(Route.Setup)
                    else -> nav.go(Route.Setup)
                }
            }) { Text(if (busy) tr(S.overview_fixing) else tr(S.overview_fix)) }
        }
    }
}

/** Before any agent ever connected: four steps, the current one lit; the stage takes over once one does. */
@Composable
private fun FirstUse(setupLeft: Boolean) {
    val nav = LocalNav.current
    val c = MiuixTheme.colorScheme
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(tr(S.overview_connect_an_agent_to_this), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            // 1.4.0-beta10 (rainbow: is there a guide for new users?): the steps follow what has really happened, read
            // from the phone: permissions, an agent connected (its first call), the agent saved the note (remembered).
            val agents by com.kilon.agentvscreen.api.AgentLedger.agents.collectAsState()
            val connected = agents.values.any { it.lastCallAt > 0 }
            val saved = agents.values.any { it.remembered }
            val steps = listOf(
                tr(S.overview_permissions) to tr(S.overview_shizuku_or_root_and_accessibility),
                tr(S.overview_connect_an_agent_2) to tr(S.overview_name_it_copy_the_setup),
                tr(S.overview_first_connection) to tr(S.overview_once_the_agent_follows_the),
                tr(S.connect_ability_note_saved) to tr(S.overview_new_conversations_will_know_they),
            )
            val tokens by Tokens.list.collectAsState()
            val cur = when {
                setupLeft -> 0
                !connected && tokens.none { it.id != Tokens.MAIN } -> 1
                !connected -> 2
                !saved -> 3
                else -> 4
            }
            steps.forEachIndexed { i, (t, sub) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(28.dp).clip(CircleShape).background(when { i < cur -> Palette.takeover; i == cur -> c.primary; else -> c.surfaceContainerHigh }),
                        contentAlignment = Alignment.Center) {
                        Text(if (i < cur) "✓" else "${i + 1}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (i <= cur) Color.White else c.onSurfaceVariantSummary)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(t, fontSize = 15.sp, fontWeight = if (i == cur) FontWeight.SemiBold else FontWeight.Normal)
                        if (i == cur) Text(sub, fontSize = 13.sp, color = c.onSurfaceVariantSummary)
                    }
                }
            }
            PrimaryButton(onClick = { nav.go(when (cur) { 0 -> Route.Setup; 1 -> Route.NewAgent; else -> Route.Connect }) }, modifier = Modifier.fillMaxWidth()) {
                Text(tr(when (cur) { 0 -> S.overview_grant_permissions; 1 -> S.connect_connect_a_new_agent; else -> S.app_connect }))
            }
        }
    }
}

/**
 * 1.4.0-beta11 (rainbow: notifications could not be tapped and the user did not know where agents' requests are
 * handled). Everything that waits on the user, from every agent, in one group at the top of the home page; every
 * notification opens this page (host.Needs). Each item names the agent it is for and offers the one tap that ends it.
 */
@Composable
private fun NeedsGroup(staged: Boolean) {
    val ctx = LocalContext.current
    val host = LocalHost.current
    val asks = pendingAsks()
    val strongPending by com.kilon.agentvscreen.host.StrongConfirm.pending.collectAsState()
    val lessonNow by com.kilon.agentvscreen.cmd.Teach.lesson.collectAsState()
    val review = (lessonNow as? com.kilon.agentvscreen.cmd.Lesson.Review)?.result
    var sureDiscard by remember(review) { mutableStateOf(false) }
    val givenAll by com.kilon.agentvscreen.core.VScreenOwnership.given.collectAsState()
    val s by BackgroundOperation.state.collectAsState()
    // An app of the user's own screen keeps nobody waiting, and the one the stage is about is handed back there.
    val given = givenAll.values.filter { !com.kilon.agentvscreen.core.ManualScreen.isManual(it.session) && !(staged && it.session == s.ownerSessionId && !it.agentMovedOn) }.sortedBy { it.at }
    val refused by com.kilon.agentvscreen.host.Needs.waiting.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    ObserveUiUpdates(enabled = refused.isNotEmpty(), fallbackMs = 5_000L) { tick++ }
    val queue = remember(refused, s.ownerSessionId, tick) { com.kilon.agentvscreen.host.Needs.waitingNow(owner = s.ownerSessionId) }
    val n = strongPending.size + asks.size + (if (review != null) 1 else 0) + given.size + queue.size
    AnimatedVisibility(n > 0, enter = slideInVertically(tween(380)) { -it / 3 } + fadeIn(tween(300)) + expandVertically(tween(380)),
        exit = fadeOut(tween(220)) + shrinkVertically(tween(320))) {
        Column {
            SmallTitle(tr(S.overview_waiting_for_you, n))
            // 2.0.0-beta6 (6.1): strong confirmation never approves inline — tapping only opens StrongConfirmActivity.
            strongPending.firstOrNull()?.let { sc ->
                NeedCard(
                    tr(S.overview_strong_confirmation, sc.risk.title),
                    tr(S.overview_token, sc.tokenName, com.kilon.agentvscreen.host.StrongConfirm.clientLabel(sc.client), sc.commandName),
                    tr(S.overview_review),
                    { StrongConfirmActivity.open(ctx, sc.id) },
                )
            }
            // Questions: the newest one as a full card; it leaves to the right when answered.
            AnimatedVisibility(asks.isNotEmpty(), enter = fadeIn(tween(300)) + expandVertically(tween(380)),
                exit = slideOutHorizontally(tween(280)) { it } + fadeOut(tween(220)) + shrinkVertically(tween(320, delayMillis = 160))) {
                asks.firstOrNull()?.let { a -> Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) { HomeAskCard(a, asks.size) } }
            }
            review?.let { r ->
                NeedCard(ReviewWords.title(r), ReviewWords.who(r), tr(S.asks_review_and_save), { ReviewWords.open(ctx) },
                    if (sureDiscard) tr(S.asks_discard_for_sure) else tr(S.asks_discard)) { if (sureDiscard) ReviewWords.discard(ctx, r) else sureDiscard = true }
            }
            FoldedRows(given, keep = 1) { g ->
                val app = remember(g.pkg) { com.kilon.agentvscreen.core.VScreenOwnership.label(ctx, g.pkg) }
                val who = com.kilon.agentvscreen.api.Agents.nameOfSession(g.session)
                NeedCard(tr(S.overview_is_under_your_control, app),
                    when (g.why) {
                        "user" -> tr(S.overview_you_opened_this_app_on, who)
                        else -> tr(S.overview_handed_it_to_you_tap, who)
                    },
                    tr(S.fullscreen_activity_hand_back_to_agent), {
                        Thread { val line = com.kilon.agentvscreen.core.VScreenOwnership.handBack(ctx.applicationContext, g.pkg, "app"); host.say(line) }.start()
                    },
                    tr(S.overview_open)) {
                    openOnMain(ctx, g.pkg)
                }
            }
            FoldedRows(queue, keep = 1) { w ->
                val who = com.kilon.agentvscreen.api.Agents.nameOfSession(w.session)
                val owner = s.ownerSessionId ?: w.owner
                val holder = com.kilon.agentvscreen.api.Agents.nameOfSession(owner)
                val left = com.kilon.agentvscreen.api.Turns.leftMs(owner)
                NeedCard(
                    tr(S.overview_is_waiting_for_the_background, who),
                    tr(S.overview_is_using_the_background_screen, holder) + (left?.let { tr(S.overview_it_gives_way_within_min, (it + 59_999) / 60_000, who) }
                        ?: tr(S.overview_the_background_screen_is_released)),
                    tr(S.overview_prioritize, who),
                    {
                        Thread({
                            BackgroundOperation.releaseOwnerForHandover(owner)
                            host.say(tr(S.overview_handed_screen_to, who))
                        }, "vscreen-handover").apply { isDaemon = true }.start()
                    },
                )
            }
        }
    }
}

@Composable
private fun NeedCard(title: String, sub: String, main: String?, onMain: () -> Unit, second: String? = null, onSecond: () -> Unit = {}) {
    Card(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AskMark(22f)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(sub, fontSize = 12.5.sp, lineHeight = 18.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
        if (main != null || second != null) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            main?.let { PrimaryButton(onClick = onMain, modifier = Modifier.weight(1f)) { Text(it) } }
            second?.let { SoftButton(onClick = onSecond) { Text(it) } }
        }
    }
}

/** Bookings and watches still to come, as a row of small cards; nothing at all when there are none. */
@Composable
private fun NextUp() {
    val ctx = LocalContext.current
    val nav = LocalNav.current
    var books by remember { mutableStateOf(emptyList<Pair<Wake.Card, Long>>()) }
    ObserveUiUpdates(ctx, sources = listOf(Wake.revision)) {
        val snapshot = withContext(Dispatchers.IO) {
            runCatching {
                val now = System.currentTimeMillis()
                Wake.cards(ctx).mapNotNull { card -> card.editorEntry().pending(now)?.let { card to it } }
            }.getOrNull()
        }
        if (snapshot != null) books = snapshot
    }
    val watches by remember {
        VScreenRules.cards.map { cards -> cards.filter { !it.stopped } }.distinctUntilChanged()
    }.collectWhileVisible(emptyList())
    if (books.isEmpty() && watches.isEmpty()) return
    SmallTitle(tr(S.overview_upcoming))
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        books.forEach { (entry, next) ->
            NextCard(tr(S.overview_scheduled), ServiceControl.hhmm(next), entry.spec.describe()) { nav.go(Route.Schedules) }
        }
        watches.forEach { l -> NextCard(tr(S.overview_watching), l.status, l.spec.name) { nav.tab(TAB_RECORDS) } }
    }
}

@Composable
private fun NextCard(kind: String, big: String, what: String, onClick: () -> Unit) {
    Column(Modifier.width(168.dp).clip(RoundedCornerShape(18.dp)).background(MiuixTheme.colorScheme.surfaceContainer).clickable(onClick = onClick).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(kind, fontSize = 11.sp, color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
        Text(big, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(what, fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * 1.4.0-beta4: the power button's sheet is the one place to choose how the service runs, as three plain choices with
 * the current one lit: always on / on demand / off. Before, it offered "block agents" and "turn the service on/off",
 * and while an agent had woken a hidden service it only offered "turn on": the notification could not be removed.
 * Choosing applies at once: on demand stops a woken service now, off stops it and nothing wakes it.
 */
@Composable
private fun ShieldSheet(show: Boolean, close: () -> Unit) {
    val ctx = LocalContext.current
    val app = LocalApp.current
    val nav = LocalNav.current
    val host = LocalHost.current
    val st = remember(show, app.tick) { if (show) com.kilon.agentvscreen.host.ThermalGuard.sampleNow(); ServiceControl.now(ctx) }
    val awake by HostService.alive.collectWhileVisible(HostService.isAlive)
    OverlayBottomSheet(show = show, title = tr(S.overview_service), onDismissRequest = close) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val reason = if (com.kilon.agentvscreen.host.ThermalGuard.locked || awake) ServiceControl.sub(ctx) else null
            Text(ServiceControl.title(ctx) + (reason?.let { " · $it" } ?: ""), fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(horizontal = 12.dp))
            fun pick(to: ServiceControl.State) {
                if (to != ServiceControl.State.BLOCKED && com.kilon.agentvscreen.host.ThermalGuard.locked && !com.kilon.agentvscreen.host.ThermalGuard.resumeFromPowerSheet()) { host.say(com.kilon.agentvscreen.host.ThermalGuard.reason()); return }
                // 1.3.0: a flip back within 1.5 s is ignored (each flip restarts the Tailscale node).
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastFlip < 1_500L) { host.say(tr(S.overview_please_wait_before_switching_again)); return }
                lastFlip = now
                when (to) {
                    ServiceControl.State.ON -> ServiceControl.turnOn(ctx, "sheet")
                    ServiceControl.State.HIDDEN -> ServiceControl.hide(ctx, "sheet")
                    ServiceControl.State.BLOCKED -> ServiceControl.block(ctx, "sheet")
                }
                app.serviceOn = com.kilon.agentvscreen.host.Prefs.serviceOn(ctx); app.bump(); close()
            }
            ServiceChoice(Icons.Outlined.PowerSettingsNew, tr(S.overview_always_running),
                tr(S.overview_keeps_running_with_a_persistent),
                st == ServiceControl.State.ON) { pick(ServiceControl.State.ON) }
            ServiceChoice(Icons.Outlined.Bolt, tr(S.connect_on_demand),
                if (st == ServiceControl.State.HIDDEN && awake) tr(S.overview_started_by_an_agent_tap)
                else tr(S.overview_not_running_normally_starts_when),
                st == ServiceControl.State.HIDDEN) { pick(ServiceControl.State.HIDDEN) }
            ServiceChoice(Icons.Outlined.Block, tr(S.overview_off),
                tr(S.overview_everything_stops_including_public_and),
                st == ServiceControl.State.BLOCKED, danger = true) { pick(ServiceControl.State.BLOCKED) }
            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.CenterEnd) {
                LinkButton(compact = true, onClick = { close(); nav.go(Route.Lifecycle) }) {
                    Text(tr(S.close_behavior_shield_link), fontSize = 13.sp)
                }
            }
            val error = HostService.server?.lastError
            (error ?: HostService.server?.portNote)?.let { raw ->
                var expanded by remember(show, raw) { mutableStateOf(false) }
                val tint = if (error != null) Palette.stopped else MiuixTheme.colorScheme.onSurfaceVariantSummary
                LinkButton(onClick = { expanded = !expanded }) {
                    Text(tr(if (expanded) S.connect_hide else if (error != null) S.overview_service_error else S.connect_details), color = tint)
                }
                if (expanded) Note(raw, tint, Modifier.padding(horizontal = 24.dp))
            }
        }
    }
}

@Composable
private fun ServiceChoice(icon: ImageVector, title: String, sub: String, on: Boolean, danger: Boolean = false, onClick: () -> Unit) {
    val c = MiuixTheme.colorScheme
    val tint = if (danger) Palette.stopped else c.primary
    Row(Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .background(if (on) tint.copy(alpha = 0.12f) else c.surfaceContainer)
        .border(1.5.dp, if (on) tint else Color.Transparent, RoundedCornerShape(16.dp))
        .clickable(onClick = onClick).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingsIconBadge(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (on) tint else c.onSurface)
            Text(sub, fontSize = 12.5.sp, lineHeight = 17.sp, color = c.onSurfaceVariantSummary)
        }
        if (on) { Spacer(Modifier.width(8.dp)); Icon(Icons.Filled.Check, null, tint = tint, modifier = Modifier.size(20.dp)) }
    }
}

/** A row's current value, on the right before the arrow. */
@Composable
fun Value(t: String, color: Color = MiuixTheme.colorScheme.onSurfaceVariantActions) =
    Text(t, fontSize = 14.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 6.dp))

private class ThumbPool {
    val lock = Any()
    val slots = arrayOfNulls<Bitmap>(2)
    val dst = Rect()
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    var next = 0
    var disposed = false

    fun render(src: Bitmap): ImageBitmap? = synchronized(lock) {
        if (disposed || src.isRecycled || src.width <= 0 || src.height <= 0) return null
        val tw = 240
        val th = (240f * src.height / src.width).toInt().coerceAtLeast(1)
        val idx = next
        var bmp = slots[idx]
        if (bmp == null || bmp.isRecycled || bmp.width != tw || bmp.height != th) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            slots[idx] = bmp
        }
        dst.set(0, 0, tw, th)
        val ok = runCatching { Canvas(bmp).drawBitmap(src, null, dst, paint); bmp.prepareToDraw(); true }.getOrDefault(false)
        if (!ok) return null
        next = 1 - idx
        bmp.asImageBitmap()
    }

    fun recycleAll() = synchronized(lock) {
        disposed = true
        for (i in slots.indices) {
            slots[i]?.recycle()
            slots[i] = null
        }
    }
}

/**
 * A small live picture of the screen from the agent's own frames. It does not use the viewer's preview stream (the
 * floating window's): turning that off when this page closes would stop the window's picture.
 * 1.4.1-beta1: scales off the main thread into a double-buffered pair of reusable Bitmaps, recycled on dispose.
 */
@Composable
fun ScreenThumb(session: String, modifier: Modifier, corner: Dp = 10.dp) {
    val st by BackgroundOperation.state.collectAsState()
    val display = remember(session, st.displayId) { BackgroundOperation.previewDisplayFor(session) }
    val v = display?.frameVersion?.collectAsState()?.value
    val pool = remember(display) { ThumbPool() }
    var img by remember(display) { mutableStateOf<ImageBitmap?>(null) }
    DisposableEffect(pool) {
        onDispose {
            img = null
            pool.recycleAll()
        }
    }
    LaunchedEffect(display, v, pool) {
        if (display == null) { img = null; return@LaunchedEffect }
        val nextImg = withContext(Dispatchers.Default) {
            display.latestFrame()?.takeIf { !it.isRecycled && it.width > 0 }?.let { pool.render(it) }
        }
        if (nextImg != null) img = nextImg
    }
    Box(modifier.clip(RoundedCornerShape(corner)).background(Palette.ink)) {
        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}
