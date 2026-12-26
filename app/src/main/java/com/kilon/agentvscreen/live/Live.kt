package com.kilon.agentvscreen.live

import android.annotation.SuppressLint
import android.content.Context
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.cmd.Call
import com.kilon.agentvscreen.cmd.VScreenOffloadHandler
import com.kilon.agentvscreen.cmd.doLaunch
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.Guard
import com.kilon.agentvscreen.core.ManualScreen
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.host.AppFront
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.ThermalGuard
import com.kilon.agentvscreen.host.UserAsk
import com.kilon.agentvscreen.host.quiet
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The one realtime session: the user talks or writes to a vendor's model in the app, and it drives the background screen
 * while they do something else. Like [ManualScreen] it is an ordinary turn on the one screen, owned by a reserved session
 * name, so everything the app already does for a turn (the floating window, takeover, Stop, records, thermal limits, the
 * idle release) holds for it too. The vendor's part is a [LiveProvider]; its commands go through [LiveHands].
 */
object Live {
    const val SESSION = "@live"
    fun isLive(session: String?): Boolean = session == SESSION

    enum class Phase {
        OFF, STARTING, READY, WORKING,
        /** The model waits for the user's yes. */
        ASKING,
        /** The vendor checks something; nothing is done meanwhile. */
        CHECKING,
        /** The user has the screen. */
        HELD,
        /** The connection dropped and is taken up again. */
        RETURNING,
    }
    enum class Who { USER, MODEL, NOTE }
    /** Something said aloud: how long it took, and its shape for the eye ([bars], 0 to 100). The sound itself is not kept. */
    data class Clip(val ms: Int, val bars: List<Int>) {
        operator fun plus(o: Clip) = Clip(ms + o.ms, squeezed((bars + o.bars).map { it / 100f }))
    }
    /** [id], [open]: a line that is still being written or said. [clip]: it was said, and nobody told us the words. */
    data class Line(val who: Who, val text: String, val id: String? = null, val open: Boolean = false, val clip: Clip? = null) {
        val spoken get() = who == Who.USER && text.isEmpty() && (open || clip != null)
    }
    /** Who is heard at this moment. */
    enum class Talk {
        NOBODY, USER,
        /** The user has spoken, the model has not answered in any way yet. */
        PENDING,
        MODEL,
    }
    /** Where the model points, as a share of the screen. [taps] counts its taps, so that each one can be seen. */
    data class Pointer(val x: Float, val y: Float, val down: Boolean, val taps: Int = 0)
    data class State(
        val phase: Phase = Phase.OFF,
        val voice: Boolean = false,
        val mic: Boolean = false,
        val talk: Talk = Talk.NOBODY,
        val pointer: Pointer? = null,
        val lines: List<Line> = emptyList(),
        val fault: LiveFault? = null,
        /** When it began ([Clock.monoMs]). */
        val since: Long = 0L,
    ) { val on: Boolean get() = phase != Phase.OFF }

    private val _state = MutableStateFlow(State())
    val state = _state.asStateFlow()
    /** What the model has drawn over the screen. */
    val board = LiveBoard()
    val sound = LiveSound()

    @SuppressLint("StaticFieldLeak") // the application context
    @Volatile private var run: Run? = null
    private val pages = AtomicInteger()
    internal fun pageShown(visible: Boolean) { pages.addAndGet(if (visible) 1 else -1) }

