package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.core.VScreenMap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Kept notes and lessons are brought to the agent when it can use them: entering an app (however it got there), on a
 * lesson's starting page, when stuck, and at `done` after a step that worked only after a miss. Each once per session.
 * Two unrelated made-up apps, both languages: nothing here depends on what an app is.
 */
@RunWith(RobolectricTestRunner::class)
class KeptRecallTest {

    @Before fun setUp() { KeptRecall.clear(); I18n.choice = I18n.Lang.ZH }
    @After fun tearDown() { KeptRecall.clear(); I18n.choice = I18n.Lang.AUTO }

    private fun page(app: String, act: String?, vararg words: String) =
        JSONObject().put("app", app).put("activity", act ?: JSONObject.NULL).put("words", JSONArray(words.toList()))

    private fun shows(vararg words: String): (String) -> Boolean = { w -> val p = TextPat(w); words.any { p.hit(it) } }

    private fun mapFor(pkg: String): VScreenMap.AppMap = VScreenMap.AppMap(pkg).apply {
        notes += VScreenMap.Note(1, "old general note", 1_000L)
        notes += VScreenMap.Note(2, "on the search page, the box is under the banner", 500L, page = page(pkg, "$pkg.Search", "Search", "History"))
        notes += VScreenMap.Note(3, "newest note", 3_000L)
        notes += VScreenMap.Note(4, "x".repeat(200), 2_000L)
        segments += VScreenMap.Segment("find", "tap Search; type {1} until text:{1}", 10L, 2, start = page(pkg, "$pkg.Home", "Home", "Feed", "Search"),
            taught = true, asked = "look up an item:find", lastUsedAt = 50L)
        segments += VScreenMap.Segment("refresh", "swipe down until change", 20L, 0)
    }

    @Test
    fun entryOncePerSessionRankedByPageWithUsageAndPurpose() {
        for ((lang, pkg) in listOf(I18n.Lang.ZH to "com.example.alpha", I18n.Lang.EN to "org.sample.beta")) {
            I18n.choice = lang; KeptRecall.clear()
            val m = mapFor(pkg)
            val onSearch = shows("Search", "History", "Results")
            val first = KeptRecall.lines("s1", pkg, "$pkg/$pkg.Search", onSearch, failed = false, map = m)
            assertEquals(first.toString(), 1, first.size)
            val line = first[0]
            // The note written on this page comes first, even though it is the oldest.
            assertTrue(line, line.indexOf("2. on the search page") in 0 until line.indexOf("3. newest note"))
            assertFalse("only ${KeptRecall.MAX_NOTES} notes: $line", line.contains("old general note"))
            assertTrue("long notes are clipped: $line", !line.contains("x".repeat(KeptRecall.NOTE_CHARS)) && line.contains("…"))
            assertTrue("blanks of a segment are said: $line", line.contains("use find <1>"))
            assertTrue("what a lesson shows is said: $line", line.contains("look up an item"))
            assertTrue(line, line.contains("use refresh"))
            assertFalse("steps are not expanded: $line", line.contains("swipe down"))
            // Said once: the next reply in the same app adds nothing.
            assertTrue(KeptRecall.lines("s1", pkg, "$pkg/$pkg.Search", onSearch, false, m).isEmpty())
            // Another session hears it too.
            assertEquals(1, KeptRecall.lines("s2", pkg, "$pkg/$pkg.Search", onSearch, false, m).size)
            // A launch is a new start: said again.
            KeptRecall.fresh("s1", pkg)
            assertEquals(1, KeptRecall.lines("s1", pkg, "$pkg/$pkg.Search", onSearch, false, m).size)
        }
    }

