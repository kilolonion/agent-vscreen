package com.kilon.agentvscreen.core

import android.app.Application
import com.kilon.agentvscreen.api.ApiConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** #161: an app the user had taken and closed stayed "with the user", and the agent could never touch it again. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class GivenAppsTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val source = VScreenShell.taskSource
    private var main: List<VScreenRemoteDisplay.DisplayTask>? = emptyList()
    private var ours: List<VScreenRemoteDisplay.DisplayTask> = emptyList()
    private fun task(id: Int, component: String?) = VScreenRemoteDisplay.DisplayTask(id, component, true, 1, null)

    @Before fun setUp() { ApiConfig.init(ctx); VScreenShell.taskSource = { if (it == 0) main else ours } }
    @After fun tearDown() { VScreenOwnership.clear(ctx, "test"); VScreenShell.taskSource = source }

    private fun look() { VScreenOwnership.stretchEnd(ctx, VScreenOwnership.stretchBegin(ctx, "s", emptyList())) }
    private fun pass(ms: Long) { ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); look() }
    private fun input() = Guard.check(Guard.Act.INPUT, "example.shop", "s")
    private fun taken(block: () -> Unit) = withTestDisplay("s") {
        main = listOf(task(9, "example.shop/.Main")); ours = emptyList()
        VScreenOwnership.movedByUser(ctx, "s", "example.shop", 9, null)
        assertEquals("APP_WITH_USER", (input() as Guard.Verdict.Deny).code)
        block()
    }

    @Test fun swipedAwayItIsNobodysAndTheAgentHears() = taken {
        pass(5_000); assertNotNull("in the background it is still theirs", VScreenOwnership.givenFor("example.shop"))
        main = emptyList()
        pass(500); assertNotNull("a task being moved is on no screen for a moment", VScreenOwnership.givenFor("example.shop"))
        pass(3_000); assertNull(VScreenOwnership.givenFor("example.shop"))
        assertEquals(Guard.Verdict.Allow, input())
        assertEquals(Guard.Verdict.Allow, Guard.check(Guard.Act.OPEN, "example.shop", "s"))
    }

    @Test fun whatCannotBeReadIsNotGone() = taken {
        main = null
        pass(1_000); pass(10_000)
        assertNotNull(VScreenOwnership.givenFor("example.shop"))
        VScreenOwnership.handBack(ctx, "example.shop", "agent")
        assertNotNull("nothing was moved: it stays with the user", VScreenOwnership.givenFor("example.shop"))
        main = listOf(task(9, null))
        pass(1_000); pass(10_000)
        assertNotNull("there, with nothing to show just now", VScreenOwnership.givenFor("example.shop"))
    }

    /** The user opened the app on the main screen while an `act` was starting: nothing had been sent, yet "your last step" was blamed. */
    @Test fun whatMovedBeforeTheFirstInputIsTheUsers() = withTestDisplay("s") {
        fun moved(act: () -> Unit): String? {
            VScreenOwnership.clear(ctx, "test"); pass(5_000)
            main = emptyList(); ours = listOf(task(9, "example.shop/.Main")); look()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2)) // past the grace of that look
            val t = VScreenOwnership.stretchBegin(ctx, "s", emptyList(), sinceInput = true)
            act()
            main = ours; ours = emptyList()
            return VScreenOwnership.stretchEnd(ctx, t)
        }
        assertNull(moved {}); assertEquals("user", VScreenOwnership.givenFor("example.shop")?.why)
        assertNotNull(moved { Control.admitInput() }); assertEquals("ours", VScreenOwnership.givenFor("example.shop")?.why)
    }

    private val held get() = BackgroundOperation.state.value.takeoverSessionId
    private fun soon(what: String, test: () -> Boolean) { for (i in 0 until 100) { if (test()) return; Thread.sleep(20) }; org.junit.Assert.fail(what) }

    /** The user holds the background screen and has its app on the main one: that was two states, and took two taps to end. */
    @Test fun oneHandBackEndsBoth() = taken {
        assertTrue(BackgroundOperation.beginTakeover("s"))
        assertNotNull("the system did not move it: nothing has changed", VScreenOwnership.giveBack(ctx, "test"))
        assertEquals("s", held); assertNotNull(VScreenOwnership.givenFor("example.shop"))
        main = emptyList()
        assertNull(VScreenOwnership.giveBack(ctx, "test"))
        assertNull(held); assertNull(VScreenOwnership.givenFor("example.shop"))
        assertEquals(Guard.Verdict.Allow, input())
        assertTrue("a second tap is not on its way for ever", VScreenOwnership.returning.value.isEmpty())
    }

    @Test fun aStoppedAgentGoesOnToo() = taken {
        BackgroundOperation.userStop(); main = emptyList()
        VScreenOwnership.giveBack(ctx, "test")
        assertEquals(false, BackgroundOperation.state.value.userStopped)
    }

    @Test fun withNoAppAwayItIsTheScreenThatIsHandedBack() = withTestDisplay("s") {
        BackgroundOperation.beginTakeover("s")
        assertNull(VScreenOwnership.giveBack(ctx, "test")); assertNull(held)
    }

    @Test fun nobodyHoldsAScreenWhoseAppTheyClosed() = taken {
        BackgroundOperation.beginTakeover("s"); main = emptyList()
        pass(500); pass(3_000)
        soon("the agent waits for a hand-back that never comes") { held == null }
    }

    @Test fun closingTheAppDoesNotLiftAStop() = taken {
        BackgroundOperation.userStop(); main = emptyList()
        pass(500); pass(3_000); Thread.sleep(200)
        assertNull(VScreenOwnership.givenFor("example.shop")); assertTrue(BackgroundOperation.state.value.userStopped)
    }

    @Test fun whatIsStillOnTheScreenIsStillHeld() = taken {
        BackgroundOperation.beginTakeover("s"); main = emptyList(); ours = listOf(task(13, "example.notes/.Main"))
        pass(500); pass(3_000); Thread.sleep(200)
        assertNull(VScreenOwnership.givenFor("example.shop")); assertEquals("s", held)
    }

    /** The app is moved away and the display draws nothing new: its last page was shown, and read, for as long as it stayed so. */
    @Test fun thePageOfAnAppThatLeftIsNotShownAnyMore() = withTestDisplay("s") { d ->
        ShadowSystemClock.advanceBy(Duration.ofSeconds(100))
        val record = VScreenDisplay::class.java.getDeclaredField("latestRecord").apply { isAccessible = true }
        val make = record.type.declaredConstructors.first { it.parameterCount == 4 }.apply { isAccessible = true }
        fun shows(at: Long) = android.graphics.Bitmap.createBitmap(d.width, d.height, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            for (y in 0 until b.height step 2) for (x in 0 until b.width) b.setPixel(x, y, 0xff000000.toInt())
            for (y in 1 until b.height step 2) for (x in 0 until b.width) b.setPixel(x, y, 0xffffffff.toInt())
            record.set(d, make.newInstance(b, d.version, at, 0))
        }
        main = emptyList(); ours = listOf(task(9, "example.shop/.Main")); look()
        val page = shows(android.os.SystemClock.elapsedRealtime()); val v = d.version
        look(); assertTrue("it is there", d.latestFrame() === page)
        ours = emptyList(); main = listOf(task(9, "example.shop/.Main")); pass(1_000)
        assertTrue(d.latestFrame() !== page); assertTrue(VScreenActivity.uniform(d.latestFrame())); assertTrue(d.version > v)
        // What is drawn after it left is what is there: a system dialog has no task of its own.
        val dialog = shows(android.os.SystemClock.elapsedRealtime() + 1); pass(1_000)
        assertTrue(d.latestFrame() === dialog)
    }

    /** An app that leaves is followed by an empty frame: drawn at once, the floating window went white until the app was found. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theLastPictureStaysUntilItIsKnownWhereTheAppWent() = withTestDisplay("s") { d ->
        VScreenDisplay::class.java.getDeclaredField("previewLongSide").apply { isAccessible = true }.set(d, 96)
        val paint = VScreenDisplay::class.java.getDeclaredMethod("paintPreview", android.graphics.Bitmap::class.java, Int::class.java, Int::class.java, Int::class.java).apply { isAccessible = true }
        val full = android.graphics.Bitmap.createBitmap(d.width, d.height, android.graphics.Bitmap.Config.ARGB_8888)
        paint.invoke(d, full, d.width, d.height, 0)
        assertNotNull("with nothing before it, it is what there is", d.previewFrame())
        full.eraseColor(0xff336699.toInt()); android.graphics.Canvas(full).drawRect(0f, 0f, d.width / 2f, d.height.toFloat(), android.graphics.Paint().apply { color = -1 })
        paint.invoke(d, full, d.width, d.height, 0)
        val page = d.previewFrame()!!; val told = d.previewVersion.value
        assertNull(d.previewFlat); assertEquals(0xff336699.toInt(), page.getPixel(page.width - 2, page.height / 2))
        full.eraseColor(0)
        repeat(4) { paint.invoke(d, full, d.width, d.height, 0) }
        assertTrue(d.previewFrame() === page); assertEquals(0xff336699.toInt(), page.getPixel(page.width - 2, page.height / 2))
        assertEquals("nothing drawn is shown as white", -1, d.previewFlat); assertTrue("the viewer hears of it", d.previewVersion.value > told)
    }

    @Test fun aScreenWhoseAppLeftIsEmptyUntilTheNextOne() = withTestDisplay("s") {
        look(); assertEquals("none was there yet", false, VScreenOwnership.empty.value)
        ours = listOf(task(9, "example.shop/.Main")); look(); assertEquals(false, VScreenOwnership.empty.value)
        ours = emptyList(); look(); assertEquals(true, VScreenOwnership.empty.value)
        ours = listOf(task(10, "example.notes/.Main")); look(); assertEquals(false, VScreenOwnership.empty.value)
    }

    @Test fun aCopyTheUserAgreedToIsTheAgents() = taken {
        assertTrue("not without asking", Guard.check(Guard.Act.OPEN, "example.shop", "s") is Guard.Verdict.Deny)
        VScreenOwnership.agentLaunched("s", "example.shop")
        assertTrue("it did not open here", input() is Guard.Verdict.Deny)
        ours = listOf(task(12, "example.shop/.Main"))
        VScreenOwnership.agentLaunched("s", "example.shop")
        assertEquals(Guard.Verdict.Allow, input())
    }

    @Test fun anotherAppLeavesItWithTheUser() = taken {
        ours = listOf(task(13, "example.notes/.Main"))
        VScreenOwnership.agentLaunched("s", "example.notes")
        assertEquals("it works on the other one", Guard.Verdict.Allow, input())
        assertTrue("and does not open this one unasked", Guard.check(Guard.Act.OPEN, "example.shop", "s") is Guard.Verdict.Deny)
    }
}
