package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaddleRecognitionInputTest {
    @Test fun widthsKeepTheOldCeilingAndClamp() {
        assertEquals(8, PaddleRecognitionInput.widthFor(2, 100))
        assertEquals(74, PaddleRecognitionInput.widthFor(20, 13))
        assertEquals(3200, PaddleRecognitionInput.widthFor(2000, 2))
    }

    private fun pixels(index: Int, width: Int) = IntArray(width * 48) { p ->
        // Different channels, alpha, rows and input ordinals; no random seed or model needed.
        val y = p / width
        val x = p % width
        (x shl 24) or (((17 * x + 9 * y + index) and 255) shl 16) or
            (((121 * y + x + 11 * index) and 255) shl 8) or ((7 * x + 51 * index) and 255)
    }

    /** Reference: normalize each crop to an unpadded CHW array, then copy one row per channel. */
    private fun oldInput(batch: List<Int>, widths: IntArray, mw: Int): FloatArray {
        val input = FloatArray(batch.size * 3 * 48 * mw)
        for ((bi, i) in batch.withIndex()) {
            val w = widths[i]
            val plane = 48 * w
            val data = FloatArray(3 * plane)
            for ((j, p) in pixels(i, w).withIndex()) {
                data[j] = (p and 255) / 127.5f - 1f
                data[plane + j] = ((p shr 8) and 255) / 127.5f - 1f
                data[2 * plane + j] = ((p shr 16) and 255) / 127.5f - 1f
            }
            for (ch in 0 until 3) for (y in 0 until 48) {
                System.arraycopy(data, (ch * 48 + y) * w, input, ((bi * 3 + ch) * 48 + y) * mw, w)
            }
        }
        return input
    }

    @Test fun stableOrderBatchLimitsAndAllTensorBitsMatch() {
        // Eight widths of 300 fit the exact 2400 budget; the 9th cannot join. 3200 runs alone.
        val widths = intArrayOf(3200, 300, 301, 300, 300, 300, 300, 300, 300, 300, 300, 777, 600, 777)
        val expected = listOf(listOf(1, 3, 4, 5, 6, 7, 8, 9), listOf(10, 2, 12), listOf(11, 13), listOf(0))
        val reads = mutableListOf<Int>()
        var calls = 0
        PaddleRecognitionInput.forEachBatch(widths, { i ->
            reads += i
            pixels(i, widths[i])
        }) { indices, paddedWidth, tensor ->
            // No crop for a later inference may have been prepared yet.
            assertEquals(expected[calls], indices)
            val group = expected[calls++]
            assertEquals(group, reads)
            reads.clear()
            assertEquals(group.maxOf { widths[it] }, paddedWidth)
            val baseline = oldInput(group, widths, paddedWidth)
            assertTrue("BGR planes, row padding or pixel mapping changed", baseline.contentEquals(tensor))
        }
        assertEquals(expected.size, calls)
    }

    @Test fun emptyAndAbortedRunsDoNotReadFutureBatches() {
        PaddleRecognitionInput.forEachBatch(intArrayOf(), { error("unexpected read") }) { _, _, _ -> error("unexpected run") }
        var readCount = 0
        val broken = IllegalStateException("synthetic crop failure")
        val failure = runCatching {
            PaddleRecognitionInput.forEachBatch(intArrayOf(3200, 3200), { readCount++; throw broken }) { _, _, _ -> error("unexpected run") }
        }.exceptionOrNull()
        assertTrue(failure === broken)
        assertEquals(1, readCount)
    }
}
