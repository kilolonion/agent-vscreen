package com.kilon.agentvscreen.host

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Logcat plus a small rolling file (files/logs/agent-vscreen.log) that `status` and the app can show. */
object AppLogger {
    @Volatile private var file: File? = null
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Synchronized fun init(ctx: Context) {
        file = File(ctx.filesDir, "logs").apply { mkdirs() }.let { File(it, "agent-vscreen.log") }
        changes.value++
    }

    fun info(tag: String, msg: String) { Log.i(tag, msg); write("I", tag, msg) }
    fun warning(tag: String, msg: String) { Log.w(tag, msg); write("W", tag, msg) }
    fun error(tag: String, msg: String, t: Throwable? = null) { Log.e(tag, msg, t); write("E", tag, msg + (t?.let { " / ${it.javaClass.simpleName}: ${it.message}" } ?: "")) }

    /** The last [lines] lines in chronological order, crossing the roll-over when needed. */
    fun tail(lines: Int = 200): String = synchronized(this) {
        val f = file ?: return ""
        RollingLogTail.newest(listOf(f, File(f.parentFile, "agent-vscreen.1.log")), lines)
    }.asReversed().joinToString("\n")

    @Synchronized private fun write(level: String, tag: String, msg: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > 1_000_000) { f.renameTo(File(f.parentFile, "agent-vscreen.1.log")) }
            f.appendText("${fmt.format(Date())} $level/$tag: $msg\n")
            changes.value++
        }
    }
}

/** Backward, bounded reads for rolled newline-delimited logs. The write/rotation policy stays with each caller. */
internal object RollingLogTail {
    private const val BLOCK = 8 * 1024
    private const val MAX_BYTES = 512 * 1024

    /** Files and returned lines are newest first. Do not decode a truncated line at the read budget boundary. */
    fun newest(
        files: List<File>,
        limit: Int,
        byteLimit: Int = MAX_BYTES,
        onError: (IOException) -> Unit = {},
    ): List<String> {
        if (limit <= 0 || byteLimit <= 0) return emptyList()
        val out = ArrayList<String>()
        val block = ByteArray(minOf(BLOCK, byteLimit))
        val line = ByteArrayOutputStream()
        var left = byteLimit
        fun emit() {
            val bytes = line.toByteArray()
            bytes.reverse()
            out += bytes.toString(Charsets.UTF_8).removeSuffix("\r")
            line.reset()
        }
        for (file in files) {
            if (out.size >= limit || left == 0) break
            if (!file.isFile) continue
            line.reset()
            try {
                RandomAccessFile(file, "r").use { input ->
                    var at = input.length()
                    var end = true
                    while (at > 0 && out.size < limit && left > 0) {
                        val count = minOf(at, block.size.toLong(), left.toLong()).toInt()
                        at -= count
                        left -= count
                        input.seek(at)
                        input.readFully(block, 0, count)
                        for (i in count - 1 downTo 0) {
                            if (block[i] == 10.toByte()) {
                                if (!end) emit()
                            } else line.write(block[i].toInt())
                            end = false
                            if (out.size >= limit) break
                        }
                    }
                    if (at == 0L && !end && out.size < limit) emit()
                }
            } catch (e: IOException) { onError(e) }
        }
        return out
    }
}

/**
 * 1.2: run [block]; an exception is not thrown on, but it is no longer lost either: it is logged with [tag] and
 * counted, and `vscreen diag` lists the counts. Use it where a failure really may be ignored (best-effort cleanup,
 * an optional probe); before 1.2 these places were bare `runCatching { }` that swallowed everything silently.
 */
inline fun <T> quiet(tag: String, block: () -> T): T? = try { block() } catch (t: Throwable) {
    if (t is VirtualMachineError) throw t
    if (t is InterruptedException) Thread.currentThread().interrupt()
    Swallowed.note(tag, t); null
}

/** What [quiet] swallowed: per tag, how often and the last one. */
object Swallowed {
    class Entry(var count: Int, var last: String, var at: Long)
    private val map = LinkedHashMap<String, Entry>()

    fun note(tag: String, t: Throwable) {
        val msg = "${t.javaClass.simpleName}: ${t.message?.take(160)}"
        val first = synchronized(map) {
            val e = map[tag]
            if (e == null) { map[tag] = Entry(1, msg, System.currentTimeMillis()); true } else { e.count++; e.last = msg; e.at = System.currentTimeMillis(); false }
        }
        // The first of a kind goes to the log in full; repeats only count (a loop must not flood the file).
        if (first) AppLogger.warning("quiet/$tag", msg)
    }

    fun totalCount(): Int = synchronized(map) { map.values.sumOf { it.count } }

    fun snapshot(): List<Pair<String, Entry>> = synchronized(map) { map.map { it.key to Entry(it.value.count, it.value.last, it.value.at) } }
}
