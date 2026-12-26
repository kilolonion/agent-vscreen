package com.kilon.agentvscreen.live

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

/** Words a model leaves on the screen never lie over each other, however many there are. */
class LiveLabelsTest {
    private data class B(val name: Int, override val left: Float, override val right: Float, override val high: Float, val y: Float) : LivePainter.Companion.Block {
        override val gap = 5f
        override fun wish(bottom: Float) = y
    }
    private fun arrange(vararg b: B, bottom: Float = 780f) = LivePainter.arrange(b.toList(), 34f, bottom)
    private fun clear(all: List<Pair<B, Float>>) {
        for ((i, a) in all.withIndex()) for (b in all.drop(i + 1))
            assertFalse("$a over $b", a.first.left < b.first.right && b.first.left < a.first.right && a.second < b.second + b.first.high && b.second < a.second + a.first.high)
    }

    @Test fun aThirdLabelDoesNotStepBackOntoTheFirst() {
        val all = arrange(B(1, 10f, 200f, 30f, 300f), B(2, 10f, 200f, 30f, 310f), B(3, 10f, 200f, 30f, 305f))
        assertEquals(3, all.size)
        assertEquals("the first one stays where it was", 300f, all[0].second, 0f)
        clear(all)
    }

    @Test fun manyLabelsAtAnyPlaceAreClearOfEachOtherAndOnTheScreen() {
        val r = Random(7)
        repeat(300) {
            val all = List(2 + r.nextInt(10)) { i -> val l = r.nextInt(200).toFloat(); B(i, l, l + 60 + r.nextInt(140), 25f + r.nextInt(60), r.nextInt(900) - 50f) }
            val placed = arrange(*all.toTypedArray())
            clear(placed)
            assertEquals("the newest is always there", all.last(), placed.last().first)
            assertTrue(placed.all { (b, y) -> y >= 34f && y + b.high <= 780f })
        }
    }

    @Test fun withoutRoomTheOldestGoAndWhatCoversTheBottomIsLeftFree() {
        val all = arrange(*Array(9) { B(it, 10f, 200f, 40f, 700f) }, bottom = 200f)
        assertEquals(listOf(6, 7, 8), all.map { it.first.name })
        clear(all)
        assertTrue(all.all { it.second + 40f <= 200f })
        assertEquals(1, arrange(B(1, 0f, 10f, 2000f, 50f)).size)
    }
}
