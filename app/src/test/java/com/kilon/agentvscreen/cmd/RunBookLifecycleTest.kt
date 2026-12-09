package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.Clock
import org.junit.Assert.*
import org.junit.Test

class RunBookLifecycleTest {
    private class Entry(override val run: RunBook.Run, policy: RunBook.Policy, waiting: Boolean = false) : RunBook.Handle {
        override val retention = RunBook.Retention(run, policy, waiting)
    }
    private fun run(name: String = "owner") = RunBook.Run(name, name, "session", "act", false)

    @Test fun eachAliasUsesItsOwnMonotonicRetentionAfterCompletion() {
        var elapsed = 100L
        var wall = 10_000L
        Clock.withSourcesForTest({ elapsed }, { wall }) {
            for (policy in listOf(RunBook.Policy.FLIGHT, RunBook.Policy.ASYNC, RunBook.Policy.BRIDGE)) {
                val shelf = RunBook.Space<Entry>(policy)
                val h = shelf.admit("done") { Entry(run(), policy, policy == RunBook.Policy.BRIDGE) }.handle!!
                if (policy == RunBook.Policy.BRIDGE) assertTrue(h.retention.beginWaitingWork())
                elapsed += policy.ttl * 3
                assertSame(h, shelf["done"]) // Long executions are never aged out.
                h.retention.complete()
                elapsed += policy.ttl
                wall += 9_000_000_000L
                assertSame(h, shelf["done"])
                wall -= 12_000_000_000L
                elapsed++
                assertNull(shelf["done"])
            }
        }
    }

    @Test fun liveAliasPinsCompletedOriginAndEvictionChecksHitFirst() {
        var elapsed = 0L
        Clock.withSourcesForTest({ elapsed }, { elapsed }) {
            val flights = RunBook.Space<Entry>(RunBook.Policy.FLIGHT)
            val tasks = RunBook.Space<Entry>(RunBook.Policy.ASYNC)
            val r = run()
            val origin = flights.admit("original", 2) { Entry(r, RunBook.Policy.FLIGHT) }.handle!!
            val async = tasks.admit("background") { Entry(r, RunBook.Policy.ASYNC) }.handle!!
            origin.retention.complete()
            val old = flights.admit("old", 2) { Entry(run(), RunBook.Policy.FLIGHT) }.handle!!
            old.retention.complete()
            val hit = flights.admit("original", 2) { error("must reuse the original") }
            assertSame(origin, hit.handle); assertTrue(hit.existing)
            val next = flights.admit("next", 2) { Entry(run(), RunBook.Policy.FLIGHT) }.handle!!
            assertNull(flights["old"]); assertSame(origin, flights["original"])
            assertNull(flights.admit("full", 2) { error("must not evict executable work") }.handle)
            elapsed = RunBook.FLIGHT_TTL_MS + 1
            assertSame(origin, flights["original"])
            async.retention.complete()
            assertNull(flights["original"])
            assertSame(next, flights["next"])
            flights.clearForTests(); tasks.clearForTests()
        }
    }

    @Test fun phoneWaitCannotStartAfterMonotonicExpiryAndAsyncLimitDoesNotCountFinishedRows() {
        var elapsed = 1L
        Clock.withSourcesForTest({ elapsed }, { elapsed }) {
            val bridge = RunBook.Space<Entry>(RunBook.Policy.BRIDGE)
            val b = bridge.admit("pending", 1) { Entry(run(), RunBook.Policy.BRIDGE, true) }.handle!!
            assertNull(bridge.admit("blocked", 1) { error("pending phone approval may still execute") }.handle)
            elapsed += RunBook.TASK_TTL_MS + 1
            assertFalse(b.retention.beginWaitingWork())
            assertNull(bridge["pending"])
            assertNotNull(bridge.admit("fresh", 1) { Entry(run(), RunBook.Policy.BRIDGE, true) }.handle)

            val tasks = RunBook.Space<Entry>(RunBook.Policy.ASYNC)
            val jobs = List(RunBook.ASYNC_ACTIVE_LIMIT) {
                tasks.admit("job$it") { Entry(run(), RunBook.Policy.ASYNC) }.handle!!
            }
            assertTrue(jobs[0].retention.cancel())
            assertNull(tasks.admit("extra") { error("cancelling does not release a live slot") }.handle)
            jobs[0].retention.complete()
            assertNotNull(tasks.admit("extra") { Entry(run(), RunBook.Policy.ASYNC) }.handle)
            assertSame(jobs[0], tasks["job0"])
            tasks.clearForTests(); bridge.clearForTests()
        }
    }

    @Test fun cancellationSpansAliasesButCannotTouchAnotherPrincipalOrStartAWaitingAlias() =
        Clock.withSourcesForTest({ 100L }, { 10_000L }) {
            val flights = RunBook.Space<Entry>(RunBook.Policy.FLIGHT)
            val bridge = RunBook.Space<Entry>(RunBook.Policy.BRIDGE)
            val r = run("original")
            val h = flights.admit("original") { Entry(r, RunBook.Policy.FLIGHT) }.handle!!
            val phone = bridge.admit("phone") { Entry(r, RunBook.Policy.BRIDGE, true) }.handle!!
            val other = flights.admit("other") { Entry(run("different"), RunBook.Policy.FLIGHT) }.handle!!
            assertTrue(phone.retention.cancel())
            assertTrue(h.run.cancellation.isRequested)
            assertFalse(other.run.cancellation.isRequested)
            assertFalse(phone.retention.beginWaitingWork())
            phone.retention.complete()
            assertFalse(phone.retention.cancel())
            assertTrue(h.run.cancellation.isRequested)
            flights.clearForTests(); bridge.clearForTests()
        }

    @Test fun terminalOldAliasCannotCancelNewWorkUnderTheSameKey() =
        Clock.withSourcesForTest({ 100L }, { 10_000L }) {
            val shelf = RunBook.Space<Entry>(RunBook.Policy.FLIGHT)
            val old = shelf.admit("same", 1) { Entry(run(), RunBook.Policy.FLIGHT) }.handle!!
            old.retention.complete()
            val newer = shelf.admit("other", 1) { Entry(run(), RunBook.Policy.FLIGHT) }.handle!!
            newer.retention.complete()
            val current = shelf.admit("same", 1) { Entry(run(), RunBook.Policy.FLIGHT) }.handle!!
            assertNotSame(old.run, current.run)
            assertFalse(old.retention.cancel())
            assertFalse(current.run.cancellation.isRequested)
            shelf.retire()
            assertSame(current, shelf["same"])
            assertTrue(current.run.cancellation.isRequested)
            current.retention.complete()
            assertNull(shelf["same"])
            assertNull(shelf.admit("late") { error("closed listener cannot admit new work") }.handle)
        }

}
