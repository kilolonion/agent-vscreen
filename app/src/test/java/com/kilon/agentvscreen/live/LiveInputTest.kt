package com.kilon.agentvscreen.live

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.TreeMap

class LiveInputTest {
    private val gesture = LiveGesture()
    private val page = PageGuard()
    private fun frame(at: Long, value: (Int, Int) -> Int): LivePicture {
        val bytes = ByteBuffer.allocate(176 * 160)
        for (y in 0 until 160) for (x in 0 until 160) bytes.put(y * 176 + x, value(x / 8, y / 8).toByte())
        return LivePicture(160, 160, 320, 320, 1, 2, Luma.sample(bytes, 176, 160, 160, at))
    }
    private val old = frame(10) { _, _ -> 240 }
    private val changed = frame(30) { _, _ -> 30 }
    private fun moved(latest: LivePicture, seen: LivePicture = old, again: Boolean = false) =
        page.moved(seen, latest, 160, 160, again)

    @Test fun cancelResetsADragAndItsKeysBeforeTheNextMove() {
        gesture.resolve(LiveCommand.Hold("ctrl"))
        gesture.downOn = 9
        val cancelled = ArrayList<Int>()
        gesture.cancel { cancelled += it }
        gesture.cancel { cancelled += it }
        gesture.move(LiveCommand.Move(Axis.To(20.0), Axis.To(50.0)), old)
        assertEquals(listOf(9), cancelled)
        assertNull("the move now points, it cannot drag", gesture.downOn)
        assertTrue(gesture.held.isEmpty())
        assertEquals(LiveCommand.Type("c"), gesture.resolve(LiveCommand.Press("", "c")))
    }

    @Test fun namedReleasesDoNotInterfereAndBareReleaseTakesTheFingerFirst() {
        gesture.downOn = 9
        gesture.resolve(LiveCommand.Hold("Control"))
        assertEquals(LiveCommand.Up, gesture.resolve(LiveCommand.Release()))
        assertEquals(listOf("ctrl"), gesture.held)
        assertEquals(LiveCommand.Up, gesture.resolve(LiveCommand.Up))
        assertEquals(listOf("ctrl"), gesture.held)
        assertEquals(LiveCommand.Pause(0), gesture.resolve(LiveCommand.Release("a")))
        assertEquals(listOf("ctrl"), gesture.held)
        assertNotEquals(LiveCommand.Up, gesture.resolve(LiveCommand.Release("ctrl")))
        assertTrue(gesture.held.isEmpty())
        assertEquals(9, gesture.downOn)
        gesture.downOn = null
        gesture.resolve(LiveCommand.Hold("shift"))
        gesture.resolve(LiveCommand.Release())
        assertTrue(gesture.held.isEmpty())
    }

    @Test fun relativeMotionRoundsOnlyTheFinalPosition() {
        gesture.move(LiveCommand.Move(Axis.To(1.25), Axis.To(30.0)), old)
        repeat(10) { gesture.move(LiveCommand.Move(Axis.By(0.2), Axis.By(-0.2)), old) }
        assertEquals(7, gesture.x)
        assertEquals(56, gesture.y)
    }

    @Test fun onlyModifiedWheelTurnsBecomeZoom() {
        val up = LiveCommand.Scroll(0, -120)
        val down = LiveCommand.Scroll(0, 120)
        assertEquals(up, gesture.resolve(up))
        for (key in listOf("Ctrl", "Cmd")) {
            gesture.resolve(LiveCommand.Hold(key))
            fun zoom(c: LiveCommand) = (gesture.resolve(c) as LiveCommand.Pinch).scale
            assertTrue(zoom(up) > 1 && zoom(down) < 1)
            assertTrue(zoom(LiveCommand.Scroll(0, -240)) > zoom(up))
            assertEquals(3f, zoom(LiveCommand.Scroll(0, -9000)))
            assertEquals(0.3f, zoom(LiveCommand.Scroll(0, 9000)))
            assertTrue(zoom(LiveCommand.Press("", "+")) > 1)
            assertTrue(zoom(LiveCommand.Press("=", "")) > 1)
            assertTrue(zoom(LiveCommand.Press("-", "")) < 1)
            assertEquals(LiveCommand.Key("ctrl+c"), gesture.resolve(LiveCommand.Press("", "C")))
            gesture.resolve(LiveCommand.Release(key))
            assertEquals(down, gesture.resolve(down))
            assertTrue(zoom(LiveCommand.Press("$key++", "")) > 1)
            assertTrue(zoom(LiveCommand.Press("$key+-", "")) < 1)
        }
    }

