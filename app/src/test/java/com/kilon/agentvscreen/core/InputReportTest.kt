package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is known of an input after it was sent, and a row of keys that may be cut short. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class InputReportTest {
    private var now = 0L
    private val log = ArrayList<String>()
    private var allowed = true
    private var cost = 1L
    private fun run(vararg keys: Pair<Int, Boolean>, until: Long = 100_000L, confirm: Boolean = true, taken: (String) -> Boolean = { true }): InputReport =
        KeyRun<String>({ now }, until, { allowed }, { e, _ -> now += cost; taken(e).also { if (it) log += e } }, { log += "cancel $it" })
            .run(keys.map { (k, down) -> KeyRun.Key(k, down, { (if (down) "+" else "-") + k }) }, confirm)

    @Test fun onlyWhatCertainlyNeverLeftMayBeSentAgain() {
        assertEquals(Delivery.SENT, InputReport.counted(4, 4, 1).delivery)
        assertEquals(Delivery.NOT_SENT, InputReport.counted(0, 4, 1).delivery)
        assertEquals(Delivery.UNKNOWN, InputReport.counted(3, 4, 1).delivery)
        assertEquals("the finger was down, the app may have acted on that", Delivery.UNKNOWN, InputReport.counted(4, 4, 1, dropped = true).delivery)
        assertEquals(Delivery.UNKNOWN, InputReport.failed(ServiceFault("no answer", "timeout")).delivery)
        assertEquals(Delivery.NOT_SENT, InputReport.failed(ServiceFault("busy", "busy").unsent()).delivery)
    }

    @Test fun aRowOfKeysGoesInWhole() {
        val r = run(1 to true, 1 to false, 2 to true, 2 to false)
        assertEquals(Delivery.SENT, r.delivery)
        assertEquals(listOf("+1", "-1", "+2", "-2"), log)
    }

    /** #164: 26 events of about 5 s each held the screen's input for two minutes. */
    @Test fun afterASlowEventNoFurtherKeyGoesDownAndTheHeldOnesComeUp() {
        cost = 5_092L
        val r = run(1 to true, 1 to false, 2 to true, 2 to false)
        assertEquals(listOf("+1", "-1"), log)
        assertEquals(Delivery.UNKNOWN, r.delivery); assertEquals(2, r.sent); assertEquals(4, r.of); assertEquals(5_092L, r.slowMs)
        log.clear()
        run(113 to true, 50 to true, 50 to false, 113 to false)
        assertEquals("a shortcut: the held one is let go as cancelled", listOf("+113", "cancel +113"), log)
    }

    @Test fun aSingleSlowKeyIsStillWhole() {
        cost = 5_092L
        assertEquals(Delivery.SENT, run(4 to true, 4 to false).delivery)
    }

    @Test fun theUsersStopEndsARowBetweenTwoKeys() {
        val r = run(1 to true, 1 to false, 2 to true, 2 to false) { if (it == "+2") allowed = false; true }
        assertEquals(listOf("+1", "-1", "+2", "cancel +2"), log)
        assertEquals(3, r.sent); assertFalse(r.delivery == Delivery.SENT)
    }

    @Test fun nothingNewStartsPastTheDeadline() {
        cost = 40L
        val r = run(1 to true, 1 to false, 2 to true, 2 to false, 3 to true, 3 to false, until = 100L)
        assertEquals(listOf("+1", "-1", "+2", "-2"), log)
        assertEquals(4, r.sent)
        assertTrue(InputReport.counted(0, 6, 0).delivery == Delivery.NOT_SENT)
    }

    @Test fun refusedAtOnceIsNotSent() {
        assertEquals(Delivery.NOT_SENT, run(1 to true, 1 to false) { false }.delivery)
        assertEquals("the last one, not confirmed", true, run(1 to true, 1 to false) { it != "-1" }.dropped)
    }

    @Test fun aKeyThatWasDownComesUpWhateverHappens() {
        val r = run(113 to true, 50 to true, 50 to false, 113 to false) { if (it == "+50") throw IllegalStateException("binder") else true }
        assertEquals(listOf("+113", "cancel +50", "cancel +113"), log)
        assertEquals(Delivery.UNKNOWN, r.delivery)
    }

    /** Counted again on the other side, a gesture the user cut short read as done: its cancel was an event like any other. */
    @Test fun theVerdictTravelsWithTheReport() {
        val p = android.os.Parcel.obtain()
        try {
            InputReport(Delivery.UNKNOWN, 2, 2, 5L).write(p); p.setDataPosition(0)
            assertEquals(InputReport(Delivery.UNKNOWN, 2, 2, 5L), InputReport.read(p))
        } finally { p.recycle() }
    }

    @Test fun aLateAllowDoesNotUndoAStop() {
        val f = InputFence()
        assertEquals(10L, f.set(7, 10, true))
        assertTrue(f.admits(7, 10))
        assertEquals(12L, f.set(7, 12, false))
        assertEquals("older: refused, and told what holds", 12L, f.set(7, 11, true))
        assertFalse(f.admits(7, 11)); assertFalse(f.admits(7, 12)); assertFalse(f.admits(7, 13))
        assertEquals(13L, f.set(7, 13, true))
        assertTrue(f.admits(7, 13)); assertFalse(f.admits(7, 12))
    }
}
