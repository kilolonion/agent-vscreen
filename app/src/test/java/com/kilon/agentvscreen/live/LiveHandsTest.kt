package com.kilon.agentvscreen.live

import com.kilon.agentvscreen.core.AppCatalog
import com.kilon.agentvscreen.core.VScreenTyping
import com.kilon.agentvscreen.live.rtc.ScreenVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The vendor-neutral arithmetic between a picture the model saw and the finger on the screen. */
class LiveHandsTest {
    private val picture = LivePicture(540, 1200, 1080, 2400, epoch = 7, generation = 3)

    @Test fun picturePixelsBecomeScreenPixels() {
        assertEquals(1080, scale(540, 540, 1080))
        assertEquals(-200, scale(-100, 540, 1080))
        assertEquals(0, scale(0, 540, 1080))
    }

    @Test fun contentFurtherDownIsShownByAFingerMovingUp() {
        val (a, b) = sweep(from = 1200, by = 600, size = 2400, slop = 20)
        assertEquals(-620, b - a)
        val (c, d) = sweep(from = 1200, by = -600, size = 2400, slop = 20)
        assertEquals(620, d - c)
        assertEquals(1200 to 1200, sweep(1200, 0, 2400, 20))
    }

    /** On a 2800 px clock page: time wheels above, a list from 1300 to 2560, a tab bar below it. */
    @Test fun aScrollStartsInTheListItIsMeantFor() {
        fun way(from: Int, by: Int, area: IntRange?, aimed: Boolean) = com.kilon.agentvscreen.cmd.Gesture.scrollWay(from, by, 2800, area, aimed)
        val list = 1300..2560
        for (from in listOf(1400, 1759, 2373)) for (by in listOf(1680, -1680)) for (aimed in listOf(true, false)) {
            val (a, b) = way(from, by, list, aimed)
            assertTrue("$from $by -> $a", a in list); assertTrue("$a..$b", if (by > 0) a - b >= 420 else b - a >= 420)
        }
        val (a, b) = way(1759, -1680, null, aimed = true)
        assertTrue("without the list: near the target, $a", a in 1339..2179); assertEquals(2520, b)
        assertEquals("nothing known: the middle of the page", sweep(1400, 1680, 2800, 0), way(1400, 1680, null, false))
        val (c, d) = way(150, 1680, 100..260, aimed = true)
        assertTrue("at the very top: $c..$d", c in 100..260 && d in 1 until c)
    }

    @Test fun aSweepStaysClearOfTheEdgesWhereverItStartsAndHoweverLongItIs() {
        for (from in listOf(0, 100, 1200, 2399)) for (by in listOf(-9000, -700, 700, 9000)) {
            val (a, b) = sweep(from, by, 2400, 20)
            assertTrue("$from $by -> $a..$b", a in 240..2160 && b in 240..2160)
            assertEquals(minOf(720 + if (kotlin.math.abs(by) == 9000) 9999 else 0, 1920), kotlin.math.abs(b - a))
        }
    }

    @Test fun aPictureFitsOnlyTheScreenItWasTakenOf() {
        assertTrue(fits(picture, 1080, 2400, generation = 3, epoch = 7))
        assertFalse("rotated", fits(picture, 2400, 1080, generation = 3, epoch = 7))
        assertFalse("rebuilt", fits(picture, 1080, 2400, generation = 4, epoch = 7))
        assertFalse("taken over since", fits(picture, 1080, 2400, generation = 3, epoch = 8))
    }

    @Test fun aServiceThatGoesByItsOwnClockStillNamesAPicture() {
        val books = java.util.TreeMap(mapOf(1_000L to "a", 1_050L to "b", 1_500L to "c"))
        assertEquals("a", seen(books, 1_000)); assertEquals("b", seen(books, 1_050))
        assertEquals("between two", "b", seen(books, 1_100))
        assertEquals("taken just before it was encoded", "b", seen(books, 900))
        assertEquals("later than all", "c", seen(books, 9_000))
        assertEquals("long gone", null, seen(books, 600))
    }

    @Test fun theVideoKeepsTheShapeAndNeverGrows() {
        assertEquals(544 to 1216, ScreenVideo.sizeFor(1080, 2400))
        assertEquals(1216 to 544, ScreenVideo.sizeFor(2400, 1080))
        assertEquals(480 to 800, ScreenVideo.sizeFor(480, 800))
        val (w, h) = ScreenVideo.sizeFor(1079, 2399)
        assertTrue("whole blocks, or the edges are cut off", w % 16 == 0 && h % 16 == 0)
    }

    @Test fun aStillScreenIsSentSoonerWhileTheModelWaitsForWhatItDid() {
        fun due(since: Long, step: Long, over: Boolean = false, warm: Boolean = false) = LiveScreen.stillDue(since, step, over, warm)
        assertTrue(due(100, step = 200)); assertFalse(due(90, step = 200))
        assertFalse("nothing was done lately", due(100, step = 5_000)); assertTrue(due(250, step = 5_000))
        assertTrue("a new mark is shown at once", due(50, step = 5_000, over = true))
        assertFalse("a warm phone rests more", due(250, step = 200, warm = true)); assertTrue(due(500, step = 200, warm = true))
    }

    @Test fun anAppIsMeantOnlyWhenThereIsNoDoubt() {
        val apps = listOf("设置" to "com.android.settings", "地图" to "com.maps", "高德地图" to "com.amap", "Clock" to "clock").map { AppCatalog.App(it.first, it.second, true) }
        assertEquals("com.android.settings", bestApp(apps, " 设置 ")?.pkg)
        assertEquals("the exact name before one that holds it", "com.maps", bestApp(apps, "地图")?.pkg)
        assertEquals("clock", bestApp(apps, "clo")?.pkg)
        assertEquals("com.amap", bestApp(apps, "COM.AMAP")?.pkg)
        assertNull("two could be meant", bestApp(apps, "图")); assertNull(bestApp(apps, ""))
    }

    @Test fun twoFingersGoApartToBringCloser() {
        val (a, b) = spread(2f, 1000); assertTrue("$a $b", b > a * 1.9)
        val (c, d) = spread(0.5f, 1000); assertTrue("$c $d", c > d * 1.9)
        assertTrue("they stay on the screen", spread(99f, 1000).second <= 380)
    }

    @Test fun whatIsTypedGoesWhereTheCursorIs() {
        assertEquals("ab", VScreenTyping.spliced("a", "b", 1, 1))
        assertEquals("select all, then type: it is replaced", "new", VScreenTyping.spliced("old text", "new", 0, 8))
        assertEquals("a-b", VScreenTyping.spliced("ab", "-", 1, 1))
        assertEquals("not known where: at the end", "abc", VScreenTyping.spliced("ab", "c", -1, -1))
    }

    @Test fun aWarmPhoneSendsFewerPictures() {
        assertEquals(50, LiveScreen.gapMs(warm = false))
        assertEquals(100, LiveScreen.gapMs(warm = true))
    }
}
