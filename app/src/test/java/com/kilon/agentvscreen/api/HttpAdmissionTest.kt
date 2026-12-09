package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.api.HttpAdmission.Lane.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HttpAdmissionTest {
    private fun key(n: Int) = HttpAdmission.Session("token", "session$n")

    @Test fun twoControlSlotsAreInsideEachExisting24SlotListener() {
        val budget = HttpAdmission()
        val local = budget.Listener(24)
        val public = budget.Listener(24)
        val jobs = List(22) { local.open(NORMAL)!! }
        assertNull(local.open(NORMAL))
        assertNull(local.open(WAIT, key(0)))
        val first = local.open(CONTROL)!!
        val second = local.open(CONTROL)!!
        assertNull(local.open(CONTROL))
        assertNotNull(public.open(NORMAL))
        first.close(); first.close() // finally blocks must not return the same slot twice
        assertNull(local.open(NORMAL))
        val replacement = local.open(CONTROL)!!
        jobs.forEach { it.close() }; second.close(); replacement.close()
        assertEquals(22, List(24) { local.open(NORMAL) }.count { it != null })
    }

    @Test fun limitsAreSharedAcrossListenersButNotAcrossDifferentTokensWithSameSessionLabel() {
        val budget = HttpAdmission()
        val a = budget.Listener(24); val b = budget.Listener(24)
        val leases = mutableListOf(a.open(WAIT, key(0))!!, b.open(WAIT, key(0))!!)
        assertNull(b.open(WAIT, key(0)))
        leases += b.open(WAIT, key(0).copy(token = "other"))!!
        repeat(5) { leases += a.open(WAIT, key(it + 1))!! }
        assertNull(a.open(WAIT, key(10)))
        assertNull(b.open(WAIT, key(10)))
        assertNotNull(b.open(NORMAL)); assertNotNull(a.open(CONTROL))
        leases.forEach { it.close() }
        assertNotNull(b.open(WAIT, key(0)))
    }

    @Test fun batchChargesCurrentSessionAndDoesNotReserveAllPreviousSessions() {
        val b = HttpAdmission().Listener(24)
        val batch = b.open(NORMAL)!!
        val a = b.open(WAIT, key(0))!!
        val b1 = b.open(WAIT, key(1))!!
        val b2 = b.open(WAIT, key(1))!!
        assertTrue(batch.allowWait(key(0)))
        assertTrue(batch.allowWait(key(0)))
        assertFalse(batch.allowWait(key(1))) // failed upgrade leaves previous charge intact
        assertNull(b.open(WAIT, key(0)))
        b2.close()
        assertTrue(batch.allowWait(key(1)))
        assertNotNull(b.open(WAIT, key(0)))
        assertNull(b.open(WAIT, key(1)))
        batch.close()
        assertFalse(batch.allowWait(key(2)))
        assertNotNull(b.open(WAIT, key(1))); a.close(); b1.close()
    }

    @Test fun cachedOrActiveRetriesCannotHoldAReservedSlot() {
        val b = HttpAdmission().Listener(24)
        val ordinary = List(22) { b.open(NORMAL)!! }
        val control = b.open(CONTROL)!!
        assertFalse(control.allowWait(key(0))); assertFalse(control.allowLargeResult())
        ordinary.first().close()
        assertTrue(control.allowLargeResult()) // cached result may be large: charge ordinary, not long
        assertNull(b.open(NORMAL)); assertNotNull(b.open(CONTROL)); assertNotNull(b.open(CONTROL))
        assertTrue(control.allowWait(key(0))); control.close()
        assertNotNull(b.open(WAIT, key(0)))
    }

    @Test fun racingOneSessionHasExactlyTwoWinnersAndReusesReleasedCapacity() {
        val budget = HttpAdmission()
        val listeners = listOf(budget.Listener(24), budget.Listener(24))
        val pool = Executors.newFixedThreadPool(12)
        val ready = CountDownLatch(12); val start = CountDownLatch(1)
        try {
            val attempts = List(12) { i -> pool.submit<HttpAdmission.Ticket?> {
                ready.countDown()
                check(start.await(5, TimeUnit.SECONDS))
                listeners[i % 2].open(WAIT, key(0))
            } }
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown()
            val winners = attempts.mapNotNull { it.get(5, TimeUnit.SECONDS) }
            assertEquals(2, winners.size)
            winners.forEach { it.close() }
            assertNotNull(listeners[0].open(WAIT, key(0)))
        } finally { start.countDown(); pool.shutdownNow() }
    }

    @Test fun classifierOnlyReservesShortResponseShapesAndRecognizesBothWaitSyntaxes() {
        for (argv in listOf(listOf("status"), listOf("status", "--quiet"), listOf("task"), listOf("task", "cancel", "t1"), listOf("task", "-q", "cancel", "t1")))
            assertEquals(CONTROL, HttpAdmission.command(argv))
        for (argv in listOf(listOf("task", "t1", "--wait", "2s"), listOf("events", "--wait=1m"), listOf("act"), listOf("ask"), listOf("diag")))
            assertEquals(WAIT, HttpAdmission.command(argv))
        for (argv in listOf(listOf("events"), listOf("task", "t1"), listOf("guide"), listOf("status", "--json"), listOf("task", "cancel", "t1", "--json")))
            assertEquals(NORMAL, HttpAdmission.command(argv))
    }
}
