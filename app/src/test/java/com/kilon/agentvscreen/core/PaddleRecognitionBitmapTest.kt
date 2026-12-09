package com.kilon.agentvscreen.core

import android.graphics.Bitmap
import android.graphics.Rect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaddleRecognitionBitmapTest {
    @Test fun filteredCropsAndIdentityAliasesPreservePixelsAndSource() {
        val source = IntArray(64 * 48) { p -> 0xff000000.toInt() or ((p * 0x12345) and 0x00ffffff) }
        val frame = Bitmap.createBitmap(source, 64, 48, Bitmap.Config.ARGB_8888)
        try {
            // Whole bitmap (both operations may alias), unscaled slice and filtered interior crop.
            assertArrayEquals(source, PaddleRecognitionInput.pixels(frame, Rect(0, 0, 64, 48), 64))
            val slice = PaddleRecognitionInput.pixels(frame, Rect(9, 0, 27, 48), 18)
            assertEquals(source[9], slice.first())
            assertEquals(source[47 * 64 + 26], slice.last())

            val c = Rect(2, 7, 42, 30)
            val w = PaddleRecognitionInput.widthFor(c.width(), c.height())
            val sub = Bitmap.createBitmap(frame, c.left, c.top, c.width(), c.height())
            val scaled = Bitmap.createScaledBitmap(sub, w, 48, true)
            val old = IntArray(w * 48)
            scaled.getPixels(old, 0, w, 0, 0, w, 48)
            scaled.recycle()
            sub.recycle()
            assertArrayEquals(old, PaddleRecognitionInput.pixels(frame, c, w))

            for (bad in listOf(Rect(2, 1, 2, 3), Rect(-1, 0, 4, 8), Rect(0, 0, 65, 48))) {
                assertThrows(IllegalArgumentException::class.java) { PaddleRecognitionInput.pixels(frame, bad, 8) }
            }
            assertFalse(frame.isRecycled)
            assertEquals(source.last(), frame.getPixel(63, 47))
        } finally {
            frame.recycle()
        }
    }
}
