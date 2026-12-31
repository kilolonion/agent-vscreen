package com.kilon.agentvscreen.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.ManualScreen
import com.kilon.agentvscreen.core.VScreenOwnership
import com.kilon.agentvscreen.tr
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The app of the background screen that the user has on the main screen, for every place that shows that screen: the
 * floating window (large, small and folded), the full screen page, the home page and the Skydive page. Each asked by
 * itself, or did not ask, so the small window went on showing the page the app had left while the large one said that it
 * was with the user.
 */
internal class WithUser(val app: String, val pkg: String, val icon: ImageBitmap?, val manual: Boolean, val busy: Boolean) {
    /** On the user's own screen there is no agent to hand anything to: the app is only put back. */
    val handBack: String get() = tr(if (manual) S.overlay_put_back else S.fullscreen_activity_hand_back_to_agent)
    val mark get() = if (manual) Icons.Filled.PhoneAndroid else Icons.Filled.SmartToy
}

@Composable
internal fun withUser(s: BackgroundOperation.State): WithUser? {
    val given by VScreenOwnership.given.collectAsState()
    val returning by VScreenOwnership.returning.collectAsState()
    val ctx = LocalContext.current
    val g = given.values.firstOrNull { it.session == s.ownerSessionId && !it.agentMovedOn } ?: return null
    val (name, icon) = appOf(g.pkg)
    return WithUser(name ?: VScreenOwnership.label(ctx, g.pkg), g.pkg, icon, ManualScreen.isManual(g.session), g.pkg in returning)
}

/** [modeOf], and yours while its app is with you, whatever the agent is doing meanwhile. */
internal fun modeOf(s: BackgroundOperation.State, with: WithUser?): Mode = modeOf(s).let { if (with != null && it != Mode.STOPPED) Mode.TAKEOVER else it }

/** Brings [w]'s app to the front of the main screen. */
internal fun openOnMain(ctx: Context, w: WithUser) = openOnMain(ctx, w.pkg)

internal fun openOnMain(ctx: Context, pkg: String) {
    // Another user's copy is not ours to start; the shell may.
    if (com.kilon.agentvscreen.core.AppId.user(pkg) != null) { Thread { com.kilon.agentvscreen.core.VScreenHandoff.showOnMain(pkg) }.start(); return }
    ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { MainDisplay.start(ctx, it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** The one "Hand back" of every surface. It takes a moment; when the system refuses the move, it says so. */
internal fun giveBack(ctx: Context, by: String) {
    val app = ctx.applicationContext
    Thread({ VScreenOwnership.giveBack(app, by)?.let { sayShort(app, it) } }, "vscreen-give-back").apply { isDaemon = true }.start()
}

internal fun sayShort(ctx: Context, line: String) {
    if (line.isNotEmpty()) Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, line, Toast.LENGTH_LONG).show() }
}

/** In place of the picture while [w]'s app is on the main screen: where it went, not only that it is gone. [brief]: for a small window; [named] false: the name is said beside it. */
@Composable
internal fun WithUserCover(w: WithUser, k: Float, modifier: Modifier, brief: Boolean = false, named: Boolean = true) {
    val c = MiuixTheme.colorScheme
    // Once, when it goes: the app slides from the empty screen behind to the one in front.
    val gone = remember { Animatable(0f) }
    val still = !shouldAnimateLook()
    LaunchedEffect(Unit) { gone.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 120f)) }
    Backdrop(Palette.brand, Palette.takeover, modifier) {
        TwoScreens(w.icon, if (still) 1f else gone.value, (if (brief) 66 * k else 112 * k).dp)
        if (!named) return@Backdrop
        Spacer(Modifier.height((if (brief) 8 * k else 16 * k).dp))
        Text(w.app, color = c.onSurface, fontSize = (if (brief) 12 * k else 17 * k).sp, lineHeight = (if (brief) 15 * k else 22 * k).sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!brief) {
            Spacer(Modifier.height((7 * k).dp))
            Text(tr(S.with_user_on_your_main_screen), color = greenText(), fontSize = (11.5f * k).sp, lineHeight = (15 * k).sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Palette.takeover.copy(alpha = 0.16f)).padding(horizontal = (10 * k).dp, vertical = (4 * k).dp))
        }
    }
}

