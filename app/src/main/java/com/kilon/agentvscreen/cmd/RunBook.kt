package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.Clock
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Process-local run lifecycle. Transport aliases retain their own payload, never their own execution authority. */
internal object RunBook {
    const val FLIGHT_TTL_MS = 10 * 60_000L
    const val FLIGHT_LIMIT = 200
    const val TASK_TTL_MS = 30 * 60_000L
    const val ASYNC_ACTIVE_LIMIT = 4

    enum class Policy(val ttl: Long, val capacity: Int, val activeLimit: Int = capacity) {
        FLIGHT(FLIGHT_TTL_MS, FLIGHT_LIMIT),
        ASYNC(TASK_TTL_MS, 64, ASYNC_ACTIVE_LIMIT),
        BRIDGE(TASK_TTL_MS, 64),
        HISTORY(TASK_TTL_MS, 64),
    }
    private enum class Phase { WAITING, ACTIVE, TERMINAL }
    private val lock = Any()
    private val seq = AtomicLong()
    private data class Key(val space: Space<*>, val key: String)
    private val entries = LinkedHashMap<Key, Handle>()

    interface Handle {
        val run: Run
        val retention: Retention
    }

    class Cancellation {
        private val requested = AtomicBoolean()
        val isRequested: Boolean get() = requested.get()
        fun request() { requested.set(true) }
    }

    /**
     * A lease holds the run (and all its indexed aliases) until execution ends. A phone wait is an
     * executable lease too: at its monotonic deadline eligibility ends atomically, before pruning.
     * Running work is never aged out, including after cancellation is requested.
     */
    class Retention internal constructor(
        private val run: Run,
        internal val policy: Policy,
        waiting: Boolean = false,
        private val now: () -> Long = Clock::monoMs,
    ) {
        private val created = now()
        private var phase = if (waiting) Phase.WAITING else Phase.ACTIVE
        private var ended: Long? = null
        private var attached = false

        internal fun attach() = synchronized(lock) {
            if (!attached && phase != Phase.TERMINAL) {
                attached = true
                run.leases.add(this)
            }
        }
        fun beginWaitingWork(): Boolean = synchronized(lock) {
            expireWaiting()
            if (phase != Phase.WAITING || run.cancellation.isRequested) return false
            phase = Phase.ACTIVE
            true
        }
        fun complete() = synchronized(lock) {
            endAt(now())
            if (!run.hasLiveLease()) entries.entries.removeAll { (key, h) -> key.space.retired && h.run === run }
        }
        private fun endAt(t: Long) {
            if (phase == Phase.TERMINAL) return
            phase = Phase.TERMINAL
            ended = t
            if (attached) {
                run.leases.remove(this)
                attached = false
            }
        }
        internal fun expireWaiting() {
            if (phase == Phase.WAITING && now() - created > policy.ttl) endAt(created)
        }
        fun isLive(): Boolean = synchronized(lock) { expireWaiting(); phase != Phase.TERMINAL }
        fun expired(t: Long = now()): Boolean = synchronized(lock) {
            expireWaiting()
            ended?.let { t - it > policy.ttl } == true
        }

        /** Terminal aliases cannot cancel an unrelated execution which reused the shelf key. */
        fun cancel(): Boolean = synchronized(lock) {
            expireWaiting()
            if (phase == Phase.TERMINAL) return false
            run.cancellation.request()
            true
        }
    }

    data class Admission<T>(val handle: T?, val existing: Boolean)

    class Space<T : Handle>(private val policy: Policy) {
        internal var retired = false
            private set
        @Suppress("UNCHECKED_CAST") private fun typed(v: Handle): T = v as T
        private fun members() = entries.entries.filter { it.key.space === this }
        @Suppress("UNCHECKED_CAST") operator fun get(key: String): T? = synchronized(lock) {
            prune()
            entries[Key(this, key)] as T?
        }
        val values: List<T> get() = synchronized(lock) { prune(); members().map { typed(it.value) } }

