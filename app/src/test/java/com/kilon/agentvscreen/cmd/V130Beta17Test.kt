package com.kilon.agentvscreen.cmd

import android.content.Context
import android.content.ContextWrapper
import com.kilon.agentvscreen.api.EventHub
import com.kilon.agentvscreen.core.Clock
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/** 1.3.0-beta17: old unconfirmed events do not come back after every restart; cut limits are said once. */
@RunWith(RobolectricTestRunner::class)
class V130Beta17Test {
    @get:Rule val folders = TemporaryFolder()

    private fun isolatedContext(): Context {
        val files = folders.newFolder()
        return object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir(): File = files
        }
    }

    private fun ev(seq: Long, at: Long, repeat: Boolean = false) = JSONObject().put("seq", seq).put("session", "s").put("kind", "keep")
        .put("name", "n$seq").put("text", "t").put("at", at).also { if (repeat) it.put("repeat", true) }

    private fun restartWith(handed: JSONArray, handedAt: Long?, wall: Long = System.currentTimeMillis()): List<JSONObject> {
        val ctx = isolatedContext()
        EventHub.resetForTest()
        val f = File(File(ctx.filesDir, "vscreen").apply { mkdirs() }, "events.json")
        val o = JSONObject().put("seq", 10).put("queues", JSONObject()).put("handed", JSONObject().put("s", handed))
        if (handedAt != null) o.put("handed_at", JSONObject().put("s", handedAt))
        f.writeText(o.toString())
        return Clock.withSourcesForTest({ System.nanoTime() / 1_000_000L }, { wall }) {
            EventHub.init(ctx)
            EventHub.take("s", 0L)
        }
    }

    @Test fun anOldUnconfirmedBatchIsNotGivenAgainAfterARestart() {
        val old = System.currentTimeMillis() - EventHub.REDELIVER_MS - 60_000L
        assertTrue(restartWith(JSONArray().put(ev(3, old)), old).isEmpty())
    }

    @Test fun aRecentUnconfirmedBatchIsGivenAgainOnceAsARepeat() {
        val now = System.currentTimeMillis()
        val got = restartWith(JSONArray().put(ev(3, now)), now)
        assertEquals(1, got.size)
        assertTrue(got[0].optBoolean("repeat"))
        // Already given again once: a further restart does not bring it a third time.
        assertTrue(restartWith(JSONArray().put(ev(3, now, repeat = true)), now).isEmpty())
    }

    @Test fun aFileFromBeforeThisVersionUsesTheEventTimes() {
        val old = System.currentTimeMillis() - 24 * 3_600_000L
        assertTrue(restartWith(JSONArray().put(ev(3, old)), null).isEmpty())
    }

    @Test fun aBatchHandedOutBeforeTheWallClockWasSetBackExpires() {
        val future = System.currentTimeMillis() + 24 * 60 * 60_000L
        assertTrue(restartWith(JSONArray().put(ev(3, future)), future).isEmpty())
    }

    @Test fun aBatchAtTheExactOldSchemaBoundaryStillRedelivers() {
        val now = 1_800_000_000_000L
        val at = now - EventHub.REDELIVER_MS
        val replay = restartWith(JSONArray().put(ev(3, at)), at, now).single()
        assertTrue(replay.optBoolean("repeat"))
        assertEquals(3L, replay.getLong("seq"))
        assertTrue(restartWith(JSONArray().put(ev(3, at - 1)), at - 1, now).isEmpty())
    }

    @Test fun wallJumpsDoNotAcknowledgeAnInProcessBatchOrHangAWait() {
        val ctx = isolatedContext()
        EventHub.resetForTest()
        var wall = 1_800_000_000_000L
        Clock.withSourcesForTest({ 0L }, { wall }) {
            EventHub.post(ctx, "live-clock-fixture", "keep", "n", "t")
            val seq = EventHub.take("live-clock-fixture", 0L).single().getLong("seq")
            for (jump in listOf(86_400_000L, -172_800_000L)) {
                wall += jump
                assertEquals(seq, EventHub.take("live-clock-fixture", 0L, again = true).single().getLong("seq"))
            }
            val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val reply = executor.submit<List<JSONObject>> { EventHub.take("frozen-clock-fixture", 40L) }
                assertTrue(reply.get(2, java.util.concurrent.TimeUnit.SECONDS).isEmpty())
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test fun aCutStepDurationIsWrittenOnce() {
        takeAdjusted()
        Steps.parse("wait 5m")
        val note = takeAdjusted().joinToString()
        assertTrue(note, note.contains("5m"))
        assertFalse(note, note.contains("5m 5m"))
    }
}
