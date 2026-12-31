package com.kilon.agentvscreen.ui

import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import com.kilon.agentvscreen.S
import androidx.compose.foundation.layout.offset
import com.kilon.agentvscreen.steps
import com.kilon.agentvscreen.tr

import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.ime
import com.kilon.agentvscreen.core.VScreenTyping
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.kilon.agentvscreen.api.Turns
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.VScreenHandoff
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.cmd.Teach
import com.kilon.agentvscreen.host.UserAsk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.hypot

/**
 * The background screen full screen, as a native page: edge-to-edge and immersive, the picture fitted with the same
 * breathing border as the floating window. Hold the picture 0.5 s to take over; then taps, long presses and swipes go
 * to the background screen, and the bar gives back, typing and the hand-back. What is done once in a while is behind one
 * button at the top.
 */
class FullscreenActivity : PageActivity() {
    override val closeWhenHidden = true
    // The floating window shows the same picture: it steps aside while this page is in front.

    /** 1.3 示教: opened from an agent's "show me how" (UserAsk TEACH): take over (1.4.0-beta4: to get ready, not recording yet). */
    private val teachAsk = mutableIntStateOf(-1)
    /** 1.4.0-beta4: opened to answer this question (its card comes first). */
    private val askOpen = mutableIntStateOf(-1)
    /** 1.4.0-beta11: which pane this page shows (the live screen, or saving a lesson). Switching never starts a page. */
    private val pane = mutableStateOf(Pane.LIVE)
    private fun paneOf(i: android.content.Intent?) = runCatching { Pane.valueOf(i?.getStringExtra(Surface.EXTRA) ?: "") }.getOrNull()
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent); teachAsk.intValue = intent.getIntExtra("teach_ask", -1); askOpen.intValue = intent.getIntExtra("ask", askOpen.intValue)
        setIntent(intent)
        paneOf(intent)?.let { pane.value = it; Surface.report(it) }
        sayNow.value = intent.getBooleanExtra(Surface.SAY, false); if (sayNow.value) BriefPlace.ball = false
    }
    /** 1.4.0-beta12: opened from the floating window's 说一句: the card opens with its box. */
    private val sayNow = mutableStateOf(false)
    private val obscuredGuard = ObscuredTouchGuard()
    @Volatile private var guardObscuredTouches = false
    override fun onStart() { super.onStart(); Surface.report(pane.value) }
    override fun onStop() { obscuredGuard.reset(); Surface.report(null); super.onStop() }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!guardObscuredTouches) {
            obscuredGuard.reset()
            return super.dispatchTouchEvent(ev)
        }
        return when (obscuredGuard.evaluate(ev.actionMasked, ObscuredTouchGuard.isObscured(ev))) {
            ObscuredTouchGuard.Decision.ALLOW -> super.dispatchTouchEvent(ev)
            ObscuredTouchGuard.Decision.REJECT -> true
            ObscuredTouchGuard.Decision.CANCEL_AND_REJECT -> {
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                true
            }
        }
    }

    /** System bars: shown while saving or holding the screen (so the system's own edge gestures stay the system's). */
    private fun bars(hidden: Boolean, darkTheme: Boolean = false) = WindowInsetsControllerCompat(window, window.decorView).run {
        isAppearanceLightStatusBars = !darkTheme
        isAppearanceLightNavigationBars = !darkTheme
        if (hidden) { hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
        else show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MainDisplay.moved(this)) return
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { back() }
        })
        teachAsk.intValue = intent.getIntExtra("teach_ask", -1)
        askOpen.intValue = intent.getIntExtra("ask", -1)
        paneOf(intent)?.let { pane.value = it }
        sayNow.value = intent.getBooleanExtra(Surface.SAY, false); if (sayNow.value) BriefPlace.ball = false
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bars(true)
        setContent {
            AvsTheme {
                val s by BackgroundOperation.state.collectAsState()
                val lesson by Teach.lesson.collectAsState()
                val session = s.ownerSessionId
                val p by pane
                val screenUp = session != null && s.displayId != null
                val saving = lesson is com.kilon.agentvscreen.cmd.Lesson.Review || lesson is com.kilon.agentvscreen.cmd.Lesson.Ending
                // DESIGN §2.3: the screen went away: a lesson waiting to be saved keeps this page (its save pane);
                // otherwise the page closes as before. Saved or discarded on the save pane: back to the floating window.
                LaunchedEffect(screenUp, saving, p) {
                    when {
                        p == Pane.REVIEW && !saving -> back()
                        !screenUp && saving -> { pane.value = Pane.REVIEW; Surface.report(Pane.REVIEW) }
                        !screenUp -> back()
                    }
                }
                val takenOver = s.takeoverSessionId != null
                val darkTheme = isSystemInDarkTheme()
                LaunchedEffect(p, takenOver, darkTheme) { bars(p == Pane.LIVE && !takenOver, darkTheme) }
                var liveDemand by remember { mutableStateOf(ProtectionDemand.LIVE_OPEN) }
                var reviewDemand by remember { mutableStateOf(ProtectionDemand.LIVE_OPEN) }
                val activeDemand = when {
                    p == Pane.REVIEW -> reviewDemand
                    session != null -> liveDemand
                    else -> ProtectionDemand.LIVE_OPEN
                }
                val protection = rememberWindowProtection(window, activeDemand) { phase ->
                    guardObscuredTouches = phase.guardObscuredTouches
                }
                val rootBg = MiuixTheme.colorScheme.surface
                when {
                    p == Pane.REVIEW -> when (val l = lesson) {
                        is com.kilon.agentvscreen.cmd.Lesson.Review -> Box(Modifier.fillMaxSize().background(rootBg)) {
                            ReviewPane(
                                r = l.result,
                                screenGone = l.screenGone || !screenUp,
                                onProtectionDemand = { reviewDemand = it },
                                onLeave = { back() },
                                onAgain = {
                                    if (Teach.again()) { pane.value = Pane.LIVE; Surface.report(Pane.LIVE) }
                                    else toast(tr(S.fullscreen_activity_background_screen_closed_cannot_record))
                                },
                            )
                        }
                        else -> Box(Modifier.fillMaxSize().background(rootBg), contentAlignment = Alignment.Center) {
                            LaunchedEffect(Unit) { reviewDemand = ProtectionDemand.LIVE_OPEN }
                            Text(
                                tr(S.fullscreen_activity_writing_down_the_steps),
                                fontSize = 15.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                    session != null -> FullScreen(session, protection) { liveDemand = it }
                }
            }
        }
    }

    private fun toast(msg: String) = runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }

    @Composable
    private fun FullScreen(
        session: String,
        protection: WindowProtectionHandle,
        onProtectionDemand: (ProtectionDemand) -> Unit,
    ) {
        val s by BackgroundOperation.state.collectAsState()
        // While its app is on the main screen there is nothing here to look at or to touch.
        val with = withUser(s)
        val mode = modeOf(s, with)
        val takenOver = mode == Mode.TAKEOVER && with == null
        var typing by remember { mutableStateOf(false) }
        var hold by remember { mutableFloatStateOf(0f) }
        var holdAt by remember { mutableStateOf(Offset.Zero) }
        var hintAt by remember { mutableLongStateOf(0L) }
        var appLabel by remember { mutableStateOf<String?>(null) }
        var left by remember { mutableLongStateOf(-1L) }
        LaunchedEffect(s.displayId, s.operating, with?.pkg) {
            if (with != null) { appLabel = with.app; return@LaunchedEffect }
            val id = s.displayId ?: return@LaunchedEffect
            appLabel = withContext(Dispatchers.IO) {
                runCatching { VScreenShell.topPackage(id) }.getOrNull()?.let { pkg ->
                    com.kilon.agentvscreen.core.VScreenOwnership.label(this@FullscreenActivity, pkg)
                }
            }
        }
        LaunchedEffect(session) { while (true) { left = Turns.leftMs(session) ?: -1L; delay(1000) } }
        val lesson by Teach.lesson.collectAsState()
        val prepId = (lesson as? com.kilon.agentvscreen.cmd.Lesson.Ready)?.askId
        val paused = (lesson as? com.kilon.agentvscreen.cmd.Lesson.Recording)?.paused == true
        // 1.4.0-beta5: what a hand-back does to a lesson is decided in one place (Teach.onTakeoverEnded), for every way back.
        LaunchedEffect(takenOver) { if (!takenOver) typing = false }
        val teachN = (lesson as? com.kilon.agentvscreen.cmd.Lesson.Recording)?.steps
        val recording = teachN != null
        // 1.4.0-beta4: the one request in front: the lesson under way, else the question this page was opened for, else the newest.
        val waiting = pendingAsks()
        val focus by askOpen
        val req: UserAsk.Ask? = when {
            recording -> Teach.recAskId()?.let { UserAsk.byId(it) }
            prepId != null -> UserAsk.byId(prepId)?.takeIf { it.live }
            // 2.1.0-beta1: a result question belongs to the screen and session it was asked on. One from another
            // session or an earlier screen is not shown here (and not refused for the user): it waits or expires.
            else -> waiting.filter { it.kind != UserAsk.Kind.FIELD || (it.session == session && it.fieldGeneration == s.generation) }
                .let { mine -> mine.firstOrNull { it.id == focus } ?: mine.firstOrNull() }
        }
        val fieldAsk = req?.takeIf { it.kind == UserAsk.Kind.FIELD && !recording && prepId == null }
        val fieldMark = remember(session, s.generation, fieldAsk?.id) {
            FieldMarkState().apply { if (fieldAsk != null) reset(fieldAsk.id) }
        }
        val fieldSelecting = fieldAsk != null && !fieldMark.finding
        val demand = when {
            fieldAsk != null -> when {
                fieldMark.finding -> ProtectionDemand.LIVE_OPEN
                fieldMark.loading -> ProtectionDemand.CAPTURE_NEUTRAL
                else -> ProtectionDemand.REVIEW_SECURE
            }
            else -> ProtectionDemand.LIVE_OPEN
        }
        LaunchedEffect(demand) { onProtectionDemand(demand) }
        DisposableEffect(Unit) { onDispose { onProtectionDemand(ProtectionDemand.LIVE_OPEN) } }
        BackHandler(enabled = fieldMark.finding) {
            fieldMark.find(false)
            if (BackgroundOperation.state.value.takeoverSessionId == session) BackgroundOperation.userResume()
            fieldMark.requestRead(sendAfter = false)
        }
        if (fieldAsk != null) FieldSelectionRead(
            state = fieldMark,
            session = session,
            generation = s.generation,
            captureReady = protection.phase.captureReady,
        ) { current ->
            val foregroundOk = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                window.decorView.hasWindowFocus()
            if (fieldAsk.live && foregroundOk) {
                UserAsk.answerField(this@FullscreenActivity, fieldAsk.id, current)
                if (fieldAsk.live) fieldMark.problem = tr(S.field_changed)
            }
        }
        val hideControls = fieldAsk != null
        LaunchedEffect(hideControls) { if (hideControls) typing = false }
        // 1.4.0-beta5: every new request opens unfolded. The folded ball was kept from an earlier request (and folded
        // by itself during a lesson), so a lesson's Start and a text question's Send were hidden behind it.
        LaunchedEffect(req?.id, recording, prepId) { BriefPlace.ball = false; BriefPlace.open = true }
        // 1.4.0-beta15 (rainbow): once there was time to read it (longer text, longer time), the card shrinks by itself
        // to the ball at the top right, out of the picture's way; a tap on the ball opens it again. Not while the user
        // is writing a reply or stepping through field selection.
        LaunchedEffect(req?.id, recording, prepId, sayNow.value) {
            val r = req ?: return@LaunchedEffect
            if (sayNow.value || r.kind == UserAsk.Kind.FIELD) return@LaunchedEffect
            delay((2_500L + (r.title.length + r.detail.length) * 80L).clampIn(4_000L, 12_000L))
            if (!sayNow.value) BriefPlace.ball = true
        }
        val mark = remember { MarkState() }
        val marking = req != null && !recording && (req.kind == UserAsk.Kind.POINT || req.kind == UserAsk.Kind.AREA) && !mark.finding && !takenOver
        var picSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        var picAt by remember { mutableStateOf(Offset.Zero) }
        val gi = WindowInsets.systemGestures
        val win = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
        val ld = androidx.compose.ui.platform.LocalLayoutDirection.current
        val edges = GestureEdges(gi.getLeft(LocalDensity.current, ld).toFloat(), gi.getTop(LocalDensity.current).toFloat(),
            gi.getRight(LocalDensity.current, ld).toFloat(), gi.getBottom(LocalDensity.current).toFloat(), win.width.toFloat(), win.height.toFloat())
        fun markReply(): org.json.JSONObject? {
            val a = mark.a ?: return null
            val w = picSize.width.toFloat(); val h = picSize.height.toFloat()
            if (w <= 0f || h <= 0f) return null
            fun scr(o: Offset) = pictureToScreen(o.x.clampIn(0f, w - 1), o.y.clampIn(0f, h - 1), android.graphics.RectF(0f, 0f, w, h))
            return when (req?.kind) {
                UserAsk.Kind.POINT -> scr(a)?.let { (x, y) -> org.json.JSONObject().put("kind", "point").put("x", x).put("y", y) }
                UserAsk.Kind.AREA -> { val b = mark.b ?: return null; if (kotlin.math.hypot(a.x - b.x, a.y - b.y) < 12f) return null
                    val p = scr(a) ?: return null; val q = scr(b) ?: return null
                    org.json.JSONObject().put("kind", "area").put("x1", minOf(p.first, q.first)).put("y1", minOf(p.second, q.second)).put("x2", maxOf(p.first, q.first)).put("y2", maxOf(p.second, q.second)) }
                else -> null
            }
        }
        val askId by teachAsk
        LaunchedEffect(askId) {
            val a = UserAsk.byId(askId) ?: return@LaunchedEffect
            teachAsk.intValue = -1
            Teach.beginFor(a)
        }

        // 1.3.0-beta17: the picture is the fixed floor of the page. Its place depends only on the title bar above and
        // the button row below at rest, never on the keyboard, the typing box, a question or the request card: those
        // float over it (beta16 squeezed the picture into whatever space they left, a thumbnail once the keyboard
        // opened). Floating things never leak through: each is a hit target of its own (eatTouches / clickable /
        // its drag), and Compose gives a touch only to the topmost thing it lands on. The request card folds into the
        // ball in the bar as soon as the user touches the picture, so it never hides what they are about to tap.
        val density = LocalDensity.current
        val cs = MiuixTheme.colorScheme
        val neutralVeil = cs.surfaceContainer
        // Turned, there is width to spare and no height: the buttons stand at the side.
        val wide = win.width > win.height
        var menu by remember { mutableStateOf(false) }
        BackHandler(enabled = menu) { menu = false }
        val showCard = req != null || recording || prepId != null
        Box(Modifier.fillMaxSize().background(cs.surface)) {
            // The picture, fitted, with its border.
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(Edge.clear).padding(top = BAR + 8.dp, start = 14.dp,
                bottom = if (wide || hideControls) 14.dp else BAR + 24.dp, end = if (wide && !hideControls) BAR + 24.dp else 14.dp),
                contentAlignment = Alignment.Center) {
                val aspect = Overlay.aspect()
                val boxAspect = maxWidth / maxHeight
                val pw = if (aspect > boxAspect) maxWidth else maxHeight * aspect
                val ph = pw / aspect
                Box(Modifier.size(pw, ph).glowBorder(mode, 22.dp, width = 3.dp, pad = 10.dp)) {
                    val liveInputReady = protection.phase.showLivePreview && demand == ProtectionDemand.LIVE_OPEN &&
                        !fieldSelecting && with == null
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(22.dp)).background(neutralVeil).onSizeChanged { picSize = it }
                        .onGloballyPositioned { picAt = it.positionInWindow() }
                        .pointerInput(session, takenOver, marking, liveInputReady, edges) {
                            if (!liveInputReady) return@pointerInput
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                // 1.4.0-beta11 (DESIGN §4.1): a finger that starts in the system's gesture area (home,
                                // back, the status bar) is the system's: never sent to the screen, never a lesson step.
                                if (takenOver && edges.has(down.position + picAt)) return@awaitEachGesture
                                // 1.4.0-beta4: answering point / area: the finger marks the live picture instead.
                                if (marking) {
                                    mark.a = down.position; mark.b = down.position
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull() ?: break
                                        if (req?.kind == UserAsk.Kind.AREA) mark.b = ch.position else mark.a = ch.position
                                        ch.consume()
                                        if (!ch.pressed) break
                                    }
                                    return@awaitEachGesture
                                }
                                val t0 = SystemClock.uptimeMillis()
                                // 1.2.0-beta2: while the user controls the screen the finger is sent as it moves
                                // (UserTouch), not replayed as one swipe after it lifts.
                                val live = takenOver && map(down.position, size.width.toFloat(), size.height.toFloat())
                                    ?.let { com.kilon.agentvscreen.core.UserTouch.down(session, it.first, it.second) } == true
                                var end = down.position
                                var moved = false
                                var held = false
                                var ended = false
                                try {
                                    while (true) {
                                        val ev = withTimeoutOrNull(16L) { awaitPointerEvent() }
                                        val elapsed = SystemClock.uptimeMillis() - t0
                                        if (!takenOver && !moved && !held) {
                                            hold = ((elapsed - 100L) / 400f).clampIn(0f, 1f); holdAt = down.position
                                            if (hold >= 1f) {
                                                held = true; hold = 0f
                                                BackgroundOperation.beginTakeover(session)
                                            }
                                        }
                                        if (ev == null) continue
                                        // Track the original down pointer and check isConsumed BEFORE calling consume():
                                        // Compose UI 1.12 turns Android ACTION_CANCEL into a pre-consumed pressed=false change.
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        val cancelledByCompose = !ch.pressed && ch.isConsumed
                                        end = ch.position
                                        if (live && ch.pressed) map(end, size.width.toFloat(), size.height.toFloat())?.let { com.kilon.agentvscreen.core.UserTouch.move(it.first, it.second) }
                                        if (hypot(end.x - down.position.x, end.y - down.position.y) > viewConfiguration.touchSlop) { moved = true; hold = 0f }
                                        if (takenOver && !cancelledByCompose) ch.consume()
                                        if (!ch.pressed) { ended = !cancelledByCompose; break }
                                    }
                                } finally {
                                    hold = 0f
                                    if (live && !ended) com.kilon.agentvscreen.core.UserTouch.cancel()
                                }
                                if (live && ended) {
                                    val b = map(end, size.width.toFloat(), size.height.toFloat())
                                    com.kilon.agentvscreen.core.UserTouch.up(b?.first ?: -1, b?.second ?: -1)
                                } else if (takenOver) {
                                } else if (!held && !moved) hintAt = SystemClock.uptimeMillis()
                            }
                        }) {
                        if (protection.phase.showLivePreview && demand == ProtectionDemand.LIVE_OPEN) {
                            VScreenLiveFrame(session, Modifier.fillMaxSize())
                        } else if (fieldSelecting && protection.phase.showSensitiveContent) {
                            if (fieldMark.capture != null) {
                                FieldSelectionFrame(fieldMark, Modifier.fillMaxSize())
                            } else {
                                Box(Modifier.fillMaxSize().background(neutralVeil))
                            }
                        } else {
                            // Opaque neutral veil during HIDING_FOR_CAPTURE / NEUTRAL_CAPTURE / SECURING_FOR_REVIEW:
                            // zero sensitive pixels visible while FLAG_SECURE is being cleared or committed.
                            Box(Modifier.fillMaxSize().background(neutralVeil), contentAlignment = Alignment.Center) {
                                if (fieldMark.loading || protection.phase == ProtectionPhase.SECURING_FOR_REVIEW) {
                                    CircularProgressIndicator(color = cs.primary)
                                }
                            }
                        }
                        Covered(with.takeIf { !fieldSelecting }) { WithUserCover(it, 1.45f, Modifier.fillMaxSize()) }
                        if (marking) Canvas(Modifier.fillMaxSize()) {
                            val pa = mark.a; val pb = mark.b
                            if (req?.kind == UserAsk.Kind.POINT && pa != null) {
                                drawCircle(Color(0x55000000), 34f, pa); drawCircle(Palette.asking, 26f, pa, style = Stroke(6f))
                            } else if (pa != null && pb != null) {
                                val tl = Offset(minOf(pa.x, pb.x), minOf(pa.y, pb.y)); val sz = Size(kotlin.math.abs(pa.x - pb.x), kotlin.math.abs(pa.y - pb.y))
                                drawRect(Palette.asking.copy(alpha = 0.18f), tl, sz); drawRect(Palette.asking, tl, sz, style = Stroke(5f))
                            }
                        }
                        if (hold > 0f) Canvas(Modifier.fillMaxSize()) {
                            val r = 40.dp.toPx()
                            drawCircle(Color(0x66000000), r + 8f, holdAt)
                            drawArc(Palette.takeover, -90f, 360f * hold, false, topLeft = Offset(holdAt.x - r, holdAt.y - r), size = Size(r * 2, r * 2),
                                style = Stroke(width = 8f, cap = StrokeCap.Round))
                        }
                    }
                }
            }

            // 1.4.0-beta4: turn the page to landscape and back, whatever the phone's rotation lock says (a
            // landscape app is small on an upright page). Without recreating the page: the takeover goes on.
            val lesson = recording || prepId != null // ended with 完成 / 不教 on the strip, not by closing the screen
            val runs = mode == Mode.ACTING || mode == Mode.STANDBY
            val more = buildList {
                // 示教: record what you do here as steps an agent can run again (its controls are on the card).
                if (takenOver && !lesson && !mark.finding) add(Key(Icons.Filled.FiberManualRecord, tr(S.fullscreen_activity_teach_record_what_you_do), fg = Palette.stopped) {
                    if (Teach.start(session, null, null)) toast(tr(if (Teach.recAskId() != null) S.fullscreen_activity_recording_do_it_as_usual else S.fullscreen_activity_recording_no_agent_is_waiting))
                })
                if (mode == Mode.STOPPED && with == null) add(Key(Icons.Filled.PhoneAndroid, tr(S.fullscreen_activity_move_to_main_screen), onClick = ::toMain))
                if (wide || s.screenWidth > s.screenHeight) add(Key(Icons.Filled.ScreenRotation, tr(if (wide) S.fullscreen_activity_switch_to_portrait else S.fullscreen_activity_switch_to_landscape)) {
                    requestedOrientation = if (wide) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                })
                if (!lesson && !runs) add(Key(Icons.Filled.Close, tr(S.fullscreen_activity_close_screen)) {
                    com.kilon.agentvscreen.host.CloseBehavior.onWindowClose(applicationContext, session = session, fromFullscreen = true); back()
                })
            }
            LaunchedEffect(more.size) { if (more.size < 2) menu = false }

            // Top block: the bar, and the request card floating under it when at the top.
            val topBtnBg = cs.surfaceContainer.copy(alpha = 0.94f)
            val topBtnFg = cs.onSurface
            Column(Modifier.fillMaxWidth().clearOfTop()) {
            Row(Modifier.fillMaxWidth().height(BAR).padding(horizontal = Edge.corner), verticalAlignment = Alignment.CenterVertically) {
                // 1.4.0-beta11: 小窗 only leaves the page; a lesson goes on in the floating window (it never stops one).
                Circle(Icons.Filled.CloseFullscreen, tr(S.fullscreen_activity_small_window), topBtnBg, topBtnFg, cs.dividerLine) { back() }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(appLabel ?: tr(S.fullscreen_activity_background_screen), color = cs.onSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.scrollIfLong())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (mode == Mode.ACTING) Brush.sweepGradient(Palette.rainbow) else SolidColor(Palette.of(mode))))
                        Spacer(Modifier.width(5.dp))
                        val word = if (recording) tr(S.fullscreen_activity_recording_a_routine, teachN, steps(teachN)) else if (prepId != null) tr(S.fullscreen_activity_getting_ready_to_show) else if (with != null) Palette.word(mode) else s.agentTitle ?: (Palette.word(mode) + if (mode == Mode.STANDBY && left >= 0) (" · " + tr(S.fullscreen_activity_power_save_in, left / 60000, "%02d".format((left / 1000) % 60))) else "")
                        Text(
                            word,
                            color = cs.onSurfaceVariantSummary,
                            fontSize = 12.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                            style = androidx.compose.ui.text.TextStyle(
                                platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                                lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                                    alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                                    trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
                                ),
                            ),
                            modifier = Modifier.scrollIfLong(),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                if (more.size > 1) Circle(Icons.Filled.MoreHoriz, tr(S.fullscreen_activity_more), topBtnBg, topBtnFg, cs.dividerLine) { menu = !menu }
                else more.firstOrNull()?.let { Circle(it.icon, it.label, topBtnBg, it.fg ?: topBtnFg, cs.dividerLine, it.onClick) }
                if (runs && !lesson) { Spacer(Modifier.width(8.dp)); Pill(tr(S.fullscreen_activity_stop_agent), Icons.Filled.Stop, Palette.stopped, Color.White) { BackgroundOperation.userStop() } }
            }

            // 1.3.0-beta14: what the agent asked to be shown, in full, while the user shows it.
            if (showCard && !BriefPlace.ball && !BriefPlace.bottom) RequestCard(req, session, recording, prepId != null && !recording, teachN ?: 0, paused, takenOver, mark, ::markReply,
                Modifier.padding(start = 14.dp, end = 14.dp, bottom = 4.dp), onFold = { BriefPlace.ball = true }, onMove = { BriefPlace.bottom = true }, atBottom = false, startSaying = sayNow.value, fieldMark = fieldMark, fieldRevealProtected = protection.phase.showSensitiveContent)
            }

            // 1.4.0-beta7 (rainbow: the card over the page could not be moved; earlier versions folded it into a button
            // that could be dragged): folded, the request is a ball floating over the picture, dragged anywhere, tapped
            // to open again.
            if (showCard && BriefPlace.ball) {
                Box(Modifier.align(Alignment.TopEnd).clearOfTop().padding(top = BAR + 10.dp, end = Edge.corner)
                    .offset { androidx.compose.ui.unit.IntOffset(BriefPlace.dx.toInt(), BriefPlace.dy.toInt()) }
                    .size(52.dp).glassSheet(CircleShape).border(1.5.dp, cs.primary.copy(alpha = 0.55f), CircleShape)
                    .pointerInput(Unit) { detectDragGestures { ch, d -> ch.consume(); BriefPlace.dx += d.x; BriefPlace.dy += d.y } }
                    .clickable { BriefPlace.ball = false; BriefPlace.open = true },
                    contentAlignment = Alignment.Center) { AskMark(30f) }
            }

            // Hint.
            var now by remember { mutableLongStateOf(0L) }
            LaunchedEffect(hintAt) { now = SystemClock.uptimeMillis(); delay(2600); now = SystemClock.uptimeMillis() }
            AnimatedVisibility(now - hintAt < 2500 && hintAt > 0, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
                Text(tr(S.fullscreen_activity_hold_the_picture_0_5), color = cs.onSurface, fontSize = 13.sp,
                    modifier = Modifier.glassSheet(RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
            }

            // What is used all the time, three at most: the keyboard the user types on has its own delete and enter.
            fun keys() = buildList {
                val green = Color(0xFF052E1C)
                fun hand(busy: Boolean = false, label: String = tr(S.fullscreen_activity_hand_back_to_agent), icon: ImageVector = Icons.Filled.SmartToy, go: () -> Unit) =
                    add(Key(icon, label, Palette.takeover.copy(alpha = if (busy) 0.5f else 1f), green, named = true) { if (!busy) go() })
                if (with != null) {
                    add(Key(Icons.AutoMirrored.Filled.OpenInNew, tr(S.overview_open), named = true) { openOnMain(this@FullscreenActivity, with) })
                    hand(with.busy, with.handBack, with.mark) { giveBack(applicationContext, "full screen") }
                } else if (takenOver) {
                    add(Key(Icons.AutoMirrored.Filled.ArrowBack, tr(S.app_back)) { vscreenUserInput(session) { Teach.key("back"); VScreenShell.key(it, "back") } })
                    add(Key(Icons.Filled.Keyboard, tr(S.fullscreen_activity_type), if (typing) cs.primary else null, if (typing) cs.onPrimary else null) { typing = !typing })
                    if (!recording && prepId == null && !mark.finding) hand { BackgroundOperation.userResume() }
                } else {
                    if (mode == Mode.STOPPED) hand { BackgroundOperation.userResume() }
                    add(Key(Icons.Filled.TouchApp, tr(S.fullscreen_activity_take_over), cs.primary, cs.onPrimary, named = true) { BackgroundOperation.beginTakeover(session) })
                    if (mode != Mode.STOPPED) add(Key(Icons.Filled.PhoneAndroid, tr(S.fullscreen_activity_move_to_main_screen), named = true, onClick = ::toMain))
                }
            }

            // Bottom block: floats over the picture and rides on top of the keyboard.
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(Edge.clear.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom).union(WindowInsets.ime)).padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showCard && !BriefPlace.ball && BriefPlace.bottom) RequestCard(req, session, recording, prepId != null && !recording, teachN ?: 0, paused, takenOver, mark, ::markReply,
                    onFold = { BriefPlace.ball = true }, onMove = { BriefPlace.bottom = false }, atBottom = true, startSaying = sayNow.value, fieldMark = fieldMark, fieldRevealProtected = protection.phase.showSensitiveContent)
                if (typing && !hideControls) {
                    // 1.4.0-beta13 (rainbow): no box of ours: the keyboard button brings up the user's own keyboard,
                    // connected to an invisible editor that writes what the keyboard commits into the screen's focused
                    // field (FieldMirror, as the 1.3 box did). Closing the keyboard ends typing.
                    val mirror = remember(session) { FieldMirror(session) }
                    var view by remember { mutableStateOf<ScreenImeView?>(null) }
                    LaunchedEffect(view) {
                        val v = view ?: return@LaunchedEffect
                        val f = withContext(Dispatchers.IO) { BackgroundOperation.state.value.displayId?.let { VScreenTyping.fieldNow(it) } }
                        mirror.adopt(f); v.secret = f?.password == true; v.reset(f?.text.orEmpty()); v.open()
                        if (f == null) toast(tr(S.fullscreen_activity_tap_the_input_box_on))
                        // Follow the field when it changes by itself (another box tapped, the app cleared or filled it).
                        while (true) {
                            delay(800)
                            if (mirror.busy()) continue
                            val g = withContext(Dispatchers.IO) { BackgroundOperation.state.value.displayId?.let { VScreenTyping.fieldNow(it) } }
                            if (g != null && mirror.follow(g)) { v.secret = g.password; v.reset(g.text) }
                        }
                    }
                    // The keyboard went away (its own hide key, back): typing is over.
                    val imeUp = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                    var wasUp by remember { mutableStateOf(false) }
                    LaunchedEffect(imeUp) { if (imeUp) wasUp = true else if (wasUp) { delay(250); typing = false } }
                    DisposableEffect(Unit) { onDispose { Teach.commitTyping(); view?.close() } }
                    AndroidView({ c -> ScreenImeView(c,
                        onText = { t -> mirror.push(t) },
                        onKey = { k -> if (k == "enter") Teach.commitTyping(); vscreenUserInput(session) { Teach.key(k); VScreenShell.key(it, k) } },
                    ).also { view = it } }, Modifier.size(1.dp).alpha(0f))
                }
                if (!wide && !hideControls) KeyRow(keys())
            }
            if (wide && !hideControls) Column(Modifier.align(Alignment.CenterEnd).windowInsetsPadding(Edge.clear).padding(end = 12.dp).eatTouches().glassSheet(CircleShape).padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) { keys().forEach { Round(it) } }

            if (menu) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { menu = false } })
            AnimatedVisibility(menu, Modifier.align(Alignment.TopEnd).clearOfTop().padding(top = BAR, end = Edge.corner), enter = fadeIn(), exit = fadeOut()) { More(more, Modifier) { menu = false } }
        }
    }

    /** What is done once in a while. */
    @Composable
    private fun More(keys: List<Key>, modifier: Modifier, done: () -> Unit) = Column(modifier.width(IntrinsicSize.Max).eatTouches().glassSheet(RoundedCornerShape(22.dp)).padding(vertical = 6.dp)) {
        keys.forEach { k ->
            Row(Modifier.fillMaxWidth().clickable { done(); k.onClick() }.padding(horizontal = 18.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(k.icon, null, tint = k.fg ?: MiuixTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
                Text(k.label, color = MiuixTheme.colorScheme.onSurface, fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }

    /** Names where there is room; in a language that needs more, the main one keeps its name. */
    @Composable
    private fun KeyRow(keys: List<Key>) = BoxWithConstraints(contentAlignment = Alignment.Center) {
        val measure = rememberTextMeasurer()
        val density = LocalDensity.current
        val all = maxWidth >= with(density) { keys.map { if (it.named) measure.measure(it.label, PILL).size.width.toDp() + PILL_AROUND else KEY }.fold(12.dp + GAP * (keys.size - 1)) { a, b -> a + b } }
        val main = keys.firstOrNull { it.named && it.bg != null }
        Row(Modifier.eatTouches().glassSheet(CircleShape).padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GAP)) {
            keys.forEach { k -> if (k.named && (all || k === main)) Pill(k.label, k.icon, k.back(), k.fg ?: MiuixTheme.colorScheme.primary, if (all) Modifier else Modifier.weight(1f, fill = false), k.onClick) else Round(k) }
        }
    }

    @Composable
    private fun Round(k: Key) = Circle(k.icon, k.label, k.back(), k.fg ?: MiuixTheme.colorScheme.onSurface, onClick = k.onClick)
    @Composable
    private fun Key.back() = bg ?: MiuixTheme.colorScheme.secondaryContainer

    /** The page's app goes to the phone's own screen; this page closes behind it. */
    private fun toMain() {
        val session = BackgroundOperation.state.value.ownerSessionId ?: return
        Thread {
            val (ok, msg) = runCatching { VScreenHandoff.userToMain(applicationContext, session) }.getOrElse { false to (it.message ?: tr(S.fullscreen_activity_failed)) }
            toast(msg); if (ok) runOnUiThread { back() }
        }.start()
    }

    private fun androidx.compose.ui.input.pointer.PointerInputScope.map(p: Offset, w: Float, h: Float): Pair<Int, Int>? {
        val r = android.graphics.RectF(0f, 0f, w, h)
        return pictureToScreen(p.x.clampIn(0f, w - 1), p.y.clampIn(0f, h - 1), r)
    }
}

/** The height of the bars above and below the picture, and of a button in them. */
private val BAR = 60.dp
private val KEY = 44.dp
private val GAP = 8.dp
private val PILL = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
/** Of a pill, all but its words. */
private val PILL_AROUND = 58.dp

/** Something the page's bars offer. [named]: its label is shown where there is room. */
private class Key(val icon: ImageVector, val label: String, val bg: Color? = null, val fg: Color? = null, val named: Boolean = false, val onClick: () -> Unit)

@Composable
private fun Circle(icon: ImageVector, desc: String, bg: Color, tint: Color = Color.White, borderColor: Color = Color.Transparent, onClick: () -> Unit) {
    Box(
        Modifier.size(KEY).clip(CircleShape).background(bg)
            .then(if (borderColor != Color.Transparent) Modifier.border(1.dp, borderColor, CircleShape) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, desc, tint = tint, modifier = Modifier.size(21.dp))
    }
}

@Composable
private fun Pill(label: String, icon: ImageVector, bg: Color, fg: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.height(KEY).clip(CircleShape).background(bg).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = fg, style = PILL, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

/** Runs [op] with the display id off the main thread, only while [sessionId] holds the screen (接管). */
/** The user's typing goes out on one lane, in order, newest value only (a burst of keystrokes is one write). */
private val typingLane = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vscreen-typing").apply { isDaemon = true } }

/** 1.3.0-beta14: keeps the full screen box and the screen's focused field the same. */
internal class FieldMirror(private val session: String) {
    /** What the screen's field reads, as far as we know. */
    @Volatile var sent = ""
    private var start = ""
    private var key: String? = null
    @Volatile private var editAt = 0L
    private val latest = java.util.concurrent.atomic.AtomicReference<String?>(null)

    fun adopt(f: VScreenTyping.FieldNow?) { sent = f?.text.orEmpty(); start = sent; key = f?.key }
    /** The user typed in the last moment, or a write is on its way: do not follow the field now. */
    fun busy() = SystemClock.uptimeMillis() - editAt < 1_500 || latest.get() != null

    fun push(v: String) {
        editAt = SystemClock.uptimeMillis()
        latest.set(v)
        typingLane.execute {
            val x = latest.getAndSet(null) ?: return@execute
            val st = BackgroundOperation.state.value
            val id = st.displayId ?: return@execute
            if (st.takeoverSessionId != session) return@execute
            // 1.3.0 (test M): the lesson's "before typing" screen is read before the first character lands.
            if (x != start) runCatching { Teach.beforeTyping()?.get(1500, java.util.concurrent.TimeUnit.MILLISECONDS) }
            runCatching { com.kilon.agentvscreen.core.Control.asUser { VScreenTyping.setField(id, x, sent) } }.onSuccess { sent = x; Teach.typingNow(if (x != start) x else null) }
        }
    }

    /** The field changed by itself: true when the box should show [g]. Another field: what was typed is one step. */
    fun follow(g: VScreenTyping.FieldNow): Boolean {
        if (g.key != key) { Teach.commitTyping(); key = g.key; start = g.text; sent = g.text; return true }
        if (g.password || g.text == sent) return false
        sent = g.text; start = g.text; Teach.typingNow(null)
        return true
    }
}

/** Where the request card is (kept while the app runs): top or bottom, open or one line, or a ball in the bar. */
private object BriefPlace {
    var open by mutableStateOf(true)
    var bottom by mutableStateOf(false)
    var ball by mutableStateOf(false)
    var dx by mutableFloatStateOf(0f)
    var dy by mutableFloatStateOf(0f)
}

internal fun vscreenUserInput(sessionId: String, op: (Int) -> Unit) {
    val s = BackgroundOperation.state.value
    val id = s.displayId ?: return
    if (s.takeoverSessionId != sessionId) return
    // 1.4.2-beta6: the user's own keys and typing: not fenced like the agent's.
    Thread { runCatching { com.kilon.agentvscreen.core.Control.asUser { op(id) } } }.apply { isDaemon = true; name = "vscreen-user-input" }.start()
}

/** The system's gesture areas along the window's edges (window pixels). */
internal data class GestureEdges(val l: Float, val t: Float, val r: Float, val b: Float, val w: Float, val h: Float) {
    fun has(p: Offset): Boolean = w > 0f && h > 0f && (p.x < l || p.y < t || p.x > w - r || p.y > h - b)
}
