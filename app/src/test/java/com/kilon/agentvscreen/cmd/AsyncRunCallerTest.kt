package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.api.Abilities
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.Clock
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AsyncRunCallerTest {
    @Test fun asyncSnapshotPreservesOwnerAuthorityEpochAndSharedCancellationOffThread(): Unit =
        Clock.withSourcesForTest({ 100L }, { 10_000L }) {
            val scopes = mutableSetOf("look")
            val actor = Call("source", "token", "client", scopes, "peer", "request", "ja",
                via = Abilities.Via.MCP, source = Call.Source.PUBLIC, srcAddr = "fixture")
            actor.runOwner = "grant"
            val run = RunBook.Run(actor.tokenId, actor.runOwner, "task-session", "act", false)
            actor.runReceipt = run
            actor.captureAsyncAuthority = {
                val check: () -> Boolean = { false }
                check
            }
            actor.epoch = Control.epoch
            val child = actor.taskCaller("task-session", run, "task")
            scopes += "operate"
            val worker = Executors.newSingleThreadExecutor()
            try {
                worker.submit {
                    assertNull(Call.current())
                    assertEquals("grant", child.runOwner)
                    assertEquals("token", child.tokenId)
                    assertEquals("task-session", child.session)
                    assertEquals(setOf("look"), child.scopes)
                    assertEquals(Call.Source.PUBLIC, child.source)
                    assertEquals("fixture", child.srcAddr)
                    assertEquals(actor.epoch, child.epoch)
                    assertEquals("BAD_TOKEN", child.deferredCheck?.invoke())
                    child.epoch--
                    assertEquals("CONTROL_CHANGED", child.deferredCheck?.invoke())
                    actor.cancelled = true
                    assertTrue(child.cancelled)
                    assertEquals("CANCELLED", child.deferredCheck?.invoke())
                    assertNull(Call.current())
                }.get(3, TimeUnit.SECONDS)
            } finally { worker.shutdownNow() }
        }
}
