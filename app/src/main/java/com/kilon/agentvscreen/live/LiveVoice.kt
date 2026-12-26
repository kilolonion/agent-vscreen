package com.kilon.agentvscreen.live

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.quiet
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The sound of a session. What the user says is recorded here from the moment they tap, so that nothing of it is lost
 * while the connection is made, or made again; the vendor's link takes it from here at its own pace ([take]). It also
 * tells when the user and the model are heard, and how loud: the vendor sends back no words of the user's, so this is all
 * that can show them they came through.
 */
class LiveVoice internal constructor(private val told: Told, private val open: () -> Mic? = ::phoneMic) : AutoCloseable {
    /** A microphone that records from when it is made. */
    internal interface Mic : AutoCloseable {
        /** Fills [into], waiting for it; false: it is gone. */
        fun read(into: ShortArray): Boolean
    }

    internal interface Told {
        /** The user began to speak. */
        fun began()
        /** They stopped; null: it was no speech after all. */
        fun ended(clip: Live.Clip?)
        /** The model's voice is heard now, or no longer. */
        fun model(speaks: Boolean)
        /** The microphone gives nothing at all: the system keeps it for someone else. */
        fun deaf()
    }

    companion object {
        const val RATE = 48_000
        /** 10 ms, the piece WebRTC works in. */
        internal const val PIECE = RATE / 100
        /** What waits for a connection is at most this long; then the oldest goes. */
        private const val KEEP = 2_000
        /** So much may lie between the microphone and the link; what is more is made up for in the pauses. */
        private const val SLACK = 8
        /** So much of a pause is left after a word, and so much before the next, or they would run together. */
        private const val PAUSE = 12
        private const val AHEAD = 6
        /** A phone that hands its sound over in large pieces is waited for so long. */
        private const val LATE_NS = 100_000_000L
        private const val MODEL_DB = -50.0
        private const val MODEL_REST = 40
        /** The model's voice comes back through the microphone a little later than it is played. */
        private const val ECHO = 30
        private const val DEAF = 400
        private const val PIECE_NS = 10_000_000L

        internal fun loudness(p: ShortArray): Double {
            var sum = 0.0
            for (s in p) sum += s.toDouble() * s
            return if (sum == 0.0) -120.0 else 20 * log10(sqrt(sum / p.size) / 32768)
        }
        /** For the eye: a whisper to a loud voice, 0 to 1. */
        internal fun shown(db: Double): Float = ((db + 52) / 40).coerceIn(0.0, 1.0).toFloat()
    }

    private class Piece(val sound: ShortArray, val quiet: Boolean)
    private val lock = Object()
    private val waiting = ArrayDeque<Piece>()
    @Volatile private var on = false
    @Volatile private var over = false
    @Volatile private var recorder: Thread? = null

    /** Whether the user is recorded. What they said before it was switched off is still sent. */
    fun record(want: Boolean) {
        synchronized(lock) {
            if (over || want == on) return
            on = want
            lock.notifyAll()
            if (want) Thread(::recording, "vscreen-live-mic").apply { priority = Thread.MAX_PRIORITY; isDaemon = true }.let { recorder = it; it.start() }
        }
    }

    /** How long what was said still waits to be sent. */
    val behindMs: Int get() = synchronized(lock) { waiting.size * 10 }

    private fun recording() {
        val me = Thread.currentThread()
        fun mine() = on && recorder === me
        val ear = Ear()
        val mic = try { open() } catch (e: Exception) { AppLogger.warning("Live", "microphone: ${e.javaClass.simpleName}: ${e.message}"); null }
        if (mic == null) { if (mine()) told.deaf(); return }
        try {
            var nothing = 0
            while (mine()) {
                val p = ShortArray(PIECE)
                if (!mic.read(p)) { if (mine()) told.deaf(); break }
                if (p.all { it.toInt() == 0 }) { if (++nothing == DEAF) told.deaf() } else nothing = 0
                val db = loudness(p)
                ear.hear(db)
                synchronized(lock) {
                    if (!mine()) return
                    waiting += Piece(p, !ear.voiced(db))
                    if (waiting.size > KEEP) waiting.removeFirst()
                    lock.notifyAll()
                }
            }
        } catch (e: Exception) {
            AppLogger.warning("Live", "recording: ${e.javaClass.simpleName}: ${e.message}")
            if (mine()) told.deaf()
        } finally {
            quiet("live-mic") { mic.close() }
            ear.stop()
            synchronized(lock) { if (recorder === me) Live.sound.user = 0f }
        }
    }

    // ── to the vendor ─────────────────────────────────────────────────────

    /** When the next piece may go: what waited is sent as fast as it was spoken, never in a burst. */
    private var due = 0L
    private var pause = PAUSE

    /**
     * The next 10 ms of the user's voice into [out], silence when there is none. Waits for it: whoever calls this goes at
     * the pace of speech. What is behind is made up for by shortening the pauses.
     */
    fun take(out: ByteBuffer) {
        var p: Piece? = null
        synchronized(lock) {
            due = maxOf(due + PIECE_NS, System.nanoTime() - 5 * PIECE_NS)
            while (true) {
                val now = System.nanoTime()
                val wait = if (now < due) due - now else if (waiting.isEmpty() && on && now < due + LATE_NS) due + LATE_NS - now else break
                lock.wait(wait / 1_000_000, (wait % 1_000_000).toInt())
            }
            while (true) {
                val next = waiting.removeFirstOrNull() ?: break
                p = next
                pause = if (next.quiet) pause + 1 else 0
                if (pause <= PAUSE || waiting.size < SLACK || (0 until AHEAD).any { !waiting[it].quiet }) break
            }
        }
        out.clear()
        val to = out.order(ByteOrder.nativeOrder()).asShortBuffer()
        val sound = p?.sound
        for (i in 0 until to.capacity()) to.put(i, sound?.getOrNull(i) ?: 0)
    }

