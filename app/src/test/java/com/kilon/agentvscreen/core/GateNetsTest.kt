package com.kilon.agentvscreen.core

import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Tests privileged [Gate] system-Tailscale forwarding, On-Demand wake over the tailnet listener,
 * same-IP VPN interface rebind (`ifIndex` change), and `VScreenDisplayService.GATE` op 6.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class GateNetsTest {

    private fun freePort(addr: String = "127.0.0.1"): Int =
        ServerSocket(0, 1, InetAddress.getByName(addr)).use { it.localPort }

    @Test
    fun gateTailnetWakesStaleAppAndSendsAuthenticatedPreface() {
        val now = AtomicLong(10_000L)
        val internalPort = freePort("127.0.0.1")
        val wantPort = freePort("127.0.0.2")
        val wakeCalls = AtomicInteger(0)
        val receivedPreface = AtomicReference<String?>(null)
        val receivedReqLine = AtomicReference<String?>(null)

        val internalServer = ServerSocket()
        internalServer.reuseAddress = true
        internalServer.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), internalPort), 16)
        val internalThread = Thread {
            runCatching {
                internalServer.accept().use { s ->
                    s.soTimeout = 3_000
                    val out = s.getOutputStream()
                    GateSeal.answer(s)
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
                    receivedPreface.set(reader.readLine())
                    receivedReqLine.set(reader.readLine())
                    val body = """{"ok":true}"""
                    val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    out.write(resp.toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
            }
        }.apply { isDaemon = true; start() }

        lateinit var gate: Gate
        val testToken = "unit-test-" + "tail-token"
        val tailAddr = InetAddress.getByName("127.0.0.2")
        gate = Gate(
            service = null,
            clock = { now.get() },
            shell = { _, _ ->
                if (wakeCalls.incrementAndGet() == 1) {
                    Thread {
                        Thread.sleep(30)
                        gate.beat()
                    }.apply { isDaemon = true; start() }
                }
                0
            },
            startWatchThread = false,
            findNets = { listOf(Nets.At(Net.TAILSCALE, tailAddr, 25)) },
            netWatchMs = 50L,
            peerOk = { _, _ -> true },
        )

        try {
            gate.setNets(setOf(Net.TAILSCALE), testToken)
            val bound = gate.start(wantPort, internalPort, "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35)
            assertEquals(wantPort, bound)
            assertEquals("127.0.0.2", gate.listening.single().at.host)

            // Make heartbeat stale to simulate On-Demand sleep / frozen app process.
            now.addAndGet(Gate.BEAT_STALE_MS + 500L)

            val resp = Socket().use { s ->
                s.connect(InetSocketAddress(tailAddr, bound), 2_000)
                s.soTimeout = 5_000
                s.getOutputStream().write("GET /v2/ping HTTP/1.1\r\nHost: 127.0.0.2:$bound\r\n\r\n".toByteArray(Charsets.US_ASCII))
                s.getOutputStream().flush()
                val buf = ByteArrayOutputStream()
                val tmp = ByteArray(1024)
                val inp = s.getInputStream()
                while (true) {
                    val n = inp.read(tmp)
                    if (n < 0) break
                    buf.write(tmp, 0, n)
                }
                buf.toString(Charsets.US_ASCII.name())
            }

            assertTrue("response should be 200 OK, got: $resp", resp.startsWith("HTTP/1.1 200 OK"))
            assertTrue("expected wake command to be invoked", wakeCalls.get() >= 1)
            val preface = receivedPreface.get().orEmpty()
            assertTrue("preface must start with 0x01 and token, got: $preface", preface.startsWith("${Gate.NET_PREFACE_BYTE.toChar()}$testToken "))
            assertTrue("preface names our address and the network, got: $preface", preface.endsWith(" 127.0.0.2 tailscale"))
            assertEquals("GET /v2/ping HTTP/1.1", receivedReqLine.get())

            val st = gate.statusJson()
            val l = com.kilon.agentvscreen.api.ApiServer.listeningOf(st.toString()).single()
            assertEquals(Triple(Net.TAILSCALE, "127.0.0.2", bound), Triple(l.net, l.host, l.port))
        } finally {
            gate.stop()
            runCatching { internalServer.close() }
            internalThread.join(1_000)
        }
    }

    /** Only the app holds the key for the local network: the Gate wakes it for an encrypted call and never answers in its place. */
    @Test
    fun theLocalNetworkWakesForTlsOnlyAndIsToldNothing() {
        val now = AtomicLong(10_000L); val wakes = AtomicInteger(0)
        val here = InetAddress.getByName("127.0.0.2"); val want = freePort("127.0.0.2")
        val gate = Gate(service = null, clock = { now.get() }, shell = { _, _ -> wakes.incrementAndGet(); 0 }, startWatchThread = false,
            findNets = { listOf(Nets.At(Net.LAN, here, 25)) }, netWatchMs = 50L, peerOk = { _, _ -> true })
        try {
            gate.setNets(setOf(Net.LAN), "unit-test-secret")
            val bound = gate.start(want, freePort(), "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35)
            now.addAndGet(Gate.BEAT_STALE_MS + 500L)
            fun say(first: ByteArray) = Socket().use { s ->
                s.connect(InetSocketAddress(here, bound), 2_000); s.soTimeout = 15_000
                s.getOutputStream().write(first)
                runCatching { s.getInputStream().readBytes().size }.getOrDefault(0)
            }
            assertEquals(0, say("GET /v2/ping HTTP/1.1\r\n\r\n".toByteArray())); assertEquals(0, wakes.get())
            assertEquals(0, say(byteArrayOf(0x16, 3, 1))); assertTrue(wakes.get() > 0)
        } finally { gate.stop() }
    }

    @Test
    fun gateTailnetRebindsWhenSameIpIfIndexChangesAndStopsWhenDisabled() {
        val now = AtomicLong(1_000L)
        val internalPort = freePort("127.0.0.1")
        val wantPort = freePort("127.0.0.2")
        val ifIndex = AtomicInteger(10)
        val tailAddr = InetAddress.getByName("127.0.0.2")
        val reboundSeen = CountDownLatch(1)

        val internalServer = ServerSocket()
        internalServer.reuseAddress = true
        internalServer.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), internalPort), 16)
        val internalThread = Thread {
            while (!internalServer.isClosed) {
                val s = try { internalServer.accept() } catch (_: Exception) { break }
                runCatching {
                    s.use { sock ->
                        val out = sock.getOutputStream()
                        GateSeal.answer(sock)
                        val body = """{"ok":true}"""
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray(Charsets.US_ASCII))
                        out.flush()
                        reboundSeen.countDown()
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        val gate = Gate(
            service = null,
            clock = { now.get() },
            shell = { _, _ -> 0 },
            startWatchThread = false,
            findNets = { listOf(Nets.At(Net.TAILSCALE, tailAddr, ifIndex.get())) },
            netWatchMs = 40L,
            peerOk = { _, _ -> true },
        )

        try {
            gate.setNets(setOf(Net.TAILSCALE), "rebind-token")
            val bound = gate.start(wantPort, internalPort, "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35)
            assertEquals(wantPort, bound)
            assertEquals("127.0.0.2", gate.listening.single().at.host)

            // Simulate Tailscale tun0 teardown/rebuild with the exact same IP but a new kernel ifIndex.
            val before = gate.listening.single().socket
            ifIndex.set(11)
            val deadline = System.currentTimeMillis() + 1_500L
            while (gate.listening.singleOrNull()?.socket.let { it == null || it === before } && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals("bound again on the new interface", 11, gate.listening.single().at.ifIndex)
            assertEquals("127.0.0.2", gate.listening.single().at.host)

            Socket().use { s ->
                s.connect(InetSocketAddress(tailAddr, bound), 2_000)
                s.soTimeout = 3_000
                s.getOutputStream().write("GET /v2/ping HTTP/1.1\r\nHost: 127.0.0.2:$bound\r\n\r\n".toByteArray(Charsets.US_ASCII))
                s.getOutputStream().flush()
                assertTrue(s.getInputStream().read() >= 0)
            }
            assertTrue(reboundSeen.await(2, TimeUnit.SECONDS))

            // Turning tailnet off closes the tailnet listener cleanly.
            assertTrue(gate.setNets(emptySet(), "").isEmpty())
            assertTrue(gate.listening.isEmpty())
            assertEquals(0, gate.statusJson().getJSONArray("listening").length())
        } finally {
            gate.stop()
            runCatching { internalServer.close() }
            internalThread.join(1_000)
        }
    }

    /** Reported: the phone left the Wi-Fi and its address stayed. The Gate's own watch had the name of the one that follows addresses, and stopped it. */
    @Test
    fun theAddressesAreFollowedWhileTheGateWatches() {
        val wifi = Nets.At(Net.LAN, InetAddress.getByName("127.0.0.2"), 24, "wlan0")
        val hotspot = Nets.At(Net.LAN, InetAddress.getByName("127.0.0.3"), 133, "wlan2")
        val has = AtomicReference(listOf(wifi, hotspot))
        val gate = Gate(service = null, clock = { System.currentTimeMillis() }, shell = { _, _ -> 0 }, startWatchThread = true, findNets = { has.get() }, netWatchMs = 40L, peerOk = { _, _ -> true })
        fun becomes(want: Set<String>) {
            val until = System.currentTimeMillis() + 3_000L
            while (gate.listening.map { it.at.host }.toSet() != want && System.currentTimeMillis() < until) Thread.sleep(20)
            assertEquals(want, gate.listening.map { it.at.host }.toSet())
        }
        try {
            gate.setNets(setOf(Net.LAN), "follow-token")
            assertTrue(gate.start(freePort("127.0.0.2"), freePort(), "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35) > 0)
            becomes(setOf("127.0.0.2", "127.0.0.3"))
            has.set(listOf(hotspot)); becomes(setOf("127.0.0.3"))
            has.set(listOf(hotspot, Nets.At(Net.LAN, InetAddress.getByName("127.0.0.4"), 25, "wlan0"))); becomes(setOf("127.0.0.3", "127.0.0.4"))
        } finally { gate.stop() }
    }

    /** Reported: the message for the agent was copied seconds after the phone had joined a Wi-Fi, and its address was missing. */
    @Test
    fun askingWhereItListensFindsANetworkJoinedJustNow() {
        fun at(host: String) = Nets.At(Net.LAN, InetAddress.getByName(host), 24, "wlan0")
        val has = AtomicReference(listOf(at("127.0.0.2")))
        val gate = Gate(service = null, shell = { _, _ -> 0 }, startWatchThread = false, findNets = { has.get() }, netWatchMs = 60_000L, peerOk = { _, _ -> true })
        fun told() = com.kilon.agentvscreen.api.ApiServer.listeningOf(gate.statusJson().toString()).map { it.host }
        try {
            gate.setNets(setOf(Net.LAN), "ask-token")
            val port = gate.start(freePort("127.0.0.2"), freePort(), "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35)
            assertEquals(listOf("127.0.0.2"), told())
            has.set(listOf(at("127.0.0.3"))); assertEquals(listOf("127.0.0.3"), told())
            Socket("127.0.0.3", port).close()
        } finally { gate.stop() }
    }

    /** Programs that look for devices knock at every port of a local network; each would have woken the sleeping app. */
    @Test
    fun aKnockWithoutARequestWakesNobody() {
        val wakes = AtomicInteger(0); val now = AtomicLong(10_000L)
        val gate = Gate(service = null, clock = { now.get() }, shell = { _, _ -> wakes.incrementAndGet(); 0 }, startWatchThread = false,
            findNets = { listOf(Nets.At(Net.LAN, InetAddress.getByName("127.0.0.2"), 3)) }, peerOk = { _, _ -> true })
        try {
            gate.setNets(setOf(Net.LAN), "knock-token")
            val port = gate.start(freePort("127.0.0.2"), freePort(), "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35)
            now.addAndGet(Gate.BEAT_STALE_MS + 500L); val before = wakes.get()
            repeat(3) { Socket("127.0.0.2", port).close() }
            Thread.sleep(400); assertEquals(before, wakes.get())
        } finally { gate.stop() }
    }

    @Test
    fun otherDevicesCannotTakeEveryPlace() {
        // The app side accepts and says nothing, so every connection stays open.
        val app = ServerSocket(0, 100, InetAddress.getByName("127.0.0.1"))
        val open = java.util.Collections.synchronizedList(ArrayList<Socket>())
        Thread { while (!app.isClosed) runCatching { app.accept().also { open += it; GateSeal.answer(it) } } }.apply { isDaemon = true; start() }
        val lan = InetAddress.getByName("127.0.0.2"); val want = freePort("127.0.0.2")
        val gate = Gate(service = null, shell = { _, _ -> 0 }, startWatchThread = false, findNets = { listOf(Nets.At(Net.LAN, lan, 3)) }, peerOk = { _, _ -> true })
        try {
            val port = gate.configure(want, app.localPort, "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35, setOf(Net.LAN), "s")
            fun stays(host: InetAddress) = Socket(host, port).let { s -> open += s; s.soTimeout = 300; try { s.getInputStream().read(); false } catch (_: java.net.SocketTimeoutException) { true } catch (_: java.io.IOException) { false } }
            repeat(Gate.MAX_CONN_REMOTE) { open += Socket(lan, port) }
            Thread.sleep(300)
            assertTrue("one more from outside is turned away", !stays(lan))
            assertTrue("this phone still gets in", stays(InetAddress.getByName("127.0.0.1")))
        } finally { gate.stop(); app.close(); open.toList().forEach { runCatching { it.close() } } }
    }

    @Test
    fun theServiceConfiguresTheGateInOneCall() {
        val svc = VScreenDisplayService().apply { ownAppUidFn = { android.os.Binder.getCallingUid() } }
        val data7 = Parcel.obtain()
        val reply7 = Parcel.obtain()
        try {
            val want = freePort("127.0.0.1")
            val internal = freePort("127.0.0.1")
            data7.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
            data7.writeInt(7)
            data7.writeInt(want)
            data7.writeInt(internal)
            data7.writeString(com.kilon.agentvscreen.BuildConfig.APPLICATION_ID)
            data7.writeString(com.kilon.agentvscreen.BuildConfig.APPLICATION_ID)
            data7.writeInt(35)
            data7.writeInt(0) // no network open
            data7.writeString("")
            data7.writeByteArray(GateSeal.key)
            assertTrue(svc.transact(VScreenDisplayService.GATE, data7, reply7, 0))
            reply7.setDataPosition(0)
            assertEquals(0, reply7.readInt())
            assertEquals(want, reply7.readInt())
        } finally {
            data7.recycle()
            reply7.recycle()
            val stopData = Parcel.obtain()
            val stopReply = Parcel.obtain()
            try {
                stopData.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                stopData.writeInt(2)
                svc.transact(VScreenDisplayService.GATE, stopData, stopReply, 0)
            } finally {
                stopData.recycle()
                stopReply.recycle()
            }
        }
    }

    @Test
    fun gateColdWakeAtomicallySwitchesInternalPortAndTailSecret() {
        val now = AtomicLong(10_000L)
        val oldInternalPort = freePort("127.0.0.1")
        val newInternalPort = freePort("127.0.0.1")
        val wantPort = freePort("127.0.0.2")
        val tailAddr = InetAddress.getByName("127.0.0.2")
        val receivedPreface = AtomicReference<String?>(null)

        val newInternalServer = ServerSocket()
        newInternalServer.reuseAddress = true
        newInternalServer.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), newInternalPort), 16)
        val newThread = Thread {
            runCatching {
                newInternalServer.accept().use { s ->
                    s.soTimeout = 3_000
                    val out = s.getOutputStream()
                    GateSeal.answer(s)
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
                    receivedPreface.set(reader.readLine())
                    reader.readLine()
                    val body = """{"ok":true}"""
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
            }
        }.apply { isDaemon = true; start() }

        lateinit var gate: Gate
        gate = Gate(
            service = null,
            clock = { now.get() },
            shell = { _, _ ->
                // Simulate new process coming up with a BRAND NEW internal port and tailnet secret.
                Thread {
                    Thread.sleep(25)
                    gate.configure(wantPort, newInternalPort, "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35, setOf(Net.TAILSCALE), "new-secret-v2")
                }.apply { isDaemon = true; start() }
                0
            },
            startWatchThread = false,
            findNets = { listOf(Nets.At(Net.TAILSCALE, tailAddr, 33)) },
            netWatchMs = 50L,
            peerOk = { _, _ -> true },
        )

        try {
            val bound = gate.configure(wantPort, oldInternalPort, "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35, setOf(Net.TAILSCALE), "old-secret-v1")
            assertEquals(wantPort, bound)
            assertEquals("127.0.0.2", gate.listening.single().at.host)
            // Heartbeat goes stale while old app dies; Gate stays alive on tailnet port.
            now.addAndGet(Gate.BEAT_STALE_MS + 500L)

            val resp = Socket().use { s ->
                s.connect(InetSocketAddress(tailAddr, bound), 2_000)
                s.soTimeout = 5_000
                s.getOutputStream().write("GET /v2/ping HTTP/1.1\r\nHost: 127.0.0.2:$bound\r\n\r\n".toByteArray(Charsets.US_ASCII))
                s.getOutputStream().flush()
                val buf = ByteArrayOutputStream()
                val tmp = ByteArray(1024)
                val inp = s.getInputStream()
                while (true) {
                    val n = inp.read(tmp)
                    if (n < 0) break
                    buf.write(tmp, 0, n)
                }
                buf.toString(Charsets.US_ASCII.name())
            }
            assertTrue("cold wake with rotated port+secret must succeed on first request, got: $resp", resp.startsWith("HTTP/1.1 200 OK"))
            assertEquals("${Gate.NET_PREFACE_BYTE.toChar()}new-secret-v2 127.0.0.1 127.0.0.2 tailscale", receivedPreface.get())
        } finally {
            gate.stop()
            runCatching { newInternalServer.close() }
            newThread.join(1_000)
        }
    }
}
