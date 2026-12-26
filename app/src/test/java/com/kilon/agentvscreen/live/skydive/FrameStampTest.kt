package com.kilon.agentvscreen.live.skydive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class FrameStampTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteBuffer.all() = ByteArray(remaining()).also { duplicate().get(it) }
    private val head = bytes("00000001 67 42 00000001 68 ce")
    private val slice = bytes("00000001 65 88 84")

    /** The message between the parameter sets and the slice, with H.264's inserted 3s taken out again. */
    private fun message(ntp: Long, us: Long): ByteArray {
        val out = FrameStamp.into(ByteBuffer.wrap(head + slice), ntp, us)!!.all()
        assertArrayEquals(head, out.copyOf(head.size))
        assertArrayEquals(slice, out.copyOfRange(out.size - slice.size, out.size))
        val sei = out.copyOfRange(head.size, out.size - slice.size)
        assertArrayEquals(bytes("00000001 06"), sei.copyOf(5))
        assertEquals(0x80.toByte(), sei.last())
        val clean = ArrayList<Byte>(); var zeros = 0
        for (b in sei.copyOfRange(5, sei.size - 1)) {
            if (zeros == 2) { check(b !in 0..2) { "start code inside the message" }; if (b.toInt() == 3) { zeros = 0; continue } }
            clean += b; zeros = if (b.toInt() == 0) zeros + 1 else 0
        }
        return clean.toByteArray()
    }

    @Test fun theStampComesOutAsItWentIn() {
        for (ms in listOf(0L, 1L, 7L, 250L, 999L)) {
            val ntp = 1_790_000_000_000L + FrameStamp.NTP_OFFSET_MS + ms
            val b = ByteBuffer.wrap(message(ntp, 123_456L))
            assertEquals(5, b.get().toInt()); assertEquals(40, b.get().toInt())
            b.position(18)
            val seconds = b.getInt().toLong() and 0xffffffffL
            val fraction = b.getInt().toLong() and 0xffffffffL
            assertEquals(ntp, seconds * 1000 + ((fraction * 1000) shr 32))
            assertEquals(123_456L, b.getLong())
            assertEquals(Long.MIN_VALUE, b.getLong())
            assertEquals(0, b.remaining())
        }
    }

    @Test fun parameterSetsAloneGetNoStamp() = assertNull(FrameStamp.into(ByteBuffer.wrap(head), 1, 1))
}
