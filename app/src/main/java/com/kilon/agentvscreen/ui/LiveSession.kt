package com.kilon.agentvscreen.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.host.UserAsk
import com.kilon.agentvscreen.live.Live
import com.kilon.agentvscreen.live.LivePrefs
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The state of a session in a word, and its colour. */
internal fun phaseWord(live: Live.State): Pair<String, Color> = when {
    live.phase == Live.Phase.OFF -> tr(S.live_ended) to Palette.idle
    live.phase == Live.Phase.ASKING -> tr(S.live_asking) to Palette.asking
    live.phase == Live.Phase.CHECKING -> tr(S.live_checking) to Palette.asking
    live.phase == Live.Phase.HELD -> tr(S.look_you_are_in_control) to Palette.takeover
    live.talk == Live.Talk.USER -> tr(S.live_listening) to Palette.brandB
    live.talk == Live.Talk.MODEL -> tr(S.live_speaking) to Palette.asking
    // What is said from the tap on is kept until the connection stands.
    live.phase == Live.Phase.STARTING -> tr(if (live.mic) S.live_connecting_go_ahead else S.live_connecting) to Palette.standby
    live.phase == Live.Phase.RETURNING -> tr(S.live_returning) to Palette.standby
    live.talk == Live.Talk.PENDING -> tr(S.live_thinking) to Palette.of(Mode.ACTING)
    live.phase == Live.Phase.WORKING -> tr(S.live_working) to Palette.of(Mode.ACTING)
    else -> tr(if (live.mic) S.live_go_ahead else S.live_your_turn) to Palette.standby
}

/** While a page of ours shows the screen, the floating window would only lie on top of the same picture. */
@Composable
internal fun FloatingWindowAside() {
    val visible = LocalUiVisible.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    DisposableEffect(visible, lifecycle) {
        var aside = false
        fun put(v: Boolean) { if (v != aside) { aside = v; Live.pageShown(v); Overlay.fullscreenShown(v) } }
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_START) put(true) else if (e == Lifecycle.Event.ON_STOP) put(false) }
        if (visible) lifecycle?.addObserver(o)
        onDispose { lifecycle?.removeObserver(o); put(false) }
    }
}

/** A running session: the screen as large as it gets, what can be done about it beside it, what is said under it. */
@Composable
internal fun SessionView(live: Live.State, bottom: Dp, onOptions: () -> Unit, picture: (@Composable () -> Unit)? = null) {
    val s by BackgroundOperation.state.collectAsState()
    if (live.on && s.displayId != null && s.ownerSessionId == Live.SESSION) FloatingWindowAside()
    val view = LocalView.current
    val up = live.phase != Live.Phase.STARTING
    var was by remember { mutableStateOf(up) }
    // Connected: felt, because someone who is talking does not read.
    LaunchedEffect(up) { if (up && !was && live.voice) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM); was = up }
    val ime = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
    val ratio = if (s.screenHeight > 0) s.screenWidth.toFloat() / s.screenHeight else 0.4514f
    BoxWithConstraints(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).statusBarsPadding().padding(bottom = maxOf(bottom, ime + 8.dp))) {
        val wide = maxWidth >= 600.dp
        val stage = @Composable { m: Modifier -> Stage(live, s, ratio, m, picture) }
        if (wide) Row(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
            Column(Modifier.weight(1.1f).fillMaxHeight()) { StatusLine(live, onOptions); stage(Modifier.weight(1f)) }
            Spacer(Modifier.width(24.dp))
            Column(Modifier.weight(1f).fillMaxHeight().padding(top = 16.dp)) {
                Talk(live, Modifier.weight(1f).fillMaxWidth())
                Questions()
                Dock(live)
            }
        } else Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            StatusLine(live, onOptions)
            stage(Modifier.weight(1f))
            Questions()
            Talk(live, Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(max = if (ime > 0.dp) 84.dp else 148.dp))
            Dock(live)
        }
    }
}

