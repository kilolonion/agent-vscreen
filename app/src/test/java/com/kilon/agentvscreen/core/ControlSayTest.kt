package com.kilon.agentvscreen.core

import android.os.Binder
import android.os.Parcel
import com.kilon.agentvscreen.host.Privileged
import com.kilon.agentvscreen.host.RootBackend
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the screen service is told about who may act, and when it is told late or not at all. */
@RunWith(RobolectricTestRunner::class)
class ControlSayTest {
    private val fence = InputFence()
    private val said = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, Boolean>>()
    /** Runs while the service has the message and has not answered. */
    @Volatile private var meanwhile: () -> Unit = {}
    private val via = Privileged.via
    private val before = BackgroundOperation.state.value
    private val service = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(VScreenDisplayService.DESCRIPTOR)
            if (code == VScreenDisplayService.FENCE) {
                val id = data.readInt(); val e = data.readLong(); val allowed = data.readInt() != 0
                said += e to allowed
                meanwhile().also { meanwhile = {} }
                val known = fence.set(id, e, allowed)
                reply!!.writeInt(0); reply.writeInt(0); reply.writeLong(known)
            } else reply!!.writeInt(0)
            return true
        }
    }
    @Before fun begin() {
        RootBackend.onBinder(service, 2000, VScreenDisplayService.PROTOCOL); Privileged.setViaForTest(Privileged.Via.ROOT)
        BackgroundOperation.updateStateForTest { it.copy(userStopped = false, takeoverSessionId = null) }
    }
    @After fun end() { RootBackend.resetForTest(); Privileged.setViaForTest(via); BackgroundOperation.updateStateForTest { before } }

    @Test fun aServiceThatOutlivedTheAppIsBroughtUpToDate() {
        fence.set(7, Control.epoch + 500, true)
        BackgroundOperation.updateStateForTest { it.copy(userStopped = true) }
        assertTrue(Control.say(7).isSuccess)
        assertTrue("ours went beyond it", Control.epoch > said.first().first + 500)
        assertFalse("the Stop holds", fence.admits(7, Control.epoch))
    }

    /** Said again with a newer epoch, the late "allow" would have undone the Stop. */
    @Test fun aLateAllowNeverCarriesAStopAway() {
        meanwhile = {
            BackgroundOperation.updateStateForTest { it.copy(userStopped = true) }
            fence.set(7, Control.bump(), false)
        }
        assertTrue(Control.say(7).isSuccess)
        assertFalse(fence.admits(7, Control.epoch))
        assertEquals("allowed, then what holds by now", listOf(true, false), said.map { it.second })
    }
}
