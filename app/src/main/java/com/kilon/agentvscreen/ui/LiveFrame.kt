package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.S
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.VScreenOwnership
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** [vscreen] The live picture of the background screen (floating window and full screen). [subtitles]: with what a realtime model says over it. */
@Composable
fun VScreenLiveFrame(sessionId: String, modifier: Modifier = Modifier, subtitles: Boolean = true) {
    // Follow the session's CURRENT screen. Before, the frame only recomposed on the old screen's
    // frame counter: after a rebuild (orientation / restart) the window kept the released screen
    // and showed "loading" or a stale picture forever, while the agent worked on the new one.
    val st = BackgroundOperation.state.collectAsState().value
    var tick by remember { mutableIntStateOf(0) }
    val display = remember(sessionId, st.displayId, st.ownerSessionId, tick) { BackgroundOperation.previewDisplayFor(sessionId) }
    LaunchedEffect(sessionId, display) {
        while (true) {
            delay(1000)
            if (BackgroundOperation.previewDisplayFor(sessionId) !== display) { tick++; break }
        }
    }
    if (display == null) {
        Box(modifier.background(Color(0xFFF2F2F7)), contentAlignment = Alignment.Center) {
            Text(tr(S.live_frame_no_background_screen_right_now), fontSize = 11.sp, color = Color.Gray)
        }
        return
    }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    // 1.2.0-beta2: the viewer's own pictures, at the size shown and at a rate made for eyes (30 a second while the
    // user controls the screen, 20 while watching), instead of the agent's full-size frames at 8 a second.
    val fast = st.takeoverSessionId == sessionId
    val viewer = remember { Any() }
    DisposableEffect(display, viewer) { onDispose { display.clearPreview(viewer) } }
    val long = maxOf(viewSize.width, viewSize.height)
    LaunchedEffect(display, fast, long) {
        if (long > 0) display.setPreview(viewer, if (fast) 33L else 50L, long)
        else display.clearPreview(viewer)
    }
    // An empty frame can be the last one a page change sends, now or while this viewer was hidden: ask for the picture.
    LaunchedEffect(display) {
        while (true) { display.revive(); delay(250) }
    }
    // Recompose on each new frame while this composable is on screen.
    val shown = display.previewVersion.collectAsState().value
    val preview = remember(display, shown) { display.previewFrame() }
    val frame = preview ?: run {
        val version = display.frameVersion.collectAsState().value
        remember(display, version) { display.latestFrame() }
    }
    // A blank picture: the app has left, or shows nothing yet. The last picture stays until it is known which.
    val flat = remember(display, shown) { display.previewFlat }
    val empty by VScreenOwnership.empty.collectAsState()
    var blankFor by remember(display) { mutableStateOf(false) }
    LaunchedEffect(display, flat != null) {
        blankFor = false
        if (flat == null) return@LaunchedEffect
        withContext(Dispatchers.IO) { VScreenOwnership.lookNow() }
        delay(500)
        blankFor = true
    }

    Box(
        modifier
            .background(Color.White)
            .onSizeChanged { viewSize = it },
        contentAlignment = Alignment.Center,
    ) {
        if (frame != null && !frame.isRecycled) {
            // A white loading page with a little text is content and is drawn; only a truly flat one is held back and labelled.
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            if (flat != null && blankFor) Box(Modifier.fillMaxSize().background(Color(flat)), contentAlignment = Alignment.BottomCenter) {
                Text(
                    tr(S.live_frame_the_background_screen_is_blank),
                    fontSize = 9.sp, color = Color.Gray,
                    modifier = Modifier.background(Color(0xCCFFFFFF)).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Text(tr(S.live_frame_loading), fontSize = 9.sp, color = Color.Gray)
            }
        }
        androidx.compose.animation.AnimatedVisibility(empty, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) { EmptyScreenCover(Modifier.fillMaxSize()) }
        if (com.kilon.agentvscreen.live.Live.isLive(sessionId)) LiveLayer(subtitles)
    }
}
