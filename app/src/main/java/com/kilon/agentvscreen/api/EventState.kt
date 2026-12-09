package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.core.Clock
import org.json.JSONArray
import org.json.JSONObject

/** In-memory reducer for the persisted inbox, shared by live calls and journal recovery. */
internal class EventState(private val capacity: Int) {
    private data class Batch(val rows: List<JSONObject>, val at: Long)
    private val queues = HashMap<String, ArrayDeque<JSONObject>>()
    /** A prior unconfirmed hand recovered after restart is separate from the normal pending queue. */
    private val replays = HashMap<String, ArrayDeque<JSONObject>>()
    private val handed = HashMap<String, Batch>()

    var seq = 0L
        private set

    /** Only for a fresh, empty store: continue numbering after [n]. */
    fun seedSeq(n: Long) {
        require(queues.isEmpty() && replays.isEmpty() && handed.isEmpty() && n >= 0L)
        seq = maxOf(seq, n)
    }

    fun pending(session: String) = (replays[session]?.size ?: 0) + (queues[session]?.size ?: 0)
    fun hasHanded(session: String) = session in handed
    fun previous(session: String) = handed[session]?.rows.orEmpty().map { JSONObject(it.toString()) }

    fun post(session: String, kind: String, name: String, text: String, now: Long): JSONObject {
        val event = JSONObject().put("seq", Math.addExact(seq, 1)).put("session", session)
            .put("kind", kind).put("name", name).put("text", text).put("at", now)
        return JSONObject().put("op", "post").put("event", event)
    }

    fun ack(session: String): JSONObject? = handed[session]?.let { describe("ack", session, it.rows) }

    fun hand(session: String, now: Long): JSONObject? = nextBatch(session)
        .takeUnless { it.isEmpty() }?.let { describe("hand", session, it).put("at", now) }

    private fun nextBatch(sid: String) = (replays[sid].orEmpty().asSequence() + queues[sid].orEmpty().asSequence())
        .take(capacity).toList()

    private fun describe(op: String, session: String, batch: List<JSONObject>) = JSONObject()
        .put("op", op).put("session", session).put("count", batch.size)
        .put("first", batch.first().getLong("seq")).put("last", batch.last().getLong("seq"))

    private fun matches(record: JSONObject, batch: List<JSONObject>): Boolean = batch.isNotEmpty() &&
        record.getInt("count") == batch.size && record.getLong("first") == batch.first().getLong("seq") &&
        record.getLong("last") == batch.last().getLong("seq")

    fun apply(record: JSONObject) {
        when (record.getString("op")) {
            "post" -> {
                val event = record.getJSONObject("event")
                val id = event.getLong("seq")
                require(id == Math.addExact(seq, 1))
                require(!event.optBoolean("repeat"))
                val sid = event.getString("session")
                val queue = queues.getOrPut(sid) { ArrayDeque() }
                queue.addLast(event)
                while (queue.size > capacity) queue.removeFirst()
                seq = id
            }
            "hand" -> {
                val sid = record.getString("session")
                val rows = nextBatch(sid)
                require(sid !in handed && matches(record, rows))
                val batch = Batch(rows, record.getLong("at"))
                val replayed = drain(replays, sid, rows.size)
                drain(queues, sid, rows.size - replayed)
                handed[sid] = batch
            }
            "ack" -> {
                val sid = record.getString("session")
                val batch = requireNotNull(handed[sid])
                require(matches(record, batch.rows))
                handed.remove(sid)
            }
            else -> throw IllegalArgumentException("unknown_event_operation")
        }
    }

    /** Called only after recovering raw committed records, before the first new call can hand out any rows. */
    fun prepareRestart(now: Long, ttl: Long) {
        for ((sid, batch) in handed) {
            if (!Clock.recentWallStamp(batch.at, now, ttl)) continue
            val back = batch.rows.filterNot { it.optBoolean("repeat") }
            if (back.isEmpty()) continue
            val replay = replays.getOrPut(sid) { ArrayDeque() }
            back.asReversed().forEach { event -> replay.addFirst(event.put("repeat", true)) }
        }
        handed.clear()
    }

    private fun drain(map: MutableMap<String, ArrayDeque<JSONObject>>, sid: String, count: Int): Int {
        val queue = map[sid] ?: return 0
        val drained = minOf(queue.size, count)
        repeat(drained) { queue.removeFirst() }
        if (queue.isEmpty()) map.remove(sid)
        return drained
    }

    fun snapshot(): JSONObject {
        val q = JSONObject()
        val r = JSONObject()
        val h = JSONObject()
        val times = JSONObject()
        for ((sid, events) in queues) q.put(sid, JSONArray(events))
        for ((sid, events) in replays) r.put(sid, JSONArray(events))
        for ((sid, batch) in handed) {
            h.put(sid, JSONArray(batch.rows))
            times.put(sid, batch.at)
        }
        return JSONObject().put("seq", seq).put("queues", q).put("replays", r).put("handed", h).put("handed_at", times)
    }

    fun readSnapshot(o: JSONObject) {
        seq = o.optLong("seq")
        require(seq >= 0L)
        val q = o.getJSONObject("queues")
        val r = o.optJSONObject("replays") ?: JSONObject()
        val h = o.optJSONObject("handed") ?: JSONObject()
        val times = o.optJSONObject("handed_at") ?: JSONObject()
        val ids = HashSet<Long>()
        fun rows(o: JSONObject, sid: String): List<JSONObject> {
            val arr = o.getJSONArray(sid)
            return List(arr.length()) { i ->
                arr.getJSONObject(i).also { row ->
                    val id = row.getLong("seq")
                    require(row.getString("session") == sid && id in 1L..seq && ids.add(id))
                }
            }
        }
        for (sid in r.keys()) replays[sid] = ArrayDeque(rows(r, sid))
        for (sid in q.keys()) {
            val (replayed, fresh) = rows(q, sid).partition { it.optBoolean("repeat") }
            if (replayed.isNotEmpty()) replays.getOrPut(sid) { ArrayDeque() }.addAll(replayed)
            if (fresh.isNotEmpty()) queues[sid] = ArrayDeque(fresh.takeLast(capacity))
        }
        for (sid in h.keys()) {
            val raw = rows(h, sid)
            if (raw.isEmpty()) continue
            val at = times.optLong(sid).takeIf { it > 0 } ?: raw.maxOf { it.getLong("at") }
            handed[sid] = Batch(raw.takeLast(capacity), at)
        }
    }
}
