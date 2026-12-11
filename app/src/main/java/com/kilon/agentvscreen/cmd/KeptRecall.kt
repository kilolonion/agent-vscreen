package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.VScreenMap
import com.kilon.agentvscreen.tr
import org.json.JSONObject

/**
 * What was kept for an app (the agent's notes, the user's lessons, saved segments) brought to the agent at the moments
 * it can use it, instead of waiting to be asked for with `note`.
 *
 * Every reply that shows the screen goes through [VScreenOffloadHandler.fourBlocks], whichever way the agent reached the
 * app (launch, a tap that opened another app, handoff, a page left from an earlier turn). There [attach] adds, in
 * 【注意】, at most:
 *  - entering an app: its most relevant notes and its lessons with what they show and how to call them;
 *  - a page that is where a lesson starts: the `use` line for it;
 *  - stuck (a stretch did not go as planned): what is kept for the app, or after repeated misses on a page with
 *    nothing kept, the suggestion to ask the user for a lesson;
 * and `done` asks for a note when a step only worked after a miss ([doneHint]).
 *
 * Each thing is said once per session (an app, a lesson's start, a stuck page), so a long task pays for it once. Pages
 * are matched only by the app, the activity and the words on screen ([Teach.atStart]), never by what an app is.
 */
internal object KeptRecall {
    const val MAX_NOTES = 3
    const val MAX_LESSONS = 4
    const val NOTE_CHARS = 80
    const val MAX_START_HINTS = 2
    /** Misses on one page, with nothing kept for the app, before a lesson is suggested. */
    const val STUCK_BEFORE_TEACH = 2
    private const val MAX_SESSIONS = 32

    private class Mem {
        val apps = HashSet<String>()
        val starts = HashSet<String>()
        val stuckSaid = HashSet<String>()
        val misses = HashMap<String, Int>()
        /** Apps where a stretch went as planned after a miss, since the last note. */
        val recovered = LinkedHashSet<String>()
        val missedIn = HashSet<String>()
    }