@Composable
private fun StatusLine(live: Live.State, onOptions: () -> Unit) {
    val c = MiuixTheme.colorScheme
    val (word, dot) = phaseWord(live)
    val now = rememberNow(time = Clock::monoMs)
    Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Dot(dot, 9.dp)
            Text(word, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 9.dp).weight(1f, fill = false))
            val sec = ((now - live.since) / 1000).coerceAtLeast(0)
            if (live.since > 0) Text("%d:%02d".format(sec / 60, sec % 60), fontSize = 14.sp, color = c.onSurfaceVariantSummary, modifier = Modifier.padding(start = 10.dp))
        }
        IconButton(onClick = onOptions) { Icon(Icons.Outlined.Tune, tr(S.live_options)) }
    }
}

@Composable
private fun Stage(live: Live.State, s: BackgroundOperation.State, ratio: Float, modifier: Modifier, picture: (@Composable () -> Unit)?) {
    val ctx = LocalContext.current.applicationContext
    val c = MiuixTheme.colorScheme
    val mine = s.displayId != null && s.ownerSessionId == Live.SESSION
    val shape = RoundedCornerShape(20.dp)
    val glow = when {
        live.phase == Live.Phase.HELD -> Mode.TAKEOVER
        live.phase == Live.Phase.WORKING -> Mode.ACTING
        !mine -> Mode.IDLE
        else -> Mode.STANDBY
    }
    val screen = @Composable { m: Modifier ->
        Box(m.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1f).glowBorder(glow, 20.dp, pad = 7.dp).clip(shape).background(c.secondaryContainer)
            .clickable(enabled = mine) { Surface.openLive(ctx) }, contentAlignment = Alignment.Center) {
            when {
                picture != null -> picture()
                mine -> VScreenLiveFrame(Live.SESSION, Modifier.fillMaxSize(), subtitles = false)
                else -> Icon(LiveIcon, null, tint = c.primary.copy(alpha = 0.3f), modifier = Modifier.size(64.dp).swells())
            }
        }
    }
    if (ratio < 1f) Row(modifier.fillMaxWidth().padding(vertical = 8.dp).wrapContentHeight(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.Bottom) {
        // As far from the edge as the buttons are wide, so the screen stands in the middle.
        Spacer(Modifier.width(62.dp))
        screen(Modifier.weight(1f, fill = false))
        Column(Modifier.padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { Controls(live, s, mine) }
    } else Column(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        screen(Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Controls(live, s, mine) }
    }
}

/** Everything that can be done about the session, one tap each; what does not apply now is not there. */
@Composable
private fun Controls(live: Live.State, s: BackgroundOperation.State, mine: Boolean) {
    val ctx = LocalContext.current
    val c = MiuixTheme.colorScheme
    val senses by LivePrefs.senses.collectAsState()
    val marks by Live.board.marks.collectAsState()
    if (marks.any { !it.subtitle }) RoundButton(Icons.Filled.LayersClear, tr(S.live_clear_marks), c.primary) { Live.clearMarks() }
    if (mine) RoundButton(Icons.Filled.Fullscreen, tr(S.overlay_full_screen), c.primary) { Surface.openLive(ctx.applicationContext) }
    if (live.voice) {
        val on = LivePrefs.Sense.VOICE in senses
        RoundButton(if (on) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, tr(S.live_voice_reply), c.primary) { LivePrefs.set(ctx, LivePrefs.Sense.VOICE, !on) }
    }
    if (mine) {
        if (s.takeoverSessionId != null) RoundButton(Icons.Filled.SmartToy, tr(S.fullscreen_activity_hand_back_to_agent), Palette.takeover, filled = true) { BackgroundOperation.userResume() }
        else RoundButton(Icons.Filled.PanTool, tr(S.fullscreen_activity_take_over), c.primary) { if (BackgroundOperation.beginTakeover(Live.SESSION)) Surface.openLive(ctx.applicationContext) }
    }
}

/** Follows the user's voice before there is a picture to show. */
@Composable
private fun Modifier.swells(): Modifier {
    if (!shouldAnimateLook()) return this
    val size = remember { Animatable(1f) }
    LaunchedEffect(Unit) { while (true) { size.animateTo(1f + 0.35f * Live.sound.user, tween(90)); delay(20) } }
    return graphicsLayer { scaleX = size.value; scaleY = size.value }
}

@Composable
internal fun RoundButton(icon: ImageVector, label: String, tint: Color, filled: Boolean = false, onClick: () -> Unit) =
    Box(Modifier.size(48.dp).clip(CircleShape).background(if (filled) tint else MiuixTheme.colorScheme.secondaryContainer).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = if (!filled) tint else if (tint == MiuixTheme.colorScheme.primary) MiuixTheme.colorScheme.onPrimary else Color.White, modifier = Modifier.size(22.dp))
    }

