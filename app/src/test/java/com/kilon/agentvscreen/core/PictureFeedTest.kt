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

    @Test fun aPageThatForbidsScreenshotsIsNotAStuckFeed() {
        // 2.0.4-beta7: banking and password pages are black in every capture while accessibility reads them.
        assertFalse(PictureFeed.stuck(PictureFeed.STUCK_MS * 10, PictureFeed.MIN_TEXTS * 10, secure = true))
    }

    @Test fun onlyTheSilentStepRunsByItselfAndOnlyWhereTheAppDoesNotNotice() {
        assertEquals(PictureFeed.Step.SOFT, PictureFeed.next(0, 0L, silent = true))
        assertEquals(PictureFeed.Step.NONE, PictureFeed.next(1, PictureFeed.RETRY_MS - 1, silent = true))
        assertEquals(PictureFeed.Step.SOFT, PictureFeed.next(1, PictureFeed.RETRY_MS, silent = true))
        assertEquals(PictureFeed.Step.SOFT, PictureFeed.next(PictureFeed.MAX_TRIES - 1, PictureFeed.RETRY_MS, silent = true))
        assertEquals(PictureFeed.Step.GAVE_UP, PictureFeed.next(PictureFeed.MAX_TRIES, Long.MAX_VALUE, silent = true))
        // A screen the app owns detaches the surface on any reattach: that pauses the app, so it never runs by itself.
        assertEquals(PictureFeed.Step.NONE, PictureFeed.next(0, Long.MAX_VALUE, silent = false))
    }

    private val dump = """
        WINDOW MANAGER WINDOWS (dumpsys window windows)
          Window #0 Window{a1 u0 com.example.bank/com.example.bank.LoginActivity}:
            mDisplayId=0 rootTaskId=11 mSession=Session{b2 1234:u0a10234} mClient=android.os.BinderProxy@c3
            mOwnerUid=10234 showForAllUsers=false package=com.example.bank appop=NONE
            mAttrs={(0,0)(fillxfill) sim={adjust=resize forwardNavigation} ty=BASE_APPLICATION fmt=TRANSPARENT wanim=0x10302f8
              fl=LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR SECURE SPLIT_TOUCH HARDWARE_ACCELERATED
              pfl=NO_MOVE_ANIMATION USE_BLAST FIT_INSETS_CONTROLLED
              bhv=DEFAULT}
            Requested w=1080 h=2400 mLayoutSeq=120
            mViewVisibility=0x0 mHaveFrame=true mObscured=false
            isOnScreen=true
          Window #1 Window{d4 u0 com.example.notes/com.example.notes.EditActivity}:
            mDisplayId=5 rootTaskId=12 mSession=Session{e5 2345:u0a10235} mClient=android.os.BinderProxy@f6
            mAttrs={(0,0)(fillxfill) sim={adjust=pan} ty=BASE_APPLICATION fmt=TRANSLUCENT
              fl=LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR SPLIT_TOUCH HARDWARE_ACCELERATED
              pfl=USE_BLAST}
            mViewVisibility=0x0 mHaveFrame=true mObscured=false
          Window #2 Window{f7 u0 com.example.pay/com.example.pay.PayActivity}:
            mDisplayId=5 rootTaskId=13
            mAttrs={(0,0)(fillxfill) ty=BASE_APPLICATION fmt=TRANSPARENT
              fl=HARDWARE_ACCELERATED SECURE}
            mViewVisibility=0x8 mHaveFrame=true mObscured=false
          Window #3 Window{g8 u0 com.example.pay/com.example.pay.PinActivity}:
            mDisplayId=12 rootTaskId=14
            mAttrs={(0,0)(fillxfill) ty=BASE_APPLICATION fl=HARDWARE_ACCELERATED SECURE}
            mViewVisibility=0x0 mHaveFrame=true mObscured=false
    """.trimIndent()

    @Test fun findsAVisibleWindowThatForbidsScreenshotsOnItsOwnDisplay() {
        assertTrue(PictureFeed.secureWindowIn(dump, 0))
        // On display 5 the secure window is hidden (a page behind the one shown); the visible one allows capture.
        assertFalse(PictureFeed.secureWindowIn(dump, 5))
        // The flags inside the mAttrs line, as some systems print them; display 1 is not display 12.
        assertTrue(PictureFeed.secureWindowIn(dump, 12))
        assertFalse(PictureFeed.secureWindowIn(dump, 1))
        assertFalse(PictureFeed.secureWindowIn("", 0))
    }

    private fun inputs(tries: Int?) = Readiness.Inputs(true, true, true, "READY", "READY", false, false, false, "off", true,
        pictureStuckTries = tries)

    @Test fun statusWarnsWithoutBlockingAndSaysWhatRan() {
        assertTrue(Readiness.evaluate(inputs(null)).isEmpty())
        val untouched = Readiness.evaluate(inputs(0))
        assertEquals(listOf("picture_stuck"), untouched.map { it.code })
        assertTrue(Readiness.ready(untouched))
        val reconnected = Readiness.evaluate(inputs(PictureFeed.MAX_TRIES)).single()
        assertNotEquals(untouched.single().text, reconnected.text)
        assertTrue(reconnected.text.contains(PictureFeed.MAX_TRIES.toString()))
    }
}
