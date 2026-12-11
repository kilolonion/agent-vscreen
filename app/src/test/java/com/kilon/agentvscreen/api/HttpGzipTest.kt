package com.kilon.agentvscreen.api

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

class HttpGzipTest {
    private fun json(n: Int) = ApiServer.Resp(200, "application/json; charset=utf-8", ("{\"text\":\"" + "第 2 轮 tap 条目 5 ".repeat(n) + "\"}").toByteArray())
    private fun gunzip(b: ByteArray) = GZIPInputStream(b.inputStream()).use { it.readBytes() }

    @Test fun acceptEncodingIsReadWithQualities() {
        assertTrue(HttpCore.acceptsGzip("gzip, deflate, br"))
        assertTrue(HttpCore.acceptsGzip("br;q=1.0, GZIP;q=0.5"))
        assertTrue(HttpCore.acceptsGzip("*"))
        assertFalse(HttpCore.acceptsGzip(null))
        assertFalse(HttpCore.acceptsGzip("identity"))
        assertFalse(HttpCore.acceptsGzip("gzip;q=0"))
        assertFalse(HttpCore.acceptsGzip("*, gzip;q=0"))
        assertFalse(HttpCore.acceptsGzip("br, *;q=0"))
    }

    @Test fun aRemoteJsonReplyGoesCompressedAndComesBackTheSame() {
        val r = json(200)
        val w = HttpCore.gzipFor(remote = true, acceptEncoding = "gzip, deflate", r = r)
        assertEquals("gzip", w.headers["Content-Encoding"])
        assertEquals("Accept-Encoding", w.headers["Vary"])
        assertTrue(w.body.size < r.body.size)
        assertArrayEquals(r.body, gunzip(w.body))
        assertEquals(r.status, w.status)
        assertEquals(r.type, w.type)
    }

    @Test fun whatIsNotCompressed() {
        val big = json(200)
        assertSame(big, HttpCore.gzipFor(remote = false, acceptEncoding = "gzip", r = big))
        assertSame(big, HttpCore.gzipFor(remote = true, acceptEncoding = null, r = big))
        val small = json(1)
        assertSame(small, HttpCore.gzipFor(remote = true, acceptEncoding = "gzip", r = small))
        val jpeg = ApiServer.Resp(200, "image/jpeg", ByteArray(4096) { (it * 7).toByte() })
        assertSame(jpeg, HttpCore.gzipFor(remote = true, acceptEncoding = "gzip", r = jpeg))
        val sse = ApiServer.Resp.sse { }
        assertSame(sse, HttpCore.gzipFor(remote = true, acceptEncoding = "gzip", r = sse))
        val encoded = ApiServer.Resp(200, "text/plain", big.body, mapOf("content-encoding" to "br"))
        assertSame(encoded, HttpCore.gzipFor(remote = true, acceptEncoding = "gzip", r = encoded))
        val random = java.util.Random(1).let { rnd -> ApiServer.Resp(200, "text/plain", ByteArray(8192).also { rnd.nextBytes(it) }) }
        assertSame(random, HttpCore.gzipFor(remote = true, acceptEncoding = "gzip", r = random))
    }

    @Test fun theWriterCountsWhatWentOutAndSaysItIsGzip() {
        val r = HttpCore.gzipFor(remote = true, acceptEncoding = "gzip", r = json(200))
        val out = ByteArrayOutputStream()
        val n = HttpCore.writeResponse(out, r, "test")
        val bytes = out.toByteArray()
        assertEquals(bytes.size.toLong(), n)
        val head = String(bytes, 0, bytes.indexOfFirstCrlfCrlf(), Charsets.ISO_8859_1)
        assertTrue(head.contains("Content-Encoding: gzip"))
        assertTrue(head.contains("Content-Length: ${r.body.size}"))
    }

    @Test fun wireStatsSumsByPlace() {
        WireStats.reset()
        try {
            WireStats.record(WireStats.Via.PUBLIC, raw = 50_000, sent = 33_000, gzipped = true, streamed = false)
            WireStats.record(WireStats.Via.PUBLIC, raw = 2_000, sent = 2_200, gzipped = false, streamed = true)
            WireStats.record(WireStats.Via.LOCAL, raw = 100, sent = 300, gzipped = false, streamed = false)
            val s = WireStats.summary().lines()
            assertEquals(2, s.size)
            assertTrue(s[0], s[0].startsWith("local: 1 replies"))
            assertTrue(s[1], s[1].startsWith("public: 2 replies, 35 KiB sent (bodies 51 KiB before compression), 1 gzip, 1 streamed, largest 33 KiB"))
            assertEquals(WireStats.Via.PUBLIC, WireStats.viaOf(public = true, remote = true))
            assertEquals(WireStats.Via.TAILNET, WireStats.viaOf(public = false, remote = true))
            assertEquals(WireStats.Via.LOCAL, WireStats.viaOf(public = false, remote = false))
        } finally {
            WireStats.reset()
        }
    }

    private fun ByteArray.indexOfFirstCrlfCrlf(): Int {
        for (i in 0 until size - 3) if (this[i] == '\r'.code.toByte() && this[i + 1] == '\n'.code.toByte() && this[i + 2] == '\r'.code.toByte() && this[i + 3] == '\n'.code.toByte()) return i
        return size
    }
}
