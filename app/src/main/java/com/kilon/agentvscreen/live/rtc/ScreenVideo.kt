package com.kilon.agentvscreen.live.rtc

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.live.LiveMark
import com.kilon.agentvscreen.live.LivePainter
import com.kilon.agentvscreen.live.LivePicture
import com.kilon.agentvscreen.live.LiveScreen
import com.kilon.agentvscreen.live.Luma
import com.kilon.agentvscreen.live.Shape
import org.webrtc.CapturerObserver
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import org.webrtc.YuvHelper
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Feeds the background screen into a WebRTC video source: upright, scaled to [SHORT_SIDE], every frame knowing what it shows. */
internal class ScreenVideo(private val screen: LiveScreen, private val out: CapturerObserver) : LiveScreen.Sink {
    companion object {
        /** Small text on a phone page stays readable at this width; twice the pixels would double the heat of encoding. */
        const val SHORT_SIDE = 544

        /**
         * The size a [w] x [h] screen is sent in. Both sides in whole 16s: hardware encoders work in such blocks, and WebRTC
         * would otherwise cut the edges off, which moves every coordinate the model gives.
         */
        fun sizeFor(w: Int, h: Int): Pair<Int, Int> {
            val k = (SHORT_SIDE.toDouble() / minOf(w, h)).coerceAtMost(1.0)
            fun blocks(v: Int) = ((v * k / 16).roundToInt() * 16).coerceAtLeast(16)
            return blocks(w) to blocks(h)
        }

        fun pictureOf(f: VideoFrame): LivePicture? = (f.buffer as? Shot)?.picture
    }

    /**
     * The buffer keeps its [picture] on the way through WebRTC. A plain I420 buffer would come out of the native side as
     * another object; one of the "native" kind (the default of [VideoFrame.Buffer]) comes back as itself.
     */
    private class Shot(val picture: LivePicture, val yuv: VideoFrame.I420Buffer) : VideoFrame.Buffer {
        override fun getWidth() = yuv.width
        override fun getHeight() = yuv.height
        override fun toI420(): VideoFrame.I420Buffer { yuv.retain(); return yuv }
        override fun retain() = yuv.retain()
        override fun release() = yuv.release()
        override fun cropAndScale(cropX: Int, cropY: Int, cropW: Int, cropH: Int, w: Int, h: Int): VideoFrame.Buffer {
            val b = yuv.cropAndScale(cropX, cropY, cropW, cropH, w, h)
            val i = b.toI420()!!
            b.release()
            return Shot(picture.copy(width = w, height = h), i)
        }
    }

    private val lock = Any()
    /** The screen as it is, upright, without anything over it. */
    private var last: Shot? = null
    private val painter by lazy { LivePainter() }
    private var stencil: Pair<LiveScreen.Over, Stencil>? = null
    private var closed = false

    override fun frame(rgba: ByteBuffer, width: Int, height: Int, rowStride: Int, turn: Int, picture: LivePicture, at: Long) {
        val whole = JavaI420Buffer.allocate(width, height)
        // libyuv names the bytes from the high end: what Android calls RGBA_8888 is its ABGR.
        YuvHelper.ABGRToI420(rgba, rowStride, whole.dataY, whole.strideY, whole.dataU, whole.strideU, whole.dataV, whole.strideV, width, height)
        val (sw, sh) = sizeFor(width, height)
        val small = whole.cropAndScale(0, 0, width, height, sw, sh).also { whole.release() }
        val flat = small.toI420()!!.also { small.release() }
        val b = if (turn == 0) flat else turned(flat, turn).also { flat.release() }
        val content = Luma.sample(b.dataY, b.strideY, b.width, b.height, at)
        send(Shot(picture.copy(width = b.width, height = b.height, content = content), b))
    }

    private fun turned(b: VideoFrame.I420Buffer, turn: Int): VideoFrame.I420Buffer {
        val r = if (turn % 180 == 0) JavaI420Buffer.allocate(b.width, b.height) else JavaI420Buffer.allocate(b.height, b.width)
        YuvHelper.I420Rotate(b.dataY, b.strideY, b.dataU, b.strideU, b.dataV, b.strideV,
            r.dataY, r.strideY, r.dataU, r.strideU, r.dataV, r.strideV, b.width, b.height, turn)
        return r
    }

    /** Takes over [b]. */
    private fun send(b: Shot) = synchronized(lock) {
        if (closed || (last?.picture?.content?.at ?: -1) > b.picture.content!!.at) { b.release(); return@synchronized }
        last?.release()
        last = b
        screen.latest = b.picture
        push(b)
    }

    private fun push(b: Shot) {
        val f = VideoFrame(Shot(b.picture, drawnOver(b.yuv)), 0, System.nanoTime())
        try { out.onFrameCaptured(f) } finally { f.release() }
    }

    /** [b] with the marks and the pointer on it: a copy, or [b] itself when there is nothing to draw. The caller owns one reference. */
    private fun drawnOver(b: VideoFrame.I420Buffer): VideoFrame.I420Buffer {
        val over = screen.over
        if (over.empty) { stencil = null; b.retain(); return b }
        val s = stencil?.takeIf { it.first === over && it.second.width == b.width && it.second.height == b.height }?.second
            ?: Stencil(b.width, b.height, drawn(over, b.width, b.height)).also { stencil = over to it }
        val c = JavaI420Buffer.allocate(b.width, b.height)
        copy(b.dataY, b.strideY, c.dataY, c.strideY, b.width, b.height)
        copy(b.dataU, b.strideU, c.dataU, c.strideU, (b.width + 1) / 2, (b.height + 1) / 2)
        copy(b.dataV, b.strideV, c.dataV, c.strideV, (b.width + 1) / 2, (b.height + 1) / 2)
        s.onto(c.dataY, c.strideY, c.dataU, c.strideU, c.dataV, c.strideV)
        return c
    }

    private fun copy(from: ByteBuffer, stride: Int, to: ByteBuffer, toStride: Int, w: Int, h: Int) {
        val src = from.duplicate(); val dst = to.duplicate()
        for (row in 0 until h) { src.limit(row * stride + w).position(row * stride); dst.position(row * toStride); dst.put(src) }
    }

    private fun drawn(over: LiveScreen.Over, w: Int, h: Int): IntArray {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        painter.marks(c, w.toFloat(), h.toFloat(), over.marks, subtitles = true)
        // The pointer a desktop would show: black, as the model knows it.
        over.pointer?.let { painter.pointer(c, it.x * w, it.y * h, painter.unit(w.toFloat(), h.toFloat()), it.down, Color.BLACK) }
        return IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h); bitmap.recycle() }
    }

    override fun cover(picture: LivePicture, words: String) = synchronized(lock) {
        if (closed) return@synchronized
        val (w, h) = sizeFor(picture.screenWidth, picture.screenHeight)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap).apply { drawColor(Color.DKGRAY) }
        painter.marks(c, w.toFloat(), h.toFloat(), listOf(LiveMark("cover", Shape.Words(words, null, null))), subtitles = true)
        val b = JavaI420Buffer.allocate(w, h)
        Stencil(w, h, IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h); bitmap.recycle() }).onto(b.dataY, b.strideY, b.dataU, b.strideU, b.dataV, b.strideV)
        send(Shot(picture.copy(width = w, height = h, content = Luma.sample(b.dataY, b.strideY, w, h, Clock.monoMs())), b))
    }

    override fun again() = synchronized(lock) { if (!closed) last?.let { push(it) } }

    override fun forget() = synchronized(lock) { last?.release(); last = null }

    fun close() = synchronized(lock) { closed = true; last?.release(); last = null }
}
