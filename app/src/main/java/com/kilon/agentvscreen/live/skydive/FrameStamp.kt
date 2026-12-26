package com.kilon.agentvscreen.live.skydive

import com.kilon.agentvscreen.live.LivePicture
import com.kilon.agentvscreen.live.rtc.ScreenVideo
import org.webrtc.EncodedImage
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Skydive tells pictures apart by a capture time carried inside the H.264 stream (an SEI message in front of the first
 * slice) and names that time, in NTP milliseconds, with every command. This writes the message.
 */
internal object FrameStamp {
    /** Payload type 5 (unregistered user data), 40 bytes, and the identifier Skydive looks for. */
    private val HEAD = "0528768bb58b6d65473fa68d5354494d4503".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    /** From 1900 (NTP) to 1970 (Unix). */
    const val NTP_OFFSET_MS = 2_208_988_800_000L
    private const val NAL_SEI: Byte = 6

    /** A copy of [sample] (Annex B) with the stamp in front of its first slice; null when it has none. */
    fun into(sample: ByteBuffer, ntpMs: Long, elapsedUs: Long): ByteBuffer? {
        val src = sample.slice()
        val cut = firstSlice(src) ?: return null
        val body = ByteBuffer.allocate(HEAD.size + 24).put(HEAD)
            .putInt((ntpMs / 1000).toInt())
            // Rounded up, so that the milliseconds come out the same when the fraction is cut again.
            .putInt(((((ntpMs % 1000) shl 32) + 999) / 1000).toInt())
            .putLong(elapsedUs).putLong(Long.MIN_VALUE).array()
        val out = ByteBuffer.allocateDirect(src.limit() + 8 + body.size * 3 / 2)
        out.put(src.duplicate().apply { limit(cut) })
        out.putInt(1).put(NAL_SEI)
        // Two zero bytes and then 0..3 would read as a start code: H.264 puts a 3 in between.
        var zeros = 0
        for (b in body) {
            if (zeros == 2 && b in 0..3) { out.put(3); zeros = 0 }
            out.put(b)
            zeros = if (b.toInt() == 0) zeros + 1 else 0
        }
        out.put(0x80.toByte())
        out.put(src.duplicate().apply { position(cut) })
        out.flip()
        return out.slice()
    }

    /** Where the start code of the first coded slice begins. */
    private fun firstSlice(b: ByteBuffer): Int? {
        for (i in 0 until b.limit() - 3) {
            if (b.get(i).toInt() != 0 || b.get(i + 1).toInt() != 0 || b.get(i + 2).toInt() != 1) continue
            if ((b.get(i + 3).toInt() and 31) in 1..5) return if (i > 0 && b.get(i - 1).toInt() == 0) i - 1 else i
        }
        return null
    }
}

/** Stamps every encoded frame and tells [sent] which picture went out under which stamp. */
internal class StampedEncoders(private val real: VideoEncoderFactory, private val sent: (Long, LivePicture) -> Unit) : VideoEncoderFactory {
    private val startNs = System.nanoTime()
    private val startNtpMs = System.currentTimeMillis() + FrameStamp.NTP_OFFSET_MS
    private var lastMs = 0L

    /** [ns] ([System.nanoTime]) on the clock the pictures carry, in seconds. */
    fun seconds(ns: Long): Double = (ns - startNs) / 1e9
    /** How long ago the picture stamped [ntpMs] was taken. */
    fun ageMs(ntpMs: Long): Long = startNtpMs + (System.nanoTime() - startNs) / 1_000_000 - ntpMs

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = real.supportedCodecs.filter { it.name == "H264" }.toTypedArray()

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? = real.createEncoder(info)?.let(::Stamped)

    private inner class Stamped(private val e: VideoEncoder) : VideoEncoder {
        private val pictures = ConcurrentHashMap<Long, LivePicture>()

        override fun initEncode(settings: VideoEncoder.Settings, cb: VideoEncoder.Callback): VideoCodecStatus =
            e.initEncode(settings) { image, info ->
                // The moment the picture was taken, not when the encoder was done with it: the service compares it with the
                // time of the model's last step to tell whether the picture shows what came of it.
                val taken = image.captureTimeNs.takeIf { it in startNs..System.nanoTime() } ?: System.nanoTime()
                val stamp = maxOf(startNtpMs + (taken - startNs) / 1_000_000, lastMs + 1).also { lastMs = it }
                val us = (stamp - startNtpMs) * 1000
                val stamped = FrameStamp.into(image.buffer, stamp, us)
                // Nothing to see in it: it goes on as it is, in the codec's own buffer.
                if (stamped == null) { cb.onEncodedFrame(image, info); return@initEncode }
                val timed = EncodedImage.builder().setBuffer(stamped) {}
                    .setEncodedWidth(image.encodedWidth).setEncodedHeight(image.encodedHeight).setCaptureTimeNs(image.captureTimeNs)
                    .setFrameType(image.frameType).setRotation(image.rotation).setQp(image.qp).createEncodedImage()
                try {
                    pictures.remove(image.captureTimeNs)?.let { sent(stamp, it) }
                    cb.onEncodedFrame(timed, info)
                } finally { timed.release() }
            }

        override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo): VideoCodecStatus {
            // Frames the codec dropped leave their entry behind.
            if (pictures.size > 64) pictures.clear()
            ScreenVideo.pictureOf(frame)?.let { pictures[frame.timestampNs] = it }
            return e.encode(frame, info)
        }

        override fun release(): VideoCodecStatus = e.release()
        override fun setRateAllocation(a: VideoEncoder.BitrateAllocation, fps: Int): VideoCodecStatus = e.setRateAllocation(a, fps)
        override fun setRates(p: VideoEncoder.RateControlParameters): VideoCodecStatus = e.setRates(p)
        override fun getScalingSettings(): VideoEncoder.ScalingSettings = e.scalingSettings
        override fun getResolutionBitrateLimits(): Array<VideoEncoder.ResolutionBitrateLimits> = e.resolutionBitrateLimits
        override fun getImplementationName(): String = e.implementationName
        override fun getEncoderInfo(): VideoEncoder.EncoderInfo = e.encoderInfo
        override fun isHardwareEncoder(): Boolean = e.isHardwareEncoder
    }
}