    @Test fun aKeyIsNamedAndNeverANumber() {
        fun press(key: String) = gesture.resolve(LiveCommand.Press(key, ""))
        assertEquals(LiveCommand.Key("112"), press("Forward_Delete"))
        assertEquals(LiveCommand.Key("123"), press("End"))
        for (code in listOf("66", "26", "223", "ctrl+66")) assertNull(code, press(code)) // Enter, power, sleep
    }

    @Test fun aPlaceIsTheSameUnlessItsPictureSaysOtherwise() {
        assertTrue(old.same(old.copy(), 160, 160))
        assertFalse(old.same(changed, 160, 160))
        assertTrue(old.same(changed.copy(content = null), 160, 160))
        assertTrue(old.copy(content = null).same(changed, 160, 160))
    }

    @Test fun aWheelBurstZoomsOnceAtItsTargetButCannotSwallowAnotherPointerMove() {
        val at = LiveCommand.Move(Axis.To(25.5), Axis.To(80.0))
        fun wheel(move: LiveCommand.Move, dy: Int) = LiveStep("wheel", 10, listOf(move, LiveCommand.Scroll(0, dy)))
        val merged = Live.mergedWheel(wheel(at, -60), wheel(at, -60))!!
        gesture.resolve(LiveCommand.Hold("ctrl"))
        gesture.move(merged.commands.first() as LiveCommand.Move, old)
        assertEquals(51 to 160, gesture.x to gesture.y)
        assertEquals(LiveCommand.Pinch(1.25f), gesture.resolve(merged.commands.last()))
        assertNull(Live.mergedWheel(merged, wheel(at.copy(x = Axis.To(1.0)), -60)))
        val relative = wheel(at.copy(x = Axis.By(1.0)), -60)
        assertNull(Live.mergedWheel(relative, relative))
    }

    @Test fun onlyEarlierContentIsComparedAndReplaysAreTheSameContent() {
        assertFalse(moved(changed))
        page.completed(20)
        assertFalse(moved(old.copy()))
        assertFalse(moved(changed, again = true))
        assertFalse(moved(changed, frame(20) { _, _ -> 240 }))
        assertTrue(moved(changed))
        assertTrue(page.stale(LiveCommand.Type("wrong field"), old.copy()))
        assertTrue(page.stale(LiveCommand.Key("enter"), frame(9) { _, _ -> 240 }))
        assertTrue(page.stale(LiveCommand.Down, old))
        for (c in listOf(LiveCommand.Up, LiveCommand.Release(), LiveCommand.Pause(1), LiveCommand.Erase(null))) assertFalse(page.stale(c, old))
        assertFalse(page.stale(LiveCommand.Tap, changed))
        assertFalse("another animation frame, no intervening input", moved(changed, frame(15) { _, _ -> 240 }))
    }

