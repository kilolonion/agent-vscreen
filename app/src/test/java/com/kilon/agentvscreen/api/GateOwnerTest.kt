package com.kilon.agentvscreen.api

import android.os.Binder
import android.os.Parcel
import com.kilon.agentvscreen.core.VScreenDisplayService
import com.kilon.agentvscreen.host.Privileged
import com.kilon.agentvscreen.host.RootBackend
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Gate says whom it serves; nobody has to connect to a port to find out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GateOwnerTest {
    private val via = Privileged.via
    private val ops = java.util.concurrent.CopyOnWriteArrayList<Int>()
    @Volatile private var port = 0
    @Volatile private var inner = 0
    @Volatile private var failures = 0
    @Volatile private var silent = false
    private val gate = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != VScreenDisplayService.GATE) return false
            data.enforceInterface(VScreenDisplayService.DESCRIPTOR)
            val op = data.readInt(); ops += op
            if (silent) { reply!!.writeInt(1); reply.writeString("no answer"); return true }
            when (op) {
                7 -> if (failures-- > 0) { reply!!.writeInt(1); reply.writeString("lost") } else {
                    port = data.readInt(); inner = data.readInt()
                    reply!!.writeInt(0); reply.writeInt(port); reply.writeString("")
                }
                1 -> { reply!!.writeInt(0); reply.writeInt(port); reply.writeInt(inner) }
                3 -> { reply!!.writeInt(0); reply.writeString("""{"port":$port,"internal_port":$inner}""") }
                else -> reply!!.writeInt(0)
            }
            return true
        }
    }
    private val server by lazy {
        RootBackend.onBinder(gate, 2000, VScreenDisplayService.PROTOCOL)
        Privileged.setViaForTest(Privileged.Via.ROOT)
        assertTrue("the test needs a ready service", Privileged.isReady())
        ApiConfig.init(RuntimeEnvironment.getApplication())
        ApiServer(RuntimeEnvironment.getApplication())
    }
    @After fun end() { server.stop(); RootBackend.resetForTest(); Privileged.setViaForTest(via) }

    private fun start() = java.net.ServerSocket(0).use { it.localPort }.also { p -> Thread { server.start(p) }.apply { start(); join(10_000) } }

    /**
     * The service was up before the permission was granted, and listens by itself. (By way of root, whose service is there at
     * once. With Shizuku it has yet to be bound, which only a phone can show: gate.py and confirm_attack.py grant it that late.)
     */
    @Test fun permissionGrantedLaterStillGetsTheGate() {
        ApiConfig.init(RuntimeEnvironment.getApplication())
        val early = ApiServer(RuntimeEnvironment.getApplication())
        try {
            val p = java.net.ServerSocket(0).use { it.localPort }
            Thread { early.start(p) }.apply { start(); join(10_000) }
            assertFalse(early.usingGate); assertEquals(p, early.boundPort)
            RootBackend.onBinder(gate, 2000, VScreenDisplayService.PROTOCOL)
            Privileged.setViaForTest(Privileged.Via.ROOT)
            assertTrue(Privileged.isReady())
            Thread { early.start(p) }.apply { start(); join(10_000) }
            assertTrue("behind the gate now", early.usingGate); assertEquals(p, early.boundPort)
        } finally { early.stop() }
    }

    @Test fun aHeartbeatFindsAGateThatServesSomebodyElse() {
        val p = start()
        assertTrue(server.usingGate); assertEquals(p, server.boundPort)
        assertEquals(true, server.reachable())
        ops.clear()
        server.beat()
        assertEquals("a heartbeat, and nothing else", listOf(1), ops.toList())
        inner = 1 // replaced: it forwards to nobody
        assertEquals(false, server.reachable())
        val t = Thread { server.beat() }.apply { start(); join(10_000) }
        assertFalse(t.isAlive)
        assertTrue("set up again", 7 in ops)
        assertEquals(true, server.reachable())
    }

    @Test fun aLostAnswerToTheSetUpIsAskedForOnceMore() {
        failures = 1
        val p = start()
        assertEquals(2, ops.count { it == 7 })
        assertTrue(server.usingGate); assertEquals(p, server.boundPort)
    }

    @Test fun noAnswerIsNotTakenForLost() {
        start()
        silent = true; ops.clear()
        assertNull(server.reachable())
        assertFalse("nothing is torn down for it", server.heal("test"))
        repeat(3) { server.beat() }
        assertEquals(3, server.beatsLost)
        assertFalse(7 in ops)
        silent = false
        server.beat()
        assertEquals(0, server.beatsLost)
    }
}