    // ── what is heard ─────────────────────────────────────────────────────

    /** Pieces recorded since the model was last heard. */
    @Volatile private var sinceModel = ECHO

    /** Follows the user's voice, piece by piece. On the recorder's thread. */
    private inner class Ear {
        private val gate = Gate()
        private val bars = Bars()
        private var speaking = false
        /** Not to be left out when what is behind is made up for; the model's echo neither, someone may speak over it. */
        fun voiced(db: Double) = gate.over(db)

        fun hear(db: Double) {
            // What the microphone hears while the model speaks is the model.
            val echo = sinceModel < ECHO
            if (echo) sinceModel++
            gate.hear(if (echo) -120.0 else db)
            Live.sound.user = if (echo) 0f else shown(db)
            if (gate.open != speaking) { speaking = gate.open; if (speaking) { bars.clear(); told.began() } else told.ended(bars.clip()) }
            if (speaking) bars.add(shown(db))
        }
        fun stop() { if (speaking) { speaking = false; told.ended(bars.clip()) } }
    }

    private var rest = MODEL_REST
    @Volatile private var speaks = false
    /** The model's voice as it is played: 16 bit, 10 ms. */
    fun played(pcm: ByteArray) {
        val p = ShortArray(pcm.size / 2).also { ByteBuffer.wrap(pcm).order(ByteOrder.nativeOrder()).asShortBuffer().get(it) }
        val db = loudness(p)
        rest = if (db > MODEL_DB) 0 else rest + 1
        val now = rest < MODEL_REST
        if (now) sinceModel = 0
        Live.sound.model = if (now) shown(db) else 0f
        if (now != speaks) { speaks = now; told.model(now) }
    }

    /** Nothing is played any more. */
    fun silent() { rest = MODEL_REST; Live.sound.model = 0f; if (speaks) { speaks = false; told.model(false) } }

    override fun close() {
        synchronized(lock) { over = true; on = false; waiting.clear(); lock.notifyAll() }
        Live.sound.model = 0f
    }

    /** Speech, told from the room by how loud it is. The room is what the pauses sound like. */
    internal class Gate {
        private var floor = -55.0
        private var up = 0
        private var down = 0
        /** Someone is speaking: short pauses between words count as speech. */
        var open = false; private set

        fun hear(db: Double) {
            if (db > -110) floor = if (db < floor) floor + (db - floor) * 0.1 else (floor + 0.03).coerceAtMost(-32.0)
            if (over(db)) { up++; down = 0 } else if (++down > 5) up = 0
            if (!open && up >= 5) open = true else if (open && down >= 60) { open = false; up = 0 }
        }
        fun over(db: Double) = db > maxOf(floor + 12, -46.0)
    }

    /** The shape of what was said, for the eye. */
    private class Bars {
        private val tenths = ArrayList<Float>()
        private var n = 0
        fun clear() { tenths.clear(); n = 0 }
        fun add(v: Float) { if (n++ % 10 == 0) tenths += v else tenths[tenths.lastIndex] = maxOf(tenths.last(), v) }
        /** The 600 ms of silence that ended it are not part of it. */
        fun clip(): Live.Clip? = tenths.dropLastWhile { it < 0.12f }.takeIf { it.size >= 3 }?.let { Live.Clip(it.size * 100, squeezed(it)) }
    }
}

/** [v] in at most [most] bars, each as tall as the tallest it stands for, in hundredths. */
internal fun squeezed(v: List<Float>, most: Int = 26): List<Int> {
    if (v.isEmpty()) return emptyList()
    val n = minOf(most, v.size)
    return (0 until n).map { i -> (v.subList(i * v.size / n, maxOf(i * v.size / n + 1, (i + 1) * v.size / n)).max() * 100).toInt() }
}

/** How loud the user and the model are at this moment, 0 to 1. The page reads it as it draws; nobody is told of a change. */
class LiveSound {
    @Volatile var user = 0f
    @Volatile var model = 0f
}

@SuppressLint("MissingPermission") // the page asks for it before anyone is recorded
private fun phoneMic(): LiveVoice.Mic? {
    val least = AudioRecord.getMinBufferSize(LiveVoice.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val r = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, LiveVoice.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(least * 2, LiveVoice.RATE / 5 * 2))
    // The model answers through the loudspeaker (or headset), not the earpiece. The phone's own canceller only knows the
    // call path; WebRTC's takes the voice out, and two of them in a row spoil each other's work.
    val effects = listOfNotNull(
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.also { it.enabled = false } else null,
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.also { it.enabled = false } else null)
    fun free() { effects.forEach { quiet("live-mic-effect") { it.release() } }; r.release() }
    if (r.state != AudioRecord.STATE_INITIALIZED) { free(); return null }
    r.startRecording()
    if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { free(); return null }
    return object : LiveVoice.Mic {
        override fun read(into: ShortArray): Boolean {
            var n = 0
            while (n < into.size) n += r.read(into, n, into.size - n).also { if (it <= 0) return false }
            return true
        }
        override fun close() { quiet("live-mic-stop") { r.stop() }; free() }
    }
}
