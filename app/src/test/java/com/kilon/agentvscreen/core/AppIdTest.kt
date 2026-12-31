package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.host.ShizukuManager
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

/** #165: a dual app is an app of its own, by the name package@user. */
@RunWith(RobolectricTestRunner::class)
class AppIdTest {
    private val own = "com.kilon.agentvscreen"
    private val tasks = VScreenShell.taskSource
    private val runner = VScreenShell.runner
    @After fun end() { VScreenShell.taskSource = tasks; VScreenShell.runner = runner; AppId.resetForTest() }

    @Test fun oneNameForEachCopy() {
        assertEquals("a.b", AppId.of("a.b", 0)); assertEquals("a.b", AppId.of("a.b", -1)); assertEquals("a.b@999", AppId.of("a.b", 999))
        assertEquals("a.b", AppId.pkg("a.b@999")); assertEquals(999, AppId.user("a.b@999")); assertNull(AppId.user("a.b"))
        assertEquals("a.b@999/.Main", AppId.mark("a.b/.Main", 999)); assertEquals("a.b/.Main", AppId.component("a.b@999/.Main"))
        assertTrue(AppId.isValid("com.a.b@999"))
        for (bad in listOf("com.a.b@", "com.a.b@0", "com.a.b@-1", "com.a.b@9 9", "com.a.b@999@1", "com.a.b@x", "@999")) assertFalse(bad, AppId.isValid(bad))
    }

    /** Work profiles, second spaces, secure folders and private spaces are users too, and must stay unseen. */
    @Test fun onlyDualAppUsersAreLookedAt() {
        assertEquals(listOf(999), AppId.dualUsers("""
            Users:
            	UserInfo{0:Owner:4c13} running
            	UserInfo{10:Second space:410} running
            	UserInfo{999:MultiApp:4001010} running
        """))
        assertEquals(listOf(11), AppId.dualUsers("""
            4 users:

            0: id=0, name=Owner, type=full.SYSTEM, flags=ADMIN|FULL (running) (current)
            1: id=10, name=Work, type=profile.MANAGED, flags=MANAGED_PROFILE (running)
            2: id=11, name=Clone, type=profile.CLONE, flags=PROFILE (running)
            3: id=12, name=Private, type=profile.PRIVATE, flags=PROFILE (running)
        """))
        assertEquals("a maker's number, but a space of its own", emptyList<Int>(), AppId.dualUsers("1: id=95, name=Kid, type=full.SECONDARY, flags=FULL (running)\nUserInfo{128:Guest:410} running"))
        assertEquals(listOf(999), AppId.dualUsers("1: id=999, name=MultiApp, type=profile.MANAGED, flags=PROFILE (running)"))
        assertEquals("not started", emptyList<Int>(), AppId.dualUsers("UserInfo{999:MultiApp:4001010}"))
    }

    @Test fun theTwoCopiesAreToldApartOnTheScreen() {
        fun t(id: Int, app: String, visible: Boolean) = VScreenRemoteDisplay.DisplayTask(id, "$app/.Main", visible, 1, null)
        VScreenShell.taskSource = { listOf(t(1, "com.a.b", false), t(2, "com.a.b@999", true)) }
        assertEquals("com.a.b@999", VScreenShell.topPackage(7))
        assertEquals(1, VScreenShell.taskIdOn(7, "com.a.b")); assertEquals(2, VScreenShell.taskIdOn(7, "com.a.b@999"))
    }

    @Test fun aDualAppIsStartedAsItsOwnUser() {
        val ran = ArrayList<String>()
        VScreenShell.taskSource = { emptyList() }
        AppId.copiesForTest("com.a.b@999")
        VScreenShell.runner = { argv, _ -> ran += argv.joinToString(" "); ShizukuManager.ProcessResult(0, if ("resolve-activity" in argv) "com.a.b/.Main" else "", "") }
        assertEquals("somebody else's space", "APP_NOT_FOUND", VScreenShell.open(7, "com.a.b@10").code)
        assertEquals("APP_NOT_FOUND", VScreenShell.stop(7, "com.a.b@10").code)
        assertTrue("$ran", ran.isEmpty())
        VScreenShell.stop(7, "com.a.b")
        assertEquals("only the user's own copy ends", "am force-stop --user 0 com.a.b", ran.last())
        assertTrue(VScreenShell.open(7, "com.a.b@999").ok)
        assertEquals("am start --user 999 --display 7 --windowingMode 1 -f 0x18000000 -n com.a.b/.Main", ran.last())
        assertNull(ExecAllowlist.check(ran.last().split(' ').toTypedArray(), null, null, own))
        assertTrue(VScreenShell.open(7, "com.a.b").ok)
        assertFalse(ran.last(), "--user" in ran.last())
    }

    @Test fun theShellMayDoNoMoreForAnotherUserThanThat() {
        fun refused(cmd: String) = assertNotNull(cmd, ExecAllowlist.check(cmd.split(' ').toTypedArray(), null, null, own))
        refused("am start --user 999 --display 7 -a android.intent.action.VIEW -d https://example.com")
        refused("am start --user 999 --display 7 -n $own/.ui.MainActivity")
        refused("am start --user 999 -n com.a.b/.Main")
        refused("am start --user all --display 7 -n com.a.b/.Main")
        refused("am force-stop --user 999 $own")
        refused("cmd user list")
        refused("cmd user remove 999")
    }

    @Test fun openOnTheMainScreenIsATapOnItsIcon() {
        val ran = ArrayList<String>()
        VScreenShell.runner = { argv, _ -> ran += argv.joinToString(" "); ShizukuManager.ProcessResult(0, "com.a.b/.Main", "") }
        VScreenHandoff.showOnMain("com.a.b@999")
        assertEquals("am start --user 999 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n com.a.b/.Main", ran.last())
        assertNull(ExecAllowlist.check(ran.last().split(' ').toTypedArray(), null, null, own))
    }

    @Test fun theUsersRuleHoldsForEveryCopy() {
        VScreenStore.init(RuntimeEnvironment.getApplication())
        try {
            VScreenStore.setRule("com.a.b", VScreenStore.Rule.BLOCK)
            assertTrue(Guard.check(Guard.Act.OPEN, "com.a.b@999") is Guard.Verdict.Deny)
        } finally { VScreenStore.setRule("com.a.b", null) }
    }
}
