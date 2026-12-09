package com.kilon.agentvscreen.api

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import java.io.File
import java.io.IOException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EventHubDeliveryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fixture(onBroadcast: (Intent) -> Unit = {}): ContextWrapper {
        val app = RuntimeEnvironment.getApplication()
        ApiConfig.init(app)
        val files = tmp.newFolder()
        return object : ContextWrapper(app) {
            override fun getFilesDir(): File = files
            override fun sendBroadcast(intent: Intent) = onBroadcast(intent)
        }
    }

    @Test(timeout = 20_000L)
    fun onlyConfiguredBroadcastIsSentAndOnlyAfterDurablePost() {
        val sent = mutableListOf<Intent>()
        val ctx = fixture { sent += it }
        val targetBefore = ApiConfig.eventTarget
        EventHub.resetForTest()
        try {
            EventHub.init(ctx)
            ApiConfig.eventTarget = null
            EventHub.post(ctx, "testing", "keep", "none", "fixture")
            assertTrue(sent.isEmpty())
            ApiConfig.eventTarget = "example.fixture.receiver"
            EventHub.post(ctx, "testing", "keep", "one", "fixture")
            assertEquals("example.fixture.receiver", sent.single().`package`)
            assertEquals(EventHub.ACTION, sent.single().action)
            assertEquals(2L, sent.single().getLongExtra("seq", 0L))
            assertEquals("testing", JSONObject(sent.single().getStringExtra("json")!!).getString("session"))
            val wal = File(ctx.filesDir, "vscreen/events.journal.jsonl")
            val prefix = wal.readBytes()
            assertTrue(wal.delete() && wal.mkdir())
            val failure = runCatching { EventHub.post(ctx, "testing", "keep", "failed", "fixture") }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals(1, sent.size)
            assertTrue(wal.delete())
            wal.writeBytes(prefix)
            EventHub.resetForTest()
            EventHub.init(ctx)
            assertEquals(listOf(1L, 2L), EventHub.take("testing", 0L).map { it.getLong("seq") })
        } finally {
            ApiConfig.eventTarget = targetBefore
            EventHub.resetForTest()
        }
    }

    @Test(timeout = 20_000L)
    fun aConcurrentOlderWaiterCannotOverwriteAnUnconfirmedBatch() {
        val ctx = fixture()
        EventHub.resetForTest()
        EventHub.init(ctx)
        val first = FutureTask { EventHub.take("test", 4_000L) }
        val second = FutureTask { EventHub.take("test", 4_000L) }
        val a = Thread(first, "event-wait-a").apply { isDaemon = true; start() }
        val b = Thread(second, "event-wait-b").apply { isDaemon = true; start() }
        fun await(check: () -> Boolean) {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (!check() && System.nanoTime() < end) Thread.sleep(2)
            assertTrue("timed out waiting for fixture condition", check())
        }
        try {
            await { a.state == Thread.State.TIMED_WAITING && b.state == Thread.State.TIMED_WAITING }
            EventHub.post(ctx, "test", "keep", "first", "fixture")
            await { first.isDone || second.isDone }
            val (returned, waiting) = if (first.isDone) first to second else second to first
            assertEquals(1L, returned.get(1, TimeUnit.SECONDS).single().getLong("seq"))
            EventHub.post(ctx, "test", "keep", "second", "fixture")
            val stillWaiting = runCatching { waiting.get(100, TimeUnit.MILLISECONDS) }.exceptionOrNull()
            assertTrue(stillWaiting is TimeoutException)
            assertEquals(1L, EventHub.take("test", 0L, again = true).single().getLong("seq"))
            assertEquals(2L, EventHub.take("test", 0L).single().getLong("seq"))
            assertTrue(EventHub.take("test", 0L).isEmpty())
            EventHub.resetForTest()
            EventHub.init(ctx)
            assertTrue(EventHub.take("test", 0L).isEmpty())
        } finally {
            a.interrupt(); b.interrupt()
            a.join(1_000L); b.join(1_000L)
            EventHub.resetForTest()
        }
    }
}
