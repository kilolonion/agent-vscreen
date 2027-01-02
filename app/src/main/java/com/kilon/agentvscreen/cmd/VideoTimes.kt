package com.kilon.agentvscreen.cmd

/** Places in a video, as people and players write them: 1:20, 1:02:03, 80s, "1分20秒", "1 minute 20 seconds". */
internal object VideoTimes {
    /** ms; null when [v] is not a place in a video. */
    fun parse(v: String): Long? {
        val t = v.trim()
        CLOCK.matchEntire(t)?.let { return clock(it) }
        return VScreenOptions.durationMs(t)
    }

    /** `1:20-1:40` → its two ends; null when [v] is not a stretch. */
    fun stretch(v: String): Pair<Long, Long>? {
        val at = v.trim().split(Regex("\\s*[-–—~]\\s*")).takeIf { it.size == 2 } ?: return null
        return (parse(at[0]) ?: return null) to (parse(at[1]) ?: return null)
    }

    fun said(ms: Long): String {
        val s = ms.coerceAtLeast(0L) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
    }
    /** With tenths, where frames lie closer than a second. */
    fun fine(ms: Long): String = said(ms) + "." + ms.coerceAtLeast(0L) / 100 % 10

    /** What a progress bar says about itself: where it is and how long the piece is. Null unless it says exactly those two. */
    fun progress(words: String): Pair<Long, Long>? {
        val at = ArrayList<Long>()
        for (m in ANY.findAll(words)) {
            val g = m.groupValues
            at += if (g[1].isNotEmpty()) clock(CLOCK.matchEntire(g[1])!!)
                else ((g[2].toLongOrNull() ?: 0L) * 3600 + (g[3].toLongOrNull() ?: 0L) * 60 + (g[4].toLongOrNull() ?: 0L)) * 1000
        }
        return if (at.size == 2 && at[1] > 0L && at[0] <= at[1]) at[0] to at[1] else null
    }

    /** Nothing but the time a player shows: "06:08/10:35". */
    fun clockOnly(words: String): Boolean = CLOCK_LINE.matches(words.trim())
    private val CLOCK_LINE = Regex("(?:\\d{1,2}:)?\\d{1,3}:\\d{2}(?:\\s*[/|]\\s*(?:\\d{1,2}:)?\\d{1,3}:\\d{2})?")

    /** The player's own word for a picture that is not there yet. */
    fun loading(words: String): Boolean = LOADING.containsMatchIn(words)
    private val LOADING = Regex("(正在|努力)?(缓冲|緩衝|加载|載入)中?\\s*(\\.|…|\\d|$)|^(buffering|loading)\\b", RegexOption.IGNORE_CASE)

    private fun clock(m: MatchResult): Long = m.groupValues.drop(1).filter { it.isNotEmpty() }.fold(0L) { a, p -> a * 60 + p.toLong() } * 1000
    private val CLOCK = Regex("(?:(\\d{1,2}):)?(\\d{1,3}):(\\d{2})")
    private const val H = "(?:小时|小時|時間|시간|(?:hours?|h)(?![a-z]))"
    private const val M = "(?:分钟|分鐘|分|분|(?:minutes?|mins?|m)(?![a-z]))"
    private const val S = "(?:秒|초|(?:seconds?|secs?|s)(?![a-z]))"
    private val ANY = Regex("((?:\\d{1,2}:)?\\d{1,3}:\\d{2})|(?=\\d+\\s*(?:$H|$M|$S))(?:(\\d+)\\s*$H[,\\s]*)?(?:(\\d+)\\s*$M[,\\s]*)?(?:(\\d+)\\s*$S)?", RegexOption.IGNORE_CASE)
}

/**
 * The video's own time while it is watched, from [begin] on: it runs at [rate] between two looks at the player, and the
 * player's word counts. Time it spends loading or paused is no time of the video. [now] is real time.
 */
internal class PlayClock(private val begin: Long, private var rate: Float, now: Long) {
    private var at = 0L
    private var since = now
    private var runs = true
    private var top = 0L

