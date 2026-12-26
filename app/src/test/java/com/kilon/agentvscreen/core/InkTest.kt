package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** A line of text is known again wherever it moved to, and no other line passes for it. */
class InkTest {
    private val white = -1
    private val black = 0xFF000000.toInt()
    /** [word] (rows of dots) at [x], [y] on a ground of [w] x [h]. */
    private fun page(w: Int, h: Int, x: Int, y: Int, word: List<String>, ground: Int = white, ink: Int = black) = IntArray(w * h) { ground }.also { px ->
        word.forEachIndexed { r, line -> line.forEachIndexed { c, ch -> if (ch != ' ') px[(y + r) * w + x + c] = ink } }
    }
    private val word = listOf("## #  #", "#  # ##", "## #  #")

    @Test fun theSameWordsAreKnownInALargerOrShiftedCrop() {
        val a = Ink.of(page(20, 9, 3, 2, word), 20, 9)
        val b = Ink.of(page(24, 11, 6, 5, word), 24, 11)
        assertEquals(a.key, b.key)
        assertEquals("where they begin in the crop", listOf(3, 6), listOf(a.left, b.left))
    }

    @Test fun otherWordsColoursOrGroundsAreNotTheSame() {
        val a = Ink.of(page(20, 9, 3, 2, word), 20, 9).key
        assertNotEquals(a, Ink.of(page(20, 9, 3, 2, listOf("## #  #", "#  ## #", "## #  #")), 20, 9).key)
        assertNotEquals("switched on", a, Ink.of(page(20, 9, 3, 2, word, ink = 0xFF2060FF.toInt()), 20, 9).key)
        assertNotEquals("dark page", a, Ink.of(page(20, 9, 3, 2, word, ground = black, ink = white), 20, 9).key)
        assertNotEquals("one faint dot more", a, Ink.of(page(20, 9, 3, 2, word).also { it[2 * 20 + 5] = 0xFFF8F8F8.toInt() }, 20, 9).key)
    }

    @Test fun anEmptyOrShadedCropIsItselfAsAWhole() {
        val e = Ink.of(page(6, 5, 0, 0, emptyList()), 6, 5)
        assertEquals(6 to 5, e.key.w to e.key.h)
        assertNotEquals(e.key, Ink.of(page(7, 5, 0, 0, emptyList()), 7, 5).key)
    }
}
