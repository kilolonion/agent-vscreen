package com.kilon.agentvscreen.core

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.PowerManager
import com.kilon.agentvscreen.cmd.Step
import com.kilon.agentvscreen.cmd.Steps
import com.kilon.agentvscreen.cmd.isLongPress
import com.kilon.agentvscreen.cmd.mayOpenPage
import com.kilon.agentvscreen.core.Vendor.DarkPages
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * 2.1.1-beta8 (#160, vivo V2352A / OriginOS 6): locked, taps arrived and lists scrolled, but some apps opened no page.
 * vivo refuses the pages of apps without "后台弹出界面" while the phone is not interactive, whatever display they are on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DarkPagesTest {
    /** vivo's table: one row per app it decided about. */
    class Table : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            assertEquals("pkgname = ?", selection)
            return MatrixCursor(arrayOf("currentstate")).apply { rows[args!!.single()]?.let { addRow(arrayOf(it)) } }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        companion object { val rows = HashMap<String, Int>() }
    }

    private lateinit var ctx: Context
    private var now = 100_000L
    private var lit = 0
    private var displayWoken = 0

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        VScreenAwake.resetWakeForTest(ctx)
        VScreenAwake.setScreenOffForTest(true)
        VScreenAwake.monoClockMs = { now }
        VScreenAwake.sleepFn = { now += it }
        VScreenAwake.isInteractiveFn = { lit > 0 }
        VScreenAwake.wakeDisplayFn = { displayWoken++; true }
        VScreenAwake.wakeLockFactory = { _, flags, tag ->
            if (tag == "agentvscreen:wake-for-input") lit++
            ctx.getSystemService(PowerManager::class.java)!!.newWakeLock(flags, tag)
        }
    }

    @After fun tearDown() {
        VScreenAwake.resetWakeForTest(); VScreenAwake.setScreenOffForTest(false)
        VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.ALLOW_SLEEP)
        Table.rows.clear()
    }

    @Test fun whatTheAppCannotReadIsAskedAsTheShell() {
        val vivo = Vendor.of("vivo"); val asked = ArrayList<List<String>>(); val was = VScreenShell.runner
        fun answers(text: String) { VScreenShell.runner = { argv, _ -> asked += argv.toList(); com.kilon.agentvscreen.host.ShizukuManager.ProcessResult(0, text, "") } }
        try {
            answers("Row: 0 currentstate=1\n"); assertEquals(DarkPages.REFUSED, vivo.darkPages(ctx, "com.shell.refused"))
            answers("Row: 0 currentstate=0\n"); assertEquals(DarkPages.ALLOWED, vivo.darkPages(ctx, "com.shell.allowed"))
            answers("No result found.\n"); assertEquals(DarkPages.UNKNOWN, vivo.darkPages(ctx, "com.shell.none"))
            val n = asked.size
            assertEquals("not asked again at the next step", DarkPages.REFUSED, vivo.darkPages(ctx, "com.shell.refused")); assertEquals(n, asked.size)
            asked.forEach { assertNull(it.joinToString(" "), ExecAllowlist.check(it.toTypedArray(), null, null, "com.kilon.agentvscreen")) }
            for (bad in listOf(listOf("content", "query", "--uri", "content://sms"), asked[0].dropLast(1) + "pkgname='a' or 1=1", asked[0].map { if (it == "query") "delete" else it },
                asked[0].map { if (it.startsWith("content://")) "content://settings/secure" else it }))
                assertNotNull(bad.joinToString(" "), ExecAllowlist.check(bad.toTypedArray(), null, null, "com.kilon.agentvscreen"))
        } finally { VScreenShell.runner = was }
    }

    @Test fun vivoSaysWhichAppsMayOpenPages() {
        val vivo = Vendor.of("vivo")
        assertEquals("no such table on this version", DarkPages.UNKNOWN, vivo.darkPages(ctx, "com.a"))
        ShadowContentResolver.registerProviderInternal(Vendor.VIVO_BACKGROUND_PAGES.authority, Robolectric.setupContentProvider(Table::class.java))
        Table.rows += mapOf("com.allowed" to 0, "com.refused" to 1)
        assertEquals(DarkPages.ALLOWED, vivo.darkPages(ctx, "com.allowed"))
        assertEquals(DarkPages.REFUSED, vivo.darkPages(ctx, "com.refused"))
        assertEquals("no row", DarkPages.UNKNOWN, vivo.darkPages(ctx, "com.other"))
        listOf("xiaomi", "honor", "samsung", "oppo", "google").forEach { assertNull(it, Vendor.of(it).darkPages(ctx, "com.refused")) }
    }

    @Test fun thePhoneItselfIsLitNotOnlyTheBackgroundDisplay() {
        VScreenStore.setPhoneScreenMode(VScreenStore.PhoneScreenMode.WAKE_WHEN_NEEDED)
        assertNull(VScreenAwake.lightForPages(7))
        assertEquals(1, lit)
        assertEquals("the display's own group does not change what the rule sees", 0, displayWoken)
        assertFalse(VScreenAwake.screenOff)
    }

    @Test fun thePhoneStaysDarkUnlessTheUserChoseOtherwise() {
        for (mode in listOf(VScreenStore.PhoneScreenMode.ALLOW_SLEEP, VScreenStore.PhoneScreenMode.KEEP_ON)) {
            VScreenStore.setPhoneScreenMode(mode)
            assertNotNull(mode.key, VScreenAwake.lightForPages(7))
        }
        assertEquals(0, lit)
        assertTrue(VScreenAwake.screenOff)
    }

    private fun step(s: String): Step = Steps.parseAll(s).single()

    @Test fun onlyStepsThatAskForAPageLightThePhone() {
        listOf("tap 我的钱包", "tap 100,200", "press 我的钱包 300ms", "enter", "key enter").forEach { assertTrue(it, mayOpenPage(step(it))) }
        listOf("scroll down", "swipe 1,2 3,4", "type abc", "key back", "key tab").forEach { assertFalse(it, mayOpenPage(step(it))) }
    }

    @Test fun aShortPressIsATapAndIsHeldAsLongAsAsked() {
        val limit = android.view.ViewConfiguration.getLongPressTimeout().toLong()
        assertFalse(isLongPress(300L.coerceAtMost(limit - 1))); assertTrue(isLongPress(limit)); assertTrue("press without a time", isLongPress(null))
        val held = ArrayList<Int>()
        val was = VScreenShell.injector
        VScreenShell.injector = object : VScreenShell.Injector {
            override fun gesture(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int): InputReport { held += holdMs; return InputReport(Delivery.SENT) }
            override fun key(displayId: Int, code: Int) = InputReport(Delivery.SENT)
            override fun text(displayId: Int, text: String) = InputReport(Delivery.SENT)
            override fun pointer(displayId: Int, op: Int, pointerId: Int, x: Float, y: Float) = Result.success(true to 1)
        }
        try {
            listOf(100, 200, 300, 900).forEach { assertTrue(VScreenShell.longPress(7, 10, 10, it).ok) }
        } finally { VScreenShell.injector = was }
        assertEquals(listOf(100, 200, 300, 900), held)
    }
}
