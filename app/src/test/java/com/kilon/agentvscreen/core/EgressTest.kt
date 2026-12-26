package com.kilon.agentvscreen.core

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class EgressTest {
    private val local = InetAddress.getByName("127.0.0.1")
    /** Answers every connection with what it got, upside down in case. */
    private val server = ServerSocket(0, 8, local).also { s ->
        Thread { runCatching { while (true) { val c = s.accept(); Thread { c.use { val i = it.getInputStream(); val o = it.getOutputStream(); while (true) { val b = i.read(); if (b < 0) break; o.write(b.toChar().uppercaseChar().code) } } }.start() } } }.apply { isDaemon = true }.start()
    }
    private val egress = Egress(resolve = { if (it == "gone.test.org") throw java.net.UnknownHostException(it) else listOf(local) }, mayReach = { true }, tlsPort = server.localPort)

    @After fun done() { egress.closeAll(); server.close() }

    private fun ask(port: Int, head: String): Pair<Socket, String> {
        val s = Socket(local, port).apply { soTimeout = 5_000 }
        s.getOutputStream().write("$head\r\nHost: x\r\n\r\n".toByteArray())
        val b = StringBuilder(); while (!b.endsWith("\r\n\r\n")) { val c = s.getInputStream().read(); if (c < 0) break; b.append(c.toChar()) }
        return s to b.toString().substringBefore("\r\n")
    }

    @Test fun theProxyTunnelsToTheNamedHostsAndNowhereElse() {
        val port = egress.proxy(setOf("a.test.org", "gone.test.org"))
        val (s, ok) = ask(port, "CONNECT a.test.org:443 HTTP/1.1")
        assertEquals("HTTP/1.1 200 Connection established", ok)
        s.getOutputStream().write("hello".toByteArray()); s.shutdownOutput()
        assertEquals("HELLO", String(s.getInputStream().readBytes())); s.close()
        for (no in listOf("CONNECT b.test.org:443 HTTP/1.1", "CONNECT a.test.org:80 HTTP/1.1", "GET http://a.test.org/ HTTP/1.1", "CONNECT xa.test.org:443 HTTP/1.1"))
            assertEquals(no, "HTTP/1.1 403 Forbidden", ask(port, no).also { it.first.close() }.second)
        assertEquals("HTTP/1.1 502 Bad Gateway", ask(port, "CONNECT gone.test.org:443 HTTP/1.1").also { it.first.close() }.second)
        assertEquals("the same hosts, the same port", port, egress.proxy(setOf("gone.test.org", "a.test.org")))
    }

    @Test fun everyLocalSenderGetsItsOwnAnswers() {
        val far = DatagramSocket(InetSocketAddress(local, 0))
        val seen = java.util.Collections.synchronizedSet(HashSet<Int>())
        Thread { runCatching { val p = DatagramPacket(ByteArray(2_000), 2_000); while (true) { p.length = 2_000; far.receive(p); seen += p.port; far.send(p) } } }.apply { isDaemon = true }.start()
        val port = egress.forward(true, "127.0.0.1", far.localPort)
        val two = List(2) { DatagramSocket(InetSocketAddress(local, 0)).apply { soTimeout = 5_000 } }
        repeat(50) { i -> two.forEachIndexed { n, s ->
            val b = ByteArray(1_200) { (it + i + n).toByte() }
            s.send(DatagramPacket(b, b.size, local, port))
            val back = DatagramPacket(ByteArray(2_000), 2_000).also(s::receive)
            assertEquals("from the relay", port, back.port)
            assertArrayEquals(b, back.data.copyOf(back.length))
        } }
        assertEquals(2, seen.size)
        two.forEach { it.close() }; far.close()
    }

    @Test fun aTcpForwardLeadsToItsOneAddress() {
        val port = egress.forward(false, "127.0.0.1", server.localPort)
        Socket(local, port).use { it.getOutputStream().write("ice".toByteArray()); it.shutdownOutput(); assertEquals("ICE", String(it.getInputStream().readBytes())) }
        assertEquals(port, egress.forward(false, "127.0.0.1", server.localPort))
        assertNotEquals(port, egress.forward(true, "127.0.0.1", server.localPort))
    }

    @Test fun whatNobodyUsesClosesItself() {
        val e = Egress(idleMs = 100, resolve = { listOf(local) }, mayReach = { true })
        val ports = listOf(e.proxy(setOf("a.test.org")), e.forward(false, "127.0.0.1", 9))
        val until = System.nanoTime() + 8_000_000_000
        fun open(p: Int) = runCatching { Socket(local, p).close() }.isSuccess
        while (ports.any(::open) && System.nanoTime() < until) Thread.sleep(2_300)
        assertFalse(ports.any(::open))
    }

    @Test fun onlyPlainPublicAddressesAndNamesAreTaken() {
        val e = Egress()
        for (bad in listOf("127.0.0.1", "10.0.0.2", "192.168.1.1", "172.16.0.1", "100.64.0.1", "169.254.1.1", "0.0.0.0", "224.0.0.1", "::1", "fd00::1", "fe80::1", "example.org", "8.8.8.8 "))
            assertTrue(bad, runCatching { e.forward(true, bad, 443) }.isFailure)
        for (bad in listOf(emptySet(), setOf("localhost"), setOf("a.org/x"), setOf("a.org:80"))) assertTrue("$bad", runCatching { e.proxy(bad) }.isFailure)
        assertTrue(Egress.isPublic(InetAddress.getByName("8.8.8.8")) && Egress.isPublic(InetAddress.getByName("2606:4700::1")))
        assertNull(Egress.asked("nonsense\r\n\r\n".byteInputStream()))
        assertNull(Egress.asked("CONNECT a.org:443".byteInputStream()))
    }
}
