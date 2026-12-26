package com.kilon.agentvscreen.live.rtc

import java.nio.ByteBuffer

/**
 * A see-through picture ([argb], [width] x [height]) made ready to lie over I420 frames of that size. What is drawn stays
 * for many frames and covers little of them, so the colours are worked out once and a frame costs only the covered pixels.
 */
internal class Stencil(val width: Int, val height: Int, argb: IntArray) {
    /** Covered pixels: row and column, what is left of the frame there (0..255), and what is added. */
    private class Plane(n: Int) { val at = IntArray(n); val keep = IntArray(n); val add = IntArray(n); var size = 0
        fun put(row: Int, col: Int, a: Int, v: Int) { at[size] = row shl 16 or col; keep[size] = 255 - a; add[size] = a * v; size++ }
        fun onto(b: ByteBuffer, stride: Int) {
            for (i in 0 until size) {
                val p = (at[i] ushr 16) * stride + (at[i] and 0xFFFF)
                b.put(p, (((b.get(p).toInt() and 255) * keep[i] + add[i] + 127) / 255).toByte())
            }
        }
    }

    private val y: Plane
    private val u: Plane
    private val v: Plane

    init {
        y = Plane(argb.count { it ushr 24 != 0 })
        val cw = (width + 1) / 2; val ch = (height + 1) / 2
        u = Plane(cw * ch); v = Plane(cw * ch)
        for (row in 0 until height) for (col in 0 until width) {
            val c = argb[row * width + col]
            val a = c ushr 24
            if (a != 0) y.put(row, col, a, ((66 * (c shr 16 and 255) + 129 * (c shr 8 and 255) + 25 * (c and 255) + 128) shr 8) + 16)
        }
        // A colour sample stands for four pixels: their colours, each as strong as it covers.
        for (row in 0 until ch) for (col in 0 until cw) {
            var a = 0; var r = 0; var g = 0; var b = 0; var n = 0
            for (dy in 0..1) for (dx in 0..1) {
                val py = row * 2 + dy; val px = col * 2 + dx
                if (py >= height || px >= width) continue
                val c = argb[py * width + px]; val ca = c ushr 24
                n++; a += ca; r += ca * (c shr 16 and 255); g += ca * (c shr 8 and 255); b += ca * (c and 255)
            }
            if (a == 0) continue
            r /= a; g /= a; b /= a
            u.put(row, col, a / n, ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128)
            v.put(row, col, a / n, ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128)
        }
    }

    fun onto(dataY: ByteBuffer, strideY: Int, dataU: ByteBuffer, strideU: Int, dataV: ByteBuffer, strideV: Int) {
        y.onto(dataY, strideY); u.onto(dataU, strideU); v.onto(dataV, strideV)
    }
}
