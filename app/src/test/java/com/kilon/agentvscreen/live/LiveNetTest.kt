package com.kilon.agentvscreen.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveNetTest {
    private fun fault(k: LiveFault.Kind) = LiveFault(k)

    @Test fun theShellGoesFirstOnlyWhenAVpnLeavesThisAppOutAndNeverAroundOne() {
        assertEquals(listOf(LiveWay.SHELL, LiveWay.DIRECT), LiveNet.ways(LiveNet.Vpn.OUT))
        assertEquals(listOf(LiveWay.DIRECT), LiveNet.ways(LiveNet.Vpn.IN))
        assertEquals("a proxy that is no VPN", listOf(LiveWay.DIRECT, LiveWay.SHELL), LiveNet.ways(LiveNet.Vpn.NONE))
    }

    @Test fun beingTurnedAwaySaysMoreThanNotArriving() {
        val exit = fault(LiveFault.Kind.EXIT); val net = fault(LiveFault.Kind.NETWORK)
        assertEquals(exit, LiveNet.telling(exit, net))
        assertEquals(exit, LiveNet.telling(net, exit))
        assertEquals(net, LiveNet.telling(null, net))
    }

    private val both = listOf(LiveWay.SHELL, LiveWay.DIRECT)

    @Test fun theNextWayStartsWhenTheFirstFailsOrDawdles() {
        val asked = java.util.Collections.synchronizedList(ArrayList<LiveWay>())
        assertEquals(LiveWay.SHELL, LiveNet.firstGood(both, 5_000) { asked += it }.first)
        assertEquals("the second was never needed", listOf(LiveWay.SHELL), asked.toList())
        assertEquals(LiveWay.DIRECT, LiveNet.firstGood(both, 5_000) { if (it == LiveWay.SHELL) throw fault(LiveFault.Kind.NETWORK) }.first)
        val t = System.nanoTime()
        assertEquals(LiveWay.DIRECT, LiveNet.firstGood(both, 100) { if (it == LiveWay.SHELL) Thread.sleep(3_000) }.first)
        assertTrue("did not wait for the slow one", System.nanoTime() - t < 2_000_000_000)
        assertEquals("slow, but the only one that works", LiveWay.SHELL, LiveNet.firstGood(both, 100) { if (it == LiveWay.SHELL) Thread.sleep(400) else throw fault(LiveFault.Kind.EXIT) }.first)
    }

    @Test fun withoutAWayTheTellingFailureIsKept() {
        val (way, f) = LiveNet.firstGood(both, 100) { throw if (it == LiveWay.SHELL) IllegalStateException() else fault(LiveFault.Kind.EXIT) }
        assertEquals(null, way); assertEquals(LiveFault.Kind.EXIT, f?.kind)
    }

    private val answer = listOf("v=0", "c=IN IP4 1.2.3.4", "m=audio 9 UDP/TLS/RTP/SAVPF 111",
        "a=candidate:1 1 udp 2130706431 1.2.3.4 3478 typ host ufrag abcd", "a=candidate:2 1 tcp 1671430143 1.2.3.4 443 typ host tcptype passive ufrag abcd",
        "m=video 9 UDP/TLS/RTP/SAVPF 96", "a=candidate:1 1 udp 2130706431 1.2.3.4 3478 typ host ufrag abcd", "a=candidate:3 1 udp 1 2606:4700::1 3478 typ host", "a=fingerprint:sha-256 AA", "").joinToString("\r\n")

    @Test fun everyAddressIsReachedThroughItsOwnLoopbackPort() {
        val asked = ArrayList<String>()
        val out = relayed(answer) { udp, ip, port -> asked += "$udp $ip $port"; if (':' in ip) null else if (udp) 40001 else 40002 }.split("\r\n")
        assertEquals("each address once", listOf("true 1.2.3.4 3478", "false 1.2.3.4 443", "true 2606:4700::1 3478"), asked)
        assertEquals(2, out.count { it == "a=candidate:1 1 udp 2130706431 127.0.0.1 40001 typ host ufrag abcd" })
        assertTrue("a=candidate:2 1 tcp 1671430143 127.0.0.1 40002 typ host tcptype passive ufrag abcd" in out)
        assertFalse("one that cannot be reached is not offered", out.any { "2606" in it })
        assertTrue("a=fingerprint:sha-256 AA" in out && out.last() == "")
    }

    @Test fun theOtherSideIsNotToldAboutLoopback() {
        val offer = "v=0\r\na=candidate:1 1 udp 1 192.168.1.5 5000 typ host\r\na=candidate:2 1 udp 1 127.0.0.1 5001 typ host\r\na=candidate:3 1 udp 1 ::1 5002 typ host\r\n"
        assertEquals("v=0\r\na=candidate:1 1 udp 1 192.168.1.5 5000 typ host\r\n", withoutLoopback(offer))
    }
}
