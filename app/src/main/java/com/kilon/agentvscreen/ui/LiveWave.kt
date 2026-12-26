package com.kilon.agentvscreen.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.live.Live
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.sin

/** Three strands of one line: how tall each swings, how often over the width, how fast and which way it runs. */
private val STRANDS = listOf(floatArrayOf(1f, 1.7f, 1f, 2.6f), floatArrayOf(0.66f, 2.4f, -1.4f, 1.8f), floatArrayOf(0.4f, 3.3f, 1.9f, 1.4f))

/** What the line shows at this moment. Read only while drawing, so that a moving line composes nothing anew. */
private class Swing {
    var user by mutableFloatStateOf(Live.sound.user)
    var model by mutableFloatStateOf(Live.sound.model)
    var run by mutableFloatStateOf(0.9f)
    var glint by mutableFloatStateOf(0.5f)
    val still get() = user < 0.01f && model < 0.01f && Live.sound.user < 0.01f && Live.sound.model < 0.01f

    fun step(sec: Float) {
        fun near(now: Float, to: Float) = now + (to - now) * (1 - Math.pow(if (to > now) 1e-9 else 2e-3, sec.toDouble()).toFloat())
        user = near(user, Live.sound.user); model = near(model, Live.sound.model)
        run = (run + sec * (2.2f + 5f * maxOf(user, model))) % (2 * PI.toFloat() * 10)
        glint = (glint + sec * 0.7f) % 1f
    }
}

/**
 * Who is heard, and how loud: the user in the page's colour, the model in the warm end of the brand's. While the model
 * thinks or works a glint runs along the line; while nothing happens it lies still.
 */
@Composable
internal fun LiveWave(live: Live.State, modifier: Modifier) {
    val m = remember { Swing() }
    val busy = live.talk == Live.Talk.PENDING || live.phase in setOf(Live.Phase.STARTING, Live.Phase.RETURNING, Live.Phase.WORKING, Live.Phase.CHECKING)
    if (shouldAnimateLook()) {
        val busyNow by rememberUpdatedState(busy)
        LaunchedEffect(Unit) {
            var last = 0L
            while (true) {
                if (!busyNow && m.still) { last = 0L; delay(40); continue }
                withFrameNanos { t -> if (last != 0L) m.step(((t - last) / 1e9f).coerceAtMost(0.1f)); last = t }
            }
        }
    }
    val c = MiuixTheme.colorScheme
    Canvas(modifier) {
        val models = m.model > m.user
        val level = maxOf(m.user, m.model)
        val hue = when { models -> listOf(Palette.brandA, Palette.asking); live.phase == Live.Phase.WORKING && level < 0.05f -> listOf(Palette.brandA, Palette.brandB); else -> listOf(Palette.brandB, c.primary) }
        val rest = if (busy) 0.10f else 0.03f
        val tall = (size.height / 2 - 3.dp.toPx()) * (rest + (1 - rest) * level)
        val mid = size.height / 2
        val n = (size.width / 3.dp.toPx()).toInt().coerceIn(8, 160)
        for ((i, s) in STRANDS.withIndex()) {
            val line = Path()
            for (p in 0..n) {
                val x = p / n.toFloat()
                val u = 2 * x - 1
                val y = mid + tall * s[0] * (1 - u * u) * (1 - u * u) * sin(2 * PI.toFloat() * s[1] * x + m.run * s[2])
                if (p == 0) line.moveTo(0f, y) else line.lineTo(x * size.width, y)
            }
            val lit = if (level > 0.05f) 1f else if (busy) 0.45f else 0.35f
            drawPath(line, Brush.horizontalGradient(0f to Color.Transparent, 0.2f to hue[0].copy(alpha = lit * (1f - 0.28f * i)), 0.8f to hue[1].copy(alpha = lit * (1f - 0.28f * i)), 1f to Color.Transparent),
                style = Stroke(s[3].dp.toPx(), cap = StrokeCap.Round))
            if (busy && i == 0) {
                val at = m.glint * 1.4f - 0.2f
                fun stop(v: Float) = v.coerceIn(0f, 1f)
                if (at > -0.18f && at < 1.18f) drawPath(line, Brush.horizontalGradient(stop(at - 0.18f) to Color.Transparent, stop(at) to hue[1], stop(at + 0.18f) to Color.Transparent), style = Stroke(3.2f.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

private fun length(ms: Int) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

/** Something said aloud, as its sound looked. While it is being said the bars run through. */
@Composable
internal fun Said(l: Live.Line, tint: Color) {
    val count = 18
    var now by remember(l.id) { mutableStateOf(List(count) { 0f }) }
    var ms by remember(l.id) { mutableIntStateOf(l.clip?.ms ?: 0) }
    if (l.open && shouldAnimateLook()) LaunchedEffect(l.id) { while (true) { now = now.drop(1) + Live.sound.user; delay(80); ms += 80 } }
    val bars = if (l.open) now else l.clip?.bars.orEmpty().map { it / 100f }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.width((bars.size * 5).dp).height(21.dp)) {
            val w = 3.dp.toPx()
            bars.forEachIndexed { i, v ->
                val h = (size.height * v).coerceAtLeast(w)
                drawRoundRect(tint, Offset(i * 5.dp.toPx(), (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
            }
        }
        Text(length(if (l.open) ms else l.clip?.ms ?: 0), fontSize = 14.sp, color = tint)
    }
}

/** The model has heard and has not answered yet. */
@Composable
internal fun Pondering(tint: Color, modifier: Modifier = Modifier) {
    val at = if (shouldAnimateLook()) rememberInfiniteTransition(label = "ponder").animateFloat(0f, 1f, infiniteRepeatable(tween(1_100, easing = LinearEasing)), label = "ponder") else null
    Canvas(modifier.padding(vertical = 7.dp).size(34.dp, 7.dp)) {
        val r = size.height / 2
        for (i in 0..2) {
            val wave = sin(((at?.value ?: 0.3f) - i * 0.16f) * 2 * PI.toFloat()).coerceAtLeast(0f)
            drawCircle(tint.copy(alpha = 0.35f + 0.65f * wave), r * (0.72f + 0.28f * wave), Offset(r + i * (size.width - 2 * r) / 2, r))
        }
    }
}
