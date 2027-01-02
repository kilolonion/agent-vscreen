package com.kilon.agentvscreen.cmd

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.kilon.agentvscreen.core.Change
import com.kilon.agentvscreen.core.Playing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoTest {
    @Test fun placesAreReadAsPeopleWriteThem() {
        assertEquals(80_000L, VideoTimes.parse("1:20")); assertEquals(3_723_000L, VideoTimes.parse("1:02:03")); assertEquals(80_000L, VideoTimes.parse("80s"))
        assertNull(VideoTimes.parse("soon"))
        assertEquals(80_000L to 100_000L, VideoTimes.stretch("1:20-1:40")); assertEquals(0L to 90_000L, VideoTimes.stretch("0:00 – 90s"))
        assertNull(VideoTimes.stretch("20s")); assertNull(VideoTimes.stretch("play"))
        assertEquals("1:20", VideoTimes.said(80_400L)); assertEquals("1:02:03", VideoTimes.said(3_723_000L)); assertEquals("1:20.4", VideoTimes.fine(80_400L))
    }

    @Test fun aProgressBarIsReadInItsOwnWords() {
        assertEquals(43_000L to 635_000L, VideoTimes.progress("视频进度，已播放到43秒，共10分35秒"))
        assertEquals(15_000L to 84_000L, VideoTimes.progress("已播放到0分15秒，共1分24秒"))
        assertEquals(43_000L to 635_000L, VideoTimes.progress("00:43/10:35"))
        assertEquals(65_000L to 3_723_000L, VideoTimes.progress("1 minute 5 seconds of 1 hour, 2 minutes, 3 seconds"))
        for (not in listOf("1:24", "8 songs of 12 songs", "2026年4月30日 01:31", "10:35 / 0:43", "3分钟前", "打唐人街还在被控三连"))
            assertNull(not, VideoTimes.progress(not))
    }

    @Test fun aSubtitleReadSeveralTimesIsOneLine() {
        val told = Subtitles.of(listOf(
            0L to listOf("小桓的频道", "比较好牵制的点位有两处"),
            400L to listOf("小桓的频道", "比较好牵制的点位有两处"),
            800L to listOf("小桓的频道", "比较好牵制的点位有俩处"),
            1_200L to listOf("小桓的频道", "都能转到优势点位"),
            1_600L to listOf("小桓的频道", "都能转到优势点位"),
            2_000L to listOf("小桓的频道"),
        ))
        assertEquals(listOf("比较好牵制的点位有两处", "都能转到优势点位"), told.said.map { it.text })
        assertEquals(listOf(0L, 1_200L), told.said.map { it.from })
        assertEquals(listOf("小桓的频道"), told.always)
        assertEquals("letters seen once in the picture", listOf("都能转到优势点位"), Subtitles.of(listOf(0L to listOf("din"), 400L to listOf("都能转到优势点位"))).said.map { it.text })
        assertFalse(Subtitles.same("能三连要么就是太近", "都能转到优势点位")); assertFalse(Subtitles.same("是", "不是"))
    }

    @Test fun theVideoIsWhereThePictureDiffersFromPlaceToPlace() {
        fun look(scene: Int): Bitmap = Bitmap.createBitmap(162, 360, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); c.drawColor(Color.WHITE)
            c.drawRect(0f, 95f, 162f, 187f, Paint().apply { color = scene })
            // A number under it that counts up is not the video.
            c.drawRect(10f, 300f, 14f + scene and 3, 303f, Paint().apply { color = Color.BLACK })
        }
        val looks = listOf(Color.RED, Color.BLUE, Color.rgb(10, 90, 20), Color.rgb(200, 180, 0)).map(::look)
        val a = Film.areaOf(looks, 1264, 2800)!!
        assertTrue("$a", a.left <= 8 && a.right >= 1256 && a.top in 700..760 && a.bottom in 1430..1500)
        val part = listOf(look(Color.RED), look(Color.BLUE)).onEach { b -> Canvas(b).drawRect(0f, 95f, 27f, 187f, Paint().apply { color = Color.GREEN }) }
        assertTrue("its left part stood still", Film.areaOf(part, 1264, 2800)!!.let { it.left == 0 && it.right == 1264 })
        assertNull("nothing moved", Film.areaOf(listOf(look(Color.RED), look(Color.RED)), 1264, 2800))
    }

    private infix fun Float.and(bits: Int): Float = (toInt() and bits).toFloat()

    @Test fun partsAndThinningKeepTheirOrder() {
        assertEquals(listOf(12_500L, 37_500L, 62_500L, 87_500L), Film.points(100_000L, 4))
        assertEquals(listOf(0, 3, 6, 9), Film.thin((0..9).toList(), 4)); assertEquals(listOf(1, 2), Film.thin(listOf(1, 2), 24)); assertEquals(listOf(1), Film.thin(listOf(1, 2, 3), 1))
        assertEquals(Rect(0, 660, 1264, 1000), Film.strip(Rect(0, 0, 1264, 1000)))
    }

    @Test fun aLineReadInHalvesIsOneLine() {
        val told = Subtitles.of(listOf(0L to listOf("要是这样你还能被反绕，", "那对方一定开挂了"), 400L to listOf("要是这样你还能被反绕，那对方一定开挂了"), 9_000L to listOf("那对方一定开挂了")))
        assertEquals(listOf("要是这样你还能被反绕，那对方一定开挂了", "那对方一定开挂了"), told.said.map { it.text })
        for (w in listOf("06:08/10:35", "1:02:03", "0:06 / 3:20")) assertTrue(w, VideoTimes.clockOnly(w))
        for (w in listOf("8:30 出发", "比分 3:20", "2027")) assertFalse(w, VideoTimes.clockOnly(w))
    }

    @Test fun aPictureStillLoadingAndScrapsAreTold() {
        for (w in listOf("正在缓冲...", "正在缓冲…", "缓冲中", "加载中 35%", "載入中", "Buffering…", "Loading")) assertTrue(w, VideoTimes.loading(w))
        for (w in listOf("缓冲液的配制方法", "He was loading the truck", "大雄兔")) assertFalse(w, VideoTimes.loading(w))
        for (w in listOf("中：", "te", "Cc", "·")) assertTrue(w, Subtitles.noise(w))
        for (w in listOf("再见", "第一章", "Peach", "OPEN MOVIE")) assertFalse(w, Subtitles.noise(w))
    }

    @Test fun whatAPlayerTakesIsReadFromItsActions() {
        val bili = Playing(true, false, 0L, 635_000L, 1f, 823L, "")
        assertTrue(bili.seeks && bili.pauses); assertFalse(bili.setsSpeed)
        val p = android.os.Parcel.obtain()
        try { bili.copy(title = "大雄兔").write(p); p.setDataPosition(0); assertEquals(bili.copy(title = "大雄兔"), Playing.read(p)) } finally { p.recycle() }
    }

    /** [Change.identicalBut] keeps, per row, which columns count; it has to say what asking every rectangle about every pixel says. */
    @Test fun theQuickComparisonSaysWhatTheSlowOneDoes() {
        val rnd = java.util.Random(7); val w = 90; val h = 140
        fun rect() = rnd.nextInt(w).let { l -> rnd.nextInt(h).let { t -> Rect(l - 5, t - 5, l + rnd.nextInt(40), t + rnd.nextInt(50)) } }
        var same = 0
        repeat(300) {
            val a = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
            val b = a.copy(Bitmap.Config.ARGB_8888, true)
            val skip = List(1 + rnd.nextInt(3)) { rect() }; val keep = List(rnd.nextInt(3)) { rect() }
            val dots = List(1 + rnd.nextInt(3)) { skip[rnd.nextInt(skip.size)].let { r -> (r.left + rnd.nextInt(r.width() + 2)).coerceIn(0, w - 1) to (r.top + rnd.nextInt(r.height() + 2)).coerceIn(0, h - 1) } }
            dots.forEach { (x, y) -> b.setPixel(x, y, Color.RED) }
            val slow = dots.none { (x, y) -> skip.none { it.contains(x, y) } || keep.any { it.contains(x, y) } }
            if (slow) same++
            assertEquals("skip=$skip keep=$keep dots=$dots", slow, Change.identicalBut(a, b, skip, keep))
        }
        assertTrue("both answers came up ($same)", same in 30..270)
    }

    /** Loading is no time of the video; before, ten seconds of it put every later picture ten seconds off. */
    @Test fun theClockIsThePlayers() {
        val c = PlayClock(60_000L, 2f, 0L)
        assertEquals(2_000L, c.here(1_000L))
        assertTrue(c.told(1_000L, 61_900L, playing = true, speed = 2f)); assertEquals("a small difference is no news", 4_000L, c.here(2_000L))
        assertTrue(c.told(2_000L, 64_000L, playing = false, speed = 2f)); assertEquals(4_000L, c.here(12_000L))
        assertTrue(c.told(12_000L, 64_000L, playing = true, speed = 2f)); assertEquals(6_000L, c.here(13_000L))
        assertTrue("it refused the speed", c.told(13_000L, 65_000L, playing = true, speed = 1f))
        assertTrue("never back", c.here(13_000L) >= 6_000L); assertEquals(7_000L, c.here(15_000L))
        assertFalse("it has started over", c.told(16_000L, 0L, playing = true, speed = 1f))
    }
}
