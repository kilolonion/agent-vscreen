package com.kilon.agentvscreen.live

import android.content.Context
import com.kilon.agentvscreen.host.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** What was said in earlier sessions, newest first. Kept on the phone only. */
object LiveLog {
    /** [at]: when it began (wall clock, ms); also its id. */
    data class Entry(val at: Long, val provider: String, val seconds: Int, val voice: Boolean, val lines: List<Live.Line>, val fault: String? = null) {
        /** What it was about: the first thing asked, or what came of it when it was asked aloud. Empty: nobody wrote a word. */
        val title: String get() = (lines.firstOrNull { it.who == Live.Who.USER && it.text.isNotEmpty() } ?: lines.lastOrNull { it.who == Live.Who.MODEL } ?: lines.first()).text
        val answer: String? get() = lines.lastOrNull { it.who == Live.Who.MODEL }?.text
    }

    private const val KEEP = 50
    private val _entries = MutableStateFlow<List<Entry>?>(null)
    /** Null until read. */
    val entries = _entries.asStateFlow()
    private val disk by lazy { Executors.newSingleThreadExecutor { Thread(it, "vscreen-live-log").apply { isDaemon = true } } }

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "live/sessions.json")

    fun load(ctx: Context) { if (_entries.value == null) disk.execute { read(ctx) } }

    fun add(ctx: Context, e: Entry) = change(ctx) { (listOf(e) + it).take(KEEP) }
    fun remove(ctx: Context, at: Long) = change(ctx) { all -> all.filterNot { it.at == at } }
    fun clear(ctx: Context) = change(ctx) { emptyList() }

    private fun change(ctx: Context, how: (List<Entry>) -> List<Entry>) = disk.execute {
        try {
            val next = how(read(ctx))
            _entries.value = next
            val f = file(ctx)
            if (next.isEmpty()) { f.delete(); return@execute }
            f.parentFile?.mkdirs()
            val part = File(f.path + ".part")
            part.writeText(write(next))
            if (!part.renameTo(f)) part.delete()
        } catch (t: Throwable) {
            if (t is VirtualMachineError) throw t
            AppLogger.warning("Live", "sessions not kept: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun read(ctx: Context): List<Entry> = _entries.value ?: run {
        val f = file(ctx)
        val all = if (!f.isFile) emptyList() else runCatching { parse(f.readText()) }.onFailure { AppLogger.warning("Live", "sessions unreadable: ${it.message}") }.getOrDefault(emptyList())
        all.also { _entries.value = it }
    }

    internal fun write(all: List<Entry>): String = JSONArray().also { a ->
        all.forEach { e ->
            val lines = JSONArray().also { l -> e.lines.forEach { l.put(JSONObject().put("who", it.who.name).put("text", it.text).putOpt("ms", it.clip?.ms).putOpt("bars", it.clip?.let { c -> JSONArray(c.bars) })) } }
            a.put(JSONObject().put("at", e.at).put("provider", e.provider).put("seconds", e.seconds).put("voice", e.voice).put("lines", lines).putOpt("fault", e.fault))
        }
    }.toString()

    private fun clip(o: JSONObject): Live.Clip? = o.optJSONArray("bars")?.let { b -> Live.Clip(o.optInt("ms"), (0 until b.length()).map { b.optInt(it).coerceIn(0, 100) }) }

    internal fun parse(text: String): List<Entry> {
        val a = JSONArray(text)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val l = o.optJSONArray("lines") ?: return@mapNotNull null
            val lines = (0 until l.length()).mapNotNull { n -> l.optJSONObject(n)?.let { x -> Live.Who.entries.firstOrNull { it.name == x.optString("who") }?.let { Live.Line(it, x.optString("text"), clip = clip(x)) } } }
            if (lines.isEmpty()) null else Entry(o.optLong("at"), o.optString("provider"), o.optInt("seconds"), o.optBoolean("voice"), lines, o.optString("fault").ifEmpty { null })
        }
    }
}
