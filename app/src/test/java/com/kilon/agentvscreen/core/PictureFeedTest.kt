package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.host.Readiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.0.4-beta6: a dead picture feed (flat picture while accessibility reads a page) is noticed, reconnected and reported. */
@RunWith(RobolectricTestRunner::class)
class PictureFeedTest {
    @Test fun stuckNeedsAFlatPictureForLongAndAPageBehindIt() {
        assertFalse(PictureFeed.stuck(null, 10))
        assertFalse(PictureFeed.stuck(PictureFeed.STUCK_MS - 1, 10))
        // A page that is really one colour (a splash, a black video) has almost no accessibility text.
        assertFalse(PictureFeed.stuck(PictureFeed.STUCK_MS * 10, PictureFeed.MIN_TEXTS - 1))
        assertTrue(PictureFeed.stuck(PictureFeed.STUCK_MS, PictureFeed.MIN_TEXTS))
    }

    @Test fun reconnectsGentlyFirstThenHardThenStops() {
        assertEquals(PictureFeed.Step.SOFT, PictureFeed.next(0, 0L))
        assertEquals(PictureFeed.Step.NONE, PictureFeed.next(1, PictureFeed.RETRY_MS - 1))
        assertEquals(PictureFeed.Step.HARD, PictureFeed.next(1, PictureFeed.RETRY_MS))
        assertEquals(PictureFeed.Step.HARD, PictureFeed.next(PictureFeed.MAX_TRIES - 1, PictureFeed.RETRY_MS))
        assertEquals(PictureFeed.Step.GAVE_UP, PictureFeed.next(PictureFeed.MAX_TRIES, Long.MAX_VALUE))
    }

    private fun inputs(tries: Int?) = Readiness.Inputs(true, true, true, "READY", "READY", false, false, false, "off", true,
        pictureStuckTries = tries)

    @Test fun statusWarnsWithoutBlocking() {
        assertTrue(Readiness.evaluate(inputs(null)).isEmpty())
        val trying = Readiness.evaluate(inputs(1))
        assertEquals(listOf("picture_stuck"), trying.map { it.code })
        assertTrue(Readiness.ready(trying))
        val gaveUp = Readiness.evaluate(inputs(PictureFeed.MAX_TRIES)).single()
        assertNotEquals(trying.single().text, gaveUp.text)
    }
}
