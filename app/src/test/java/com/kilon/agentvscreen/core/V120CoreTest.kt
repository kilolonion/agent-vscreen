package com.kilon.agentvscreen.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 1.2: what is on a display comes only from the system's task list; injection goes through one seam; phases; vendors. */
@RunWith(RobolectricTestRunner::class)
class V120CoreTest {
    private val savedSource = VScreenShell.taskSource
    private val savedInjector = VScreenShell.injector
    private fun t(id: Int, comp: String, visible: Boolean = true, type: Int = 1) = VScreenRemoteDisplay.DisplayTask(id, comp, visible, type, null)
    private val tasks = mapOf(
        0 to listOf(t(36165, "com.tencent.mm/.ui.LauncherUI"), t(36170, "com.example.notes/.Main", visible = false), t(1, "com.android.launcher3/.Home", type = 2)),
        4 to listOf(t(36200, "com.taobao.taobao/.Welcome")),
        7 to emptyList())

    @Before fun setUp() { VScreenShell.taskSource = { id -> tasks[id] } }
    @After fun tearDown() { VScreenShell.taskSource = savedSource; VScreenShell.injector = savedInjector }

    @Test fun eachDisplayHasItsOwnTasks() {
        assertEquals("com.taobao.taobao/.Welcome", VScreenShell.topActivity(4))
        assertEquals("com.tencent.mm/.ui.LauncherUI", VScreenShell.topActivity(0))
        assertEquals(36200, VScreenShell.taskIdOn(4, "com.taobao.taobao"))
        assertNull(VScreenShell.taskIdOn(4, "com.tencent.mm"))
    }

    @Test fun anEmptyOrUnknownDisplayHasNoAppAndIsNeverGuessed() {
        assertNull(VScreenShell.topActivity(7))
        assertNull(VScreenShell.topPackage(7))
        // The list cannot be read (service gone): unknown, not "the main screen's app".
        assertNull(VScreenShell.topActivity(99))
        assertTrue(VScreenHandoff.tasksOn(99).isEmpty())
    }

    @Test fun handoffTasksSkipHomeAndKeepOrder() {
        val l = VScreenHandoff.tasksOn(0)
        assertEquals(listOf(36165, 36170), l.map { it.taskId })
        assertTrue(l[0].visible); assertFalse(l[1].visible)
    }

    @Test fun protectedPackagesAreNeverForceStopped() {
        VScreenShell.protectedPackages = setOf("com.kilon.agentvscreen", "com.android.systemui")
        val o = VScreenShell.stop(7, "com.kilon.agentvscreen")
        assertFalse(o.ok); assertEquals("PROTECTED_APP", o.code)
    }

    @Test fun everyGestureGoesThroughTheOneInjector() {
        val seen = ArrayList<String>()
        VScreenShell.injector = object : VScreenShell.Injector {
            override fun gesture(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int): InputReport { seen += "g $displayId $x1,$y1>$x2,$y2 $durationMs $holdMs"; return InputReport(Delivery.SENT) }
            override fun key(displayId: Int, code: Int): InputReport { seen += "k $displayId $code"; return InputReport(Delivery.SENT) }
            override fun text(displayId: Int, text: String): InputReport { seen += "t $displayId $text"; return InputReport(Delivery.SENT) }
            override fun pointer(displayId: Int, op: Int, pointerId: Int, x: Float, y: Float): Result<Pair<Boolean, Int>> { seen += "p $op"; return Result.success(true to 1) }
        }
        assertTrue(VScreenShell.tap(4, 10, 20).ok)
        assertTrue(VScreenShell.swipe(4, 1, 2, 3, 4, 300).ok)
        assertTrue(VScreenShell.key(4, "back").ok)
        assertTrue(VScreenShell.typeKeys(4, "abc").ok)
        assertEquals(4, seen.size)
        assertTrue(seen[0], seen[0].startsWith("g 4 10,20>10,20"))
        assertTrue(seen[1], seen[1].endsWith(" -1"))          // a swipe is a fling: no hold at the end
        assertEquals("k 4 4", seen[2])
        assertEquals("t 4 abc", seen[3])
    }

