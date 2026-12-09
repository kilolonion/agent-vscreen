package com.kilon.agentvscreen.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskTitleSpacingTest {
    private fun zh(name: String) = withNameSpacing(name) { "在${it}里操作了 3 步" }

    @Test fun latinNamesGetASpaceOnlyWhereTheyTouchCjk() {
        assertEquals("在 Chrome 里操作了 3 步", zh("Chrome"))
        assertEquals("在中国联通里操作了 3 步", zh("中国联通"))
        assertEquals("在 QQ音乐里操作了 3 步", zh("QQ音乐"))
        assertEquals("在微信 8里操作了 3 步".replace("8里", "8 里"), zh("微信 8"))
    }

    @Test fun templatesWithoutCjkAroundTheNameAreUnchanged() {
        assertEquals("3 steps in Chrome", withNameSpacing("Chrome") { "3 steps in $it" })
        assertEquals("3 ステップ（Chrome）", withNameSpacing("Chrome") { "3 ステップ（$it）" })
    }
}
