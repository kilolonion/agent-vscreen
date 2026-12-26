package com.kilon.agentvscreen.ui

import android.app.Application
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import com.kilon.agentvscreen.host.Risk
import com.kilon.agentvscreen.host.StrongConfirm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The buttons on the confirmation page answer the request the page shows. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class StrongConfirmPageTest {
    private var now = 1_000_000L

    @Before fun setUp() { StrongConfirm.resetForTests(); StrongConfirm.postNotification = false; StrongConfirm.clock = { now } }
    @After fun tearDown() = StrongConfirm.resetForTests()

    private fun ask(what: String) = StrongConfirm.getOrCreateRequest(Risk.HIGH_RISK, what, "main", "main", "operate", Risk.CLIENT_LOCAL, what, "", StrongConfirm.VALID_MS,
        reusable = false, allowHold = true, nowMs = now, strength = Risk.Strength.TAP).first
    private fun View.find(): StrongConfirmButtonView? = this as? StrongConfirmButtonView ?: (this as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { g.getChildAt(it).find() } }

    @Test fun aRequestThatRanOutBehindTheLockScreenDoesNotLendItsPageToTheNext() {
        val first = ask("open the notes app")
        val page = Robolectric.buildActivity(StrongConfirmActivity::class.java, Intent().putExtra(StrongConfirmActivity.EXTRA_ID, first.id)).setup()
        val bar = page.get().window.decorView.find()!!.parent as View
        assertEquals(View.VISIBLE, bar.visibility)

        page.pause()
        now += StrongConfirm.VALID_MS + 1
        val second = ask("uninstall an app")
        StrongConfirm.expireDue()
        page.resume()
        ShadowLooper.idleMainLooper()

        assertEquals("nothing on this page may answer the other one", View.GONE, bar.visibility)
        assertNull(second.answer)
    }

    @Test fun anOldNotificationOpensTheOneThatWaits() {
        val old = ask("open the notes app")
        now += StrongConfirm.VALID_MS + 1
        ask("uninstall an app")
        val page = Robolectric.buildActivity(StrongConfirmActivity::class.java, Intent().putExtra(StrongConfirmActivity.EXTRA_ID, old.id)).setup()
        assertEquals(View.VISIBLE, (page.get().window.decorView.find()!!.parent as View).visibility)
    }
}