/** In place of the picture while no app is on the background screen. It sizes itself: it is shown from a thumbnail to a whole page. */
@Composable
internal fun EmptyScreenCover(modifier: Modifier) = Backdrop(Palette.brand, Palette.standby, modifier) {
    BoxWithConstraints(contentAlignment = Alignment.Center) {
        val k = (minOf(maxWidth, 400.dp) / 200.dp).coerceIn(0.4f, 1.4f)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            GhostPhone(Modifier.size((44 * k).dp, (84 * k).dp))
            Spacer(Modifier.height((12 * k).dp))
            Text(tr(S.live_frame_no_app_is_running_on), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = (12 * k).coerceAtLeast(8f).sp, lineHeight = (16 * k).coerceAtLeast(10f).sp,
                fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The app's soft violet ground, running into [to], with a light of each colour in two corners. */
@Composable
private fun Backdrop(from: Color, to: Color, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val dark = isSystemInDarkTheme()
    val base = if (dark) listOf(Color(0xFF1E1B33), Color(0xFF14181F)) else listOf(Color(0xFFF6F3FF), Color(0xFFFFFFFF))
    val glow = if (dark) 0.30f else 0.24f
    Column(modifier.drawBehind {
        drawRect(Brush.verticalGradient(base))
        drawRect(Brush.radialGradient(listOf(from.copy(alpha = glow), Color.Transparent), Offset(size.width * 0.08f, size.height * 0.16f), size.width * 0.95f))
        drawRect(Brush.radialGradient(listOf(to.copy(alpha = glow), Color.Transparent), Offset(size.width * 0.95f, size.height * 0.80f), size.width * 1.05f))
    }.padding(8.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally, content = content)
}

/** The green of the state, dark enough to be read on its own tint. */
@Composable
private fun greenText() = if (isSystemInDarkTheme()) Color(0xFF7FE8C1) else Color(0xFF0B7A55)

/** The background screen with nothing on it: the phone of the folded tab, as an outline. */
@Composable
private fun GhostPhone(modifier: Modifier) {
    val line = Palette.brand
    Canvas(modifier) {
        val r = CornerRadius(size.width * 0.20f); val w = size.width * 0.035f
        drawRoundRect(line.copy(alpha = 0.10f), cornerRadius = r)
        drawRoundRect(line.copy(alpha = 0.55f), cornerRadius = r, style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(w * 3.2f, w * 2.6f))))
        bar(line.copy(alpha = 0.45f))
    }
}

private fun DrawScope.bar(color: Color) {
    val w = size.width * 0.30f; val h = size.width * 0.045f
    drawRoundRect(color, Offset((size.width - w) / 2, size.height - size.width * 0.12f), Size(w, h), CornerRadius(h / 2))
}

/** The background screen behind, empty, and the main one in front with [icon] on it; [t] 0..1: how far the icon has come. */
@Composable
private fun TwoScreens(icon: ImageBitmap?, t: Float, size: Dp) {
    val dark = isSystemInDarkTheme()
    val shape = RoundedCornerShape(size * 0.095f)
    Box(Modifier.size(size, size * 0.90f)) {
        GhostPhone(Modifier.align(Alignment.TopStart).offset(size * 0.10f, size * 0.04f).size(size * 0.36f, size * 0.70f).rotate(-9f))
        Box(Modifier.align(Alignment.TopStart).offset(size * 0.44f, size * 0.10f).size(size * 0.42f, size * 0.80f)
            .shadow(size * 0.12f, shape, ambientColor = Palette.takeover, spotColor = Palette.takeover)
            .background(if (dark) Color(0xFF262A3D) else Color.White, shape)
            .border(size * 0.018f, Brush.verticalGradient(listOf(Palette.takeover, Palette.takeover.copy(alpha = 0.55f))), shape)
            .drawBehind { bar(Palette.takeover.copy(alpha = 0.8f)) })
        // From the middle of the one to the middle of the other, over a small arch.
        val x = 0.28f + (0.65f - 0.28f) * t; val y = 0.39f + (0.47f - 0.39f) * t - 0.16f * (4 * t * (1 - t)).coerceAtLeast(0f)
        val badge = size * 0.27f
        Box(Modifier.offset(size * x - badge / 2, size * y - badge / 2)) { AppBadge(icon, badge) }
    }
}
