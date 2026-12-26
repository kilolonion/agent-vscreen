package com.kilon.agentvscreen.cmd

import android.app.Application
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.api.Policy
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.core.withTestDisplay
import com.kilon.agentvscreen.host.StrongConfirm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An agent that may only look changes nothing and reaches nothing of another agent. An act that only waits counts as looking. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LookOnlyTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    @Before fun setUp() { ApiConfig.init(ctx); Tokens.init(ctx); StrongConfirm.resetForTests() }
    @After fun tearDown() = StrongConfirm.resetForTests()

    private fun onlyLooks(call: Call, vararg act: String) = Call.with(call) { VScreenOffloadHandler(ctx).onlyLooks(VScreenOptions.args("act", VScreenOptions.normalize("act", act.toList()))) }
    private fun caller(t: Tokens.Token, source: Call.Source = Call.Source.LOCAL) = Call("s", t.id, t.name, t.scopes, source = source)

    @Test fun aLookOnlyAgentBringsNoStepsAlong() {
        val looks = caller(Tokens.createLevel("looks", Tokens.LOOK).first)
        for (act in listOf(arrayOf("wait 1s"), arrayOf("--watch", "2s"), arrayOf())) assertEquals(act.joinToString(" "), true, onlyLooks(looks, *act))
        assertEquals("the same from the cloud", true, onlyLooks(caller(Tokens.createPublic("cloud", "look"), Call.Source.PUBLIC), "wait 1s"))
    }

    @Test fun anAgentThatIsAskedAboutEachStepBringsNoneAlongEither() {
        val asks = Tokens.createLevel("asks", Policy.CUSTOM, mapOf(Policy.OPERATE to Policy.Act.ASK)).first
        assertEquals(true, onlyLooks(caller(asks), "wait 1s"))
    }

    /** It looks at whoever's screen there is. What happened to that agent, and what it did, is not the screen. */
    @Test fun aLookOnlyAgentBorrowsTheScreenAndNothingElse() = withTestDisplay("worker.default") {
        val looks = caller(Tokens.createLevel("looks", Tokens.LOOK).first)
        val h = VScreenOffloadHandler(ctx)
        for (sub in listOf("look", "spots", "act", "tasks", "status")) assertEquals(sub, "worker.default", Call.with(looks) { h.sessionFor(sub, "s") })
        for (sub in listOf("events", "task", "note", "keep", "ask", "done", "release")) assertEquals(sub, "s", Call.with(looks) { h.sessionFor(sub, "s") })
        assertEquals("s", Call.with(caller(Tokens.createLevel("operates", Tokens.FREE).first)) { h.sessionFor("look", "s") })
        assertEquals("the numbers it was given are its own", "s", Call.with(looks) { memoryOf("worker.default") })
        assertEquals("worker.default", memoryOf("worker.default"))
    }

    @Test fun anAgentThatOperatesKeepsThem() {
        val operates = caller(Tokens.createLevel("operates", Tokens.FREE).first)
        for (act in listOf(arrayOf("wait 1s"), arrayOf("--watch", "2s"), arrayOf("tap 1 2"))) assertEquals(act.joinToString(" "), false, onlyLooks(operates, *act))
        assertEquals(false, onlyLooks(caller(Tokens.createPublic("cloud", "operate"), Call.Source.PUBLIC), "wait 1s"))
    }
}
