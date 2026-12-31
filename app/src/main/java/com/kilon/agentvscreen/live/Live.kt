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
import kotlinx.coroutines.flow.conflate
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
    enum class Who { USER, MODEL, NOTE,
        /** What the model took the user's spoken words to ask for. Its words, not theirs: the vendor gives no transcript. */
        TASK,
        /** What the model did on the screen between two things that were said ([Line.deeds]). */
        DEED,
    }
    enum class Deed { TAP, SWIPE, TYPE, KEY, OPEN }
    /** Something said aloud: how long it took, and its shape for the eye ([bars], 0 to 100). The sound itself is not kept. */
    data class Clip(val ms: Int, val bars: List<Int>) {
        operator fun plus(o: Clip) = Clip(ms + o.ms, squeezed((bars + o.bars).map { it / 100f }))
    }
    /** [id], [open]: a line that is still being written or said. [clip]: it was said aloud, and is only seen; what the model made of it is a [Who.TASK]. [by]: the agent that asked, when it was not the user. */
    data class Line(val who: Who, val text: String, val id: String? = null, val open: Boolean = false, val clip: Clip? = null, val by: String? = null, val deeds: Map<Deed, Int> = emptyMap()) {
        val spoken get() = who == Who.USER && text.isEmpty() && (open || clip != null)
        /** It asks for something: in the user's own words or in the model's. */
        val asks get() = who == Who.USER || who == Who.TASK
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
        /** Something is being done on the screen right now, whoever speaks meanwhile. */
        val acting: Boolean = false,
        val pointer: Pointer? = null,
        val lines: List<Line> = emptyList(),
        val fault: LiveFault? = null,
        /** When it began ([Clock.monoMs]). */
        val since: Long = 0L,
        /** Which conversation this is ([LiveLog.Entry.at]). It outlives its connections. */
        val id: Long = 0L,
        /** The connection has ended, the conversation has not: what is said next goes on with it. */
        val parked: Boolean = false,
    ) {
        val on: Boolean get() = phase != Phase.OFF
        /** There is a conversation to look at. Only the user leaves it. */
        val shown: Boolean get() = on || parked
    }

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

    private const val LINES = 200
    /** Nobody asked for anything and nothing happened: the video and the connection are not kept for that. The conversation is. */
    private const val IDLE_TEXT_MS = 2 * 60_000L
    private const val IDLE_VOICE_MS = 3 * 60_000L
    /** An agent has its answer: the screen is free for the next one. What the model still has to put into its memory comes by then. */
    private const val SETTLED_MS = 3_000L
    /** A screen that is built anew for another app is gone for about a second. */
    private const val GONE_MS = 4_000L
    private const val SAVE_MS = 1_500L
    /** A conversation left open longer ago than this is over; the vendor's own app draws the line there too. */
    private const val FRESH_MS = 8 * 3_600_000L
    private const val CONNECT_MS = 60_000L
    /** The model went quiet without saying it is done. */
    private const val QUIET_MS = 8_000L
    private const val ANSWER_MS = 60_000L
    /** An answer that takes longer than this may not come: the page no longer says that it is on its way. */
    private const val PENDING_MS = 10_000L
    /** Whoever spoke or wrote and got nothing back for this long waits in vain; the log says where it stands. */
    private const val MUTE_MS = 15_000L
    /** Someone who goes on after a shorter pause is still saying the same thing: a row of short sounds with nothing between them tells nobody anything. */
    private const val SAME_SOUND_MS = 8_000L
    /** Between two steps the model looks and thinks: it is still at it. */
    private const val ACTING_MS = 2_500L
    /** Waits before each try to take up a dropped connection; after [STEADY_MS] of a good one they start over. */
    private val AGAIN_MS = longArrayOf(300, 1_000, 2_500, 5_000)
    private const val STEADY_MS = 20_000L

    /**
     * Say [text], or talk; [on]: the app to begin in. While a session runs, [text] goes to it; a conversation whose
     * connection has ended goes on with a new one; otherwise a new conversation begins.
     */
    @Synchronized fun start(ctx: Context, text: String?, voice: Boolean, on: String? = null) {
        run?.let { r -> text?.let { r.say(it) }; return }
        begin(ctx, text, voice, on, _state.value.takeIf { it.parked }, null)
    }

    /**
     * An agent's task for the model; [last]: goes on with that one. It never mixes with what the user talks about: a session
     * of somebody else is left alone (LIVE_BUSY), and otherwise it is a conversation of its own.
     */
    @Synchronized internal fun send(ctx: Context, session: String, call: Call, text: String, on: String?, last: LiveErrand?): LiveErrand {
        run?.let { r ->
            val mine = r.errand ?: throw ActionError("LIVE_BUSY", tr(S.live_busy_user, providerTitle))
            if (mine !== last) throw ActionError("LIVE_BUSY", if (mine.call.tokenId == call.tokenId) tr(S.live_busy_own) else tr(S.live_busy_other, mine.call.tokenName, providerTitle))
            r.say(text, call.tokenName)
            return mine
        }
        val before = last?.let { l -> _state.value.takeIf { it.id == l.id } ?: State(id = l.id, lines = l.lines) }
        // The user's own conversation waits aside and is on the page again afterwards.
        aside = _state.value.takeIf { it.parked && it.id != last?.id } ?: aside
        val e = LiveErrand(call, session, before?.id ?: Clock.wallMs())
        begin(ctx, text, false, on, before ?: State(id = e.id), e)
        return e
    }
    private var aside: State? = null
    /** The agent calls its task off. */
    internal fun recall(e: LiveErrand) { run?.takeIf { it.errand === e }?.finish(null, "called off by the agent", cut = true) }

    private fun begin(ctx: Context, text: String?, voice: Boolean, on: String?, from: State?, errand: LiveErrand?) {
        val app = ctx.applicationContext
        val p = LivePrefs.provider(app)
        providerTitle = p.title
        looked = true
        board.clear()
        LiveNotice.cancel(app)
        _state.value = State(Phase.STARTING, voice = voice, mic = voice, since = Clock.monoMs(), id = from?.id ?: Clock.wallMs(),
            // The ids are the last connection's: this one counts anew.
            lines = from?.lines.orEmpty().map { it.copy(id = null) })
        if (voice) HostService.setMic(true)
        val turn = Turn(lastTurn)
        lastTurn = turn
        val r = Run(app, p, voice, turn, errand)
        run = r
        r.begin(text, on)
    }

    /** Stop what is going on. The conversation stays, to be gone on with. */
    fun end() { run?.finish(null, "stopped by the user", manual = true) }
    /** The user is done with the conversation on the page. */
    @Synchronized fun leave(ctx: Context) {
        end()
        aside = null
        _state.value = State()
        LiveLog.close(ctx)
    }
    /** Look at an earlier conversation; what is said next goes on with it. */
    @Synchronized fun resume(e: LiveLog.Entry) {
        if (run != null) return
        looked = true
        _state.value = State(id = e.at, parked = true, lines = e.lines)
    }
    private var looked = false
    /** The page is opened: the conversation that was on it when the app was closed or killed is there again, and one from long ago is not. */
    @Synchronized fun back(ctx: Context, all: List<LiveLog.Entry>) {
        val now = Clock.wallMs()
        fun old(e: LiveLog.Entry) = now - e.last > FRESH_MS
        if (!looked) { looked = true; all.firstOrNull { it.open && !old(it) }?.let(::resume) }
        else if (run == null && _state.value.parked && all.any { it.at == _state.value.id && old(it) }) leave(ctx)
    }

    fun mic(on: Boolean) { run?.mic(on) }
    fun speaker(on: Boolean) { run?.speaker(on) }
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
        if (t.isEmpty() && !l.spoken && l.deeds.isEmpty()) return rest
        if (l.who == Who.MODEL && !l.open) {
            val turn = rest.drop(rest.indexOfLast { it.asks } + 1)
            if (turn.any { it.who == Who.MODEL && !it.open && it.text == t }) return rest
        }
        val new = l.copy(text = t)
        return if (at < 0) (lines + new).takeLast(LINES) else lines.toMutableList().also { it[at] = new }
    }

    /** What was asked for last; null when it was said aloud and the model has not told what it made of it. */
    internal fun asked(lines: List<Line>): String? = lines.lastOrNull { it.asks }?.text?.takeIf { it.isNotEmpty() }

    /** Something was said in it: notes and deeds alone are no conversation. */
    internal fun talked(lines: List<Line>) = lines.any { it.who == Who.USER || it.who == Who.MODEL }

    /** [lines] with [deeds] done: counted together until somebody says something. */
    internal fun did(lines: List<Line>, deeds: List<Deed>): List<Line> {
        if (deeds.isEmpty()) return lines
        val at = lines.indexOfLast { it.who != Who.NOTE }.takeIf { it >= 0 && lines[it].who == Who.DEED }
        val all = (at?.let { lines[it].deeds }.orEmpty()).toMutableMap()
        deeds.forEach { all.merge(it, 1, Int::plus) }
        return if (at == null) added(lines, Line(Who.DEED, "", deeds = all)) else lines.toMutableList().also { it[at] = it[at].copy(deeds = all) }
    }

    /**
     * The model tells what it took the user's speech for, perhaps while they already say the next thing: it stands under
     * what was said last and has none yet, and all that was said without an answer before that is one with it. The same
     * [id] again replaces the words.
     */
    internal fun understood(lines: List<Line>, id: String, text: String): List<Line> {
        val task = Line(Who.TASK, text.trim(), id)
        if (lines.any { it.id == id }) return added(lines, task)
        // One request may become several tasks: only what was said after the last one is still without.
        val told = lines.indexOfLast { it.who == Who.TASK }
        fun free(i: Int) = i > told && lines[i].spoken
        val answered = lines.indexOfLast { it.who == Who.MODEL }
        val at = lines.indices.lastOrNull { it > answered && free(it) && !lines[it].open } ?: lines.indices.lastOrNull(::free) ?: return added(lines, task)
        val since = lines.take(at).indexOfLast { it.who == Who.MODEL || it.asks && !it.spoken }
        val whole = lines.subList(since + 1, at + 1).filter { it.spoken }.mapNotNull { it.clip }.reduceOrNull(Clip::plus)
        return lines.flatMapIndexed { i, l -> if (i == at) listOf(l.copy(clip = whole), task) else if (i in since + 1 until at && l.spoken) emptyList() else listOf(l) }
    }
    /** The user begins ([open]) or stops saying the line [id]; [clip]: how it sounds so far. */
    internal fun voiced(lines: List<Line>, id: String, open: Boolean, clip: Clip?): List<Line> =
        if (lines.any { it.id == id }) lines.map { if (it.id == id) it.copy(open = open, clip = clip) else it }.filterNot { it.id == id && !open && clip == null }
        else added(lines, Line(Who.USER, "", id, open, clip))
    /** [lines] once nobody writes or speaks any more. */
    internal fun still(lines: List<Line>): List<Line> = lines.filterNot { it.open }

    /** Whether a session that lost its connection this way is worth taking up again. */
    internal fun returns(f: LiveFault?): Boolean = f == null || f.again || f.kind == LiveFault.Kind.NETWORK || f.kind == LiveFault.Kind.MEDIA || f.detail == "session_expired"

    /** For the log: half of them are below the first number, nine of ten below the second. */
    internal fun spread(v: List<Long>): String = if (v.isEmpty()) "-" else v.sorted().let { "${it[it.size / 2]}/${it[(it.size * 9 / 10).coerceAtMost(it.lastIndex)]}" }

    private class Run(private val app: Context, private val provider: LiveProvider, @Volatile private var voice: Boolean, private val turn: Turn, val errand: LiveErrand?) {
        private val worker get() = turn.worker
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val screen = LiveScreen()
        /** A task from an agent runs under that agent's own rules; what the user allowed it for a while does not come along. */
        private val call = errand?.call?.let { Call(SESSION, it.tokenId, it.tokenName, it.scopes, via = it.via, source = it.source) } ?: Call(SESSION, "live:${provider.id}", provider.title)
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
        /** The end cut short what waited under this revision: what it was about to do is off, what it was about to say is its answer. */
        @Volatile private var standing = -1
        /** Connected and shown the screen: instructions go out at once. */
        @Volatile private var up = false
        @Volatile private var upAt = 0L
        private var tries = 0
        /** The revision the step on the worker runs under. */
        @Volatile private var running = 0
        private val began = Clock.monoMs()
        private val id = _state.value.id
        /** What the conversation held before this connection. */
        private val before = _state.value.lines
        private val secondsBefore = LiveLog.entries.value?.firstOrNull { it.at == id }?.seconds ?: 0

        /** What was asked of the screen and how it went, by kind; no content. */
        private val tally = ConcurrentSkipListMap<String, Int>()
        private val ages = ArrayList<Long>()
        private val takes = ArrayList<Long>()
        /** How talking and doing went together: whether it goes on while the user speaks, and how soon it follows. */
        private var saidMs = 0L
        private var saidTimes = 0
        private val meanwhile = AtomicInteger()
        private val follows = ArrayList<Long>()
        /** When the user stopped speaking while nothing was being done; 0: that is not waited for. */
        private var follow = 0L
        private fun count(s: LiveStep, how: String) = tally.merge("${s.name.ifEmpty { "step" }} $how", 1, Int::plus)
        val rtt: Int? get() = link?.rttMs

        fun begin(text: String?, on: String?) {
            ear.record(voice)
            // Trying again what did not get through: it stands there already.
            val stands = before.lastOrNull { it.asks }?.takeIf { it.text == text && (it.who == Who.TASK || it === before.last()) } != null
            if (text != null) { if (!stands) line(Line(Who.USER, text, by = errand?.call?.tokenName)); first += text }
            turn.begin()
            onWorker {
                scope.launch { watch() }
                // The app may be killed at any time: what was said is kept as it goes.
                scope.launch { _state.map { still(it.lines) }.distinctUntilChanged { a, b -> a.filter { it.who != Who.DEED } == b.filter { it.who != Who.DEED } }.conflate().collect { save(it, null); delay(SAVE_MS) } }
                scope.launch {
                    combine(board.marks, _state.map { it.pointer }.distinctUntilChanged()) { m, p -> LiveScreen.Over(m, p) }.collect { screen.over = it }
                }
                join(before) { claim(on) }
            }
        }

        /** Connect, do [meanwhile], and send what waits to be said. On the worker. */
        private fun join(history: List<Line> = emptyList(), meanwhile: () -> Unit = {}) {
            val seen = screen.sent
            val f = Feed().also { feed = it }
            val spoken = voice
            val t0 = Clock.monoMs()
            link = provider.connect(app, LiveSpec(ear.takeIf { spoken }, LivePrefs.options(app, provider), LivePrefs.Sense.MARKS in LivePrefs.senses.value, history, LiveLog.memory(app, id)), screen, f)
            if (closed) return
            meanwhile()
            if (closed) return
            fun anew() { f.off = true; quiet("live-close") { link?.close() }; join(history) }
            if (!f.answered.await(CONNECT_MS, TimeUnit.MILLISECONDS)) throw LiveFault(LiveFault.Kind.NETWORK)
            f.fault?.let { if (it.again) return anew() else throw it }
            if (closed) return
            val t1 = Clock.monoMs()
            // The model must see the screen before it hears what to do with it.
            if (!screen.awaitPicture(6_000L, seen)) throw LiveFault(LiveFault.Kind.VIDEO)
            f.fault?.let { if (it.again) return anew() else throw it }
            // The microphone was turned on meanwhile: this connection has no ear for it.
            if (voice != spoken) return anew()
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
                com.kilon.agentvscreen.host.A11y.use(app)
                if (closed) return
                if (errand == null) {
                    ManualScreen.handOver()
                    if (BackgroundOperation.state.value.userStopped) BackgroundOperation.userResume()
                } else BackgroundOperation.state.value.let { s ->
                    // An agent's task does not undo what the user decided about the screen; the agent's own turn on it makes way.
                    if (s.userStopped) throw ActionError("USER_STOPPED", BackgroundOperation.userStoppedMessage())
                    if (s.ownerSessionId == errand.session && s.takeoverSessionId == null) BackgroundOperation.onTaskFinished(errand.session)
                }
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
                        if (first.isEmpty()) first += RESUME + (asked(lines)?.let { ": $it" } ?: ".")
                    }
                    try { join(still(lines)); break }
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
            var goneAt = 0L
            var asked = false
            var page: String? = null
            var round = 0
            while (!closed) {
                delay(250)
                try {
                    val s = BackgroundOperation.state.value
                    val mine = s.ownerSessionId == SESSION && s.displayId != null
                    if (mine) { owned = true; goneAt = 0L; asked = false }
                    else if (owned && goneAt == 0L) goneAt = Clock.monoMs()
                    when {
                        ThermalGuard.locked -> finish(LiveFault(LiveFault.Kind.SCREEN, ThermalGuard.reason()), "")
                        // Stop and closing the screen come through [end]; this is somebody else's screen now.
                        owned && (s.userStopped || s.ownerSessionId != null && s.ownerSessionId != SESSION) -> finish(null, "the screen went to ${if (s.userStopped) "the user" else "another session"}", cut = true)
                        // Built anew for another app, it is back in a moment; lost with its service, it is asked for once more.
                        owned && !mine -> if (Clock.monoMs() - goneAt > GONE_MS) {
                            if (asked) finish(LiveFault(LiveFault.Kind.SCREEN), "the screen is gone")
                            else { asked = true; goneAt = Clock.monoMs(); fact("the screen is gone, asked for again"); onWorker { claim(null) } }
                        }
                        !up -> {}
                        s.takeoverSessionId != null || com.kilon.agentvscreen.core.VScreenOwnership.blocking(SESSION) != null -> { if (_state.value.phase != Phase.HELD) phase(Phase.HELD); lastAt.set(Clock.monoMs()) }
                        held -> { if (_state.value.phase != Phase.CHECKING) phase(Phase.CHECKING); lastAt.set(Clock.monoMs()) }
                        else -> {
                            val quiet = Clock.monoMs() - lastAt.get()
                            val phase = _state.value.phase
                            val idle = busy.get() == 0
                            if (phase == Phase.HELD || phase == Phase.CHECKING || (phase == Phase.WORKING && idle && quiet > QUIET_MS)) phase(Phase.READY)
                            val enough = when { _state.value.mic -> IDLE_VOICE_MS; errand != null && settled -> SETTLED_MS; else -> IDLE_TEXT_MS }
                            if (idle && quiet > enough) finish(null, if (enough == SETTLED_MS) "done" else "nothing happened for ${enough / 1000} s")
                        }
                    }
                    if (closed) return
                    if (_state.value.acting && busy.get() == 0 && Clock.monoMs() - stepAt > ACTING_MS) acting(false)
                    if (up && askedAt > 0 && Clock.monoMs() - askedAt > MUTE_MS) {
                        askedAt = 0L
                        fact("${provider.id} has not answered for ${MUTE_MS / 1000} s: ${_state.value.phase}${if (held) ", held for a check" else ""}, $busy waiting, last picture ${Clock.monoMs() - screen.bookedAt} ms ago, blank ${screen.blankFacts} ms, rtt ${link?.rttMs}")
                    }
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

        fun say(text: String, by: String? = null) {
            line(Line(Who.USER, text, by = by))
            synchronized(first) { if (up) tell(text) else first += text }
        }

        private fun tell(text: String) {
            drop()
            board.clear()
            settled = false; untold = false
            lastAt.set(Clock.monoMs())
            phase(Phase.WORKING)
            spokenAt = lastAt.get()
            askedAt = spokenAt
            talk(Talk.PENDING)
            link?.say(if (errand == null) text else "$text\n\n$REPORT")
        }
        /** The model has said that it is done with what it was told last. */
        @Volatile private var settled = false
        /** It did, without a word of what came of it: the user hears when the words come. */
        @Volatile private var untold = false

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
        private var breath: Clip? = null
        @Volatile private var spokenAt = 0L
        /** Since when the user waits for a sign of the model, of any kind; 0: they do not. */
        @Volatile private var askedAt = 0L
        /** From the moment of the tap, before there is a connection. */
        private val ear = LiveVoice(object : LiveVoice.Told {
            override fun began() {
                if (closed) return
                lastAt.set(Clock.monoMs())
                breath = _state.value.lines.lastOrNull { it.asks || it.who == Who.MODEL }
                    ?.takeIf { it.id == "voice-$clips" && Clock.monoMs() - spokenAt < SAME_SOUND_MS }?.clip
                if (breath == null) clips++
                _state.update { if (closed) it else it.copy(talk = Talk.USER, lines = voiced(it.lines, "voice-$clips", open = true, breath)) }
            }
            override fun ended(clip: Clip?) {
                if (closed) return
                spokenAt = Clock.monoMs()
                lastAt.set(spokenAt)
                if (clip != null) askedAt = spokenAt
                if (clip != null) synchronized(ages) { saidMs += clip.ms; saidTimes++; follow = if (_state.value.acting) 0L else spokenAt }
                val all = if (clip != null) breath?.plus(clip) ?: clip else breath
                _state.update { s ->
                    if (closed) s else s.copy(
                        talk = if (s.talk != Talk.USER) s.talk else if (clip != null && s.phase != Phase.WORKING) Talk.PENDING else Talk.NOBODY,
                        lines = voiced(s.lines, "voice-$clips", open = false, all))
                }
            }
            override fun model(speaks: Boolean) {
                lastAt.set(Clock.monoMs())
                askedAt = 0L
                if (speaks) talk(Talk.MODEL) else talk(Talk.NOBODY, only = Talk.MODEL)
            }
            override fun deaf() { if (!closed) line(Line(Who.NOTE, tr(S.live_deaf))) }
        })
        private fun talk(t: Talk, only: Talk? = null) = _state.update { if (closed || (only != null && it.talk != only)) it else it.copy(talk = t) }
        private fun acting(now: Boolean) = _state.update { if (closed) it else it.copy(acting = now) }
        @Volatile private var stepAt = 0L
        /** For the log: how long the hands stood still between two batches of steps, and how many batches came while they moved. */
        private val gaps = ArrayList<Long>()
        private var flowing = 0
        private val deeds = Deeds()
        /** The words [s] writes, if it writes any. */
        private fun spell(s: LiveStep) = s.commands.forEach { c -> ((c as? LiveCommand.Draw)?.mark?.shape as? Shape.Words)?.let { line(Line(Who.MODEL, it.text, s.id)) } }
        /** The model does something: what the user said has arrived. */
        private fun stirs() {
            lastAt.set(Clock.monoMs())
            askedAt = 0L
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
            val a = Call.with(call) { UserAsk.create(app, UserAsk.Kind.CONFIRM, "live:$id:${text.hashCode()}:${Clock.monoMs()}", text.take(200), "", validMs = ANSWER_MS) }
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
            override fun said(text: String) { if (!off) { askedAt = 0L; talk(Talk.NOBODY, only = Talk.PENDING); line(Line(Who.MODEL, text)) } }
            override fun note(text: String) { if (!off) line(Line(Who.NOTE, text)) }
            override fun understood(id: String, text: String) { if (!off) { askedAt = 0L; _state.update { it.copy(lines = understood(it.lines, id, text)) } } }
            override fun done(text: String) {
                if (off || answer() != null) return
                line(Line(Who.MODEL, text))
                if (untold) tellAway()
            }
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
                if (returns(fault) && (wanted || fault?.again == true)) rejoin(fault, changing = false) else finish(if (returns(fault)) null else fault, "closed by the other side")
            }
        }

        @Synchronized private fun arrived(batch: List<LiveStep>) {
            lastAt.set(Clock.monoMs())
            val ends = batch.any { s -> s.commands.any { it == LiveCommand.Finish || it == LiveCommand.HangUp } }
            if (busy.get() > 0) flowing++ else if (stepAt > 0 && _state.value.phase == Phase.WORKING) synchronized(ages) { gaps += Clock.monoMs() - stepAt }
            if (ends && busy.get() > 0) {
                standing = revision.get()
                drop()
            }
            val rev = if (held) -1 else revision.get()
            val acts = !ends && rev >= 0 && batch.any { s -> s.commands.any(Deeds::touches) }
            synchronized(ages) {
                batch.forEach { s -> s.ageMs?.takeIf { it in 0..60_000 }?.let(ages::add) }
                if (acts && follow > 0) { follows += Clock.monoMs() - follow; follow = 0L }
            }
            if (acts) { stepAt = Clock.monoMs(); acting(true) }
            busy.addAndGet(batch.size)
            batch.forEach { queue += it to rev }
            settled = false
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
                if (out == LiveOutcome.DONE) {
                    val done = deeds.of(s)
                    if (_state.value.talk == Talk.USER) meanwhile.addAndGet(1 + same.size)
                    if (done.isNotEmpty()) _state.update { if (closed) it else it.copy(lines = did(it.lines, done)) }
                }
                if (out == LiveOutcome.DONE || rev == standing) spell(s)
                if (out != LiveOutcome.DONE) return
                if (LiveCommand.HangUp in s.commands) finish(null, "the model hung up")
                else if (LiveCommand.Finish in s.commands) { phase(Phase.READY); acting(false); settled = true; tellAway() }
            } finally {
                busy.addAndGet(-1 - same.size)
                lastAt.set(Clock.monoMs())
                stepAt = lastAt.get()
                synchronized(ages) { takes += Clock.monoMs() - t0 }
            }
        }

        /** What the model last said to what it was last asked. */
        private fun answer(): String? = _state.value.lines.let { l -> l.drop(l.indexOfLast { it.asks } + 1).lastOrNull { it.who == Who.MODEL && !it.open }?.text }

        /** The model says it is done: tell a user who went on with something else. An agent tells them itself. */
        private fun tellAway() {
            if (AppFront.visible || errand != null) return
            val answer = answer()
            untold = answer == null
            LiveNotice.answer(app, provider.title, asked(_state.value.lines) ?: provider.title, answer ?: return)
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
                    catch (e: LiveFault) { finish(e, "") }
                    catch (e: InterruptedException) { if (!closed) finish(null, "interrupted") }
                    catch (t: Throwable) {
                        if (t is VirtualMachineError) throw t
                        AppLogger.error("Live", "session failed", t)
                        finish(LiveFault(LiveFault.Kind.SCREEN, t.message ?: t.javaClass.simpleName), "")
                    }
                }
            }
        }

        private val seconds get() = ((Clock.monoMs() - began) / 1000).toInt()
        private fun save(lines: List<Line>, fault: LiveFault?) {
            if (talked(lines)) LiveLog.put(app, LiveLog.Entry(id, provider.id, secondsBefore + seconds, voice, lines.map { it.copy(id = null) }, fault?.text, Clock.wallMs(), open = users(lines)))
        }
        /** Whether the user has a part in it; an agent's task alone does not take their page. */
        private fun users(lines: List<Line>) = errand == null || lines.any { it.who == Who.USER && it.by == null }

        /** The connection ends, for [why] or because of [fault]. The conversation stays where it is, whoever ended it. */
        fun finish(fault: LiveFault?, why: String, manual: Boolean = false, cut: Boolean = manual) = synchronized(Live) {
            if (closed) return@synchronized
            closed = true
            call.cancelled = true
            feed?.off = true
            BackgroundOperation.endLive(manual, pages.get() > 0)
            fact(synchronized(ages) {
                "${provider.id} ended: ${fault?.message ?: why}; $seconds s, ${screen.sent} pictures, stamps ${screen.exact} exact/${screen.neighbour} nearby, picture to step ${spread(ages)} ms, step ${spread(takes)} ms, between steps ${spread(gaps)} ms ($flowing came while one was done), ${hands.blind} presses on something that had changed, screen without a picture ${screen.blankFacts} ms; ${link?.facts}; ${LivePrefs.options(app, provider).values.joinToString("/")}; "
            } + if (tally.isEmpty()) "no commands" else tally.entries.take(30).joinToString { "${it.key} x${it.value}" })
            if (voice) fact(synchronized(ages) { "${provider.id} voice: $saidTimes times, ${saidMs / 1000} s; ${meanwhile.get()} steps while the user spoke, from the end of speech to the next step ${spread(follows)} ms (${follows.size}); ${ear.facts}" })
            feed?.answered?.countDown()
            ear.record(false)
            HostService.setMic(false)
            board.clear()
            val lines = still(_state.value.lines)
            val stays = users(lines) || pages.get() > 0
            _state.update { if (!stays) aside ?: State() else it.copy(phase = Phase.OFF, mic = false, talk = Talk.NOBODY, acting = false, pointer = null, fault = fault, lines = lines, since = 0L, parked = talked(lines)) }
            aside = null
            save(lines, fault)
            errand?.finish(if (fault != null) LiveErrand.End.FAILED else if (cut) LiveErrand.End.STOPPED else LiveErrand.End.DONE, fault, lines)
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

    /** Commands as the user would count them: a drag is one swipe however many moves it has, a word typed key by key is one input. */
    internal class Deeds {
        companion object {
            /** It reaches an app, unlike a mark or a title. */
            fun touches(c: LiveCommand) = when (c) {
                is LiveCommand.Draw, is LiveCommand.Erase, is LiveCommand.Rub, is LiveCommand.Ask, is LiveCommand.Title, is LiveCommand.Pause, LiveCommand.Finish, LiveCommand.HangUp -> false
                else -> true
            }
        }
        private var down = false
        private var moved = false
        private var typing = false

        fun of(s: LiveStep): List<Deed> = s.commands.mapNotNull { c ->
            val typed = typing
            if (touches(c)) typing = c is LiveCommand.Type || c is LiveCommand.Press && c.character.isNotEmpty()
            when (c) {
                LiveCommand.Tap, LiveCommand.LongPress, is LiveCommand.TapText -> Deed.TAP
                is LiveCommand.Scroll, is LiveCommand.Fling, is LiveCommand.Pinch -> Deed.SWIPE
                LiveCommand.Down -> { down = true; moved = false; null }
                is LiveCommand.Move -> { moved = down; null }
                LiveCommand.Up, is LiveCommand.Release -> if (!down || c is LiveCommand.Release && c.key != null) null else { down = false; if (moved) Deed.SWIPE else Deed.TAP }
                is LiveCommand.Type -> Deed.TYPE
                is LiveCommand.Press -> if (!typing) Deed.KEY else if (typed) null else Deed.TYPE
                is LiveCommand.Key, LiveCommand.Home -> Deed.KEY
                is LiveCommand.Open -> Deed.OPEN
                else -> null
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
    private const val RESUME = "The connection was interrupted. Go on with what was under way from what the screen shows now, and do not repeat what is already done"
    /** To the model, after a task that came from an agent: nobody watches, and only its words get back. */
    private const val REPORT = "This comes from an assistant that cannot see the screen and gets only your closing words. When it is done, or cannot be done, look at the screen once more and end with a short label that holds what came of it: the facts that were asked for, or what stood in the way. Do not do anything twice to make sure. Leave out passwords and codes."
}
