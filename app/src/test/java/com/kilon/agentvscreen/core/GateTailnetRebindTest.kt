package com.kilon.agentvscreen.core

import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class GateTailnetRebindTest {

    private fun freePort(addr: String = "127.0.0.1"): Int =
        ServerSocket(0, 1, InetAddress.getByName(addr)).use { it.localPort }

    @Test
    fun isTailnetMatchesCgnatRangeOnly() {
        assertTrue(Gate.isTailnet(InetAddress.getByName("100.64.0.1")))
        assertTrue(Gate.isTailnet(InetAddress.getByName("100.67.93.118")))
        assertTrue(Gate.isTailnet(InetAddress.getByName("100.127.255.254")))
        assertFalse(Gate.isTailnet(InetAddress.getByName("100.63.255.255")))
        assertFalse(Gate.isTailnet(InetAddress.getByName("100.128.0.1")))
        assertFalse(Gate.isTailnet(InetAddress.getByName("127.0.0.1")))
        assertFalse(Gate.isTailnet(InetAddress.getByName("192.168.1.1")))
    }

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
                    out.write(Gate.ACCEPT_ACK_BYTE)
                    out.flush()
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
            tailnetEndpoint = { Gate.TailnetEndpoint(tailAddr, 25) },
            tailWatchMs = 50L,
            allowLoopbackTailnetPeer = true,
        )

        try {
            gate.setTailnet(true, testToken)
            val bound = gate.start(wantPort, internalPort, "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35)
            assertEquals(wantPort, bound)
            assertEquals("127.0.0.2", gate.tailAddress)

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
            assertTrue("preface must start with 0x01 and token, got: $preface", preface.startsWith("${Gate.TAIL_PREFACE_BYTE.toChar()}$testToken "))
            assertTrue("preface must end with local tail address, got: $preface", preface.endsWith(" 127.0.0.2"))
            assertEquals("GET /v2/ping HTTP/1.1", receivedReqLine.get())

            val st = gate.statusJson()
            assertEquals("127.0.0.2", st.getString("tail_address"))
            assertEquals(bound, st.getInt("tail_port"))
        } finally {
            gate.stop()
            runCatching { internalServer.close() }
            internalThread.join(1_000)
        }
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
                        out.write(Gate.ACCEPT_ACK_BYTE)
                        out.flush()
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
            tailnetEndpoint = { Gate.TailnetEndpoint(tailAddr, ifIndex.get()) },
            tailWatchMs = 40L,
            allowLoopbackTailnetPeer = true,
        )

        try {
            gate.setTailnet(true, "rebind-token")
            val bound = gate.start(wantPort, internalPort, "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35)
            assertEquals(wantPort, bound)
            assertEquals("127.0.0.2", gate.tailAddress)

            // Simulate Tailscale tun0 teardown/rebuild with the exact same IP but a new kernel ifIndex.
            ifIndex.set(11)
            Thread.sleep(150)
            assertEquals("127.0.0.2", gate.tailAddress)

            Socket().use { s ->
                s.connect(InetSocketAddress(tailAddr, bound), 2_000)
                s.soTimeout = 3_000
                s.getOutputStream().write("GET /v2/ping HTTP/1.1\r\nHost: 127.0.0.2:$bound\r\n\r\n".toByteArray(Charsets.US_ASCII))
                s.getOutputStream().flush()
                assertTrue(s.getInputStream().read() >= 0)
            }
            assertTrue(reboundSeen.await(2, TimeUnit.SECONDS))

            // Turning tailnet off closes the tailnet listener cleanly.
            assertNull(gate.setTailnet(false, ""))
            assertNull(gate.tailAddress)
            assertTrue(gate.statusJson().isNull("tail_address"))
        } finally {
            gate.stop()
            runCatching { internalServer.close() }
            internalThread.join(1_000)
        }
    }

    @Test
    fun serviceGateBinderSupportsSetTailnetOp6() {
        val svc = VScreenDisplayService().apply { ownAppUidFn = { android.os.Binder.getCallingUid() } }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
            data.writeInt(6)
            data.writeInt(0) // disabled
            data.writeString("")
            assertTrue(svc.transact(VScreenDisplayService.GATE, data, reply, 0))
            reply.setDataPosition(0)
            assertEquals(0, reply.readInt())
            assertEquals("", reply.readString())
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
