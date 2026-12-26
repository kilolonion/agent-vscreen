package com.kilon.agentvscreen.host

import android.os.Binder
import android.os.Bundle
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.RootMain
import com.kilon.agentvscreen.core.VScreenDisplayService
import com.kilon.agentvscreen.host.RootBackend.Phase
import com.kilon.agentvscreen.host.ShizukuManager.State
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** 1.4.2-beta3: the root way in. What su's answer means, the launch script, root phases in the shared states. */
@RunWith(RobolectricTestRunner::class)
class RootWayTest {
    @After
    fun tearDown() {
        val app = RuntimeEnvironment.getApplication()
        HostService.dropServer()
        RootBackend.resetForTest()
        RootBackend.remember(app)
        Privileged.setViaForTest(Privileged.Via.SHIZUKU)
        Prefs.setServiceOn(app, true)
        Prefs.setBlocked(app, false)
    }

    @Test fun suAnswers() {
        assertNull(RootBackend.verdict(true, 0, "AVS started 1234 2000"))
        assertNull(RootBackend.verdict(true, 0, "AVS reused 1234 0"))
        assertEquals(Phase.DENIED, RootBackend.verdict(true, 1, "Permission denied")!!.first)
        assertEquals(Phase.DENIED, RootBackend.verdict(false, -1, "")!!.first)
        val f = RootBackend.verdict(true, 0, "AVS failed\nException in thread main: boom")!!
        assertEquals(Phase.FAILED, f.first); assertTrue(f.second, f.second.contains("boom"))
    }

    @Test fun scriptAdoptsOrStartsAsShell() {
        val s = RootBackend.script("com.kilon.agentvscreen", 54, "/data/app/~~a==/com.kilon.agentvscreen-b==/base.apk", 0)
        assertTrue(s.contains("A='/data/app/~~a==/com.kilon.agentvscreen-b==/base.apk'"))
        assertTrue(s.contains("V=54"))
        assertTrue(s.contains("su 2000 -c"))
        assertTrue(s.contains("--nice-name=${RootMain.NICE_NAME} ${RootMain::class.java.name} com.kilon.agentvscreen \$V \$A 0"))
        assertTrue(s.contains("echo x > \$P.req"))
        assertTrue(s.contains("P=/data/local/tmp/agent-vscreen-root\n"))
        // The folder is the shell's: root makes each file anew and never writes to one that is there. The kernel's are.
        assertTrue(s.startsWith("set -C\n"))
        for (f in listOf("req", "log")) {
            val lines = s.lines()
            val made = lines.indexOfFirst { Regex(">\\s*\"?\\\$P\\.$f").containsMatchIn(it) }
            val gone = lines.indexOfFirst { "rm -f" in it && "\$P.$f" in it }
            assertTrue("$f: removed at $gone, written at $made", gone in 0..made && (gone < made || lines[made].indexOf("rm -f") < lines[made].indexOf('>')))
        }
        assertTrue(s.contains("echo \$NP >| \$g"))
        assertTrue(s.endsWith("exit 0\n"))
    }

    @Test fun rootPhasesInSharedStates() {
        assertEquals(State.READY, Privileged.rootState(Phase.IDLE, alive = true))
        assertEquals(State.READY, Privileged.rootState(Phase.SLEEPING, alive = true))
        assertEquals(State.NOT_INSTALLED, Privileged.rootState(Phase.NO_SU, false))
        assertEquals(State.NOT_RUNNING, Privileged.rootState(Phase.STARTING, false))
        assertEquals(State.NOT_RUNNING, Privileged.rootState(Phase.FAILED, false))
        assertEquals(State.NOT_RUNNING, Privileged.rootState(Phase.SLEEPING, false))
        assertEquals(State.NEED_PERMISSION, Privileged.rootState(Phase.DENIED, false))
        assertEquals(State.NEED_PERMISSION, Privileged.rootState(Phase.IDLE, false))
    }

