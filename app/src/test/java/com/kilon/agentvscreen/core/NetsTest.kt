package com.kilon.agentvscreen.core

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Test

class NetsTest {
    private fun ip(a: String) = InetAddress.getByName(a)
    private fun link(name: String, vararg a: String, index: Int = 7, up: Boolean = true, p2p: Boolean = false, bits: Int = 24) =
        Nets.Link(name, index, a.map { ip(it) to bits }, up, pointToPoint = p2p)
    private fun find(net: Net, vararg l: Nets.Link, privileged: Boolean = true) = Nets.find(setOf(net), l.toList(), privileged).map { it.host }

    @Test fun theMobileNetworkIsNeverListenedOn() {
        val mobile = arrayOf(link("rmnet_data0", "10.20.30.40"), link("ccmni1", "192.168.5.5"), link("v4-rmnet_data0", "192.0.0.4"), link("rmnet_data2", "100.72.1.1"), link("p2p-wlan0-0", "192.168.49.1"))
        for (n in Net.entries) assertTrue("$n", find(n, *mobile).isEmpty())
    }

    @Test fun theLocalNetworkIsWifiCableAndHotspot() {
        assertEquals(listOf("192.168.1.7", "192.168.43.1", "10.0.0.5"), find(Net.LAN, link("wlan0", "fe80::1", "192.168.1.7"), link("swlan0", "192.168.43.1"), link("eth0", "10.0.0.5"), link("tun0", "10.126.126.2")))
        assertTrue("down, and public addresses", find(Net.LAN, link("wlan0", "192.168.1.7", up = false), link("wlan1", "8.8.8.8")).isEmpty())
    }

    @Test fun easyTierIsAPrivateAddressOfATunnel() {
        val l = arrayOf(link("tun0", "10.126.126.2"), link("wlan0", "192.168.1.7"))
        assertEquals(listOf("10.126.126.2"), find(Net.EASYTIER, *l))
        assertTrue("Tailscale's range is Tailscale's", find(Net.EASYTIER, link("tun0", "100.64.0.9")).isEmpty())
        assertTrue(find(Net.TAILSCALE, *l).isEmpty())
        assertEquals("both at once, each once", setOf(Net.EASYTIER to "10.126.126.2", Net.LAN to "192.168.1.7"), Nets.find(Net.entries.toSet(), l.toList(), true).map { it.net to it.host }.toSet())
    }

    @Test fun tailscaleIsTheAppsTunnelOrOneUnambiguousKernelDevice() {
        assertEquals(listOf("100.64.0.9"), find(Net.TAILSCALE, link("tun1", "fd00::1", "100.64.0.9"), privileged = false))
        val k = link("tailscale0", "fd00::1", "100.64.0.9", p2p = true)
        assertEquals(listOf("100.64.0.9"), find(Net.TAILSCALE, link("rmnet_data0", "100.64.0.10"), k))
        assertTrue("only for the privileged Gate", find(Net.TAILSCALE, k, privileged = false).isEmpty())
        assertTrue("its address on another link too", find(Net.TAILSCALE, k, link("rmnet_data0", "100.64.0.9")).isEmpty())
        for (bad in listOf(link("tailscale1", "100.64.0.9", p2p = true), link("tailscale0", "100.64.0.9"), link("tailscale0", "100.64.0.9", p2p = true, index = 0), link("tailscale0", "100.64.0.9", "100.64.0.8", p2p = true)))
            assertTrue(bad.name, find(Net.TAILSCALE, bad).isEmpty())
    }

    @Test fun onlyDevicesOfTheNetworkComeIn() {
        val et = Nets.At(Net.EASYTIER, ip("10.126.126.2"), 7, 24)
        assertTrue(Nets.peerOk(et, ip("10.126.126.9")))
        for (bad in listOf("10.126.127.9", "192.168.1.5", "8.8.8.8", "100.64.0.1")) assertFalse("$bad came by Wi-Fi to the tunnel's address", Nets.peerOk(et, ip(bad)))
        assertTrue("a bare /32 stands for /24", Nets.peerOk(et.copy(prefix = 32), ip("10.126.126.9")))
        assertTrue(Nets.peerOk(et.copy(prefix = 16), ip("10.126.127.9")))
        val lan = Nets.At(Net.LAN, ip("192.168.1.7"), 7)
        assertTrue(Nets.peerOk(lan, ip("192.168.2.5"))); assertFalse(Nets.peerOk(lan, ip("8.8.8.8"))); assertFalse(Nets.peerOk(lan, ip("fe80::2"))); assertFalse(Nets.peerOk(lan, null))
        assertTrue(Nets.isTailnet(ip("100.127.255.254"))); assertFalse(Nets.isTailnet(ip("100.128.0.1"))); assertFalse(Nets.isTailnet(ip("100.63.255.255")))
        assertEquals(setOf(Net.EASYTIER, Net.LAN), Net.of(Net.bits(setOf(Net.LAN, Net.EASYTIER)))); assertNull(Net.of("wan"))
    }

