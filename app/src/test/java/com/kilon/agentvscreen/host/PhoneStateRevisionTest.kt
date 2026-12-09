package com.kilon.agentvscreen.host

import android.app.Application
import com.kilon.agentvscreen.core.TaskLog
import com.kilon.agentvscreen.core.VScreenRules
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneStateRevisionTest {
    @Test(timeout = 30_000L) fun taskCardsChangeOncePerCommandAndEndAndAreDetachedFromWriter() {
        val ctx = RuntimeEnvironment.getApplication()
        TaskLog.init(ctx)
        val start = TaskLog.revision.value
        TaskLog.onCommand("local-fixture", "main", listOf("status"), "OK", 0)
        assertEquals(start, TaskLog.revision.value)
        TaskLog.onCommand("local-fixture", "main", listOf("look"), "OK", 0)
        assertEquals(start + 1, TaskLog.revision.value)
        val initial = TaskLog.cards(60).single()
        assertTrue(initial.running)
        assertEquals(1, initial.commands)
        assertEquals(initial, TaskLog.cards(60).single())
        TaskLog.onCommand("local-fixture", "main", listOf("look"), "TEST_ERROR", 1)
        assertEquals(start + 2, TaskLog.revision.value)
        val second = TaskLog.cards().single()
        assertEquals(2, second.commands)
        assertEquals(1, initial.commands)
        assertNotEquals(initial, second)

        TaskLog.onTurnEnd("local-fixture", byUser = true)
        TaskLog.onTurnEnd("local-fixture", byUser = true)
        assertEquals(start + 3, TaskLog.revision.value)
        val ended = TaskLog.cards().single()
        assertFalse(ended.running)
        assertTrue(ended.stoppedByUser)
        assertTrue(second.running)
        TaskLog.flushForTest(10_000L)
        assertTrue(File(ctx.filesDir, "tasks/log.jsonl").readText().contains("local-fixture"))
        TaskLog.init(ctx)
        val restored = TaskLog.cards().single()
        assertEquals(ended.id, restored.id)
        assertEquals(ended.end, restored.end)
        assertEquals(ended.commands, restored.commands)
        assertEquals(ended.lastCode, restored.lastCode)
    }

    @Test(timeout = 30_000L) fun livenessSuppressesRepeatedForegroundStateButPublishesNewFailureAndFreeze() {
        Liveness.foregroundOk()
        val ok = Liveness.revision.value
        Liveness.foregroundOk()
        assertEquals(ok, Liveness.revision.value)
        Liveness.foregroundFailed("fixture")
        Liveness.foregroundFailed("fixture")
        assertEquals(ok + 1, Liveness.revision.value)
        assertFalse(Liveness.foreground)
        Liveness.noteScreenOnFreeze(3_000L, System.currentTimeMillis())
        assertEquals(ok + 2, Liveness.revision.value)
        assertEquals(3_000L, Liveness.lastScreenOnFreezeMs)
        Liveness.foregroundOk()
    }

    @Test(timeout = 30_000L) fun addingEditingAndRemovingSchedulesPublishCommittedChangesOnly() {
        val ctx = RuntimeEnvironment.getApplication()
        Wake.resetForTest()
        val baseline = Wake.revision.value
        val entry = Wake.add(ctx, "fixture", "11:00", 10, "local-fixture", "main", "fixture-agent").entry
        assertEquals(baseline + 1, Wake.revision.value)
        val first = Wake.cards(ctx).single()
        assertTrue(first.on)
        Wake.arm(ctx)
        Wake.edit(ctx, entry.agentId, entry.name, entry.text, entry.forMin, true)
        assertEquals(baseline + 1, Wake.revision.value)
        assertEquals(first, Wake.cards(ctx).single())
        Wake.edit(ctx, entry.agentId, entry.name, entry.text, entry.forMin, false)
        assertEquals(baseline + 2, Wake.revision.value)
        assertFalse(Wake.cards(ctx).single().on)
        assertEquals(1, Wake.remove(ctx, entry.name, entry.agentId))
        assertEquals(0, Wake.remove(ctx, entry.name, entry.agentId))
        assertEquals(baseline + 3, Wake.revision.value)
        assertTrue(Wake.cards(ctx).isEmpty())
    }

    @Test(timeout = 30_000L) fun watchCardRemainsEqualUntilVisibleStatusActuallyChanges() {
        val ctx = RuntimeEnvironment.getApplication()
        VScreenRules.init(ctx)
        VScreenRules.resetForTest()
        val spec = VScreenRules.Spec("fixture", "local-fixture", "fixture", null, 1_000L, 60_000L,
            wake = false, notify = false, agentId = "fixture-agent")
        val live = VScreenRules.start(spec, object : VScreenRules.Host {
            override fun check(l: VScreenRules.Live, d: com.kilon.agentvscreen.core.VScreenDisplay): String? = null
        })
        try {
            // Stop the evaluator's real worker so its clock and background reading cannot race the assertions.
            val worker = requireNotNull(live.thread)
            worker.interrupt()
            worker.join(2_000L)
            assertFalse(worker.isAlive)
            VScreenRules.updateStatus(live, "fixture status")
            val first = VScreenRules.cards.value
            assertEquals("fixture status", first.single().status)
            VScreenRules.updateStatus(live, "fixture status")
            assertTrue(first === VScreenRules.cards.value)
            VScreenRules.updateStatus(live, "fixture changed")
            assertEquals("fixture changed", VScreenRules.cards.value.single().status)
            assertEquals("fixture status", first.single().status)
            assertTrue(VScreenRules.stop(spec.agentId, spec.name))
            assertTrue(VScreenRules.cards.value.single().stopped)
            assertEquals(1, VScreenRules.clearEnded(spec.agentId, spec.name))
            assertTrue(VScreenRules.cards.value.isEmpty())
        } finally {
            VScreenRules.resetForTest()
        }
    }
}
