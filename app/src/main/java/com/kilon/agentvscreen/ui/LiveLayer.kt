package com.kilon.agentvscreen.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.live.Live
import com.kilon.agentvscreen.live.LiveMark
import com.kilon.agentvscreen.live.LivePainter
import com.kilon.agentvscreen.live.LivePrefs
import kotlinx.coroutines.delay

/** How many pixels at the bottom of a picture are covered by what is shown over it. */
internal val LocalFoot = androidx.compose.runtime.compositionLocalOf { 0 }

/** What a realtime model draws over the screen, and where it points: laid over the picture of the screen, wherever that is shown. */
@Composable
internal fun LiveLayer(subtitles: Boolean, modifier: Modifier = Modifier) {
    val marks by Live.board.marks.collectAsState()
    val live by Live.state.collectAsState()
    val senses by LivePrefs.senses.collectAsState()
    LiveLayer(marks, live.pointer.takeIf { LivePrefs.Sense.POINTER in senses }, subtitles, modifier)
}

@Composable
internal fun LiveLayer(marks: List<LiveMark>, pointer: Live.Pointer?, subtitles: Boolean, modifier: Modifier = Modifier) = Box(modifier.fillMaxSize().clipToBounds()) {
    val painter = remember { LivePainter() }
    val foot = LocalFoot.current
    if (marks.isNotEmpty()) Canvas(Modifier.fillMaxSize().graphicsLayer {}) {
        // In a small window letters in proportion to the screen could not be read.
        val least = 10.5.sp.toPx()
        drawIntoCanvas { painter.marks(it.nativeCanvas, size.width, size.height, marks, subtitles, least, foot.toFloat()) }
    }
    if (pointer != null) PointerLayer(painter, pointer)
}

/** The pointer glides to where the model puts it; a tap leaves a ring that grows and fades. Left alone it steps back. */
@Composable
private fun PointerLayer(painter: LivePainter, p: Live.Pointer) {
    val move = shouldAnimateLook()
    val at = remember { Animatable(Offset(p.x, p.y), Offset.VectorConverter) }
    val ring = remember { Animatable(1f) }
    val seen = remember { Animatable(1f) }
    LaunchedEffect(p.x, p.y) { if (move) at.animateTo(Offset(p.x, p.y), spring(dampingRatio = 0.86f, stiffness = 900f, visibilityThreshold = Offset(0.0005f, 0.0005f))) else at.snapTo(Offset(p.x, p.y)) }
    LaunchedEffect(p.taps) { if (p.taps > 0 && move) { ring.snapTo(0f); ring.animateTo(1f, tween(420)) } }
    LaunchedEffect(p) { seen.snapTo(1f); if (move) { delay(4_000); seen.animateTo(0.4f, tween(600)) } }
    Canvas(Modifier.fillMaxSize().graphicsLayer {}) {
        val u = painter.unit(size.width, size.height)
        val tip = Offset(at.value.x * size.width, at.value.y * size.height)
        if (ring.value < 1f) drawCircle(Palette.brand.copy(alpha = 0.55f * (1f - ring.value)), (6f + 24f * ring.value) * u, tip, style = Stroke(2.4f * u))
        drawIntoCanvas { painter.pointer(it.nativeCanvas, tip.x, tip.y, u, p.down, alpha = seen.value) }
    }
}