        /** Lookup before capacity checks so even a full shelf can rejoin an existing flight. */
        fun admit(key: String, capacity: Int = policy.capacity, create: () -> T): Admission<T> = synchronized(lock) {
            prune()
            val k = Key(this, key)
            entries[k]?.let { return Admission(typed(it), true) }
            if (retired) return Admission(null, false)
            if (members().count { it.value.retention.isLive() } >= policy.activeLimit) return Admission(null, false)
            while (members().size >= capacity.coerceAtLeast(1)) {
                val victim = members().firstOrNull { !it.value.run.hasLiveLease() } ?: return Admission(null, false)
                entries.remove(victim.key)
            }
            val h = create()
            check(h.retention.policy == policy)
            h.retention.attach()
            entries[k] = h
            Admission(h, false)
        }
        /** Permanently discarded listener. Keep live aliases joinable until they settle. */
        fun retire() = synchronized(lock) {
            retired = true
            members().forEach { it.value.retention.cancel() }
            prune()
        }
        fun clearForTests() = synchronized(lock) {
            members().map { it.key to it.value }.forEach { (key, h) -> h.retention.complete(); entries.remove(key) }
        }
    }

    private fun prune() {
        entries.values.forEach { it.retention.expireWaiting() }
        entries.entries.removeAll { (key, h) -> (key.space.retired || h.retention.expired()) && !h.run.hasLiveLease() }
    }

    private val recent = Space<Handle>(Policy.HISTORY)
    fun remember(run: Run, lease: Retention) {
        lease.attach() // Unindexed/passive commands still protect their related aliases while executing.
        if (!run.passive) recent.admit(run.id) { object : Handle {
            override val run = run
            override val retention = lease
        } }
    }

    /** What `task runs` lists. It makes no claim about the effect on the screen. */
    data class View(val id: String, val command: String, val state: String, val updatedAt: Long) {
        fun json(): JSONObject = JSONObject().put("id", id).put("command", command)
            .put("state", state).put("updated_at", updatedAt)
    }

    class Run(val token: String, val owner: String, val session: String, val command: String, val passive: Boolean,
              val createdAt: Long = Clock.wallMs()) {
        val id = "r_" + seq.incrementAndGet().toString(36)
        val cancellation = Cancellation()
        internal val leases = mutableSetOf<Retention>() // accessed only under RunBook.lock
        internal fun hasLiveLease(): Boolean = leases.toList().any { it.isLive() }
        private var phase = "queued"
        private var updated = createdAt
        internal val createdMonoAt = Clock.monoMs()
        private var updatedMonoAt = createdMonoAt
        private fun set(p: String) { phase = p; updated = Clock.wallMs(); updatedMonoAt = Clock.monoMs() }
        @Synchronized fun begin() { set("running") }
        @Synchronized fun finish(code: String, ok: Boolean, data: JSONObject?) {
            if (code == "TASK_STARTED") return // worker owns the published result, even if it finished first
            val pending = code in setOf("CONFIRM_PENDING", "NEEDS_CONFIRM", "ASK_PENDING") && data?.optBoolean("continuation_skipped") != true
            set(if (pending) "waiting_phone" else if (code == "CANCELLED") "cancelled" else if (ok) "completed" else "failed")
        }
        @Synchronized fun stop(p: String) { set(p) }
        @Synchronized fun view(): View = View(id, command, phase, updated)
        fun json(): JSONObject = view().json()
        fun visible(now: Long): Boolean = synchronized(lock) {
            hasLiveLease() || synchronized(this) { now - updatedMonoAt <= TASK_TTL_MS }
        }
    }

    /** The user took [token] back: what it has running stops before its next step. */
    fun cancel(token: String) = synchronized(lock) { entries.values.filter { it.run.token == token }.forEach { it.retention.cancel() } }

    fun list(token: String?, owner: String?, session: String?, limit: Int = 40): List<Run> {
        val now = Clock.monoMs()
        return synchronized(lock) { prune(); entries.values.map { it.run } }.distinctBy { it.id }
            .filter { (token == null || it.token == token) && (owner == null || it.owner == owner) &&
                (session == null || it.session == session) && it.visible(now) }
            .sortedByDescending { it.createdMonoAt }.take(limit)
    }
}
