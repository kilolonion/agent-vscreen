package com.kilon.agentvscreen.api

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EventJournalTest {
    @get:Rule val tmp = TemporaryFolder()

    private val at = 1_800_000_000_000L
    private val ttl = 600_000L
    private fun open(dir: File, now: Long = at, report: (String, Exception) -> Unit = { _, e -> throw e }) =
        EventJournal(dir, 50, report).also { it.open(now, ttl) }
    private fun wal(dir: File) = File(dir, "events.journal.jsonl")
    private fun checkpoint(dir: File) = File(dir, "events.snapshot.json")
    private fun post(j: EventJournal, name: String, sid: String = "s") {
        j.append(j.state.post(sid, "keep", name, "内容\n🌃", at))
    }
    private fun hand(j: EventJournal, sid: String = "s"): List<JSONObject> {
        val op = j.state.hand(sid, at) ?: return emptyList()
        j.append(op)
        return j.state.previous(sid)
    }
    private fun ack(j: EventJournal, sid: String = "s") { j.append(requireNotNull(j.state.ack(sid))) }
    private fun List<JSONObject>.ids() = map { it.getLong("seq") }
    private fun payload(line: String) = JSONObject(JSONObject(line).getString("payload"))
    private fun frame(revision: Long, op: JSONObject): ByteArray {
        val value = JSONObject().put("revision", revision).put("operation", op).toString()
        val crc = CRC32().apply { update(value.toByteArray(Charsets.UTF_8)) }.value
        val envelope = JSONObject().put("crc32", crc).put("payload", value)
        return ("$envelope\n").toByteArray(Charsets.UTF_8)
    }
    private fun event(n: Long, sid: String = "s", repeat: Boolean = false) =
        JSONObject().put("seq", n).put("session", sid).put("name", "fixture").put("kind", "keep")
            .put("text", "内容\n🌃").put("at", at).also { if (repeat) it.put("repeat", true) }
    private fun legacy(id: Long, pending: Boolean): String = JSONObject().put("seq", id)
        .put("queues", if (pending) JSONObject().put("s", JSONArray().put(event(id))) else JSONObject())
        .put("handed", JSONObject()).toString()

    @Test(timeout = 20_000L) fun appendKeepsCheckpointUntouchedAndAckSurvivesRestart() {
        val dir = tmp.newFolder()
        val j = open(dir)
        val oldCheckpoint = checkpoint(dir).readBytes()
        post(j, "one")
        val firstLine = wal(dir).readLines().single()
        post(j, "other agent", "other")
        assertEquals(listOf(1L), hand(j).ids())
        assertEquals("内容\n🌃", j.state.previous("s").single().getString("text"))
        assertEquals(listOf(1L), j.state.previous("s").ids())
        assertEquals(3, wal(dir).readLines().size) // --again is an unchanged read.
        ack(j)
        assertArrayEquals(oldCheckpoint, checkpoint(dir).readBytes())
        val lines = wal(dir).readLines()
        assertEquals(firstLine, lines.first())
        assertEquals(listOf("post", "post", "hand", "ack"), lines.map { payload(it).getJSONObject("operation").getString("op") })
        val reloaded = open(dir)
        assertTrue(hand(reloaded).isEmpty())
        assertEquals(listOf(2L), hand(reloaded, "other").ids())
    }

    @Test(timeout = 20_000L) fun handsAreRepeatedOnceAtTheInclusiveDeadlineButNotAfterItOrWallRollback() {
        for ((now, expected) in listOf(at to true, at + ttl to true, at + ttl + 1L to false, at - 1L to false)) {
            val dir = tmp.newFolder()
            val j = open(dir)
            post(j, "once")
            assertFalse(hand(j).single().optBoolean("repeat"))
            val resumed = open(dir, now)
            assertEquals(expected, resumed.state.pending("s") == 1)
            if (expected) {
                val repeated = hand(resumed).single()
                assertEquals(1L, repeated.getLong("seq"))
                assertTrue(repeated.getBoolean("repeat"))
            }
            assertTrue(hand(open(dir, at)).isEmpty())
        }
    }

    @Test(timeout = 20_000L) fun pendingAndRecoveredHandAreCappedSeparatelyAndNeitherIsDiscardedByRestart() {
        val dir = tmp.newFolder()
        val j = open(dir)
        repeat(51) { post(j, "first:$it") }
        assertEquals(50, j.state.pending("s"))
        assertEquals((2L..51L).toList(), hand(j).ids())
        repeat(50) { post(j, "second:$it") }
        assertEquals(50, j.state.pending("s"))
        val resumed = open(dir)
        val repeated = hand(resumed)
        assertEquals((2L..51L).toList(), repeated.ids())
        assertTrue(repeated.all { it.getBoolean("repeat") })
        ack(resumed)
        val queued = hand(resumed)
        assertEquals((52L..101L).toList(), queued.ids())
        assertTrue(queued.none { it.optBoolean("repeat") })
    }

    @Test(timeout = 20_000L) fun tornAckTailDoesNotHideRecoverableHandOrEraseEarlierCompleteRecords() {
        val dir = tmp.newFolder()
        val j = open(dir)
        post(j, "to ack later")
        hand(j)
        val tail = frame(3, requireNotNull(j.state.ack("s")))
        wal(dir).appendBytes(tail.copyOf(tail.size - 5))
        val resumed = open(dir)
        val replay = hand(resumed).single()
        assertEquals(1L, replay.getLong("seq"))
        assertTrue(replay.getBoolean("repeat"))
        ack(resumed)
        assertTrue(hand(open(dir)).isEmpty())
    }

    @Test(timeout = 20_000L) fun tornPostTailPreservesCommittedAckAndTheNextSequence() {
        val dir = tmp.newFolder()
        val j = open(dir)
        post(j, "to ack")
        hand(j)
        ack(j)
        val tail = frame(4, j.state.post("s", "keep", "uncommitted", "🌃", at))
        wal(dir).appendBytes(tail.copyOf(tail.size - 1))
        val resumed = open(dir)
        assertTrue(hand(resumed).isEmpty())
        post(resumed, "committed")
        assertEquals(listOf(2L), hand(resumed).ids())
    }

    @Test(timeout = 20_000L) fun completeCorruptRecordFailsClosedAndPreservesTheOriginalBytes() {
        val dir = tmp.newFolder()
        val j = open(dir)
        post(j, "valid")
        val original = wal(dir).readBytes()
        wal(dir).appendText("{\"crc32\":0,\"payload\":\"not a record\"}\n")
        val corrupt = wal(dir).readBytes()
        assertTrue(runCatching { open(dir) }.isFailure)
        assertArrayEquals(corrupt, wal(dir).readBytes())
        wal(dir).writeBytes(original)
        assertEquals(listOf(1L), hand(open(dir)).ids())
    }

    @Test(timeout = 20_000L) fun committedCheckpointWithOldWalAndTornTemporaryFileDoesNotReapplyAnyAckOrPost() {
        val dir = tmp.newFolder()
        val j = open(dir)
        post(j, "to ack")
        hand(j)
        ack(j)
        post(j, "still queued")
        val beforeRotation = wal(dir).readBytes()
        open(dir)
        assertEquals(0L, wal(dir).length())
        // Simulate process death after the new checkpoint's rename but before the old WAL was replaced.
        wal(dir).writeBytes(beforeRotation)
        File(dir, "events.journal.jsonl.tmp").writeText("incomplete")
        val resumed = open(dir)
        assertEquals(listOf(2L), hand(resumed).ids())
        ack(resumed)
        assertTrue(hand(open(dir)).isEmpty())
    }

    @Test(timeout = 20_000L) fun checkpointWriteFailureLeavesSyncedOperationsReadableRatherThanReportingFailure() {
        val dir = tmp.newFolder()
        val reported = mutableListOf<String>()
        val j = open(dir) { tag, _ -> reported += tag }
        val priorCheckpoint = checkpoint(dir).readBytes()
        val blocked = File(dir, "events.snapshot.json.tmp").apply { assertTrue(mkdir()) }
        repeat(128) { post(j, "volume:$it") }
        assertEquals(listOf("events-checkpoint"), reported)
        assertArrayEquals(priorCheckpoint, checkpoint(dir).readBytes())
        assertEquals(128, wal(dir).readLines().size)
        assertTrue(blocked.delete())
        assertEquals((79L..128L).toList(), hand(open(dir)).ids())
    }

    @Test(timeout = 20_000L) fun failedWalRotationCanLeaveCoveredAndNewRecordsTogether() {
        val dir = tmp.newFolder()
        val reported = mutableListOf<String>()
        val j = open(dir) { tag, _ -> reported += tag }
        val blocker = File(dir, "events.journal.jsonl.tmp").apply { assertTrue(mkdir()) }
        repeat(128) { post(j, "before:$it") }
        assertEquals(128L, payload(checkpoint(dir).readText()).getLong("revision"))
        assertEquals(128, wal(dir).readLines().size)
        post(j, "after")
        assertEquals(129, wal(dir).readLines().size)
        assertEquals(listOf("events-checkpoint", "events-checkpoint"), reported)
        assertTrue(blocker.delete())
        assertEquals((80L..129L).toList(), hand(open(dir)).ids())
    }

    @Test(timeout = 20_000L) fun journalWriteFailureDoesNotPublishUncommittedStateAndFailsClosedWhenPathIsLost() {
        val dir = tmp.newFolder()
        val j = open(dir)
        post(j, "committed")
        val good = wal(dir).readBytes()
        assertTrue(wal(dir).delete() && wal(dir).mkdir())
        assertTrue(runCatching { post(j, "not committed") }.isFailure)
        assertEquals(1L, j.state.seq)
        assertTrue(runCatching { j.checkHealthy() }.isFailure)
        assertTrue(wal(dir).delete())
        wal(dir).writeBytes(good)
        assertEquals(listOf(1L), hand(open(dir)).ids())
    }

    @Test(timeout = 20_000L) fun oldInboxIsImportedThenRetiredAndNewDowngradeWritesAreIsolated() {
        val dir = tmp.newFolder()
        val old = File(dir, "events.json").apply { writeText(legacy(7, true)) }
        val imported = open(dir)
        assertFalse(old.exists()) // The prior APK opened only this exact filename.
        assertFalse(File(dir, "events.legacy-import.json").exists())
        assertEquals(listOf(7L), hand(imported).ids())
        ack(imported)
        post(imported, "modern")
        // A downgraded APK can start and use a separate empty inbox without re-reading modern history.
        val downgradedInbox = legacy(1, true)
        old.writeText(downgradedInbox)
        val upgradedAgain = open(dir)
        assertEquals(listOf(8L), hand(upgradedAgain).ids())
        ack(upgradedAgain)
        assertEquals(downgradedInbox, old.readText())
        assertTrue(hand(open(dir)).isEmpty())
    }

    @Test(timeout = 20_000L) fun interruptedLegacyMoveResumesFromTheSafeguardedSourceOnce() {
        val dir = tmp.newFolder()
        val old = File(dir, "events.json").apply { writeText(legacy(12, true)) }
        val staging = File(dir, "events.legacy-import.json")
        Files.move(old.toPath(), staging.toPath(), StandardCopyOption.ATOMIC_MOVE)
        // There was no checkpoint yet; the renamed source is authoritative for initial import.
        val j = open(dir)
        assertEquals(listOf(12L), hand(j).ids())
        ack(j)
        assertFalse(old.exists())
        assertFalse(staging.exists())
        assertTrue(hand(open(dir)).isEmpty())
    }

    @Test(timeout = 20_000L) fun quarantineKeepsTheThreeNewestFoldersAndReportsTheHighestSeq() {
        val dir = tmp.newFolder()
        for (i in 1..5) {
            val j = open(dir)
            post(j, "a$i")
            assertEquals(1L, EventJournal.quarantine(dir, at + i))
            assertTrue(dir.listFiles { f -> f.name.startsWith("events.") }.isNullOrEmpty())
        }
        val kept = File(dir, EventJournal.QUARANTINE).listFiles().orEmpty().map { it.name }.sorted()
        assertEquals(listOf((at + 3).toString(), (at + 4).toString(), (at + 5).toString()), kept)
        val fresh = EventJournal(dir, 50) { _, e -> throw e }.also { it.open(at, ttl, seqFloor = 9L) }
        assertEquals(10L, fresh.state.post("s", "keep", "n", "t", at).getJSONObject("event").getLong("seq"))
    }
}
