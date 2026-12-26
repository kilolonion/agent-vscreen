package com.kilon.agentvscreen.cmd

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.kilon.agentvscreen.core.A11yTree
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.live.pressedFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Enter on a focused button is a tap on it: a payment is asked about whichever way it is pressed. */
@RunWith(RobolectricTestRunner::class)
class PayGuardKeyTest {
    @Suppress("DEPRECATION")
    private fun node(words: String?, focused: Boolean = true, editable: Boolean = false, visible: Boolean = true, children: List<A11yTree.Node> = emptyList()) =
        A11yTree.Node(AccessibilityNodeInfo.obtain().apply {
            text = words; isFocused = focused; isEditable = editable; isVisibleToUser = visible; setBoundsInScreen(Rect(0, 0, 100, 40))
        }, 0, children)

    private fun pressed(key: String, vararg roots: A11yTree.Node) = pressedBy(key) { A11yTree.Snapshot(roots.toList()).nodes }.map { it.words }

    @Test fun aPressingKeyMeansWhatHasTheFocus() {
        val page = node("page", children = listOf(node("Coupon", focused = false), node("Pay now"), node("hidden", visible = false)))
        for (k in listOf("enter", "space", "66", "23", "160", "96", "108", "ctrl+enter")) assertEquals(k, listOf("Pay now"), pressed(k, page))
        for (k in listOf("tab", "down", "back", "a", "ctrl+a", "nonsense")) assertTrue(k, pressed(k, page).isEmpty())
        assertTrue("the tree is only read for a key that presses", pressedBy("tab") { error("read") }.isEmpty())
    }

    @Test fun inATextBoxEnterSendsTheFormAndSpaceIsASpace() {
        val box = node("card number", editable = true)
        assertEquals(listOf("card number"), pressed("enter", box))
        assertTrue(pressed("space", box).isEmpty())
    }

    @Test fun enterInABoxOfACheckoutPageAsksAndElsewhereDoesNot() {
        val ctx = RuntimeEnvironment.getApplication()
        VScreenStore.init(ctx)
        val h = VScreenOffloadHandler(ctx)
        fun el(words: String) = El(1, words, Rect(0, 0, 100, 40), fromA11y = true)
        fun enter(vararg page: String) = runCatching {
            h.payGuardCheck("s", 77, "OK", 50, 500, fromRule = true, contextEls = page.map(::el), pkgOverride = "com.example.shop", shown = "Enter")
        }.exceptionOrNull()
        val asked = enter("Order total", "$ 129.00", "Card number") as StepRefused
        assertEquals("CONFIRM_PENDING", asked.code)
        assertTrue(asked.message, "Enter" in asked.message.orEmpty())
        assertEquals(null, enter("Search", "Recent searches"))
        assertEquals("a price alone is no checkout", null, enter("Search", "$ 129.00"))
    }

    @Test fun enterInASearchBoxOnlySearches() {
        val row = Rect(40, 100, 880, 180)
        fun searches(id: String?, hint: String?, vararg beside: El) =
            searches(node(null, editable = true).also { it.info.viewIdResourceName = id; it.info.hintText = hint }, row) { beside.toList() }
        fun button(words: String, top: Int) = El(1, words, Rect(900, top, 1040, top + 80), fromA11y = true, clickable = true)
        assertTrue(searches("com.example.shop:id/search_src_text", null))
        assertTrue(searches(null, "搜索商品"))
        assertTrue("the button in its row", searches(null, null, button("搜索", 100)))
        assertFalse("a button elsewhere on the page", searches("com.example.shop:id/card_number", "Card number", button("Search", 1200)))
        assertFalse("another box in a row with a link that has the word in it", searches(null, "Coupon code", button("Search for coupons", 100)))
    }

    @Test fun aSwipeOrDragThatPressesIsAskedAboutLikeATap() {
        fun el(words: String, l: Int, t: Int, r: Int, b: Int, button: Boolean = true) = El(1, words, Rect(l, t, r, b), fromA11y = true, clickable = button)
        val pay = el("Pay now", 100, 1800, 980, 1950)
        val page = listOf(el("Order total $ 129.00", 40, 900, 1040, 980, button = false), pay)
        fun along(vararg p: Pair<Int, Int>, on: List<El> = page) = pressedAlong(on, p.toList(), 21)
        assertEquals("where it came down", listOf("Pay now"), along(500 to 1900, 500 to 1900))
        assertEquals("a few pixels", listOf("Pay now"), along(500 to 1900, 512 to 1890))
        assertEquals("never off the button", listOf("Pay now"), along(200 to 1900, 800 to 1900, 210 to 1890))
        assertTrue("the page pushed up from it", along(500 to 1900, 500 to 700).isEmpty())
        assertTrue("dragged off it", along(500 to 1900, 500 to 1500).isEmpty())
        val slider = page + el("Slide to pay", 300, 2000, 780, 2080, button = false)
        assertEquals(listOf("Slide to pay"), along(120 to 2040, 960 to 2040, on = slider))
        assertTrue("above it", along(120 to 1400, 960 to 1400, on = slider).isEmpty())
        assertEquals("a finger that comes down on its handle and stays", listOf("Slide to pay"), pressedFrom(null, slider, 120, 2040, 1080, 21))
        assertEquals("or on a button, asked about once", listOf("Pay now"), pressedFrom("Pay now", slider, 500, 1900, 1080, 21))
    }

    @Test fun anAppTheUserOnlyLetsBeReadTakesNoKeysThatDoSomething() {
        val ctx = RuntimeEnvironment.getApplication()
        VScreenStore.init(ctx)
        val h = VScreenOffloadHandler(ctx)
        val app = "com.example.readonly"
        fun refused(key: String) = runCatching { h.appRuleForPkg(app, Steps.parse("key $key")) }.exceptionOrNull()?.let { (it as StepRefused).code }
        try {
            VScreenStore.setRule(app, VScreenStore.Rule.READONLY)
            for (k in listOf("enter", "space", "del", "5", "a", "ctrl+v", "menu", "66")) assertEquals(k, "APP_READ_ONLY", refused(k))
            for (k in listOf("back", "esc", "up", "page_down", "tab", "123")) assertEquals(k, null, refused(k))
            VScreenStore.setRule(app, VScreenStore.Rule.BLOCK)
            assertEquals("APP_BLOCKED", refused("page_down"))
            assertEquals("the way out", null, refused("back"))
        } finally { VScreenStore.setRule(app, null) }
    }
}
