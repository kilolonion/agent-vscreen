package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.S
import android.content.Context
import android.content.Intent
import com.kilon.agentvscreen.host.Swallowed
import com.kilon.agentvscreen.host.quiet
import com.kilon.agentvscreen.tr
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Events for callers that are not running when something happens (a kept watch saw its condition).
 *
 * 1.2:
 *  - Delivery is at-least-once. `events` hands out a batch and keeps it until the caller's NEXT `events` call (which
 *    confirms the previous batch arrived); `events --again` returns the last batch once more. Before, the queue was
 *    emptied the moment the reply was written, so a reply lost on the network lost the events.
 *  - Events are on disk: an app restart does not drop them.
 *  - Every event has a number (`seq`) that only grows, so a caller can tell a repeat from a new one.
 *  - The broadcast is no longer sent to every app on the phone (it carried what was seen on the screen). It goes
 *    only to the one package the user names in the app (ApiConfig.eventTarget); none by default.
 */
object EventHub {
    const val ACTION = "com.kilon.agentvscreen.action.EVENT"
    private const val MAX = 50
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    internal const val REDELIVER_MS = 10 * 60_000L
    private var journal: EventJournal? = null
    private var dir: File? = null
    private var failed = false

    fun init(ctx: Context) = lock.withLock {
        val d = File(ctx.filesDir, "vscreen")
        if (journal?.dir == d) return@withLock
        dir = d
        journal = openOrReset(d)
        failed = journal == null
        arrived.signalAll()
    }

    /**
     * Opens the store; if it cannot be read (damaged checkpoint or journal, a legacy file that breaks the format's
     * rules), its files are moved to a quarantine folder and an empty store starts, numbering past the old events.
     * Before, one unreadable file made `events` fail until the app's data was cleared. Only a failed reset (e.g. the
     * disk is read-only) leaves events unavailable, and the next call tries again.
     */
    private fun openOrReset(d: File): EventJournal? {
        val cause = try {
            return EventJournal(d, MAX, ::report).also { it.open(Clock.wallMs(), REDELIVER_MS) }
        } catch (e: Exception) { report("events-read", e); e }
        return try {
            val floor = EventJournal.quarantine(d, Clock.wallMs())
            report("events_store_reset", cause)
            EventJournal(d, MAX, ::report).also { it.open(Clock.wallMs(), REDELIVER_MS, seqFloor = floor) }
        } catch (e: Exception) { report("events-reset", e); null }
    }

    // A parser or filesystem exception may contain event text or a local path. Do not copy it into diagnostics.
    private fun report(tag: String, e: Exception) = Swallowed.note(tag, IOException(e.javaClass.simpleName))

    private fun unavailable() = IOException(tr(S.event_hub_unavailable))

    /** The open store. A store left uncertain by a failed write is reopened from disk (or reset) on the next call. */
    private fun readable(): EventJournal? {
        journal?.let { store -> if (runCatching { store.checkHealthy() }.isSuccess) return store }
        if (journal == null && !failed) return null
        val d = dir ?: throw unavailable()
        journal = openOrReset(d)
        failed = journal == null
        return journal ?: throw unavailable()
    }

    private fun append(store: EventJournal, op: JSONObject) {
        try {
            store.append(op)
        } catch (e: Exception) {
            report("events-write", e)
            arrived.signalAll()
            throw unavailable()
        }
    }

    /** Returns a short note of where it went. */
    fun post(ctx: Context, session: String, kind: String, name: String, text: String): String {
        val ev = lock.withLock {
            if (journal == null && !failed) init(ctx)
            val store = readable() ?: throw unavailable()
            val op = store.state.post(session, kind, name, text, Clock.wallMs())
            append(store, op)
            arrived.signalAll()
            op.getJSONObject("event")
        }
        val target = ApiConfig.eventTarget
        val sent = target != null && quiet("event-broadcast") {
            ctx.sendBroadcast(Intent(ACTION).setPackage(target).putExtra("session", session).putExtra("kind", kind).putExtra("name", name)
                .putExtra("seq", ev.optLong("seq")).putExtra("text", text).putExtra("json", ev.toString())); true
        } == true
        return tr(S.event_hub_queued_for_session_collect_with, session) + if (sent) tr(S.event_hub_and_broadcast_to, target) else ""
    }

    /**
     * The events of [session]; when there is none, wait up to [waitMs]. Calling it confirms the previous batch.
     * [again]: the previous batch once more (plus nothing new).
     */
    fun take(session: String, waitMs: Long, again: Boolean = false): List<JSONObject> = lock.withLock {
        var store = readable()
        if (again) return@withLock store?.state?.previous(session).orEmpty()
        store?.let { hub ->
            hub.state.ack(session)?.let {
                append(hub, it)
                arrived.signalAll()
            }
        }
        // Check cancellation in the same short slices as before; elapsed time and the wire format stay unchanged.
        val call = com.kilon.agentvscreen.cmd.Call.current()
        val wait = Clock.Wait(waitMs.coerceIn(0, 120_000))
        // A second call may already have been waiting before another call handed out a batch.
        // Only a call that starts after that hand can confirm it; the older waiter cannot replace it.
        fun deliverable() = store?.state?.let { it.pending(session) > 0 && !it.hasHanded(session) } == true
        while (!deliverable() && call?.cancelled != true) {
            val slice = wait.remainingMs(500L)
            if (slice == 0L) break
            arrived.await(slice, java.util.concurrent.TimeUnit.MILLISECONDS)
            store = readable()
        }
        if (call?.cancelled == true || !deliverable()) return@withLock emptyList()
        val hub = store ?: return@withLock emptyList()
        val hand = hub.state.hand(session, Clock.wallMs()) ?: return@withLock emptyList()
        append(hub, hand)
        hub.state.previous(session)
    }

    fun pending(session: String): Int = lock.withLock { journal?.state?.pending(session) ?: 0 }

    internal fun resetForTest() = lock.withLock { journal = null; dir = null; failed = false; arrived.signalAll() }
}