    @Test
    fun lessonStartPageIsPointedOutOnceAndNotAfterUse() {
        val pkg = "com.example.alpha"
        val m = mapFor(pkg)
        val home = shows("Home", "Search", "Feed")
        // Entering on the start page: the entry and the start hint.
        val l1 = KeptRecall.lines("s", pkg, "$pkg/$pkg.Home", home, false, m)
        assertEquals(l1.toString(), 2, l1.size)
        assertTrue(l1[1], l1[1].contains("find") && l1[1].contains("use find <1>"))
        // Not again on the next reply.
        assertTrue(KeptRecall.lines("s", pkg, "$pkg/$pkg.Home", home, false, m).isEmpty())
        // A page without the start's words is not its start; a segment without a start is never "here".
        assertTrue(KeptRecall.startsHere(m, pkg, "$pkg/$pkg.Other", shows("Cart")).isEmpty())
        // Already used in this session: not pointed out.
        KeptRecall.clear()
        KeptRecall.used("t", pkg, "find")
        assertEquals(1, KeptRecall.lines("t", pkg, "$pkg/$pkg.Home", home, false, m).size)
        // Another app with the same words is not this app's start.
        assertTrue(KeptRecall.startsHere(m, "org.other.app", "org.other.app/.Home", home).isEmpty())
    }

    @Test
    fun stuckPointsToKeptOrSuggestsTeachAfterRepeatedMisses() {
        for (lang in listOf(I18n.Lang.ZH, I18n.Lang.EN)) {
            I18n.choice = lang; KeptRecall.clear()
            val pkg = "com.example.alpha"
            val m = mapFor(pkg)
            val other = shows("Cart")
            KeptRecall.lines("s", pkg, "$pkg/$pkg.Cart", other, false, m) // entry said
            val stuck = KeptRecall.lines("s", pkg, "$pkg/$pkg.Cart", other, failed = true, map = m)
            assertEquals(stuck.toString(), 1, stuck.size)
            assertTrue(stuck[0], stuck[0].contains("use find <1>") && stuck[0].contains("4"))
            assertTrue("once per page", KeptRecall.lines("s", pkg, "$pkg/$pkg.Cart", other, true, m).isEmpty())

            // Nothing kept: a lesson is suggested only after repeated misses on the same page.
            val bare = "org.sample.beta"
            assertTrue(KeptRecall.lines("s", bare, "$bare/.Pay", other, true, null).isEmpty())
            val teach = KeptRecall.lines("s", bare, "$bare/.Pay", other, true, null)
            assertEquals(teach.toString(), 1, teach.size)
            assertTrue(teach[0], teach[0].contains("teach"))
            assertTrue(KeptRecall.lines("s", bare, "$bare/.Pay", other, true, null).isEmpty())
            // A success in between starts the count again.
            val fresh = "net.third.app"
            KeptRecall.lines("s", fresh, "$fresh/.A", other, true, null)
            KeptRecall.lines("s", fresh, "$fresh/.A", other, false, null)
            assertTrue(KeptRecall.lines("s", fresh, "$fresh/.A", other, true, null).isEmpty())
        }
    }

    @Test
    fun doneAsksForANoteOnlyAfterARecoveryWithoutNote() {
        val pkg = "com.example.alpha"
        val none = shows()
        assertNull(KeptRecall.doneHint("s") { it })
        KeptRecall.lines("s", pkg, "$pkg/.A", none, false, null)
        assertNull("no miss, nothing to ask", KeptRecall.doneHint("s") { it })
        KeptRecall.lines("s", pkg, "$pkg/.A", none, true, null)
        KeptRecall.lines("s", pkg, "$pkg/.A", none, false, null)
        val hint = KeptRecall.doneHint("s") { "Alpha" }
        assertTrue(hint, hint!!.contains("Alpha") && hint.contains("note"))
        assertNull("asked once", KeptRecall.doneHint("s") { it })
        // A note written after the recovery: not asked.
        KeptRecall.lines("s", pkg, "$pkg/.A", none, true, null)
        KeptRecall.lines("s", pkg, "$pkg/.A", none, false, null)
        KeptRecall.noted("s", pkg)
        assertNull(KeptRecall.doneHint("s") { it })
    }

    @Test
    fun notePageSurvivesTheFile() {
        val n = VScreenMap.Note(7, "t", 1L, page = page("a.b", "a.b.X", "One"))
        val back = n.json()
        assertEquals("a.b", back.getJSONObject("page").getString("app"))
        assertFalse(VScreenMap.Note(8, "t", 1L).json().has("page"))
    }
}