/** What waits for the user's yes: here, because the floating window that would show it is aside. */
@Composable
private fun Questions() {
    val asks = pendingAsks().filter { it.session == Live.SESSION }
    AnimatedVisibility(asks.isNotEmpty()) { asks.firstOrNull()?.let { Question(it, asks.size) } }
}
@Composable
private fun Question(a: UserAsk.Ask, count: Int) = AskQuick(a, count, 1.15f, Modifier.fillMaxWidth().padding(top = 10.dp))

/** What was said, the newest in view. */
@Composable
internal fun Talk(live: Live.State, modifier: Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(live.lines, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    Column(modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        live.lines.forEach { Bubble(it) }
        if (live.talk == Live.Talk.PENDING) Pondering(MiuixTheme.colorScheme.primary,
            Modifier.clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)).background(MiuixTheme.colorScheme.surfaceContainer).padding(horizontal = 14.dp, vertical = 9.dp))
    }
}

@Composable
internal fun Bubble(l: Live.Line) {
    val c = MiuixTheme.colorScheme
    when (l.who) {
        Live.Who.USER -> Box(Modifier.fillMaxWidth().padding(start = 48.dp), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.clip(RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp)).background(c.primary).padding(horizontal = 14.dp, vertical = 9.dp)) {
                if (l.spoken) Said(l, c.onPrimary) else Text(l.text, fontSize = 15.sp, lineHeight = 21.sp, color = c.onPrimary)
            }
        }
        Live.Who.MODEL -> Box(Modifier.fillMaxWidth().padding(end = 48.dp)) {
            Text(if (l.open) l.text + " ▍" else l.text, fontSize = 15.sp, lineHeight = 21.sp, color = c.onSurface,
                modifier = Modifier.clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)).background(c.surfaceContainer).padding(horizontal = 14.dp, vertical = 9.dp))
        }
        Live.Who.NOTE -> Text(l.text, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.stopped, modifier = Modifier.padding(horizontal = 6.dp))
    }
}

/** Where the user talks to the model: by voice while the microphone is on, in writing while it is off. */
@Composable
private fun Dock(live: Live.State) {
    val c = MiuixTheme.colorScheme
    var text by rememberSaveable { mutableStateOf("") }
    val talk = rememberTalk { Live.mic(true) }
    fun send() { text.trim().takeIf { it.isNotEmpty() }?.let { Live.say(it); text = "" } }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (LivePrefs.provider(LocalContext.current).voice) RoundButton(if (live.voice && !live.mic) Icons.Filled.MicOff else Icons.Filled.Mic, tr(S.live_talk), c.primary, filled = live.mic) { if (live.mic) Live.mic(false) else talk() }
        if (live.mic) Box(Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(28.dp)).background(c.secondaryContainer.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
            LiveWave(live, Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 5.dp))
        } else AvsField(text, { text = it }, tr(S.live_say_more), Modifier.weight(1f).widthIn(min = 0.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), onSubmit = ::send)
        if (!live.mic && text.isNotBlank()) RoundButton(Icons.Filled.ArrowUpward, tr(S.live_send), c.primary, filled = true) { send() }
        else RoundButton(Icons.Filled.Stop, tr(S.connect_stop), Palette.stopped, filled = true) { Live.end() }
    }
}