    /** Never back: what was seen later is later. */
    fun here(now: Long): Long = (at + if (runs) ((now - since) * rate).toLong() else 0L).coerceAtLeast(top).also { top = it }

    /** The player says it is at [position]. False when it has gone back a good way: it has started over, or somebody moved it. */
    fun told(now: Long, position: Long, playing: Boolean, speed: Float): Boolean {
        val mine = here(now); val its = position - begin
        if (its < mine - BACK_MS) return false
        // Its word may be up to a second old; a smaller difference is no news.
        at = if (Math.abs(its - mine) > SLACK_MS) its else mine
        since = now; runs = playing
        if (speed > 0f) rate = speed
        return true
    }
    private companion object { const val SLACK_MS = 600L; const val BACK_MS = 5_000L }
}

/**
 * The words under a playing picture, read over and over, as what was said when. A line stays for several looks and is
 * read a little differently each time; it is one line, in the reading seen most.
 */
internal object Subtitles {
    class Line(val from: Long, var to: Long, text: String) {
        private val read = LinkedHashMap<String, Int>()
        val text: String get() = read.maxByOrNull { it.value }!!.key
        var looks = 0; private set
        init { add(text, from) }
        fun add(t: String, at: Long) { read[t] = (read[t] ?: 0) + 1; looks++; to = at }
        fun says(t: String): Boolean = read.keys.any { same(it, t) }
    }
    class Told(val said: List<Line>, val always: List<String>)

    /** [looks]: when, and the lines read then. What is there nearly all the time is no subtitle (a watermark, the player's own words). */
    fun of(looks: List<Pair<Long, List<String>>>): Told {
        val all = ArrayList<Line>()
        for ((at, lines) in looks.sortedBy { it.first }) for (t in lines) {
            val open = all.lastOrNull { l -> at - l.to <= GAP_MS && l.says(t) }
            if (open != null) open.add(t, at) else all += Line(at, at, t)
        }
        // A few letters seen once are something in the picture taken for writing.
        all.removeAll { it.looks == 1 && (com.kilon.agentvscreen.core.VScreenOcr.norm(it.text).length <= 3 || noise(it.text)) }
        // One line read in two halves at one look and whole at the next is the whole one.
        val norm = all.associateWith { com.kilon.agentvscreen.core.VScreenOcr.norm(it.text) }
        val halves = all.filter { l -> all.any { m -> norm[m]!!.length > norm[l]!!.length && norm[l]!! in norm[m]!! && l.from <= m.to + PIECE_MS && m.from <= l.to + PIECE_MS } }
        all.removeAll(halves.toSet())
        if (looks.size < 5) return Told(all, emptyList())
        val (always, said) = all.partition { l -> all.filter { it === l || it.says(l.text) }.sumOf { it.looks } * 10 >= looks.size * 6 }
        return Told(said, always.map { it.text }.distinctBy { com.kilon.agentvscreen.core.VScreenOcr.norm(it) })
    }

    /** A scrap: fewer than two letters, or two or three Latin ones, which are more often something drawn than a word. */
    fun noise(t: String): Boolean = t.filter { it.isLetterOrDigit() }.let { l -> l.length < 2 || l.length <= 3 && l.all { it.code < 0x250 } }

    /** The same line read twice: most of its characters, in their order. */
    fun same(a: String, b: String): Boolean {
        val x = com.kilon.agentvscreen.core.VScreenOcr.norm(a); val y = com.kilon.agentvscreen.core.VScreenOcr.norm(b)
        if (x == y) return true
        val long = maxOf(x.length, y.length)
        if (long < 4 || minOf(x.length, y.length) * 10 < long * 6) return false
        var row = IntArray(y.length + 1)
        for (i in x.indices) {
            val next = IntArray(y.length + 1)
            for (j in y.indices) next[j + 1] = if (x[i] == y[j]) row[j] + 1 else maxOf(row[j + 1], next[j])
            row = next
        }
        return row[y.length] * 10 >= long * 7
    }
    private const val GAP_MS = 6_000L
    private const val PIECE_MS = 1_500L
}
