package com.kilon.agentvscreen.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Tests for Gate public MCP wake-forwarder (op 8/9) and GateTunnels security & state handoff. */
class GatePublicWakeTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun freePort(): Int = ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", 0)); it.localPort }

    @Test fun publicForwarderWakesSleepingAppAndRelaysPendingRequest() {
        val now = AtomicLong(1_000L)
        val wakeCalls = AtomicInteger(0)
        val mainListen = freePort()
        val mainInternal = freePort()
        val pubListen = freePort()
        var lateInternalServer: ServerSocket? = null
        lateinit var gate: Gate
        val shell = Gate.Shell { argv, _ ->
            if (argv.contains("start-foreground-service")) {
                wakeCalls.incrementAndGet()
                // Simulate HostService waking up and bringing up PublicServer on a fresh internal port.
                Thread({
                    Thread.sleep(60)
                    val ss = ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
                    }
                    lateInternalServer = ss
                    val newPort = ss.localPort
                    Thread({
                        val s = ss.accept()
                        s.use { sock ->
                            GateSeal.answer(sock)
                            val line = sock.getInputStream().bufferedReader().readLine()
                            sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\n$line".toByteArray())
                            sock.getOutputStream().flush()
                        }
                    }, "fake-pub-server").apply { isDaemon = true; start() }
                    gate.beat()
                    gate.configurePublic(pubListen, newPort)
                }, "fake-wake").apply { isDaemon = true; start() }
            }
            0
        }
        gate = Gate(
            service = null,
            clock = Gate.Clock { now.get() },
            shell = shell,
            startWatchThread = false,
            holdFile = File(tmp.root, "hold.txt"),
        )
        try {
            val boundMain = gate.configure(mainListen, mainInternal, "com.kilon.agentvscreen", "com.kilon.agentvscreen", 35, emptySet(), "")
            assertTrue(boundMain > 0)
            // Configure public listener with internalPort=0 (app is asleep!).
            val boundPub = gate.configurePublic(pubListen, 0)
            assertEquals(pubListen, boundPub)
            // Advance clock past heartbeat stale threshold so Gate knows app is sleeping.
            now.addAndGet(Gate.BEAT_STALE_MS + 5_000L)

            val response = Socket("127.0.0.1", pubListen).use { c ->
                c.soTimeout = 5_000
                c.getOutputStream().write("PING\n".toByteArray())
                c.getOutputStream().flush()
                c.getInputStream().bufferedReader().readText()
            }
            assertTrue("Expected woke response, got: $response", response.contains("PING"))
            assertTrue("Expected wake command to run", wakeCalls.get() >= 1)
            assertEquals(pubListen, gate.statusJson().optInt("public_port"))
        } finally {
            gate.stop()
            runCatching { lateInternalServer?.close() }
        }
        assertEquals(0, gate.pubBoundPort)
    }

    @Test fun gateTunnelsEnforcesBinaryAllowlistAndStateSyncRoundtrip() {
        val pkg = "com.kilon.agentvscreen"
        assertTrue(GateTunnels.isAllowedBinary("/data/app/~~abc/$pkg-xyz/lib/arm64/libtsbridge.so", pkg))
        assertTrue(GateTunnels.isAllowedBinary("/data/app/~~abc/$pkg-xyz/lib/arm64/libcloudflared.so", pkg))
        assertFalse(GateTunnels.isAllowedBinary("/system/bin/sh", pkg))
        assertFalse(GateTunnels.isAllowedBinary("/data/app/~~abc/$pkg-xyz/lib/arm64/libevil.so", pkg))
        assertFalse(GateTunnels.isAllowedBinary("/tmp/libtsbridge.so", pkg))

        assertTrue(GateTunnels.isValidStateKey("tailscale"))
        assertTrue(GateTunnels.isValidStateKey("tailscale-0123456789ab"))
        assertTrue(GateTunnels.isValidStateKey("cloudflared"))
        assertTrue(GateTunnels.isValidStateKey("ngrok"))
        assertFalse(GateTunnels.isValidStateKey("../etc"))
        assertFalse(GateTunnels.isValidStateKey("tailscale/nested"))

        val stageDir = tmp.newFolder("stage")
        val stateDir = tmp.newFolder("state")
        val appDir = tmp.newFolder("appfiles")
        val gt = GateTunnels(
            ownPkg = pkg,
            versionCode = 112,
            uidProvider = { 2000 },
            stagingRoot = stageDir,
            stateRoot = stateDir,
        )
        val rawBytes = "fake-tailscale-node-key-v1".toByteArray()
        val payload = JSONObject()
            .put("b64", Base64.getEncoder().encodeToString(rawBytes))
            .put("mtime", 1_700_000_000_000L)
            .toString()
        assertTrue(gt.pushState(appDir.absolutePath, "tailscale", payload, userId = 0))
        val pulled = gt.pullState(appDir.absolutePath, "tailscale", userId = 0)
        assertTrue(pulled.isNotBlank())
        val pulledBytes = Base64.getDecoder().decode(JSONObject(pulled).getString("b64"))
        assertEquals("fake-tailscale-node-key-v1", String(pulledBytes))

        assertTrue(gt.wipeState(appDir.absolutePath, "tailscale", userId = 0))
        assertEquals("", gt.pullState(appDir.absolutePath, "tailscale", userId = 0))
    }
}