    @Test fun injectionFailureIsSaidNotSwallowed() {
        VScreenShell.injector = object : VScreenShell.Injector {
            override fun gesture(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int): InputReport = InputReport(Delivery.NOT_SENT, error = IllegalStateException("service gone"))
            override fun key(displayId: Int, code: Int): InputReport = InputReport(Delivery.NOT_SENT)
            override fun text(displayId: Int, text: String): InputReport = InputReport(Delivery.NOT_SENT)
            override fun pointer(displayId: Int, op: Int, pointerId: Int, x: Float, y: Float): Result<Pair<Boolean, Int>> = Result.success(false to 0)
        }
        val o = VScreenShell.tap(4, 1, 1)
        assertFalse(o.ok); assertTrue(o.code, o.code in setOf("NOT_CONNECTED", "INPUT_FAILED"))
        assertFalse(VScreenShell.key(4, "enter").ok)
    }

    @Test fun keysThatLeaveTheScreenDoNotExist() {
        assertNull(VScreenShell.keyCode("home")); assertEquals(10, VScreenShell.keyCode("3")); assertNull(VScreenShell.keyCode("03")); assertNull(VScreenShell.keyCode("26")); assertNull(VScreenShell.keyCode("187"))
        assertEquals(4, VScreenShell.keyCode("back")); assertEquals(66, VScreenShell.keyCode("ENTER")); assertEquals(61, VScreenShell.keyCode("61"))
    }

    /** The system takes these before any app does, whichever display they are sent to. */
    @Test fun keysThatActOnThePhoneItselfDoNotExist() {
        val phone = mapOf("take a call" to "05", "end it" to "06", "volume" to "24", "browser" to "64", "headset hook" to "79", "notifications" to "83", "play" to "85",
            "microphone off" to "91", "screenshot" to "120", "mute" to "164", "calendar" to "208", "sleep" to "276", "panel" to "281")
        for ((what, code) in phone) { assertNull(what, VScreenShell.keyCode(code)); assertTrue(what, runCatching { VScreenShell.combo("ctrl+$code") }.isFailure) }
        for (code in listOf(19, 23, 66, 96, 112, 123, 142, 160, 168, 279)) assertEquals(code, VScreenShell.keyCode("$code"))
    }

    @Test fun phaseIsDerivedAndTheGateIsOneTable() {
        fun ph(connected: Boolean = true, screen: Boolean = true, owner: String? = "a", takeover: String? = null, stopped: Boolean = false, idle: Boolean = false, parked: Boolean = false, sid: String? = "a") =
            ScreenPhase.of(connected, screen, owner, takeover, stopped, idle, parked, sid)
        assertEquals(ScreenPhase.ACTIVE, ph())
        assertEquals(ScreenPhase.STOPPED, ph(stopped = true, connected = false))   // the user's stop wins over everything
        assertEquals(ScreenPhase.OFFLINE, ph(connected = false))
        assertEquals(ScreenPhase.NO_SCREEN, ph(screen = false))
        assertEquals(ScreenPhase.TAKEN_OVER, ph(takeover = "a"))
        assertEquals(ScreenPhase.FOREIGN, ph(owner = "b"))
        assertEquals(ScreenPhase.IDLE, ph(owner = "b", idle = true))                 // an idle screen may be taken by another session
        assertEquals(ScreenPhase.PARKED, ph(idle = true, parked = true))
        assertEquals("USER_STOPPED", ScreenPhase.refusal(ScreenPhase.STOPPED, creates = true))
        assertEquals("BUSY", ScreenPhase.refusal(ScreenPhase.FOREIGN, creates = false))
        assertEquals("NO_SCREEN", ScreenPhase.refusal(ScreenPhase.NO_SCREEN, creates = false))
        assertNull(ScreenPhase.refusal(ScreenPhase.NO_SCREEN, creates = true))
        for (p in listOf(ScreenPhase.ACTIVE, ScreenPhase.IDLE, ScreenPhase.PARKED)) assertNull(ScreenPhase.refusal(p, creates = false))
    }

