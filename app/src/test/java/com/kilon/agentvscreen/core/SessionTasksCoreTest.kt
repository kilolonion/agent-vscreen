package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.api.Turns
import com.kilon.agentvscreen.cmd.Call
import com.kilon.agentvscreen.cmd.waitOn
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import com.kilon.agentvscreen.host.ShizukuManager.ProcessResult
import org.robolectric.RuntimeEnvironment
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Real frame waits and ownership transitions, without a privileged display service. */
internal fun withTestDisplay(sid: String, block: (VScreenDisplay) -> Unit) {
    val old = BackgroundOperation.state.value
    val field = BackgroundOperation::class.java.getDeclaredField("display").apply { isAccessible = true }
    val previous = field.get(null)
    val d = VScreenDisplay.create(RuntimeEnvironment.getApplication(), "test", 320, 480, 160).getOrThrow()
    try {
        field.set(null, d)
        BackgroundOperation.updateStateForTest { it.copy(enabled = true, connection = BackgroundOperation.Connection.READY,
            displayId = d.displayId, ownerSessionId = sid, generation = d.generation) }
        block(d)
    } finally {
        field.set(null, previous)
        BackgroundOperation.updateStateForTest { old }
        d.release()
    }
}

@RunWith(RobolectricTestRunner::class)
class SessionTasksCoreTest {
    private val source = VScreenShell.taskSource
    private val focus = VScreenShell.taskFocus
    private val runner = VScreenShell.runner

    @After fun restore() {
        VScreenShell.taskSource = source
        VScreenShell.taskFocus = focus
        VScreenShell.runner = runner
    }

    private fun task(id: Int, pkg: String, visible: Boolean, type: Int = 1, top: String? = null) =
        VScreenRemoteDisplay.DisplayTask(id, "$pkg/.Home", visible, type, top)

