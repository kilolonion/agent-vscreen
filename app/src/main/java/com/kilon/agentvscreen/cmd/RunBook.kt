package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.Clock
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/** One process-local table. A namespace gives each transport typed payloads without sharing cancellation authority.
 * Aliases may refer to the same receipt, e.g. an originating request, an async task and a confirmed tail. */
internal object RunBook {
    interface Handle { val run: Run }
    private data class Key(val space: Space<*>, val key: String)
    private val entries = LinkedHashMap<Key, Handle>()
    private val seq = AtomicLong()
    class Space<T : Handle> {
        private var count = 0
        val size get() = synchronized(entries) { count }
        @Suppress("UNCHECKED_CAST") operator fun get(key: String): T? = synchronized(entries) { entries[Key(this, key)] as T? }
        operator fun set(key: String, value: T) { synchronized(entries) { if (entries.put(Key(this, key), value) == null) count++ } }
        @Suppress("UNCHECKED_CAST") val values: List<T> get() = synchronized(entries) {
            entries.mapNotNull { (k, v) -> if (k.space === this) v as T else null }
        }
        @Suppress("UNCHECKED_CAST") fun firstKey(test: (T) -> Boolean = { true }): String? = synchronized(entries) {
            entries.entries.firstOrNull { (k,v) -> k.space === this && test(v as T) }?.key?.key
        }
        fun remove(key: String) { synchronized(entries) { if (entries.remove(Key(this, key)) != null) count-- } }
        @Suppress("UNCHECKED_CAST") fun removeIf(test: (T) -> Boolean) { synchronized(entries) {
            val it = entries.entries.iterator()
            while (it.hasNext()) { val (k,v) = it.next(); if (k.space === this && test(v as T)) { it.remove(); count-- } }
        } }
        fun clear() = removeIf { true }
    }

    // Non-idempotent ordinary command history contains only tiny metadata, never a response, argv or picture.
    private val recent = Space<Handle>()
    fun remember(run: Run) = synchronized(recent) {
        if (run.passive) return@synchronized
        recent[run.id] = object : Handle { override val run = run }
        while (recent.size > 64) recent.firstKey()?.let(recent::remove)
    }

    /** What `task runs` lists: the command and where it got to. It makes no claim about the effect on the screen. */
    data class View(val id: String, val command: String, val state: String, val updatedAt: Long) {
        fun json(): JSONObject = JSONObject().put("id", id).put("command", command)
            .put("state", state).put("updated_at", updatedAt)
    }
    class Run(val token: String, val owner: String, val session: String, val command: String, val passive: Boolean,
              val createdAt: Long = Clock.wallMs()) {
        val id = "r_" + seq.incrementAndGet().toString(36)
        private var phase = "queued"
        private var updated = createdAt
        internal val createdMonoAt = Clock.monoMs()
        private var updatedMonoAt = createdMonoAt
        private fun set(p: String) { phase = p; updated = Clock.wallMs(); updatedMonoAt = Clock.monoMs() }
        @Synchronized fun begin() { set("running") }
        @Synchronized fun finish(code: String, ok: Boolean, data: JSONObject?) {
            if (code == "TASK_STARTED") return // the async worker owns the terminal state, even when it finished first
            val pending = code in setOf("CONFIRM_PENDING", "NEEDS_CONFIRM", "ASK_PENDING") && data?.optBoolean("continuation_skipped") != true
            set(if (pending) "waiting_phone" else if (code == "CANCELLED") "cancelled" else if (ok) "completed" else "failed")
        }
        @Synchronized fun stop(p: String) { set(p) }
        @Synchronized fun view(): View = View(id, command, phase, updated)
        fun json(): JSONObject = view().json()
        @Synchronized fun visible(now: Long): Boolean = now - updatedMonoAt <= 30 * 60_000L || phase == "running"
    }

    fun list(token: String?, owner: String?, session: String?, limit: Int = 40): List<Run> {
        val now = Clock.monoMs()
        return synchronized(entries) { entries.values.map { it.run } }.distinctBy { it.id }
            .filter { (token == null || it.token == token) && (owner == null || it.owner == owner) &&
                (session == null || it.session == session) && it.visible(now) }
            .sortedByDescending { it.createdMonoAt }.take(limit)
    }
}