    @Test fun onDemandSleepTransitionsAuthorizedRootToSleepingWithoutMaskingFailures() {
        RootBackend.resetForTest()
        // Never authorized / denied / no_su must NOT become SLEEPING if stop(sleeping = true) is called.
        for (p in listOf(Phase.IDLE, Phase.DENIED, Phase.NO_SU, Phase.FAILED)) {
            RootBackend.setPhaseForTest(p)
            RootBackend.stop(sleeping = true)
            assertEquals(p, RootBackend.phase)
            assertFalse(RootBackend.isSleepingOrWaking())
            assertFalse(RootBackend.canAutoStart())
        }

        // Once authorized and connected, on-demand sleep transitions cleanly to SLEEPING.
        RootBackend.onBinder(Binder(), 2000, VScreenDisplayService.PROTOCOL)
        assertEquals(Phase.READY, RootBackend.phase)
        assertNotNull(RootBackend.binder)
        assertFalse(RootBackend.isSleepingOrWaking())
        assertFalse(RootBackend.canAutoStart())

        RootBackend.stop(sleeping = true)
        assertNull(RootBackend.binder)
        assertEquals(Phase.SLEEPING, RootBackend.phase)
        assertTrue(RootBackend.isSleepingOrWaking())
        assertTrue(RootBackend.canAutoStart())

        // Non-sleep stop while already SLEEPING (e.g. switching Root -> Shizuku during sleep) resets to IDLE.
        RootBackend.stop(sleeping = false)
        assertEquals(Phase.IDLE, RootBackend.phase)
        assertFalse(RootBackend.isSleepingOrWaking())
        assertFalse(RootBackend.canAutoStart())

        // Reconnecting clears sleeping; non-sleep stop from READY goes back to IDLE.
        RootBackend.onBinder(Binder(), 2000, VScreenDisplayService.PROTOCOL)
        assertEquals(Phase.READY, RootBackend.phase)
        assertFalse(RootBackend.isSleepingOrWaking())

        RootBackend.stop(sleeping = false)
        assertNull(RootBackend.binder)
        assertEquals(Phase.IDLE, RootBackend.phase)
        assertFalse(RootBackend.isSleepingOrWaking())
        assertFalse(RootBackend.canAutoStart())
    }

    @Test fun rootSleepingKeepsApiServerDirectWithoutBlockingReadinessOrSetup() {
        val app = RuntimeEnvironment.getApplication()
        RootBackend.resetForTest()
        Privileged.setViaForTest(Privileged.Via.ROOT)
        RootBackend.onBinder(Binder(), 2000, VScreenDisplayService.PROTOCOL)
        assertTrue(Privileged.isReady())

        RootBackend.stop(sleeping = true)
        // ApiServer / VScreenPower / A11yHeal / PortHolder check Privileged.isReady() and must see false during sleep
        // so ApiServer falls back to direct listening without respawning Root.
        assertFalse(Privileged.isReady())
        assertEquals(State.NOT_RUNNING, Privileged.snapshot.value.state)
        assertTrue(Privileged.isRootSleeping())

        val base = Readiness.Inputs(
            serviceOn = true,
            serviceAlive = false,
            foreground = false,
            privilege = "NOT_RUNNING",
            connection = "DISCONNECTED",
            needsReconnect = true,
            userStopped = false,
            frozen = false,
            remoteMode = "off",
            remoteUp = true,
        )
        // Sleeping root must not emit a blocking no_privilege error.
        val sleepingItems = Readiness.evaluate(base.copy(rootSleeping = true))
        assertTrue(Readiness.ready(sleepingItems))
        assertTrue(sleepingItems.none { it.code == "no_privilege" })

        // Non-sleeping NOT_RUNNING / NOT_AUTHORIZED / NOT_INSTALLED must still block.
        for (priv in listOf("NOT_RUNNING", "NOT_AUTHORIZED", "NOT_INSTALLED")) {
            val blocked = Readiness.evaluate(base.copy(privilege = priv, rootSleeping = false))
            assertFalse("privilege=$priv must block when not sleeping", Readiness.ready(blocked))
            assertTrue(blocked.any { it.code == "no_privilege" && it.blocking })
        }

        // Setup marks Root ok while sleeping on demand, and not ok when IDLE / DENIED / NO_SU.
        val sleepingItem = Setup.check(app).first { it.key == "privilege" }
        assertTrue(sleepingItem.ok)

        for (p in listOf(Phase.IDLE, Phase.DENIED, Phase.NO_SU)) {
            RootBackend.setPhaseForTest(p)
            assertFalse(Privileged.isRootSleeping())
            val item = Setup.check(app).first { it.key == "privilege" }
            assertFalse("phase=$p must not be ok in Setup", item.ok)
        }
    }

    @Test fun wakingFromSleepStaysNonBlockingOnlyUntilReadyOrFailure() {
        RootBackend.resetForTest()
        Privileged.setViaForTest(Privileged.Via.ROOT)

        // Mid-wake from SLEEPING: still standby (no red UI flash), auto-start waits on binder.
        RootBackend.setPhaseForTest(Phase.STARTING, waking = true)
        assertTrue(RootBackend.isSleepingOrWaking())
        assertTrue(Privileged.isRootSleeping())
        assertTrue(RootBackend.canAutoStart())

        // First-time start from IDLE: not standby, but connect still waits for the in-progress start.
        RootBackend.setPhaseForTest(Phase.STARTING, waking = false)
        assertFalse(RootBackend.isSleepingOrWaking())
        assertFalse(Privileged.isRootSleeping())
        assertTrue(RootBackend.canAutoStart())

        // Failure / denial clears standby and stops auto-start.
        for (p in listOf(Phase.DENIED, Phase.NO_SU, Phase.FAILED)) {
            RootBackend.setPhaseForTest(p, waking = false, error = "boom")
            assertFalse(RootBackend.isSleepingOrWaking())
            assertFalse(Privileged.isRootSleeping())
            assertFalse(RootBackend.canAutoStart())
        }
    }

