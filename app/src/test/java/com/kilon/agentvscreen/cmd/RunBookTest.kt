package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.Clock
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RunBookTest {
    private class H(override val run: RunBook.Run) : RunBook.Handle {
        override val retention = RunBook.Retention(run, RunBook.Policy.HISTORY)
    }
    private fun withTime(test: () -> Unit) = Clock.withSourcesForTest({ 100L }, { 10_000L }, test)

    @Test fun stateFollowsTheRunWithoutClaimingAnEffect() = withTime {
        val run = RunBook.Run("t", "t", "s", "act", false)
        assertEquals("queued", run.json().getString("state"))
        run.begin(); assertEquals("running", run.json().getString("state"))
        run.finish("OK", true, null); assertEquals("completed", run.json().getString("state"))
        assertFalse(run.json().has("effect"))
    }

    @Test fun pendingConfirmationAndAsyncStartAreNotTerminal() = withTime {
        val r = RunBook.Run("t", "t", "s", "act", false)
        r.begin(); r.finish("CONFIRM_PENDING", false, null)
        assertEquals("waiting_phone", r.json().getString("state"))
        r.finish("CONFIRM_PENDING", false, JSONObject().put("continuation_skipped", true))
        assertEquals("failed", r.json().getString("state"))
        val t = RunBook.Run("t", "t", "s", "act", false)
        t.begin(); t.finish("TASK_STARTED", true, null)
        assertEquals("running", t.json().getString("state"))
        t.finish("CANCELLED", false, null)
        assertEquals("cancelled", t.json().getString("state"))
    }

    @Test fun aliasesAreIsolatedAndListedOnlyOnceWithoutPayload() = withTime {
        val a = RunBook.Space<H>(RunBook.Policy.HISTORY); val b = RunBook.Space<H>(RunBook.Policy.HISTORY)
        val r = RunBook.Run("agent", "grant-a", "session#1", "act", false); val s = RunBook.Run("agent", "grant-b", "session#2", "ask", true)
        try {
            a.admit("same") { H(r) }; b.admit("same") { H(s) }; b.admit("alias") { H(r) }
            assertSame(r, a["same"]!!.run); assertSame(s, b["same"]!!.run)
            assertEquals(listOf(r), RunBook.list("agent", "grant-a", "session#1"))
            assertTrue(RunBook.list("agent", "grant-b", "session#1").isEmpty())
            assertTrue(RunBook.list("other", "grant-a", "session#1").isEmpty())
            assertFalse(r.json().has("owner")); assertFalse(r.json().has("session"))
            a.clearForTests(); assertEquals(0, a.values.size); assertEquals(2, b.values.size)
            assertEquals(listOf(r), RunBook.list("agent", "grant-a", "session#1"))
        } finally { a.clearForTests(); b.clearForTests() }
    }

    @Test fun ordinaryReceiptsStayBounded() = withTime {
        repeat(70) {
            val run = RunBook.Run("bounded", "bounded", "b", "act", false)
            val retention = RunBook.Retention(run, RunBook.Policy.HISTORY)
            RunBook.remember(run, retention)
            run.finish("OK", true, null)
            retention.complete()
        }
        assertEquals(64, RunBook.list("bounded", "bounded", "b", 100).size)
    }
}