    @Test fun releaseDuringWaitCannotRestoreTheOldOwnerOrEndANewerTurn() = withTestDisplay("a") { d ->
        val old = Turns.begin("a")
        val call = Call("a")
        try {
            val started = CountDownLatch(1)
            val waiting = java.util.concurrent.CompletableFuture.supplyAsync {
                Call.with(call) {
                    started.countDown()
                    runCatching { waitOn(d, null, 22_000, null) }.exceptionOrNull()
                }
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            BackgroundOperation.releaseOwnerForHandover("a")
            assertNull(BackgroundOperation.state.value.ownerSessionId)
            assertFalse("a" in BackgroundOperation.activeTurns.value)
            for (tick in 1..10) {
                if (waiting.isDone) break
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100))
                Thread.sleep(50)
            }
            val stop = waiting.get(1, TimeUnit.SECONDS) as BackgroundOperation.ActionError
            assertEquals("CONTROL_CHANGED", stop.code)
            Call.with(call) {
                val tail = runCatching { BackgroundOperation.agentAction("a", null, false, "tail") { fail() } }
                assertEquals("CONTROL_CHANGED", (tail.exceptionOrNull() as BackgroundOperation.ActionError).code)
            }
            assertFalse(BackgroundOperation.isTaskActive("a"))
            val b = Turns.begin("b")
            assertSame(d, BackgroundOperation.acquire("b", create = false))
            val newer = Turns.begin("a")
            Turns.endCommand(old)
            assertEquals("b", BackgroundOperation.state.value.ownerSessionId)
            assertNull(Turns.leftMs("a"))
            Turns.endCommand(newer)
            assertNotNull(Turns.leftMs("a"))
            Turns.endCommand(b)
        } finally {
            Turns.forceFinish("a"); Turns.forceFinish("b")
        }
    }

    @Test fun keepFocusesExactTaskRatherThanSendingALauncherIntent() {
        val a = task(4, "example.a", true)
        val b = task(5, "example.b", false)
        var rows = listOf(a, b)
        VScreenShell.taskSource = { if (it == 7) rows else error("unexpected display $it") }
        VScreenShell.runner = { _, _ -> error("KEEP must not issue a shell command for an existing task") }
        val calls = mutableListOf<Pair<Int, Int>>()
        VScreenShell.taskFocus = { id, d ->
            calls += id to d
            rows = listOf(b.copy(visible = true), a.copy(visible = false))
            Result.success(true)
        }
        assertTrue(VScreenShell.launch(7, "example.b", null, VScreenShell.LaunchMode.KEEP).ok)
        assertTrue(VScreenShell.launch(7, "example.b", null, VScreenShell.LaunchMode.KEEP).ok)
        assertEquals(listOf(5 to 7), calls)
    }

    @Test fun keepStartsMissingTaskOnTheSameDisplay() {
        var rows = listOf(task(4, "example.a", true))
        val calls = mutableListOf<List<String>>()
        VScreenShell.taskSource = { if (it == 7) rows else null }
        VScreenShell.taskFocus = { _, _ -> error("must not focus another display's task") }
        VScreenShell.runner = { argv, _ ->
            calls += argv.toList()
            if (argv.first() == "cmd") ProcessResult(0, "example.b/.Home", "")
            else {
                rows = listOf(task(5, "example.b", true), task(4, "example.a", false))
                ProcessResult(0, "Status: ok", "")
            }
        }
        assertTrue(VScreenShell.launch(7, "example.b", null, VScreenShell.LaunchMode.KEEP).ok)
        assertEquals(listOf("am", "start", "-W", "--display", "7", "--windowingMode", "1", "-f", "0x18000000", "-n", "example.b/.Home"), calls.last())
        assertEquals(listOf(5, 4), rows.map { it.taskId })
    }

    @Test fun anAppThatIsThereComesBackAsItWasAndAnotherIsStartedWithoutWaiting() {
        val rows = listOf(task(4, "example.a", true), task(5, "example.b", false))
        val focused = mutableListOf<Int>()
        val started = mutableListOf<List<String>>()
        VScreenShell.taskSource = { if (it == 7) rows else null }
        VScreenShell.taskFocus = { id, _ -> focused += id; Result.success(true) }
        VScreenShell.runner = { argv, _ -> started += argv.toList(); ProcessResult(0, if (argv.first() == "cmd") "example.c/.Home" else "Starting: Intent", "") }
        val t = System.nanoTime()
        assertTrue(VScreenShell.open(7, "example.a").ok)
        assertTrue("in front already", focused.isEmpty())
        assertTrue(VScreenShell.open(7, "example.b").ok)
        assertEquals(listOf(5), focused); assertTrue(started.isEmpty())
        assertTrue(VScreenShell.open(7, "example.c").ok)
        assertEquals("no -W: nobody waits for its first picture", listOf("am", "start", "--display", "7", "--windowingMode", "1", "-f", "0x18000000", "-n", "example.c/.Home"), started.last())
        assertTrue(VScreenShell.open(7, "example.b", "example.b.List").ok)
        assertEquals("another page of it than the one that is there", "example.b/.List", started.last().last())
        assertTrue("it did not come up yet, and that is not waited for", System.nanoTime() - t < 1_000_000_000L)
        VScreenShell.runner = { argv, _ -> ProcessResult(0, if (argv.first() == "cmd") "example.d/.Home" else "Error type 3", "") }
        assertEquals("LAUNCH_FAILED", VScreenShell.open(7, "example.d").code)
        VScreenShell.taskSource = { null }
        assertEquals("NOT_CONNECTED", VScreenShell.open(7, "example.a").code)
    }

    @Test fun aLaunchIsOverAsSoonAsTheAppIsThere() {
        val rows = listOf(task(5, "example.b", true))
        var asked = 0
        VScreenShell.taskSource = { if (it == 7 && ++asked >= 3) rows else emptyList() }
        VScreenShell.runner = { _, _ -> ProcessResult(0, "Status: ok", "") }
        val t = System.nanoTime()
        assertTrue(VScreenShell.launch(7, "example.b", ".Home").ok)
        assertTrue((System.nanoTime() - t) / 1_000_000 < 300)
    }

    @Test fun anAppSeenAtFullSizeIsNotMeasuredAtEveryLaunch() = withTestDisplay("a") { d ->
        var dumps = 0
        var scale = "1.0"
        VScreenShell.runner = { argv, _ ->
            if (argv.first() == "dumpsys") synchronized(this) { dumps++ }
            ProcessResult(0, if ("window" in argv) "  Window #1 Window{1 u0 example.full/.Home}:\n    mDisplayId=${d.displayId} rootTaskId=1\n    mGlobalScale=$scale\n" else "", "")
        }
        assertFalse(VScreenDownscale.afterLaunch(d, "example.full", again = false).scaled)
        assertEquals(2, dumps)
        assertFalse(VScreenDownscale.afterLaunch(d, "example.full", again = false).scaled)
        assertEquals("remembered", 2, dumps)
        scale = "1.17"
        assertTrue("asked for again", VScreenDownscale.afterLaunch(d, "example.full", again = true).scaled)

    }

    @Test fun successfulAmStartCannotVerifyAnUnreadableDisplay() {
        VScreenShell.taskSource = { null }
        VScreenShell.runner = { _, _ -> ProcessResult(0, "Status: ok", "") }
        val result = VScreenShell.launch(7, "example.b", ".Home")
        assertFalse(result.ok)
        assertEquals("NOT_CONNECTED", result.code)
    }

    @Test fun keepDoesNotPretendItSwitchedWhenFocusWasRefused() {
        VScreenShell.taskSource = { listOf(task(4, "example.a", true), task(5, "example.b", false)) }
        VScreenShell.taskFocus = { _, _ -> Result.success(false) }
        VScreenShell.runner = { _, _ -> error("must not relaunch") }
        assertEquals("LAUNCH_NOT_ON_TOP", VScreenShell.launch(7, "example.b", null, VScreenShell.LaunchMode.KEEP).code)
    }

    @Test fun tasksUseBasePackageAndOnlyMarkOneActualForegroundTask() {
        VScreenShell.taskSource = {
            when (it) {
                7 -> listOf(task(1, "launcher", true, type = 2), task(4, "example.a", false),
                    task(5, "example.b", true, top = "other.package/.Picker"), task(6, "example.c", true))
                8 -> listOf(task(9, "parked.app", false))
                9 -> emptyList()
                else -> null
            }
        }
        val tasks = VScreenHandoff.tasksOrNull(7)!!
        assertEquals(listOf("example.b", "example.a", "example.c"), tasks.map { it.pkg })
        assertEquals(listOf(5), tasks.filter { it.foreground }.map { it.taskId })
        assertTrue(VScreenHandoff.tasksOn(8).none { it.foreground })
        assertEquals(emptyList<VScreenHandoff.TaskRef>(), VScreenHandoff.tasksOrNull(9))
        assertNull(VScreenHandoff.tasksOrNull(10))
    }
}
