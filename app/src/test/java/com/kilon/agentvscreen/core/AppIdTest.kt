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

    /** One line as phones print it (most of them published by their owners) and the dual-app user in it, or none. */
    private fun users(dual: Int?, vararg lines: String) = lines.forEach { assertEquals(it, listOfNotNull(dual), AppId.dualUsers(it)) }

    @Test fun everyMakersDualAppsAreFound() {
        users(999, "UserInfo{999:XSpace:800010} running", "UserInfo{999:XSpace:801030} running", // Xiaomi
            "UserInfo{999:MultiApp:4000418} running", "UserInfo{999:MultiApp:4001010} running", // OPPO, realme, OnePlus
            "1: id=999, name=MultiApp, type=full.SECONDARY, flags=FULL|INITIALIZED|RESTRICTED|4000000 (running)",
            "UserInfo{999:Parallel Apps:4000030} running", // OnePlus before
            "UserInfo{999:DOBULE_APP:20001010} running", "UserInfo{999:DOBULE_APP:20000030} running", // vivo
            "UserInfo{999:FlymeParallelSpace:1010} running", // Meizu
            "2: id=999, name=DualApps, type=profile.CLONE, flags=INITIALIZED|PROFILE|4000000 (parentId=0) (running) (visible)", // Nothing
            "1: id=999, name=MultiApp, type=profile.MANAGED, flags=PROFILE (running)")
        users(128, "3: id=128, name=分身应用, type=full.SECONDARY, flags=CLONED_PROFILE|FULL|INITIALIZED (parentId=0) (running) (visible)", // Honor
            "UserInfo{128:分身应用:4000410} running", "UserInfo{128:App Twin:4000010} running")
        users(10, "UserInfo{10:Gemella:4000010} running", // Huawei, Android 7
            "1: id=10, name=cloneUser, type=profile.CLONE, flags=INITIALIZED|PROFILE (parentId=0) (running) (visible)")
        users(95, "UserInfo{95:DUAL_APP:20000030} running", "UserInfo{95:DUAL_APP:20001010} running", // Samsung
            "1: id=95, name=DUAL_APP, type=profile.CLONE, flags=DUALAPP_PROFILE|INITIALIZED|PROFILE (parentId=0) (running)")
        users(97, "UserInfo{97:dual:1030} running") // LG
        users(2357, "UserInfo{2357:Twin Apps:1010} running") // Asus
        assertEquals("Motorola: a user for each further copy", listOf(900, 901, 904),
            AppId.dualUsers("UserInfo{900:应用分身:10001010} running\nUserInfo{901:应用分身:1010} running\nUserInfo{904:应用分身:1010} running"))
    }

    /** Work profiles, second spaces, secure folders and private spaces are users too, and must stay unseen. */
    @Test fun nobodyElsesSpaceIsLookedAt() {
        users(null, "UserInfo{0:Owner:4c13} running", "UserInfo{11:security space:13} running", "UserInfo{10:Second space:410} running", // Xiaomi
            "UserInfo{10:system_clone:20000410} running", "UserInfo{666:XSpace:1010} running", // OPPO's second system, vivo's private one
            "1: id=10, name=隐私空间, type=full.SECONDARY, flags=FULL|HW_HIDDENSPACE|INITIALIZED (running)", "UserInfo{10:隐私空间:2000410} running", // Honor
            "2: id=100, name=平行空间, type=full.SECONDARY, flags=FULL|INITIALIZED|PARALLEL_SPACE (parentId=0) (running)", "UserInfo{100:平行空间:20000410} running",
            "UserInfo{150:Secure Folder:61010} running", "UserInfo{10:Knox:14001030} running", // Samsung: the bit means something else there
            "1: id=10, name=Work, type=profile.MANAGED, flags=INITIALIZED|MANAGED_PROFILE|PROFILE (parentId=0) (running)",
            "1: id=999, name=Work, type=profile.MANAGED, flags=INITIALIZED|MANAGED_PROFILE|PROFILE (parentId=0) (running) (profile-owner)",
            "1: id=12, name=Private, type=profile.PRIVATE, flags=INITIALIZED|PROFILE (parentId=0) (running)",
            "1: id=95, name=Kid, type=full.SECONDARY, flags=FULL (running)", "UserInfo{128:Guest:414} running", "UserInfo{128:Guest:410} running",
            "1: id=95, name=Guest, type=full.GUEST, flags=FULL|GUEST|INITIALIZED (running)",
            "1: id=15, name=Clone, type=profile.CLONE, flags=PROFILE (parentId=11) (running)", // somebody else's
            "1: id=15, name=Clone, type=profile.CLONE, flags=PROFILE|QUIET_MODE (parentId=0) (running)",
            "UserInfo{999:XSpace:800010}", "UserInfo{999:} running:800010}", // not started
            "1: id=10, name=type=profile.CLONE, type=full.SECONDARY, flags=FULL (running)") // a name proves nothing
    }

    /** An app that came with the phone is not listed as a dual app, as the copies' helpers are not, but it can be named. */
    @Test fun whatCameWithThePhoneCanBeNamed() {
        VScreenShell.runner = { argv, _ ->
            val c = argv.joinToString(" "); assertNull(c, ExecAllowlist.check(argv, null, null, own))
            when {
                "user" in argv -> ShizukuManager.ProcessResult(255, "", "Unknown command")
                "users" in argv -> ShizukuManager.ProcessResult(0, "UserInfo{95:DUAL_APP:20001010} running\nUserInfo{97:dual:1030} running", "")
                "97" in argv -> ShizukuManager.ProcessResult(255, "", "SecurityException: Shell does not have permission to access user 97")
                else -> ShizukuManager.ProcessResult(0, if ("-3" in argv) "package:com.a.b" else "package:com.a.b\npackage:com.maker.social", "")
            }
        }
        val f = AppId.ask()
        assertEquals(listOf("com.a.b@95"), f.shown); assertEquals(setOf("com.a.b@95", "com.maker.social@95"), f.all); assertTrue(f.whole)
        VScreenShell.runner = { _, _ -> throw java.io.IOException("gone") }
        assertFalse("to be asked again", AppId.ask().whole)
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
