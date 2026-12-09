package com.kilon.agentvscreen.api

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An unreadable event store is set aside and a fresh one starts; events never stay unavailable for good. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EventStoreRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var files: File
    private val dir get() = File(files, "vscreen")
    private val wal get() = File(dir, "events.journal.jsonl")
    private val checkpoint get() = File(dir, "events.snapshot.json")
    private val quarantined get() = File(dir, EventJournal.QUARANTINE).listFiles().orEmpty()

    private fun ctx(): ContextWrapper {
        val app = RuntimeEnvironment.getApplication()
        ApiConfig.init(app)
        ApiConfig.eventTarget = null
        files = tmp.newFolder()
        return object : ContextWrapper(app) {
            override fun getFilesDir(): File = files
            override fun sendBroadcast(intent: Intent) {}
        }
    }

    /** Two events posted and the store closed, as before an app restart. */
    private fun twoEvents(c: ContextWrapper) {
        EventHub.resetForTest()
        EventHub.init(c)
        EventHub.post(c, "s", "keep", "one", "fixture")
        EventHub.post(c, "s", "keep", "two", "fixture")
        EventHub.resetForTest()
        assertTrue(wal.length() > 0)
    }

    /** After a reset: a new event is accepted, numbered past the old ones, and can be taken. */
    private fun assertFreshStoreWorks(c: ContextWrapper, minSeq: Long) {
        EventHub.post(c, "s", "keep", "after", "fixture")
        val got = EventHub.take("s", 0L)
        assertEquals(listOf("after"), got.map { it.getString("name") })
        assertTrue("seq ${got.single().getLong("seq")} should be > $minSeq", got.single().getLong("seq") > minSeq)
        assertEquals(1, quarantined.size)
    }

    @After fun tearDown() = EventHub.resetForTest()

    @Test(timeout = 20_000L) fun badChecksumIsQuarantined() {
        val c = ctx(); twoEvents(c)
        val o = JSONObject(checkpoint.readText().trim())
        checkpoint.writeText(o.put("crc32", o.getLong("crc32") + 1).toString() + "\n")
        EventHub.init(c)
        assertFreshStoreWorks(c, 2L)
        assertTrue(File(quarantined.single(), "events.snapshot.json").isFile)
    }

    @Test(timeout = 20_000L) fun revisionGapIsQuarantined() {
        val c = ctx(); twoEvents(c)
        val lines = wal.readLines()
        assertTrue(lines.size >= 2)
        wal.writeText(lines.drop(1).joinToString("\n", postfix = "\n"))
        EventHub.init(c)
        assertFreshStoreWorks(c, 2L)
    }

    @Test(timeout = 20_000L) fun journalWithoutCheckpointIsQuarantined() {
        val c = ctx(); twoEvents(c)
        assertTrue(checkpoint.delete())
        EventHub.init(c)
        assertFreshStoreWorks(c, 2L)
    }

    @Test(timeout = 20_000L) fun invalidLegacyFileIsQuarantined() {
        val c = ctx()
        dir.mkdirs()
        // A row filed under another session breaks the import rules.
        val row = JSONObject().put("seq", 7).put("session", "other").put("kind", "keep").put("name", "x").put("text", "t").put("at", 1L)
        File(dir, "events.json").writeText(JSONObject().put("seq", 7).put("queues", JSONObject().put("s", JSONArray().put(row))).toString())
        EventHub.resetForTest()
        EventHub.init(c)
        assertFreshStoreWorks(c, 7L)
    }

    @Test(timeout = 20_000L) fun failedWriteRecoversOnTheNextCall() {
        val c = ctx()
        EventHub.resetForTest()
        EventHub.init(c)
        EventHub.post(c, "s", "keep", "one", "fixture")
        assertTrue(wal.delete() && wal.mkdir())
        assertTrue(runCatching { EventHub.post(c, "s", "keep", "lost", "fixture") }.isFailure)
        // No restart and no manual repair: the next call sets the broken store aside and goes on.
        // (The journal holding event 1 is gone here, so its number cannot be recovered.)
        assertFreshStoreWorks(c, 0L)
    }

    @Test(timeout = 20_000L) fun anIntactStoreIsReopenedAfterAFailedWrite() {
        val c = ctx()
        EventHub.resetForTest()
        EventHub.init(c)
        EventHub.post(c, "s", "keep", "one", "fixture")
        val keep = wal.readBytes()
        assertTrue(wal.delete() && wal.mkdir())
        assertTrue(runCatching { EventHub.post(c, "s", "keep", "lost", "fixture") }.isFailure)
        assertTrue(wal.delete()); wal.writeBytes(keep)
        // The committed event survives: the store is reopened from disk, not reset.
        assertEquals(listOf("one"), EventHub.take("s", 0L).map { it.getString("name") })
        assertTrue(quarantined.isEmpty())
    }
}