    @Test fun theSocketTableTellsWhoConnected() {
        val table = """  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
   0: 0100007F:494D 00000000:0000 0A 00000000:00000000 00:00000000 00000000  2000        0 1
   1: 0100007F:494D 0100007F:C350 01 00000000:00000000 00:00000000 00000000  2000        0 2
   2: 0100007F:C350 0100007F:494D 01 00000000:00000000 00:00000000 00000000 10321        0 3
   3: 0501A8C0:C351 0100007F:494D 01 00000000:00000000 00:00000000 00000000 10400        0 4"""
        assertEquals("the side that connected, not ours", 10321, NetRelay.uidIn(table, 50000, 18765))
        assertNull(NetRelay.uidIn(table, 50001, 18765)); assertNull(NetRelay.uidIn(table, 50000, 18766)); assertNull(NetRelay.uidIn("", 1, 2))
        assertEquals("tcp6", 10321, NetRelay.uidIn("  0: 0000000000000000FFFF00000100007F:C350 0000000000000000FFFF00000100007F:494D 01 0:0 0:0 0 10321 0 3", 50000, 18765))
    }

    @Test fun onlyAPrivateAddressIsTakenAsOne() {
        for (ok in listOf("10.126.126.2", "192.168.1.1", " 172.16.0.9 ")) assertEquals(ok.trim(), Nets.privateIp(ok))
        for (bad in listOf("", "8.8.8.8", "127.0.0.1", "10.1", "10.1.1.256", "phone", "10.1.1.1.1", "evil.example", "100.64.0.1")) assertNull(bad, Nets.privateIp(bad))
    }

    @Test fun listenersFollowTheAddresses() {
        fun at(host: String, net: Net, index: Int = 1) = Nets.At(net, ip(host), index)
        val now = java.util.concurrent.atomic.AtomicReference(listOf(at("127.0.0.2", Net.LAN), at("127.0.0.3", Net.EASYTIER)))
        val calls = CopyOnWriteArrayList<Net>()
        val l = NetListeners(LoopWatchdog(), "t", { now.get() }, 50L, {}) { s, a -> calls += a.net; s.close() }
        fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 3_000; while (!ok()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(20) } }
        fun reach(host: String, port: Int) = runCatching { Socket(host, port).use { it.getInputStream().read() } }.isSuccess
        val port = ServerSocket(0, 1, ip("127.0.0.2")).use { it.localPort }
        try {
            assertEquals(listOf("127.0.0.2", "127.0.0.3"), l.set(setOf(Net.LAN, Net.EASYTIER), listOf(port)).map { it.at.host })
            assertTrue(reach("127.0.0.2", port)); assertTrue(reach("127.0.0.3", port)); until("$calls") { calls.toSet() == setOf(Net.LAN, Net.EASYTIER) }
            val kept = l.bound[1].socket
            now.set(listOf(at("127.0.0.4", Net.LAN), at("127.0.0.3", Net.EASYTIER)))
            until("the new Wi-Fi address") { l.bound.any { it.at.host == "127.0.0.4" && it.alive } }
            assertFalse("the old address is closed", reach("127.0.0.2", port)); assertTrue("the other network is left alone", l.bound.any { it.socket === kept && it.alive })
            l.bound.first { it.at.host == "127.0.0.4" }.socket.close()
            until("a closed socket is opened again") { l.bound.any { it.at.host == "127.0.0.4" && it.alive } }
            l.set(emptySet(), listOf(port)); assertTrue(l.bound.isEmpty()); assertFalse(reach("127.0.0.3", port))
        } finally { l.stop() }
    }
}
