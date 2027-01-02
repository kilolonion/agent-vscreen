package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.host.LanFinder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The question `vscreen` asks a local network (shout in vscreen.sh) and the phone's answer. */
class LanFinderTest {
    private val nonce = "0123456789abcdef01234567"
    private fun name(key: String, at: Long) = "avs1.$at.$nonce.${Tokens.sha256("$key\n$at\n$nonce\nfind\n$key")}"
    private fun packet(name: String) = byteArrayOf(0, 1) + name.toByteArray() + byteArrayOf(0) + "octet".toByteArray() + byteArrayOf(0)

    @Test fun onlyAReadRequestIsAQuestion() {
        val p = packet("avs1.1.2.3")
        assertEquals("avs1.1.2.3", LanFinder.request(p, p.size))
        assertNull(LanFinder.request(byteArrayOf(0, 2) + p.drop(2), p.size)); assertNull(LanFinder.request(p, 5)); assertNull("no end", LanFinder.request(ByteArray(40) { 1 }.also { it[0] = 0 }, 40))
    }

    @Test fun thePhoneAnswersItsOwnComputersAndNobodyElse() {
        val url = "https://192.168.1.7:18765"; val now = 1_800_000_000L
        val a = LanFinder.answer(name("mine", now - 20), now, listOf("other", "mine"), url)!!
        assertArrayEquals("one TFTP data block", byteArrayOf(0, 3, 0, 1), a.copyOf(4)); assertTrue("and the last", a.size < 516)
        assertEquals("${Tokens.sha256("mine\n$nonce\nfound\n$url\nmine")} $url\n", String(a, 4, a.size - 4))
        assertNull("not a token of this phone", LanFinder.answer(name("stranger", now), now, listOf("mine"), url))
        assertNull("heard and said again later", LanFinder.answer(name("mine", now - 400), now, listOf("mine"), url))
        for (bad in listOf("", "avs1", "avs1.x.$nonce.0", "avs2" + name("mine", now).drop(4), name("mine", now).dropLast(1))) assertNull(bad, LanFinder.answer(bad, now, listOf("mine"), url))
    }
}