    @Test fun awaitBinderResolvesWhenBinderArrivesDuringWake() {
        RootBackend.resetForTest(clearAppCtx = true)
        RootBackend.setPhaseForTest(Phase.STARTING, waking = true)
        val fake = Binder()
        val deliver = Thread {
            Thread.sleep(40)
            RootBackend.onBinder(fake, 2000, VScreenDisplayService.PROTOCOL)
        }.apply { isDaemon = true; start() }

        val res = RootBackend.awaitBinder()
        deliver.join(2_000)
        assertTrue(res.isSuccess)
        assertEquals(fake, res.getOrNull())
        assertEquals(Phase.READY, RootBackend.phase)
    }

    @Test fun connectDoesNotAutoStartWhenIdleDeniedOrNoSu() {
        val app = RuntimeEnvironment.getApplication()
        RootBackend.resetForTest(clearAppCtx = true)
        Privileged.setViaForTest(Privileged.Via.ROOT)
        BackgroundOperation.init(app)
        val prevEnabled = BackgroundOperation.state.value.enabled
        BackgroundOperation.setEnabled(true)
        try {
            for (p in listOf(Phase.IDLE, Phase.DENIED, Phase.NO_SU)) {
                RootBackend.setPhaseForTest(p)
                val st = BackgroundOperation.connect()
                assertEquals(BackgroundOperation.Connection.ERROR, st.connection)
                assertEquals(p, RootBackend.phase)
            }
        } finally {
            BackgroundOperation.setEnabled(prevEnabled)
        }
    }

    @Test fun onDemandSleepGenerationCancelledByTurnOnWakeAndAllow() {
        val app = RuntimeEnvironment.getApplication()
        // Keep Shizuku via so turnOn/wake do not invoke su on the CI host.
        Privileged.setViaForTest(Privileged.Via.SHIZUKU)
        Prefs.setServiceOn(app, false)
        Prefs.setBlocked(app, false)
        assertEquals(ServiceControl.State.HIDDEN, ServiceControl.now(app))

        val gen0 = ServiceControl.currentSleepGenForTest()
        assertTrue(ServiceControl.shouldFinishOnDemandSleep(gen0, ServiceControl.State.HIDDEN, alive = false))
        assertFalse(ServiceControl.shouldFinishOnDemandSleep(gen0, ServiceControl.State.HIDDEN, alive = true))
        assertFalse(ServiceControl.shouldFinishOnDemandSleep(gen0, ServiceControl.State.ON, alive = false))

        // wake() bumps sleepGen so a delayed sleptOnDemand thread aborts even if HostService is not yet alive.
        assertTrue(ServiceControl.wake(app, "test-wake"))
        assertFalse(ServiceControl.shouldFinishOnDemandSleep(gen0, ServiceControl.State.HIDDEN, alive = false))

        // turnOn() bumps sleepGen and switches state to ON.
        val gen1 = ServiceControl.currentSleepGenForTest()
        ServiceControl.turnOn(app, "test-on")
        assertEquals(ServiceControl.State.ON, ServiceControl.now(app))
        assertFalse(ServiceControl.shouldFinishOnDemandSleep(gen1, ServiceControl.State.HIDDEN, alive = false))

        // allow() bumps sleepGen too.
        val gen2 = ServiceControl.currentSleepGenForTest()
        ServiceControl.allow(app, "test-allow")
        assertFalse(ServiceControl.shouldFinishOnDemandSleep(gen2, ServiceControl.State.HIDDEN, alive = false))
    }

    @Test fun providerCallSignatures() {
        val s = String::class.java; val b = Bundle::class.java
        val r = RootMain.callArgs(arrayOf(s, s, s, s, s, b), "x.root", Bundle())
        assertNotNull(r); assertEquals("x.root", r!![2]); assertEquals(RootMain.METHOD, r[3])
        val q = RootMain.callArgs(arrayOf(s, s, s, s, b), "x.root", Bundle())
        assertEquals("x.root", q!![1]); assertEquals(RootMain.METHOD, q[2])
        assertNull(RootMain.callArgs(arrayOf(s, b), "x.root", Bundle()))
    }
}