    /**
     * One session's worker and its place in the row. The next session's worker, never the UI, waits until this one has let
     * go of the screen; even one that was stopped at once waits its turn.
     */
    internal class Turn(previous: Turn? = null) {
        private val before = previous?.done
        private val done = CountDownLatch(1)
        @Volatile private var thread: Thread? = null
        val worker: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "vscreen-live").also { thread = it } }

        fun begin() = worker.execute { try { before?.await() } catch (_: InterruptedException) { /* stopped before its turn: [end] waits */ } }

        /** Whatever the worker still waits for (a connection, a picture, the next try) is of no use now; [cleanup] is not cut short. */
        fun end(cleanup: () -> Unit) {
            // Before the cleanup is queued: the executor clears the flag between two tasks.
            thread?.takeIf { it !== Thread.currentThread() }?.interrupt()
            worker.execute { try { before?.await(); cleanup() } finally { done.countDown() } }
            worker.shutdown()
        }
    }
    private var lastTurn: Turn? = null
    @Volatile var providerTitle: String = LiveProviders.all.first().title; private set
    /** The way to the vendor and back in ms, while connected. */
    val rttMs: Int? get() = run?.rtt

    /** The last sessions in numbers, for the diagnostic: the log may have rolled over them. No content. */
    private val facts = ArrayDeque<String>()
    internal fun facts(): List<String> = synchronized(facts) { facts.toList() }
    private fun fact(s: String) {
        AppLogger.info("Live", s)
        val at = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(Clock.wallMs()))
        synchronized(facts) { facts += "$at $s"; while (facts.size > 8) facts.removeFirst() }
    }

    private const val LINES = 80
    /** Nobody asked for anything and nothing happened: the video and the connection are not kept for that. */
    private const val IDLE_TEXT_MS = 60_000L
    private const val IDLE_VOICE_MS = 3 * 60_000L
    private const val CONNECT_MS = 60_000L
    /** The model went quiet without saying it is done. */
    private const val QUIET_MS = 8_000L
    private const val ANSWER_MS = 60_000L
    /** An answer that takes longer than this may not come: the page no longer says that it is on its way. */
    private const val PENDING_MS = 10_000L
    /** Someone who goes on after a shorter pause is still saying the same thing. */
    private const val SAME_BREATH_MS = 4_000L
    /** Waits before each try to take up a dropped connection; after [STEADY_MS] of a good one they start over. */
    private val AGAIN_MS = longArrayOf(300, 1_000, 2_500, 5_000)
    private const val STEADY_MS = 20_000L

    /**
     * Start with [text] as the first instruction, or by voice; [on]: the app to begin in. While a session runs, [text]
     * goes to it.
     */
    @Synchronized fun start(ctx: Context, text: String?, voice: Boolean, on: String? = null) {
        run?.let { r -> text?.let(r::say); return }
        val app = ctx.applicationContext
        val p = LivePrefs.provider(app)
        providerTitle = p.title
        board.clear()
        LiveNotice.cancel(app)
        _state.value = State(Phase.STARTING, voice = voice, mic = voice, since = Clock.monoMs())
        if (voice) HostService.setMic(true)
        val turn = Turn(lastTurn)
        lastTurn = turn
        val r = Run(app, p, voice, turn)
        run = r
        r.begin(text, on)
    }

    fun say(text: String) { run?.say(text) }
    fun mic(on: Boolean) { run?.mic(on) }
    fun speaker(on: Boolean) { run?.speaker(on) }
    fun end() { run?.finish(null, manual = true) }
    fun clearFault() = _state.update { it.copy(fault = null) }
    /** The user takes the model's marks away. */
    fun clearMarks() { board.clear(); run?.cleared() }

    /** An app picked in the app list ([com.kilon.agentvscreen.ui.LiveHomeActivity]), by the model or by the user holding the screen. */
    fun open(ctx: Context, pkg: String) {
        val s = BackgroundOperation.state.value
        val r = run
        if (r != null && s.takeoverSessionId == null) { r.open(pkg); return }
        val owner = s.ownerSessionId ?: return
        // The list can outlive its session; an agent that finds it there still opens apps as an agent.
        val user = s.takeoverSessionId != null || ManualScreen.isManual(owner)
        fun go() { with(VScreenOffloadHandler(ctx.applicationContext)) { if (!user) Guard.require(Guard.Act.OPEN, pkg, owner); doLaunch(owner, pkg, null, false) } }
        Thread({
            runCatching { if (user) Control.asUser(::go) else go() }
                .onFailure { AppLogger.warning("Live", "open $pkg: ${it.message}") }
        }, "vscreen-live-open").apply { isDaemon = true }.start()
    }

    private fun line(l: Line) = _state.update { it.copy(lines = added(it.lines, l)) }

    /**
     * [lines] with [l] at the end. A line with an id takes the place of what was there of it. The model's words come
     * twice at times, once drawn and once announced, or again when it was not sure they were seen: the same words after
     * the same instruction are shown once.
     */
    internal fun added(lines: List<Line>, l: Line): List<Line> {
        val t = l.text.trim()
        val at = if (l.id == null) -1 else lines.indexOfFirst { it.id == l.id }
        val rest = if (at < 0) lines else lines.filterIndexed { i, _ -> i != at }
        if (t.isEmpty() && !l.spoken) return rest
        if (l.who == Who.MODEL && !l.open) {
            val turn = rest.drop(rest.indexOfLast { it.who == Who.USER } + 1)
            if (turn.any { it.who == Who.MODEL && !it.open && it.text == t }) return rest
        }
        val new = l.copy(text = t)
        return if (at < 0) (lines + new).takeLast(LINES) else lines.toMutableList().also { it[at] = new }
    }

    /** Whether a session that lost its connection this way is worth taking up again. */
    internal fun returns(f: LiveFault?): Boolean = f == null || f.kind == LiveFault.Kind.NETWORK || f.kind == LiveFault.Kind.MEDIA || f.detail == "session_expired"

    /** For the log: half of them are below the first number, nine of ten below the second. */
    internal fun spread(v: List<Long>): String = if (v.isEmpty()) "-" else v.sorted().let { "${it[it.size / 2]}/${it[(it.size * 9 / 10).coerceAtMost(it.lastIndex)]}" }

    private class Run(private val app: Context, private val provider: LiveProvider, @Volatile private var voice: Boolean, private val turn: Turn) {
        private val worker get() = turn.worker
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val screen = LiveScreen()
        private val call = Call(SESSION, "live:${provider.id}", provider.title)
        /** Moves when what is waiting is taken back; a step runs only under the count it arrived with. */
        private val revision = AtomicInteger()
        /** A null step cancels the worker's finger and keyboard, before the first step of the new revision. */
        private val queue = ConcurrentLinkedDeque<Pair<LiveStep?, Int>>()
        private val busy = AtomicInteger()
        private val lastAt = AtomicLong(Clock.monoMs())
        private var taps = 0
        private val hands = LiveHands(app, call, screen, { !closed && revision.get() == running }, board, ::point, { line(Line(Who.NOTE, it)) }, ::ask)
        private val first = ArrayList<String>()
        @Volatile private var link: LiveLink? = null
        @Volatile private var feed: Feed? = null
        @Volatile private var closed = false
        @Volatile private var held = false
        /** Connected and shown the screen: instructions go out at once. */
        @Volatile private var up = false
        @Volatile private var upAt = 0L
        private var tries = 0
        /** The revision the step on the worker runs under. */
        @Volatile private var running = 0
        private val began = Clock.monoMs()
        private val beganAt = Clock.wallMs()

        /** What was asked of the screen and how it went, by kind; no content. */
        private val tally = ConcurrentSkipListMap<String, Int>()
        private val ages = ArrayList<Long>()
        private val takes = ArrayList<Long>()
        private fun count(s: LiveStep, how: String) = tally.merge("${s.name.ifEmpty { "step" }} $how", 1, Int::plus)
        val rtt: Int? get() = link?.rttMs

        fun begin(text: String?, on: String?) {
            ear.record(voice)
            if (text != null) { line(Line(Who.USER, text)); first += text }
            turn.begin()
            onWorker {
                scope.launch { watch() }
                scope.launch {
                    combine(board.marks, _state.map { it.pointer }.distinctUntilChanged()) { m, p -> LiveScreen.Over(m, p) }.collect { screen.over = it }
                }
                join { claim(on) }
            }
        }

        /** Connect, do [meanwhile], and send what waits to be said. On the worker. */
        private fun join(history: List<Line> = emptyList(), meanwhile: () -> Unit = {}) {
            val seen = screen.sent
            val f = Feed().also { feed = it }
            val spoken = voice
            val t0 = Clock.monoMs()
            link = provider.connect(app, LiveSpec(ear.takeIf { spoken }, LivePrefs.options(app, provider), LivePrefs.Sense.MARKS in LivePrefs.senses.value, history), screen, f)
            if (closed) return
            meanwhile()
            if (closed) return
            if (!f.answered.await(CONNECT_MS, TimeUnit.MILLISECONDS)) throw LiveFault(LiveFault.Kind.NETWORK)
            f.fault?.let { throw it }
            if (closed) return
            val t1 = Clock.monoMs()
            // The model must see the screen before it hears what to do with it.
            if (!screen.awaitPicture(6_000L, seen)) throw LiveFault(LiveFault.Kind.VIDEO)
            f.fault?.let { throw it }
            // The microphone was turned on meanwhile: this connection has no ear for it.
            if (voice != spoken) { f.off = true; quiet("live-close") { link?.close() }; return join(history) }
            f.joined = true
            upAt = Clock.monoMs()
            lastAt.set(upAt)
            held = false
            link?.speaker(LivePrefs.Sense.VOICE in LivePrefs.senses.value)
            if (voice) link?.mic(_state.value.mic)
            fact("${provider.id} connected in ${upAt - t0} ms, of these ${upAt - t1} for the picture; ${ear.behindMs} ms of voice waited")
            synchronized(first) {
                up = true
                if (first.isEmpty()) phase(Phase.READY)
                first.forEach(::tell)
                first.clear()
            }
        }

        /** Take the one screen: a new one opens on [on] or its app list; one that is idle or the user's own goes on with its page. */
        private fun claim(on: String?) {
            try {
                ManualScreen.wakeService(app, "live")
                if (closed) return
                ManualScreen.handOver()
                if (BackgroundOperation.state.value.userStopped) BackgroundOperation.userResume()
                Control.withPlan(Control.epoch) {
                    val had = BackgroundOperation.currentDisplay() != null
                    val d = BackgroundOperation.acquire(SESSION, create = true)
                    synchronized(Live) {
                        if (closed) {
                            BackgroundOperation.endLive(manual = false, aside = true)
                            return@withPlan
                        }
                        BackgroundOperation.onTaskStarted(SESSION)
                        BackgroundOperation.setTitle(SESSION, first.firstOrNull()?.take(40) ?: provider.title)
                    }
                    if (on != null && hands.open(on)) return@withPlan
                    if (!closed && (!had || VScreenShell.topActivity(d.displayId) == null)) Call.with(call) { hands.home() }
                }
            } catch (e: ActionError) { throw LiveFault(LiveFault.Kind.SCREEN, e.message) }
            catch (e: IllegalStateException) { throw LiveFault(LiveFault.Kind.SCREEN, e.message) }
        }

        /** The connection dropped ([why]), or a voice is wanted that it was not made for (null): make a new one and go on where it stopped. */
        private fun rejoin(why: LiveFault?, changing: Boolean) {
            val working = _state.value.phase.let { it == Phase.WORKING || it == Phase.ASKING || it == Phase.CHECKING }
            up = false
            feed?.off = true
            drop()
            phase(Phase.RETURNING)
            fact("${provider.id} ${if (changing) "changes to voice" else "dropped: ${why?.message ?: "closed"}"}, taken up again")
            val old = link
            onWorker {
                quiet("live-close") { old?.close() }
                if (Clock.monoMs() - upAt > STEADY_MS) tries = 0
                var last = why
                while (!closed) {
                    if (!changing || last != why) {
                        if (tries >= AGAIN_MS.size) throw last ?: LiveFault(LiveFault.Kind.NETWORK)
                        Thread.sleep(AGAIN_MS[tries++])
                    }
                    val lines = _state.value.lines
                    if (working) synchronized(first) {
                        val task = lines.lastOrNull { it.who == Who.USER }?.text?.takeIf { it.isNotEmpty() }
                        if (first.isEmpty() && task != null) first += RESUME + task
                    }
                    try { join(lines.filterNot { it.open }); break }
                    catch (e: LiveFault) {
                        if (!returns(e)) throw e
                        last = e
                        feed?.off = true
                        quiet("live-close") { link?.close() }
                    }
                }
            }
        }

        private suspend fun watch() {
            var owned = false
            var page: String? = null
            var round = 0
            while (!closed) {
                delay(250)
                try {
                    val s = BackgroundOperation.state.value
                    val mine = s.ownerSessionId == SESSION && s.displayId != null
                    if (mine) owned = true
                    when {
                        ThermalGuard.locked -> finish(LiveFault(LiveFault.Kind.SCREEN, ThermalGuard.reason()))
                        // The user pressed Stop, closed the screen, or gave it to another agent.
                        owned && (!mine || s.userStopped) -> finish(null)
                        !up -> {}
                        s.takeoverSessionId != null -> { if (_state.value.phase != Phase.HELD) phase(Phase.HELD); lastAt.set(Clock.monoMs()) }
                        held -> { if (_state.value.phase != Phase.CHECKING) phase(Phase.CHECKING); lastAt.set(Clock.monoMs()) }
                        else -> {
                            val quiet = Clock.monoMs() - lastAt.get()
                            val phase = _state.value.phase
                            val idle = busy.get() == 0
                            if (phase == Phase.HELD || phase == Phase.CHECKING || (phase == Phase.WORKING && idle && quiet > QUIET_MS)) phase(Phase.READY)
                            if (idle && quiet > if (_state.value.mic) IDLE_VOICE_MS else IDLE_TEXT_MS) finish(null)
                        }
                    }
                    if (closed) return
                    if (_state.value.talk == Talk.PENDING && Clock.monoMs() - spokenAt > PENDING_MS) talk(Talk.NOBODY)
                    if (++round % 4 == 0 && board.marks.value.any { !it.subtitle }) {
                        // A page that changed by itself or through the user's hand leaves its marks pointing at nothing.
                        val now = s.displayId?.let(VScreenShell::topActivity)
                        if (page != null && now != null && now != page) board.clearPlaced()
                        page = now
                    } else if (board.marks.value.all { it.subtitle }) page = null
                    subtitle()
                    if (!closed) quiet("live-lift") { worker.execute { hands.liftIfForgotten() } }
                } catch (t: Throwable) {
                    if (t is VirtualMachineError || t is kotlinx.coroutines.CancellationException) throw t
                    AppLogger.warning("Live", "watch: ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        }

        private var said: LiveMark? = null
        private var saidAt = 0L
        /** What is said over the screen goes once there was time to read it. */
        private fun subtitle() {
            val now = board.marks.value.firstOrNull { it.subtitle }
            if (now != said) { said = now; saidAt = Clock.monoMs() }
            else if (now != null && Clock.monoMs() - saidAt > (4_000L + 90L * (now.shape as Shape.Words).text.length).coerceAtMost(15_000L)) board.clearSubtitle()
        }

        // ── the user ──────────────────────────────────────────────────────

        fun say(text: String) {
            line(Line(Who.USER, text))
            synchronized(first) { if (up) tell(text) else first += text }
        }

        private fun tell(text: String) {
            drop()
            board.clear()
            lastAt.set(Clock.monoMs())
            phase(Phase.WORKING)
            spokenAt = lastAt.get()
            talk(Talk.PENDING)
            link?.say(text)
        }

        fun mic(on: Boolean) {
            ear.record(on)
            _state.update { it.copy(mic = on) }
            HostService.setMic(on)
            if (voice) { if (up) link?.mic(on) }
            else if (on) {
                voice = true
                _state.update { it.copy(voice = true) }
                if (up) rejoin(null, changing = true)
            }
        }

        private var clips = 0
        /** What the line that is being said held before it was gone on with. */
        private var before: Clip? = null
        @Volatile private var spokenAt = 0L
        /** From the moment of the tap, before there is a connection. */
        private val ear = LiveVoice(object : LiveVoice.Told {
            override fun began() {
                if (closed) return
                lastAt.set(Clock.monoMs())
                before = _state.value.lines.lastOrNull()?.takeIf { it.spoken && Clock.monoMs() - spokenAt < SAME_BREATH_MS }?.clip
                if (before == null) clips++
                _state.update { if (closed) it else it.copy(talk = Talk.USER, lines = added(it.lines, Line(Who.USER, "", "voice-$clips", open = true, clip = before))) }
            }
            override fun ended(clip: Clip?) {
                if (closed) return
                spokenAt = Clock.monoMs()
                lastAt.set(spokenAt)
                val all = if (clip != null) before?.plus(clip) ?: clip else before
                _state.update { s ->
                    if (closed) s else s.copy(
                        talk = if (s.talk != Talk.USER) s.talk else if (clip != null && s.phase != Phase.WORKING) Talk.PENDING else Talk.NOBODY,
                        lines = if (all == null) s.lines.filterNot { it.id == "voice-$clips" } else added(s.lines, Line(Who.USER, "", "voice-$clips", clip = all)))
                }
            }
            override fun model(speaks: Boolean) {
                lastAt.set(Clock.monoMs())
                if (speaks) talk(Talk.MODEL) else talk(Talk.NOBODY, only = Talk.MODEL)
            }
            override fun deaf() { if (!closed) line(Line(Who.NOTE, tr(S.live_deaf))) }
        })
        private fun talk(t: Talk, only: Talk? = null) = _state.update { if (closed || (only != null && it.talk != only)) it else it.copy(talk = t) }
        /** The model does something: what the user said has arrived. */
        private fun stirs() {
            lastAt.set(Clock.monoMs())
            _state.update { if (closed) it else it.copy(phase = if (it.phase == Phase.READY) Phase.WORKING else it.phase, talk = if (it.talk == Talk.PENDING) Talk.NOBODY else it.talk) }
        }

        fun speaker(on: Boolean) { link?.speaker(on) }
        fun cleared() { if (up) link?.cleared() }
        fun open(pkg: String) = onWorker { hands.open(pkg) }

        private fun point(x: Float, y: Float, down: Boolean, tapped: Boolean) {
            if (tapped) taps++
            _state.update { if (closed) it else it.copy(pointer = Pointer(x, y, down, taps)) }
        }

        /** The model's question to the user, answered where they are: this page, the floating window or the notification. On the worker. */
        private fun ask(text: String): Boolean? {
            val rev = running
            phase(Phase.ASKING)
            val a = Call.with(call) { UserAsk.create(app, UserAsk.Kind.CONFIRM, "live:$beganAt:${text.hashCode()}:${Clock.monoMs()}", text.take(200), "", validMs = ANSWER_MS) }
            try {
                val w = Clock.Wait(ANSWER_MS)
                while (!closed && revision.get() == rev && a.answer == null) {
                    val left = w.remainingMs(500)
                    if (left == 0L) break
                    UserAsk.await(a, left)
                }
                return a.answer
            } finally {
                if (a.answer == null) UserAsk.withdraw(app, a)
                if (_state.value.phase == Phase.ASKING) phase(Phase.WORKING)
            }
        }

        // ── the vendor ────────────────────────────────────────────────────

        /** What one connection tells; one that was given up is no longer listened to. */
        private inner class Feed : LiveEvents {
            val answered = CountDownLatch(1)
            @Volatile var fault: LiveFault? = null
            /** In use: from now on its end is the session's business, not that of whoever is connecting. */
            @Volatile var joined = false
            @Volatile var off = false

            override fun ready() = answered.countDown()
            override fun coming() { if (!off) stirs() }
            override fun steps(batch: List<LiveStep>) { if (!off) arrived(batch) }
            override fun drop(pending: List<LiveStep>) { if (!off) this@Run.drop(pending) }
            override fun hold(on: Boolean) {
                if (off) return
                held = on
                if (on) this@Run.drop()
            }
            override fun said(text: String) { if (!off) { talk(Talk.NOBODY, only = Talk.PENDING); line(Line(Who.MODEL, text)) } }
            override fun note(text: String) { if (!off) line(Line(Who.NOTE, text)) }
            override fun draft(id: String, stamp: Long?, mark: LiveMark?) {
                if (off) return
                lastAt.set(Clock.monoMs())
                val words = (mark?.shape as? Shape.Words)?.text
                if (mark == null) _state.update { s -> s.copy(lines = s.lines.filterNot { it.id == id }) }
                else if (words != null) line(Line(Who.MODEL, words, id, open = true))
                val p = screen.find(stamp) ?: screen.find(null) ?: return
                board.draft(id, mark?.shares(p.width, p.height)?.let(LivePrefs::shown))
            }
            override fun ended(fault: LiveFault?) {
                if (off || closed) return
                if (!joined) { this.fault = fault ?: LiveFault(LiveFault.Kind.NETWORK, "closed"); answered.countDown(); return }
                val wanted = _state.value.phase != Phase.READY || _state.value.mic
                if (returns(fault) && wanted) rejoin(fault, changing = false) else finish(if (returns(fault)) null else fault)
            }
        }

        @Synchronized private fun arrived(batch: List<LiveStep>) {
            lastAt.set(Clock.monoMs())
            val ends = batch.any { s -> s.commands.any { it == LiveCommand.Finish || it == LiveCommand.HangUp } }
            if (ends && busy.get() > 0) drop()
            val rev = if (held) -1 else revision.get()
            synchronized(ages) { batch.forEach { s -> s.ageMs?.takeIf { it in 0..60_000 }?.let(ages::add) } }
            busy.addAndGet(batch.size)
            batch.forEach { queue += it to rev }
            if (ends) talk(Talk.NOBODY, only = Talk.PENDING) else stirs()
            onWorker(::work)
        }

        /** Everything that waits, in order. Turns of the wheel that wait together are one movement. */
        private fun work() {
            while (true) {
                val (s, rev) = queue.poll() ?: return
                if (s == null) { hands.lift(); running = rev; continue }
                val same = ArrayList<LiveStep>()
                var combined: LiveStep = s
                while (combined.commands.lastOrNull() is LiveCommand.Scroll) {
                    val next = queue.peek()?.takeIf { it.second == rev }?.first ?: break
                    if (hands.acrossRejection(s, next)) break
                    combined = mergedWheel(combined, next) ?: break
                    queue.poll()
                    same += next
                }
                step(combined, rev, same)
            }
        }

        private fun step(s: LiveStep, rev: Int, same: List<LiveStep>) {
            val t0 = Clock.monoMs()
            try {
                running = rev
                var how: String? = null
                val out = when {
                    closed -> return
                    rev != revision.get() || held -> LiveOutcome.STALE.also { how = if (held) "held" else "taken back" }
                    LiveCommand.Finish in s.commands || LiveCommand.HangUp in s.commands -> { hands.lift(); LiveOutcome.DONE }
                    else -> hands.perform(s).also { how = hands.why }
                }
                // Done, not begun: an app answers when the finger lifts, and a picture from before that shows nothing of it.
                if (closed) return
                val at = System.nanoTime()
                for (one in listOf(s) + same) {
                    count(one, out.name.lowercase() + how?.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty())
                    link?.report(one.id, out, at, hands.modifiers)
                }
                if (out != LiveOutcome.DONE) return
                s.commands.forEach { c -> ((c as? LiveCommand.Draw)?.mark?.shape as? Shape.Words)?.let { line(Line(Who.MODEL, it.text, s.id)) } }
                if (LiveCommand.HangUp in s.commands) finish(null)
                else if (LiveCommand.Finish in s.commands) { phase(Phase.READY); done() }
            } finally {
                busy.addAndGet(-1 - same.size)
                lastAt.set(Clock.monoMs())
                synchronized(ages) { takes += Clock.monoMs() - t0 }
            }
        }

        /** The model says it is done: tell a user who went on with something else. */
        private fun done() {
            if (AppFront.visible) return
            val lines = _state.value.lines
            val asked = lines.indexOfLast { it.who == Who.USER }
            val answer = lines.drop(asked + 1).lastOrNull { it.who == Who.MODEL }?.text ?: return
            LiveNotice.answer(app, provider.title, lines.getOrNull(asked)?.text?.takeIf { it.isNotEmpty() } ?: provider.title, answer)
        }

        @Synchronized private fun drop(pending: List<LiveStep> = emptyList()) {
            val rev = revision.incrementAndGet()
            queue += null to rev
            busy.addAndGet(pending.size)
            pending.forEach { queue += it to (rev - 1) }
            onWorker(::work)
        }

        // ── the end ───────────────────────────────────────────────────────

        private fun phase(p: Phase) = _state.update { if (closed) it else it.copy(phase = p) }

        private fun onWorker(block: () -> Unit) {
            quiet("live-worker") {
                worker.execute {
                    try { if (!closed) block() }
                    catch (e: LiveFault) { finish(e) }
                    catch (e: InterruptedException) { if (!closed) finish(null) }
                    catch (t: Throwable) {
                        if (t is VirtualMachineError) throw t
                        AppLogger.error("Live", "session failed", t)
                        finish(LiveFault(LiveFault.Kind.SCREEN, t.message ?: t.javaClass.simpleName))
                    }
                }
            }
        }

        fun finish(fault: LiveFault?, manual: Boolean = false) = synchronized(Live) {
            if (closed) return@synchronized
            closed = true
            call.cancelled = true
            feed?.off = true
            BackgroundOperation.endLive(manual, pages.get() > 0)
            val seconds = ((Clock.monoMs() - began) / 1000).toInt()
            fact(synchronized(ages) {
                "${provider.id} ended: ${fault?.message ?: "ok"}; $seconds s, ${screen.sent} pictures, stamps ${screen.exact} exact/${screen.neighbour} nearby, picture to step ${spread(ages)} ms, step ${spread(takes)} ms, rtt ${rtt ?: "-"} ms, "
            } + if (tally.isEmpty()) "no commands" else tally.entries.take(30).joinToString { "${it.key} x${it.value}" })
            feed?.answered?.countDown()
            ear.record(false)
            HostService.setMic(false)
            board.clear()
            _state.update { s -> s.copy(phase = Phase.OFF, mic = false, talk = Talk.NOBODY, pointer = null, fault = fault, lines = s.lines.filterNot { it.open }) }
            _state.value.lines.takeIf { l -> l.any { it.who == Who.USER || it.who == Who.MODEL } }?.let {
                LiveLog.add(app, LiveLog.Entry(beganAt, provider.id, seconds, voice, it.map { l -> Line(l.who, l.text, clip = l.clip) }, fault?.text))
            }
            scope.cancel()
            run = null
            turn.end {
                quiet("live-lift") { hands.lift() }
                quiet("live-close") { link?.close() }
                ear.close()
                screen.close()
                hands.close()
                LiveNet.release()
                if (BackgroundOperation.isTaskActive(SESSION)) BackgroundOperation.onTaskFinished(SESSION)
            }
        }
    }

    /** A repeated absolute wheel target is still one turn; a relative target would move twice. */
    internal fun mergedWheel(a: LiveStep, b: LiveStep): LiveStep? {
        val first = a.commands.lastOrNull() as? LiveCommand.Scroll ?: return null
        val next = b.commands.lastOrNull() as? LiveCommand.Scroll ?: return null
        val aim = a.commands.dropLast(1)
        if (aim != b.commands.dropLast(1) || aim.any { it !is LiveCommand.Move || it.x is Axis.By || it.y is Axis.By }) return null
        return LiveStep(a.id, a.stamp, aim + LiveCommand.Scroll(first.dx + next.dx, first.dy + next.dy), a.name, a.ageMs)
    }

    /** To the model, before the instruction that was under way when the connection dropped. */
    private const val RESUME = "The connection was interrupted. Go on with this from what the screen shows now, and do not repeat what is already done: "
}
