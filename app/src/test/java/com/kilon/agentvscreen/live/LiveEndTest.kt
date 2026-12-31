package com.kilon.agentvscreen.live

import com.kilon.agentvscreen.core.BackgroundOperation as BO
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.Delivery
import com.kilon.agentvscreen.core.InputReport
import com.kilon.agentvscreen.core.VScreenShell
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LiveEndTest {
    private val previous = BO.state.value
    private val injector = VScreenShell.injector
    @Before fun begin() = BO.updateStateForTest { it.copy(ownerSessionId = Live.SESSION, displayId = 9, operating = true) }
    @After fun restore() { BO.updateStateForTest { previous }; VScreenShell.injector = injector }

    @Test fun manualEndHidesBeforePageDisposalAndRevokesAnInputAlreadyReadingAhead() {
        var injections = 0
        VScreenShell.injector = object : VScreenShell.Injector by injector {
            override fun gesture(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int): InputReport {
                injections++
                return InputReport(Delivery.SENT)
            }
        }
        val plan = Control.epoch
        Control.withPlan(plan) {
            Control.admitInput()
            BO.endLive(manual = true, aside = false)
            val s = BO.state.value
            assertTrue(s.windowHidden)
            assertEquals(9, s.displayId)
            assertFalse(s.operating || s.userStopped)
            assertEquals(plan + 1, Control.epoch)
            assertEquals("CONTROL_CHANGED", assertThrows(BO.ActionError::class.java) { VScreenShell.tap(9, 8, 8) }.code)
            assertEquals(0, injections)
        }
        assertTrue(VScreenShell.tap(9, 8, 8).ok)
        assertEquals(1, injections)
    }

    @Test fun passiveEndPreservesTakeoverAndOnlyHidesAWindowTheSessionWasCovering() {
        BO.updateStateForTest { it.copy(takeoverSessionId = Live.SESSION) }
        val epoch = Control.epoch
        BO.endLive(manual = false, aside = false)
        assertFalse(BO.state.value.windowHidden)
        BO.endLive(manual = false, aside = true)
        assertTrue(BO.state.value.windowHidden)
        assertEquals(Live.SESSION, BO.state.value.takeoverSessionId)
        assertEquals(epoch, Control.epoch)
        BO.endLive(manual = true, aside = true)
        assertNull(BO.state.value.takeoverSessionId)
    }

    @Test fun neitherPathTouchesAnotherOwner() {
        BO.updateStateForTest { it.copy(ownerSessionId = "other", takeoverSessionId = "other") }
        val before = BO.state.value
        val epoch = Control.epoch
        for (manual in listOf(true, false)) BO.endLive(manual, aside = true)
        assertSame(before, BO.state.value)
        assertEquals(epoch, Control.epoch)
    }

    @Test fun immediateRestartCannotClaimTheScreenBeforeThePreviousCleanup() {
        val first = Live.Turn(); val second = Live.Turn(first); val third = Live.Turn(second)
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val cleaning = CountDownLatch(1); val go = CountDownLatch(1); val started = CountDownLatch(1)
        first.begin(); second.begin(); third.begin()
        third.worker.execute { order += "third"; started.countDown() }
        // Even a session stopped before its turn cannot let the third one overtake the first.
        second.end { order += "second" }
        first.end { cleaning.countDown(); go.await(); order += "first" }
        assertTrue(cleaning.await(2, TimeUnit.SECONDS))
        assertFalse(started.await(50, TimeUnit.MILLISECONDS))
        go.countDown()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("first", "second", "third"), order.toList())
        third.end {}
    }

    @Test fun aSessionStuckConnectingDoesNotHoldUpTheNext() {
        val old = Live.Turn(); val next = Live.Turn(old)
        val stuck = CountDownLatch(1); val started = CountDownLatch(1)
        var cut = true
        old.begin()
        old.worker.execute { stuck.countDown(); try { CountDownLatch(1).await(20, TimeUnit.SECONDS) } catch (_: InterruptedException) {} }
        assertTrue(stuck.await(2, TimeUnit.SECONDS))
        next.begin()
        next.worker.execute { started.countDown() }
        old.end { cut = Thread.currentThread().isInterrupted }
        assertTrue(started.await(300, TimeUnit.MILLISECONDS))
        assertFalse("the cleanup itself runs undisturbed", cut)
        next.end {}
    }
}
