package com.kilon.agentvscreen.api

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.zip.CRC32

/**
 * Single-writer, newline-framed inbox journal. A response or broadcast can only follow a synced append.
 * Atomic checkpoints cover a numbered prefix; the old log can remain after a crash without being applied twice.
 *
 * Downgrade isolation: the legacy APK can only open events.json. Move the original file away atomically before
 * writing anything new. A downgrade may create a new events.json; it remains a separate inbox and is never read
 * by an already migrated store. This deliberately favors isolation over replaying acknowledged or renumbered items.
 */
internal class EventJournal(
    val dir: File,
    capacity: Int,
    private val report: (String, Exception) -> Unit,
) {
    private val legacy = File(dir, "events.json")
    private val staging = File(dir, "events.legacy-import.json")
    private val checkpoint = File(dir, "events.snapshot.json")
    private val wal = File(dir, "events.journal.jsonl")

    val state = EventState(capacity)

    private var revision = 0L
    private var records = 0
    private var broken = false

    /** [seqFloor]: after a reset, new events continue numbering above what the quarantined store had used. */
    fun open(now: Long, replayAgeMs: Long, seqFloor: Long = 0L) {
        if (dir.mkdir()) syncDirectory(requireNotNull(dir.parentFile))
        require(dir.isDirectory)
        if (checkpoint.exists()) {
            val record = unframe(checkpoint.readBytes())
            require(record.getInt("version") == 1)
            revision = record.getLong("revision")
            require(revision >= 0L)
            state.readSnapshot(record.getJSONObject("state"))
            recover()
        } else {
            // Never fall back to a legacy inbox after losing an established checkpoint.
            if (wal.exists()) throw IOException("events_checkpoint_missing")
            if (!staging.exists() && legacy.exists()) replaceName(legacy, staging)
            if (staging.exists()) state.readSnapshot(JSONObject(staging.readText()))
            else if (seqFloor > 0L) state.seedSeq(seqFloor)
        }
        state.prepareRestart(now, replayAgeMs)
        // Persist restart conversion before accepting new posts/acks; redo remains safe after any interrupted rename.
        compact()
        if (staging.exists()) {
            // Once the modern checkpoint covers the migration, do not retain another copy of legacy events.
            try {
                Files.delete(staging.toPath())
                syncDirectory(dir)
            } catch (e: IOException) { report("events-legacy-cleanup", e) }
        }
    }

    /** Caller serializes all operations and must not publish an append which throws. */
    fun append(op: JSONObject) {
        checkHealthy()
        val next = Math.addExact(revision, 1)
        val bytes = frame(JSONObject().put("revision", next).put("operation", op))
        if (wal.length() >= HARD_LIMIT_BYTES) compact()
        if (!wal.isFile) {
            broken = true
            throw IOException("events_journal_missing")
        }
        try {
            RandomAccessFile(wal, "rw").use { fd ->
                val start = fd.length()
                fd.seek(start)
                try {
                    fd.write(bytes)
                    fd.fd.sync()
                } catch (e: IOException) {
                    // A failed sync may have left a complete-looking line. Remove it durably before another live call.
                    try {
                        fd.setLength(start)
                        fd.fd.sync()
                    } catch (rollback: IOException) {
                        broken = true
                        e.addSuppressed(rollback)
                    }
                    throw e
                }
                // Apply only after sync (also before closing a possibly unreliable file descriptor).
                try {
                    state.apply(op)
                    revision = next
                    records++
                } catch (e: Exception) {
                    broken = true
                    throw e
                }
            }
        } catch (e: IOException) {
            // An error closing after a verified commit is not an invitation to retry the operation.
            if (revision != next) throw e
            report("events-journal-close", e)
        }
        if (records >= COMPACT_RECORDS || wal.length() >= SOFT_LIMIT_BYTES) {
            // This record is already synced. A failed checkpoint must not make its caller retry the commit.
            try { compact() } catch (e: IOException) { report("events-checkpoint", e) }
        }
    }

    fun checkHealthy() {
        if (broken) throw IOException("events_journal_uncertain")
    }

    private fun recover() {
        if (!wal.exists()) {
            if (revision != 0L) throw IOException("events_journal_missing")
            return
        }
        RandomAccessFile(wal, "rw").use { fd ->
            val snapshotRevision = revision
            var last: Long? = null
            while (fd.filePointer < fd.length()) {
                val start = fd.filePointer
                val line = fd.readLine() ?: break
                val end = fd.filePointer
                fd.seek(end - 1)
                val terminated = fd.read() == '\n'.code
                if (!terminated && end == fd.length()) {
                    // Only an unterminated suffix can be discarded as an uncommitted torn append.
                    fd.setLength(start)
                    fd.fd.sync()
                    break
                }
                fd.seek(end)
                require(terminated)
                val record = unframe(line.toByteArray(Charsets.ISO_8859_1) + byteArrayOf('\n'.code.toByte()))
                val n = record.getLong("revision")
                require(n > 0 && (last?.let { n == Math.addExact(it, 1) } ?: (n <= Math.addExact(snapshotRevision, 1))))
                last = n
                if (n <= snapshotRevision) continue
                require(n == Math.addExact(revision, 1))
                state.apply(record.getJSONObject("operation"))
                revision = n
            }
        }
    }

    private fun compact() {
        val snapshot = JSONObject().put("version", 1).put("revision", revision).put("state", state.snapshot())
        replaceBytes(checkpoint, frame(snapshot))
        // A crash here sees either old WAL (its checkpoint-covered prefix is skipped) or the empty WAL.
        replaceBytes(wal, byteArrayOf())
        records = 0
    }

    private fun replaceBytes(file: File, content: ByteArray) {
        val tmp = File(dir, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(content)
            out.fd.sync()
        }
        replaceName(tmp, file)
    }

    private fun replaceName(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        syncDirectory(dir)
    }

    private fun syncDirectory(folder: File) {
        FileChannel.open(folder.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    private fun checksum(payload: String): Long =
        CRC32().apply { update(payload.toByteArray(Charsets.UTF_8)) }.value

    private fun frame(record: JSONObject): ByteArray {
        val payload = record.toString()
        val framed = JSONObject().put("crc32", checksum(payload)).put("payload", payload)
        return ("$framed\n").toByteArray(Charsets.UTF_8)
    }

    private fun unframe(bytes: ByteArray): JSONObject {
        require(bytes.isNotEmpty() && bytes.last() == '\n'.code.toByte())
        val framed = JSONObject(String(bytes, 0, bytes.size - 1, Charsets.UTF_8))
        val payload = framed.getString("payload")
        require(framed.getLong("crc32") == checksum(payload))
        return JSONObject(payload)
    }

    companion object {
        internal const val QUARANTINE = "events-quarantine"
        internal const val QUARANTINE_KEEP = 3
        private val SEQ = Regex("""\\?"seq\\?":(\d+)""")

        /**
         * Moves every events.* entry of [dir] into events-quarantine/<now>/ so a fresh store can start, keeping at most
         * [QUARANTINE_KEEP] such folders. Returns the highest event number the moved files mention (best effort), so new
         * events keep growing past numbers a caller may already have seen.
         */
        internal fun quarantine(dir: File, now: Long): Long {
            val moved = dir.listFiles { f -> f.name.startsWith("events.") }.orEmpty()
            var floor = 0L
            for (f in moved) if (f.isFile && f.length() <= HARD_LIMIT_BYTES * 2) {
                runCatching { SEQ.findAll(f.readText(Charsets.UTF_8)).forEach { m -> m.groupValues[1].toLongOrNull()?.let { floor = maxOf(floor, it) } } }
            }
            val root = File(dir, QUARANTINE)
            if (!root.isDirectory && !root.mkdirs()) throw IOException("events_quarantine_unavailable")
            var target = File(root, now.toString())
            var n = 1
            while (target.exists()) target = File(root, "$now-${n++}")
            if (!target.mkdir()) throw IOException("events_quarantine_unavailable")
            for (f in moved) Files.move(f.toPath(), File(target, f.name).toPath(), StandardCopyOption.ATOMIC_MOVE)
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
            root.listFiles { f -> f.isDirectory }.orEmpty()
                .sortedWith(compareByDescending<File> { it.name.substringBefore('-').toLongOrNull() ?: 0L }.thenByDescending { it.name })
                .drop(QUARANTINE_KEEP).forEach { it.deleteRecursively() }
            return floor
        }

        private const val COMPACT_RECORDS = 128
        private const val SOFT_LIMIT_BYTES = 256 * 1024L
        private const val HARD_LIMIT_BYTES = 4 * 1024 * 1024L
    }
}