    /** Pixels, not cells. Lines of text are strokes two or three pixels wide, as in a video of a phone page. */
    private fun page(at: Long, pixel: (Int, Int) -> Int): LivePicture {
        val bytes = ByteBuffer.allocate(176 * 160)
        for (y in 0 until 160) for (x in 0 until 160) bytes.put(y * 176 + x, pixel(x, y).toByte())
        return LivePicture(160, 160, 320, 320, 1, 2, Luma.sample(bytes, 176, 160, 160, at))
    }
    private fun text(seed: Int, paper: Int = 250, ink: Int = 20): (Int, Int) -> Int {
        val r = java.util.Random(seed.toLong())
        val dark = Array(160) { BooleanArray(160) }
        for (top in listOf(48, 72, 96)) for (left in 0 until 160 step 22) if (r.nextInt(5) > 0) repeat(5) {
            val wide = 2 + r.nextInt(2); val along = r.nextInt(18)
            for (i in 0 until 20) for (j in 0 until wide) {
                val (x, y) = if (it % 2 == 0) left + i to top + along + j else left + along + j to top + i
                if (x < 160) dark[y][x] = true
            }
        }
        return { x, y -> if (dark[y][x]) ink else paper }
    }

    @Test fun anotherLineOfTextIsAnotherTarget() {
        for ((paper, ink) in listOf(250 to 20, 18 to 235)) for (seed in 1..12) {
            page.completed(20)
            assertTrue("$paper $seed", moved(page(30, text(seed + 100, paper, ink)), page(10, text(seed, paper, ink))))
        }
        page.completed(20)
        assertTrue("another photo", moved(page(30) { _, _ -> 90 }, page(10) { _, _ -> 170 }))
    }

    @Test fun aPressedRowARippleOrACaretIsNoOtherTarget() {
        for ((paper, ink, tint) in listOf(Triple(250, 20, 0), Triple(18, 235, 255))) for (seed in 1..6) {
            val seen = text(seed, paper, ink)
            fun tinted(v: Int) = v + (tint - v) * 12 / 100
            val later = mapOf<String, (Int, Int) -> Int>(
                "row" to { x, y -> if (y in 40..120) tinted(seen(x, y)) else seen(x, y) },
                "ripple" to { x, y -> if ((x - 80) * (x - 80) + (y - 80) * (y - 80) < 26 * 26) tinted(seen(x, y)) else seen(x, y) },
                "caret" to { x, y -> if (x in 80..82 && y in 66..94) 100 else seen(x, y) },
                "elsewhere" to { x, y -> if (x < 40) 128 else seen(x, y) },
            )
            page.completed(20)
            for ((what, now) in later) assertFalse("$what $paper $seed", moved(page(30, now), page(10, seen)))
        }
    }

    @Test fun anUnevenEdgeIsSampledToo() {
        val bytes = ByteBuffer.allocate(20 * 13)
        val one = Luma.sample(bytes, 20, 17, 13, 1)
        assertFalse(one.moved(Luma.sample(bytes, 20, 17, 13, 2), 319, 319, LivePicture(17, 13, 320, 320, 1, 2)))
    }

    @Test fun aReplayedStillKeepsItsCaptureAndControlIdentityDespiteANewStamp() {
        LiveScreen().use { screen ->
            screen.book(1000, old)
            screen.book(1020, old)
            screen.book(1040, changed.copy(epoch = 2))
            val (exact, content) = screen.decision(1020)
            assertSame(old, exact)
            assertSame(old.content, content?.content)
            val (early, prior) = screen.decision(1030)
            assertEquals(2L, early?.epoch)
            assertEquals(1L, prior?.epoch)
            assertEquals(1, screen.exact)
            assertEquals(1, screen.neighbour)
            assertTrue(screen.rejected(1020, 10))
            assertFalse(screen.rejected(1040, 10))
        }
    }

    @Test fun onAMissingStampTheContentNeverComesFromTheFuture() {
        val books = TreeMap(mapOf(1000L to old, 1020L to changed, 1050L to changed.copy()))
        assertSame(old, contentAt(books, 1000))
        assertSame(old, contentAt(books, 1010))
        assertNull(contentAt(books, 999))
        assertSame(books[1050], seen(books, 1010)) // Epoch still has the early-capture allowance.
    }
}
