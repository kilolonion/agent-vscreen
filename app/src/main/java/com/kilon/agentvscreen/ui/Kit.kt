package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.core.Clock

import com.kilon.agentvscreen.S
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.Icon
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.tr

/*
 * 1.3 beta3: the app's one design system. Everything is glass on a soft violet backdrop: cards in the app, the
 * question card on the floating window and the full screen, the folded tab. One accent family (the brand violet),
 * with the state colours (standby blue, takeover green, stopped red, asking orchid) only as small signals.
 * Text is short where it is shown; the long explanations live behind a "?" ([Help]).
 */

object Glass {
    /** Backdrop blur needs RuntimeShader (API 33) and hardware drawing; screenshot tests draw in software and turn it off. */
    @Volatile var blurOk: Boolean = android.os.Build.VERSION.SDK_INT >= 33

    /** Brand violet gradient accent used for small circular marks & letter badges. */
    val accent = Brush.horizontalGradient(listOf(Color(0xFF6C5CE7), Color(0xFF9B7BFF)))
}

/**
 * 1.3.0-beta17: glass for what FLOATS over content (a dialog, a bar over a scrolling list). Nearly opaque, tinted
 * violet, with a soft shadow so floating overlays over the live screen stay legible against any app behind them.
 */
@Composable
fun Modifier.glassSheet(shape: Shape = RoundedCornerShape(28.dp)): Modifier {
    val dark = isSystemInDarkTheme()
    val fill = if (dark) Brush.verticalGradient(listOf(Color(0xF7272B44), Color(0xFA1A1D2E)))
        else Brush.verticalGradient(listOf(Color(0xFAFCFBFF), Color(0xF7F3F0FF)))
    val edge = if (dark) Brush.verticalGradient(listOf(Color(0x40FFFFFF), Color(0x14FFFFFF)))
        else Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0x80C9C0F5)))
    return this.shadow(24.dp, shape, ambientColor = Color(0x405B4BDB), spotColor = Color(0x405B4BDB))
        .clip(shape).background(fill).border(1.dp, edge, shape)
}

/**
 * 1.3.0-beta17: this element is a hit target of its own. Compose gives a touch to the topmost sibling it lands on, so a
 * card or button bar drawn over the live picture takes the touch and the picture under it never sees it (never sent to
 * the background screen, never recorded in a lesson). Its own buttons still get their taps: nothing is consumed here.
 */
/**
 * 2.0.0-beta15: the current time, redrawn every [everyMs]. A countdown that only reads System.currentTimeMillis() is
 * drawn once and freezes (the beta13 test saw "还剩 9:59" for half a minute): read this instead.
 */
@Composable
fun rememberNow(everyMs: Long = 1000L, time: () -> Long = Clock::wallMs): Long {
    var now by remember { androidx.compose.runtime.mutableLongStateOf(time()) }
    androidx.compose.runtime.LaunchedEffect(everyMs) { while (true) { kotlinx.coroutines.delay(everyMs); now = time() } }
    return now
}

/** A one-line title too long for its room scrolls through twice, then rests at its start; one that fits stays still. Not for ever: see [slowClock]. */
@Composable
fun Modifier.scrollIfLong(): Modifier =
    if (shouldAnimateLook()) this.basicMarquee(iterations = 2, initialDelayMillis = 1500, repeatDelayMillis = 2000, velocity = 28.dp)
    else this

fun Modifier.eatTouches(): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        while (awaitPointerEvent().changes.any { it.pressed }) Unit
    }
}

/** A small "?" that opens the explanation: the long words live here, not under every setting. */
@Composable
fun Help(title: String, body: String, tint: Color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceVariantActions) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.size(32.dp).clip(CircleShape).clickable { open = true }, contentAlignment = Alignment.Center) {
        Icon(Icons.AutoMirrored.Outlined.HelpOutline, tr(S.kit_about_this), tint = tint, modifier = Modifier.size(18.dp))
    }
    if (open) GlassDialog(
        onDismissRequest = { open = false },
        title = { DialogTitle(title) },
        text = { Text(body, fontSize = 14.sp, lineHeight = 21.sp) },
        confirmButton = { LinkButton(onClick = { open = false }) { Text(tr(S.app_ok)) } },
    )
}

/** A switch row (miuix switch preference): title, a few words under it, the "?" when there is more to say. */
@Composable
fun SwitchRow(title: String, sub: String? = null, checked: Boolean, help: String? = null, icon: ImageVector? = null, onChange: (Boolean) -> Unit) {
    top.yukonga.miuix.kmp.preference.SwitchPreference(
        checked = checked, onCheckedChange = onChange, title = title, summary = sub,
        startAction = if (icon != null) { { SettingsIconBadge(icon) } } else null,
        endActions = { if (help != null) Help(title, help) },
        insideMargin = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
    )
}

/** Match the 16.dp preference inset and reserve the trailing check even when unselected. */
@Composable
internal fun SelectRow(
    title: String,
    selected: Boolean,
    icon: ImageVector? = null,
    summary: String? = null,
    /** The summary tells the choices apart, so it is there before one is made. */
    summaryAlways: Boolean = false,
    /** Not a choice yet: says so at the end and leads to the page where it becomes one. */
    goes: String? = null,
    onClick: () -> Unit,
) {
    val c = MiuixTheme.colorScheme
    val bg by animateColorAsState(if (selected) c.primary.copy(alpha = 0.08f) else Color.Transparent, tween(180), label = "rowBg")
    val color by animateColorAsState(if (selected) c.primary else c.onSurface, tween(180), label = "rowTitle")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(12.dp)).background(bg)
            .then(if (goes != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) SettingsIconBadge(icon, selected = selected)
        Column(Modifier.weight(1f)) {
            Text(title, style = MiuixTheme.textStyles.body1, color = color,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
            if (summary != null) AnimatedVisibility(
                visible = (selected || summaryAlways) && summary.isNotBlank(),
                enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically(),
            ) {
                Text(summary, style = MiuixTheme.textStyles.footnote1, color = c.onSurfaceVariantSummary)
            }
        }
        if (goes != null) {
            Value(goes)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = c.onSurfaceVariantActions, modifier = Modifier.size(20.dp))
        } else Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(
                visible = selected, enter = fadeIn() + scaleIn(initialScale = 0.7f),
                exit = fadeOut() + scaleOut(targetScale = 0.7f),
            ) {
                Icon(Icons.Filled.Check, null, tint = c.primary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** A short grey line. One line where it can be. */
@Composable
fun Note(t: String, color: Color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier: Modifier = Modifier) =
    Text(t, fontSize = 12.sp, lineHeight = 17.sp, color = color, modifier = modifier.fillMaxWidth())

/**
 * Unified pill button for floating sheets, request cards and overlay strips, matching the main app's white-purple
 * Miuix palette: solid primary violet for the main action, quiet lavender secondaryContainer for secondary actions.
 */
@Composable
fun GlassPill(label: String, primary: Boolean, k: Float = 1f, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = MiuixTheme.colorScheme
    val bg = if (primary) c.primary else c.secondaryContainer
    val fg = if (primary) c.onPrimary else c.primary
    val borderColor = if (primary) Color.Transparent else c.dividerLine
    Box(
        modifier.clip(RoundedCornerShape(50))
            .background(bg)
            .then(if (!primary) Modifier.border(1.dp, borderColor, RoundedCornerShape(50)) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = (12 * k).dp, vertical = (7 * k).dp),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.text.BasicText(label,
            style = androidx.compose.ui.text.TextStyle(color = fg, fontSize = (12.5f * k).sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = (9 * k).sp, maxFontSize = (12.5f * k).sp))
    }
}