    private val sessions = object : LinkedHashMap<String, Mem>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Mem>?) = size > MAX_SESSIONS
    }

    private fun mem(sid: String): Mem = sessions.getOrPut(sid) { Mem() }

    /** `launch`: a new start in [pkg], so what is kept for it is said again. */
    @Synchronized fun fresh(sid: String, pkg: String) {
        val m = mem(sid)
        m.apps.remove(pkg)
        m.starts.removeAll { it.startsWith("$pkg|") }
        m.stuckSaid.removeAll { it.startsWith("$pkg|") }
    }

    /** A lesson was run with `use`: its start need not be pointed out any more. */
    @Synchronized fun used(sid: String, pkg: String, name: String) { mem(sid).starts += "$pkg|$name" }

    /** The agent wrote a note: the recovery it may have been about is kept. */
    @Synchronized fun noted(sid: String, pkg: String) { val m = mem(sid); m.recovered.remove(pkg); m.missedIn.remove(pkg) }

    /** For tests. */
    @Synchronized fun clear() = sessions.clear()

    /**
     * The lines to add for one reply. [pkg] / [activity]: what is in front; [shown]: whether words are on the screen;
     * [failed]: the stretch did not go as planned. Pure apart from the per-session memory.
     */
    @Synchronized fun lines(sid: String, pkg: String?, activity: String?, shown: (String) -> Boolean, failed: Boolean, map: VScreenMap.AppMap?): List<String> {
        if (pkg.isNullOrEmpty()) return emptyList()
        val m = mem(sid)
        val page = activity ?: pkg
        val out = ArrayList<String>()
        val kept = map?.takeIf { it.notes.isNotEmpty() || it.segments.isNotEmpty() }
        if (kept != null && m.apps.add(pkg)) entryLine(pkg, kept, activity, shown)?.let { out += it }
        if (kept != null) {
            startsHere(kept, pkg, activity, shown).filter { "$pkg|${it.name}" !in m.starts }.take(MAX_START_HINTS).forEach { s ->
                m.starts += "$pkg|${s.name}"
                out += tr(S.kept_recall_start_here, s.name, useLine(s))
            }
        }
        if (failed) {
            m.missedIn += pkg
            val n = (m.misses[page] ?: 0) + 1
            m.misses[page] = n
            val key = "$pkg|$page"
            if (key !in m.stuckSaid) {
                if (kept != null && out.isEmpty()) { m.stuckSaid += key; out += tr(S.kept_recall_stuck_has, summary(kept)) }
                else if (kept == null && n >= STUCK_BEFORE_TEACH) { m.stuckSaid += key; out += tr(S.kept_recall_stuck_teach, n) }
            }
        } else {
            m.misses.remove(page)
            if (pkg in m.missedIn) m.recovered += pkg
        }
        return out
    }

    /** `done`: a step worked only after a miss and no note was written since. Said once. */
    @Synchronized fun doneHint(sid: String, label: (String) -> String): String? {
        val m = sessions[sid] ?: return null
        if (m.recovered.isEmpty()) return null
        val apps = m.recovered.joinToString(tr(S.automation_list_sep)) { label(it) }
        m.recovered.clear(); m.missedIn.clear()
        return tr(S.kept_recall_done_note, apps)
    }

    // ── pure ──

    /** The page [page] (app / activity / words) is the screen now. */
    fun samePage(page: JSONObject?, pkg: String?, activity: String?, shown: (String) -> Boolean): Boolean =
        page != null && page.optString("app").let { it.isEmpty() || it == "null" || it == pkg } && Teach.atStart(page, pkg, activity, shown) == null

    /** Segments whose start is this page (a segment that knows no start yet is never "here"). */
    fun startsHere(map: VScreenMap.AppMap, pkg: String?, activity: String?, shown: (String) -> Boolean): List<VScreenMap.Segment> =
        map.segments.filter { s -> s.start?.let { st -> st.optJSONArray("words")?.length() ?: 0 } ?: 0 > 0 && samePage(s.start, pkg, activity, shown) }
            .sortedWith(compareByDescending<VScreenMap.Segment> { it.lastUsedAt }.thenByDescending { it.at })

    /** The blanks a segment takes: `use NAME <1> <2>`. */
    fun useLine(s: VScreenMap.Segment): String {
        val n = Regex("\\{([1-9]\\d*)\\}").findAll(s.steps).maxOfOrNull { it.groupValues[1].toInt() } ?: 0
        return "use ${s.name}" + (1..n).joinToString("") { " <$it>" }
    }

    /** What the user was asked to show, for a taught lesson. */
    fun shows(s: VScreenMap.Segment): String? = s.asked?.substringBeforeLast(':')?.trim()?.takeIf { it.isNotEmpty() }?.let { ScreenText.clean(it, maxLen = 40) }

    private fun clip(t: String): String = if (t.length <= NOTE_CHARS) t else t.take(NOTE_CHARS - 1) + "…"

    /** Entering [pkg]: the notes for this page first, then the newest; the lessons used most recently. */
    fun entryLine(pkg: String, map: VScreenMap.AppMap, activity: String?, shown: (String) -> Boolean): String? {
        val parts = ArrayList<String>()
        if (map.notes.isNotEmpty()) {
            val ranked = map.notes.sortedWith(compareByDescending<VScreenMap.Note> { samePage(it.page, pkg, activity, shown) }.thenByDescending { it.at })
            val shown3 = ranked.take(MAX_NOTES)
            parts += tr(S.kept_recall_notes, shown3.joinToString(tr(S.agent_guide_sep)) { n ->
                "${n.id}. ${clip(n.text)}" + if (samePage(n.page, pkg, activity, shown)) tr(S.kept_recall_this_page) else ""
            }) + (map.notes.size - shown3.size).takeIf { it > 0 }?.let { tr(S.kept_recall_more, it) }.orEmpty()
        }
        if (map.segments.isNotEmpty()) {
            val ranked = map.segments.sortedWith(compareByDescending<VScreenMap.Segment> { it.lastUsedAt }.thenByDescending { it.uses }.thenByDescending { it.at })
            val top = ranked.take(MAX_LESSONS)
            parts += tr(S.kept_recall_lessons, top.joinToString(tr(S.agent_guide_sep)) { s ->
                useLine(s) + (shows(s)?.let { tr(S.kept_recall_shows, it) } ?: "")
            }) + (map.segments.size - top.size).takeIf { it > 0 }?.let { tr(S.kept_recall_more, it) }.orEmpty()
        }
        if (parts.isEmpty()) return null
        return tr(S.kept_recall_head) + parts.joinToString(" | ")
    }

    /** Stuck: names of the lessons and how many notes. */
    fun summary(map: VScreenMap.AppMap): String {
        val parts = ArrayList<String>()
        if (map.segments.isNotEmpty()) parts += map.segments.sortedByDescending { it.lastUsedAt }.take(MAX_LESSONS).joinToString(tr(S.automation_list_sep)) { useLine(it) }
        if (map.notes.isNotEmpty()) parts += tr(S.kept_recall_note_count, map.notes.size)
        return parts.joinToString(tr(S.agent_guide_sep))
    }
}
