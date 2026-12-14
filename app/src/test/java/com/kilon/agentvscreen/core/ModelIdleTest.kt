package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelIdleTest {
    private class Fake(val name: String, var since: Long?, var inUse: Boolean = false) {
        var released = 0
        val model = ModelIdle.Model(name, { since }) {
            if (inUse || since == null) false else { since = null; released++; true }
        }
    }

    @Test fun onlyLoadedModelsUnusedLongEnoughAreReleased() {
        val old = Fake("old", 0L)
        val recent = Fake("recent", 290_000L)
        val busy = Fake("busy", 0L, inUse = true)
        val none = Fake("none", null)
        val list = listOf(old, recent, busy, none).map { it.model }
        assertEquals(listOf("old"), ModelIdle.sweep(list, now = 300_000L, idleMs = 300_000L))
        assertEquals(1, old.released)
        assertEquals(0, recent.released + busy.released + none.released)
        assertTrue(ModelIdle.anyLoaded(list))
    }

    @Test fun releaseAllSkipsOnlyModelsInUse() {
        val a = Fake("a", 1_000L)
        val b = Fake("b", 2_000L, inUse = true)
        val list = listOf(a, b).map { it.model }
        assertEquals(listOf("a"), ModelIdle.sweep(list, Long.MAX_VALUE, 0L))
        b.inUse = false
        assertEquals(listOf("b"), ModelIdle.sweep(list, Long.MAX_VALUE, 0L))
        assertFalse(ModelIdle.anyLoaded(list))
    }

    @Test fun aFailingModelDoesNotStopTheOthers() {
        val bad = ModelIdle.Model("bad", { throw IllegalStateException("x") }) { true }
        val ok = Fake("ok", 0L)
        assertEquals(listOf("ok"), ModelIdle.sweep(listOf(bad, ok.model), 1_000_000L, 1L))
    }
}
