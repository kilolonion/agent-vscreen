package com.kilon.agentvscreen.live

import com.kilon.agentvscreen.live.rtc.Stencil
import com.kilon.agentvscreen.live.skydive.SkydiveDrawing
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/** Marks from the wire to the picture the model gets back. */
class LiveMarksTest {
    private fun mark(json: String) = SkydiveDrawing.mark("c1", JSONObject(json))
    private fun words(id: String, t: String, at: Spot? = Spot(0f, 0f)) = LiveMark(id, Shape.Words(t, at))

    @Test fun shapesAreReadWhicheverWayTheyAreWritten() {
        val box = Shape.Box(Spot(10f, 20f), Spot(110f, 60f))
        assertEquals(box, mark("""{"type":"computer.box","from":[10,20],"to":[110,60]}""")?.shape)
        assertEquals(box, mark("""{"type":"computer.rect","origin":{"x":10,"y":20},"size":{"width":100,"height":40}}""")?.shape)
        assertEquals(box.copy(solid = true), mark("""{"type":"computer.fill","at":"10,20","to":"110,60"}""")?.shape)
        assertEquals(Shape.Round(Spot(5f, 6f), 14f), mark("""{"type":"computer.circle","center":[5,6],"radius":14}""")?.shape)
        assertEquals(Shape.Round(Spot(5f, 6f), 14f, 90f, 180f), mark("""{"type":"computer.arc","center":[5,6],"radius":14,"start_degrees":90,"end_degrees":270}""")?.shape)
        assertEquals(Shape.Line(listOf(Spot(1f, 2f), Spot(3f, 4f))), mark("""{"type":"computer.line","from":[1,2],"to":[3,4]}""")?.shape)
        assertEquals(Shape.Line(listOf(Spot(1f, 2f), Spot(3f, 4f))), mark("""{"type":"computer.ink","tool":"pen","points":["1,2","3,4"],"size":4}""")?.shape)
        assertEquals(Shape.Words("hi", Spot(7f, 8f), 24f), mark("""{"type":"computer.ink","ink":{"tool":"text1","text":"hi","points":["7,8"],"size":24}}""")?.shape)
        assertEquals("said, not placed", Shape.Words("hi"), mark("""{"type":"computer.label","text":"hi"}""")?.shape)
    }

    @Test fun aShapeWithoutItsPlaceIsNone() {
        for (j in listOf("""{"type":"computer.box","from":[1,2]}""", """{"type":"computer.circle","radius":3}""", """{"type":"computer.label","text":" "}""", """{"type":"computer.ink","tool":"pen","points":[]}""", """{"type":"computer.click"}"""))
            assertNull(j, mark(j))
    }

    @Test fun coloursAndNamesComeAlong() {
        val m = mark("""{"type":"computer.box","drawing_id":"d","from":[1,2],"to":[3,4],"style":{"stroke":"#FF0000","fill":"blue","width":3}}""")!!
        assertEquals("d", m.id); assertEquals(0xFFFF0000.toInt(), m.color); assertEquals(LivePainter.colorOf("blue"), m.fill); assertEquals(3f, m.width)
        assertNull(LivePainter.colorOf("no such colour"))
    }

    @Test fun placesBecomeSharesOfTheScreen() {
        val m = LiveMark("a", Shape.Box(Spot(50f, 100f), Spot(100f, 200f)), width = 5f).shares(100, 400)
        assertEquals(Shape.Box(Spot(0.5f, 0.25f), Spot(1f, 0.5f)), m.shape); assertEquals(0.05f, m.width)
    }

    @Test fun oneSubtitleAtATimeAndMarksThatOutliveTheirPageGo() {
        val b = LiveBoard()
        b.put(words("a", "one", null)); b.put(words("b", "two", null)); b.put(words("c", "here")); b.put(LiveMark("d", Shape.Line(listOf(Spot(0.5f, 0.5f)))))
        assertEquals(listOf("two", "here"), b.marks.value.mapNotNull { (it.shape as? Shape.Words)?.text })
        b.clearPlaced()
        assertEquals("what is said stays", listOf(LiveBoard.SUBTITLE), b.marks.value.map { it.id })
        b.clearSubtitle(); assertTrue(b.marks.value.isEmpty())
    }

    @Test fun aDraftGivesWayToTheMarkItBecomes() {
        val b = LiveBoard()
        b.draft("a", words("a", "h")); b.draft("a", words("a", "he")); assertEquals(1, b.marks.value.size)
        b.put(words("a", "hello")); assertEquals(listOf("hello"), b.marks.value.map { (it.shape as Shape.Words).text })
        b.draft("z", words("z", "x")); b.draft("z", null); assertEquals(1, b.marks.value.size)
    }

    @Test fun theEraserTakesTheLinesItTouches() {
        val b = LiveBoard()
        b.put(LiveMark("near", Shape.Line(listOf(Spot(0.1f, 0.1f), Spot(0.5f, 0.5f))))); b.put(LiveMark("far", Shape.Line(listOf(Spot(0.9f, 0.9f))))); b.put(words("w", "stay"))
        b.rub(listOf(Spot(0.51f, 0.5f)), 0.03f, ratio = 2f)
        assertEquals(listOf("far", "w"), b.marks.value.map { it.id })
    }

    @Test fun marksLieOverTheVideoAndTouchNothingElse() {
        val w = 4; val h = 4
        val argb = IntArray(w * h).also { it[0] = 0xFFFFFFFF.toInt(); it[1] = 0xFFFFFFFF.toInt(); it[4] = 0xFFFFFFFF.toInt(); it[5] = 0xFFFFFFFF.toInt(); it[10] = 0x80FF0000.toInt() }
        fun plane(n: Int, v: Int): ByteBuffer = ByteBuffer.allocateDirect(n).also { b -> repeat(n) { b.put(it, v.toByte()) } }
        val y = plane(6 * h, 16); val u = plane(3 * 2, 128); val v = plane(3 * 2, 128)
        Stencil(w, h, argb).onto(y, 6, u, 3, v, 3)
        fun at(b: ByteBuffer, i: Int) = b.get(i).toInt() and 255
        assertEquals("white", 235, at(y, 0)); assertEquals(235, at(y, 6 + 1))
        assertEquals("untouched", 16, at(y, 2)); assertEquals("the padding too", 16, at(y, 4))
        assertEquals("half red over black", 49, at(y, 2 * 6 + 2))
        assertTrue("reddish there", at(v, 3 + 1) > 135); assertEquals(128, at(v, 1))
        assertFalse(at(u, 3 + 1) > 128)
    }
}
