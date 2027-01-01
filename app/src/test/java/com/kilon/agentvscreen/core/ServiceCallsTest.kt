package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A call that hangs is given up on; that it hangs is read off the calls that are out, never remembered. */
class ServiceCallsTest {
    private val calls = ServiceCalls { System.nanoTime() / 1_000_000 }
    private val work = ServiceCalls.Lane.WORK
    private val control = ServiceCalls.Lane.CONTROL
    private fun hang(on: Any?, ms: Long, until: CountDownLatch) = assertThrows(ServiceCalls.Late::class.java) { calls.run("hang", ms, work, on) { until.await(20, TimeUnit.SECONDS) } }

    @Test fun workBehindAHangingCallFailsAtOnceAndGoesOnAsSoonAsItReturns() {
        val service = Any(); val back = CountDownLatch(1)
        hang(service, 80, back)
        val t0 = System.nanoTime()
        assertThrows(ServiceCalls.Busy::class.java) { calls.run("next", 5_000, work, service) { error("must not be sent") } }
        assertTrue("at once", System.nanoTime() - t0 < 1_000_000_000L)
        assertEquals("the heartbeat gets through", "beat", calls.run("beat", 1_000, control, service) { "beat" })
        assertEquals("another service is not to blame", 1, calls.run("other", 1_000, work, Any()) { 1 })
        back.countDown()
        val end = System.nanoTime() + 5_000_000_000L
        while (calls.hangs(service) != null && System.nanoTime() < end) Thread.sleep(5)
        assertNull(calls.hangs(service))
        assertEquals("ok", calls.run("again", 1_000, work, service) { "ok" })
    }

    /** The mark of old was cleared only when the call had begun before the wait for it: a race it could lose for good. */
    @Test fun nothingIsLeftBehindHoweverTheCallAndTheWaitForItOverlap() {
        val service = Any()
        repeat(200) { n ->
            runCatching { calls.run("edge", 3, work, service) { Thread.sleep((n % 6).toLong()) } }
        }
        val end = System.nanoTime() + 5_000_000_000L
        while (calls.hangs(service) != null && System.nanoTime() < end) Thread.sleep(5)
        assertEquals("fine", calls.run("after", 2_000, work, service) { "fine" })
    }

    /** An older call with a longer time must not hide a shorter one that is overdue. */
    @Test fun eachCallHasItsOwnTime() {
        val service = Any(); val back = CountDownLatch(1); val begun = CountDownLatch(1)
        val long = Thread { runCatching { calls.run("scan", 20_000, work, service) { begun.countDown(); back.await(20, TimeUnit.SECONDS) } } }.apply { start() }
        begun.await(5, TimeUnit.SECONDS)
        assertEquals("a slow one within its time holds nobody up", 1, calls.run("short", 1_000, work, service) { 1 })
        hang(service, 60, back)
        assertThrows(ServiceCalls.Busy::class.java) { calls.run("next", 1_000, work, service) {} }
        back.countDown(); long.join(5_000)
    }

    /** A slow command is not a hanging service. */
    @Test fun aCommandWithoutATargetBlamesNobody() {
        val back = CountDownLatch(1); val service = Any()
        hang(null, 50, back)
        assertEquals(1, calls.run("next", 1_000, work, service) { 1 })
        back.countDown()
    }

    @Test fun aFailureIsTheCallsOwn() {
        val e = assertThrows(IllegalStateException::class.java) { calls.run("bad", 1_000, work, Any()) { error("no such display") } }
        assertEquals("no such display", e.message)
        assertThrows(ServiceCalls.Busy::class.java) { calls.run("late already", 0, work, Any()) {} }
    }

    @Test fun whoeverGivesUpOnACommandCanCloseTheirEndOfThePipe() {
        val end = PipedOutputStream(); val text = PipeText(PipedInputStream(end), "test-pipe")
        end.write("first line\n".toByteArray()); end.flush()
        val (sofar, whole) = text.text(400)
        assertEquals("first line", sofar); assertFalse("the command still holds the pipe", whole)
        val closed = Thread { end.close() }.apply { start() }
        closed.join(5_000); assertFalse(closed.isAlive)
        assertEquals("first line" to true, text.text(5_000))
    }

    /** The next call came before the thread of the last one was waiting again, and was refused as if the lane were taken. */
    @Test fun aLaneIsFreeAsSoonAsItsCallHasAnswered() {
        val calls = ServiceCalls()
        repeat(2_000) { n -> assertEquals(n, calls.run("beat", 1_000, ServiceCalls.Lane.BEAT, null) { n }) }
    }
}
