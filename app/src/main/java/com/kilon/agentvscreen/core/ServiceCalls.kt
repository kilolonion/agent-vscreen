package com.kilon.agentvscreen.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Calls into the privileged service, each with a deadline of its own. A binder call into a frozen process never comes
 * back by itself, so it runs on a thread that is given up on; the caller gets its answer or a [Late].
 *
 * Whether the service hangs is not noted anywhere, it follows from the calls that have not come back: while one of them
 * is past its deadline, further [Lane.WORK] on the same service fails at once ([Busy]) instead of waiting in line behind
 * it. A new service starts clean. A kept mark needed clearing, and lost that race: it then refused everything, the
 * Gate's heartbeat included, until the process ended (#164).
 *
 * The other lanes are for what must get through while work hangs, each with threads of its own, as a service that hangs
 * keeps every thread sent to it: a change of control ([Lane.FENCE]) must not find them taken by the Gate and by
 * registering a service ([Lane.CONTROL]), nor by a heartbeat a second ([Lane.BEAT], one at a time).
 */
internal class ServiceCalls(private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    enum class Lane(val threads: Int) { WORK(16), CONTROL(6), BEAT(1), FENCE(4) }

    /** Not carried out: the service hangs since [forMs], or every thread is taken. Nothing was sent. */
    class Busy(val forMs: Long) : Exception("busy")
    /** Sent and not answered in [ms]: it may have been carried out, or still be. */
    class Late(what: String, val ms: Long) : TimeoutException("$what: no answer in ${ms}ms")

    private class Open(val target: Any, val began: Long, val deadline: Long)
    private val open = ConcurrentHashMap.newKeySet<Open>()
    /** A place is given back by the call itself, before its answer is: a thread that has just answered may not be waiting for the next call yet. */
    private val places = Lane.entries.associateWith { java.util.concurrent.Semaphore(it.threads) }
    private val pools = Lane.entries.associateWith { lane ->
        ThreadPoolExecutor(0, Int.MAX_VALUE, 30L, TimeUnit.SECONDS, SynchronousQueue()) { r ->
            Executors.defaultThreadFactory().newThread(r).apply { isDaemon = true; name = "vscreen-${lane.name.lowercase()}" }
        }
    }

    /** How long [target] has kept a call waiting that should have come back by now; null: it has not. */
    fun hangs(target: Any): Long? {
        val t = now()
        return open.filter { it.target === target && t >= it.deadline }.minOfOrNull { it.began }?.let { t - it }
    }

    /**
     * Run [block] and wait [ms] for it. [target]: the service it goes to, when its silence says something about it (that
     * of a shell command does not: the command may be slow). [block] is told its deadline, on the clock of [now].
     */
    fun <T> run(what: String, ms: Long, lane: Lane, target: Any?, block: (Long) -> T): T {
        if (ms <= 0L) throw Busy(0L)
        val t0 = now()
        if (lane == Lane.WORK && target != null) hangs(target)?.let { throw Busy(it) }
        val place = places.getValue(lane)
        if (!place.tryAcquire()) throw Busy(0L)
        val mine = target?.let { Open(it, t0, t0 + ms) }
        // In the list before it can end: what is added after the call has come back would stay for good.
        if (mine != null && lane == Lane.WORK) open += mine
        val f = try {
            pools.getValue(lane).submit<T> { try { block(t0 + ms) } finally { mine?.let(open::remove); place.release() } }
        } catch (e: Throwable) { // no thread to be had
            mine?.let(open::remove); place.release()
            throw e
        }
        return try { f.get(ms, TimeUnit.MILLISECONDS) }
        catch (_: TimeoutException) { throw Late(what, ms) }
        catch (e: ExecutionException) { throw e.cause ?: e }
    }
}

/** Text that comes out of a pipe while a command runs, read on a thread of its own. */
internal class PipeText(from: java.io.InputStream, name: String) {
    // Locked per piece, never while waiting for the next one: whoever gives up on the command must be able to close
    // their end of the pipe, without which the reading never ends.
    private val got = StringBuffer()
    @Volatile private var whole = false
    private val thread = Thread({
        com.kilon.agentvscreen.host.quiet("vscreen-pipe") {
            from.bufferedReader().use { r ->
                val buf = CharArray(8_192)
                while (true) { val n = r.read(buf); if (n < 0) break; got.append(buf, 0, n) }
            }
            whole = true
        }
    }, name).apply { isDaemon = true; start() }

    /** What has come, and whether that is all of it. Waits [ms] for the end. */
    fun text(ms: Long): Pair<String, Boolean> { thread.join(ms); return got.toString().trimEnd('\n') to whole }
}
