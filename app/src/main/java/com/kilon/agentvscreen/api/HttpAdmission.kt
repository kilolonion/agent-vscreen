package com.kilon.agentvscreen.api

/**
 * Admission is non-blocking: a worker must never sleep waiting for an admission slot.
 * The two reserved slots are part of each existing socket pool, not extra connections.
 * Long waits share a budget across listeners. Keys come from authenticated, normalized
 * sessions, never from an unverified header. No work executes while this lock is held.
 */
internal class HttpAdmission {
    enum class Lane { CONTROL, NORMAL, WAIT }
    data class Session(val token: String, val name: String)

    inner class Listener(private val limit: Int) {
        private var total = 0
        private var ordinary = 0
        fun open(lane: Lane, session: Session? = null): Ticket? = synchronized(this@HttpAdmission) {
            require((lane == Lane.WAIT) == (session != null))
            if (total >= limit || (lane != Lane.CONTROL && ordinary >= limit - RESERVED)) return null
            if (session != null && !canWait(session)) return null
            total++
            if (lane != Lane.CONTROL) ordinary++
            if (session != null) { waits++; add(session) }
            Ticket(this, lane, session)
        }
        internal fun leave(control: Boolean) {
            total--
            if (!control) ordinary--
        }
        internal fun demote(): Boolean {
            if (ordinary >= limit - RESERVED) return false
            ordinary++
            return true
        }
    }

    inner class Ticket internal constructor(private val listener: Listener, private var lane: Lane, initial: Session?) : AutoCloseable {
        private var waitingFor = initial
        private var closed = false

        /** A batch or a duplicate id can discover an actual wait only inside dispatch. */
        fun allowWait(key: Session): Boolean = synchronized(this@HttpAdmission) {
            if (closed) return false
            if (key == waitingFor) return true
            if ((lane != Lane.WAIT && waits >= MAX_WAITS) || (bySession[key] ?: 0) >= PER_SESSION) return false
            if (lane == Lane.CONTROL && !listener.demote()) return false
            if (lane != Lane.WAIT) waits++
            lane = Lane.WAIT
            // A batch executes sequentially; don't retain previous sessions for the rest of the batch.
            waitingFor?.let(::remove)
            waitingFor = key
            add(key)
            true
        }
        /** A terminal task or idempotent replay might contain a large result: do not use a control slot to write it. */
        fun allowLargeResult(): Boolean = synchronized(this@HttpAdmission) {
            if (closed) return false
            if (lane != Lane.CONTROL) return true
            if (!listener.demote()) return false
            lane = Lane.NORMAL
            true
        }
        override fun close() = synchronized(this@HttpAdmission) {
            if (!closed) {
                closed = true
                listener.leave(lane == Lane.CONTROL)
                if (lane == Lane.WAIT) waits--
                waitingFor?.let(::remove)
            }
        }
    }
    private var waits = 0
    private val bySession = mutableMapOf<Session, Int>()
    private fun canWait(key: Session) = waits < MAX_WAITS && (bySession[key] ?: 0) < PER_SESSION
    private fun remove(key: Session) {
        val n = bySession.getValue(key) - 1
        if (n == 0) bySession.remove(key) else bySession[key] = n
    }
    private fun add(key: Session) { bySession[key] = (bySession[key] ?: 0) + 1 }

    companion object {
        const val RESERVED = 2
        const val MAX_WAITS = 8
        const val PER_SESSION = 2

        /** Only bounded response shapes enter the reserve: e.g. 'task ID' may return images. */
        private val outputOnly = setOf("--quiet", "-q", "--q", "--compact")
        private val normalVerbs = setOf(null, "help", "-h", "--help", "guide", "remembered", "permissions", "apps", "status")
        fun command(argv: List<String>): Lane {
            val verb = argv.firstOrNull()
            val shortArgs = if (verb == "task" || verb == "status") argv.drop(1).filterNot { it in outputOnly } else emptyList()
            return when {
                (verb == "status" || verb == "task") && shortArgs.isEmpty() -> Lane.CONTROL
                verb == "task" && shortArgs.size == 2 && shortArgs[0] == "cancel" && !shortArgs[1].startsWith("-") -> Lane.CONTROL
                verb == "task" || verb == "events" -> if (argv.any { it == "--wait" || it.startsWith("--wait=") }) Lane.WAIT else Lane.NORMAL
                verb in normalVerbs -> Lane.NORMAL
                // Screen queue, confirmation, diagnostics, and future/unrecognized verbs: conservative.
                else -> Lane.WAIT
            }
        }
    }
}