    @Test fun makersMapToOneLayer() {
        assertEquals("vivo", Vendor.keyOf("vivo", "iQOO")); assertEquals("honor", Vendor.keyOf("HONOR", "HONOR"))
        assertEquals("xiaomi", Vendor.keyOf("Xiaomi", "Redmi")); assertEquals("oppo", Vendor.keyOf("OnePlus", "OnePlus").let { Vendor.keyOf("x", "oneplus") })
        assertTrue(Vendor.of("vivo").hints().isNotEmpty())
        assertTrue(Vendor.of("nobody").hints().isEmpty())
        assertEquals("samsung", Vendor.keyOf("samsung", "samsung")); assertEquals("samsung", Vendor.keyOf("", "samsung"))
        assertEquals("One UI 6.1.1", Vendor.oneUiName("60101")); assertEquals("One UI 7.0", Vendor.oneUiName("70000"))
        assertEquals("One UI 5.1", Vendor.oneUiName(" 50100 ")); assertEquals("", Vendor.oneUiName("")); assertEquals("", Vendor.oneUiName(null))
        assertEquals("One UI 8", Vendor.oneUiName("8"))
        assertTrue(Vendor.of("samsung").keepOnMayBlank); assertTrue(Vendor.of("samsung").hints().isNotEmpty())
        assertFalse(Vendor.of("nobody").keepOnMayBlank); assertFalse(Vendor.of("vivo").keepOnMayBlank)
        assertTrue(Vendor.of("nobody").downscaleHint().isNotEmpty())
        assertTrue(Vendor.of("oppo").adbLimitedFix().contains("切成英文"))
        assertTrue(Vendor.of("oppo").adbLimitedFix().contains("“权限监控”，要关闭"))
        assertTrue(Vendor.of("oppo").adbLimitedFix().contains("shizuku.rikka.app"))
        assertTrue(Vendor.of("oppo").adbLimitedFix().contains("Disable permission monitoring"))
        assertTrue(Vendor.of("xiaomi").adbLimitedFix().contains("安全设置"))
        assertTrue(Vendor.of("nobody").adbLimitedFix().isNotEmpty())
        assertEquals(Vendor.of("nobody").adbLimitedFix(), Vendor.of("vivo").adbLimitedFix())
    }

    @Test fun aDenialBelongsToItsRequestAndARetryForgetsIt() {
        val a = com.kilon.agentvscreen.host.ShizukuBackend.Attempts()
        assertFalse(a.lastDenied)
        assertFalse(a.answered(a.codeOf(1), granted = false))
        val first = a.start(); assertTrue(a.answered(a.codeOf(first), granted = false))
        assertTrue(a.lastDenied)
        val retry = a.start()
        assertFalse(a.lastDenied)
        assertEquals(retry, a.current)
        assertTrue(a.answered(a.codeOf(retry), granted = false))
        assertTrue(a.lastDenied)
        val granted = a.start(); assertTrue(a.answered(a.codeOf(granted), granted = true))
        assertFalse(a.lastDenied)
    }

    @Test fun aLateAnswerToAnOlderRequestIsNotTheRetrysAnswer() {
        val a = com.kilon.agentvscreen.host.ShizukuBackend.Attempts()
        val first = a.start()
        val retry = a.start()
        assertFalse(a.answered(a.codeOf(first), granted = false))
        assertFalse(a.lastDenied)
        assertEquals(retry, a.current)
        assertTrue(a.answered(a.codeOf(retry), granted = false))
        assertTrue(a.lastDenied)
    }

    @Test fun aNewBinderEndsTheRequestAndItsChecks() {
        val a = com.kilon.agentvscreen.host.ShizukuBackend.Attempts()
        val asked = a.start()
        a.invalidate()
        assertTrue(a.current != asked)
        assertFalse(a.answered(a.codeOf(asked), granted = false))
        assertFalse(a.lastDenied)
    }
}
