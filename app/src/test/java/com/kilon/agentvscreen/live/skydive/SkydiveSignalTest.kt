package com.kilon.agentvscreen.live.skydive

import com.kilon.agentvscreen.live.Live
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SkydiveSignalTest {
    private fun faultOf(block: () -> Unit): LiveFault { try { block() } catch (e: LiveFault) { return e }; fail("no fault"); throw AssertionError() }

    @Test fun aReplyMayArriveInPiecesButNeverReadsPastTheByteBudget() {
        val input = object : java.io.ByteArrayInputStream("ab中rest".toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(1, len))
        }
        assertEquals("ab中", input.readReply(5))
        assertEquals(4, input.available())
        assertEquals("short", "short".byteInputStream().readReply(64))
        assertEquals("", "".byteInputStream().readReply(64))
    }

    @Test fun theOfferCarriesTheUsersChoices() {
        val b = SkydiveSignal.body("v=0 offer", LiveSpec(voice = null, mapOf("model" to "sd-ultrafast", "effort" to "high")))
        val s = b.getJSONObject("session")
        assertEquals("sd-ultrafast", s.getString("model"))
        assertEquals("high", s.getJSONObject("computer").getString("reasoning_effort"))
        assertEquals("v=0 offer", b.getJSONObject("transport").getString("sdp"))
        assertFalse(SkydiveSignal.body("v=0", LiveSpec(null, emptyMap())).getJSONObject("session").has("model"))
    }

    @Test fun aModelThatIsSpokenToBeginsBeforeTheSentenceEnds() {
        val plain = SkydiveSignal.context(emptyList()); val heard = SkydiveSignal.context(emptyList(), heard = true)
        assertTrue(heard.startsWith(plain))
        for (w in listOf("Do not wait for them to finish", "change course at once", "cannot be undone")) assertTrue(w, w in heard)
        assertFalse("nobody is heard in a written session", "Do not wait for them to finish" in plain)
    }

    @Test fun whatWasSaidAloudIsNotToldAsAnEmptyLine() {
        val said = listOf(Live.Line(Live.Who.USER, "", clip = Live.Clip(900, listOf(50))), Live.Line(Live.Who.MODEL, "Two so far"))
        assertTrue(SkydiveSignal.context(said).endsWith("So far:\nYou: Two so far"))
    }

    @Test fun theModelIsToldWhatItCanDrawWith() {
        fun tools(marks: Boolean) = SkydiveSignal.body("v=0", LiveSpec(null, emptyMap(), marks)).getJSONObject("session").getJSONObject("computer").getJSONObject("drawing").getJSONArray("supported").length()
        assertEquals(SkydiveDrawing.TOOLS.size, tools(true)); assertEquals(0, tools(false))
    }

    @Test fun aSessionTakenUpAgainKnowsWhatWasSaid() {
        val said = listOf(Live.Line(Live.Who.USER, "find a café"), Live.Line(Live.Who.NOTE, "blocked"), Live.Line(Live.Who.MODEL, "Two so far"))
        val c = SkydiveSignal.context(said)
        assertEquals(true, c.endsWith("User: find a café\nYou: Two so far"))
        for (w in listOf("act as soon as the picture shows", "do not sleep", "aim again from the new picture")) assertTrue(w, w in c)
        assertEquals("a fresh one hears of nothing before", false, "So far" in SkydiveSignal.context(emptyList()))
    }

    @Test fun anAnswerNeedsASessionAndADescription() {
        assertEquals("s", SkydiveSignal.answer("""{"session":{"id":"s"},"transport":{"sdp":"v=0\r\n"}}""").session)
        for (bad in listOf("", "<html>", """{"session":{"id":"s"}}""", """{"session":{"id":""},"transport":{"sdp":"v=0"}}"""))
            assertEquals(LiveFault.Kind.PROTOCOL, faultOf { SkydiveSignal.answer(bad) }.kind)
    }

    @Test fun whereTheTrafficComesOutIsNotTheAccountsFault() {
        assertEquals(LiveFault.Kind.EXIT, SkydiveSignal.refusal(403, """{"error":{"code":"unsupported_country_region_territory"}}""").kind)
        assertEquals(LiveFault.Kind.EXIT, SkydiveSignal.refusal(403, """{"error":{"message":"Country, region, or territory not supported"}}""").kind)
        assertEquals(LiveFault.Kind.EXIT, SkydiveSignal.refusal(403, "<html>check</html>").kind)
        assertEquals(LiveFault.Kind.NO_ACCESS, SkydiveSignal.refusal(403, """{"error":{"code":"not_enabled"}}""").kind)
    }

    @Test fun theFastestSpeedIsOfferedToPro500Only() {
        val speed = SkydiveProvider.options.first { it.key == "model" }
        fun offered(plan: String?) = speed.choicesFor(plan).map { it.value }
        assertEquals(listOf("sd-fast", "sd-ultrafast"), offered("promax"))
        for (plan in listOf("prolite", "pro", "plus", "free", "team", "self_serve_business_prolite", "enterprise")) assertEquals(plan, listOf("sd-fast"), offered(plan))
        assertEquals("not known: the page says whom it is for", 2, offered(null).size)
        assertEquals("the default is there for everyone", "sd-fast", speed.default)
    }

    @Test fun thePlanIsWhatTheServiceSaysAboutThisAccount() {
        assertEquals("promax", SkydiveSignal.planIn("""{"account_id":"a1","plan_type":"promax"}""", "a1"))
        assertEquals("pro", SkydiveSignal.planIn("""{"plan_type":"pro"}""", "a1"))
        assertEquals("pro", SkydiveSignal.planIn("""{"account_id":null,"plan_type":"pro"}""", "a1"))
        for (no in listOf("""{"account_id":"a2","plan_type":"promax"}""", """{"plan_type":"unknown"}""", """{"plan_type":{"x":1}}""", """{"plan_type":null}""", "{}", "<html>")) assertEquals(no, null, SkydiveSignal.planIn(no, "a1"))
        assertEquals(listOf("Pro 100", "Pro 200", "Pro 500", "Plus", "Business Premium"), listOf("prolite", "pro", "promax", "plus", "self_serve_business_prolite").map(SkydiveAccount::planName))
    }

    @Test fun theAllowanceIsSkydivesOwn() {
        val own = SkydiveSignal.limits("""{"rate_limit":{"primary_window":{"used_percent":5}},"additional_rate_limits":[{"limit_name":"skydive","rate_limit":{"primary_window":{"used_percent":100,"limit_window_seconds":18000,"reset_at":1790000000},"secondary_window":{"used_percent":40.5,"limit_window_seconds":604800,"reset_at":1790000000000}}}]}""")!!
        assertEquals(listOf(0.0, 59.5), own.map { it.left }); assertEquals(listOf(18_000L, 604_800L), own.map { it.spanSec })
        assertEquals("seconds or milliseconds", listOf(1_790_000_000_000L, 1_790_000_000_000L), own.map { it.resetsAt })
        assertEquals(95.0, SkydiveSignal.limits("""{"source":"skydive","rate_limit":{"primary_window":{"used_percent":5}}}""")!!.single().left, 0.01)
        for (no in listOf("", "{}", """{"source":"codex","rate_limit":{"primary_window":{"used_percent":5}}}""")) assertEquals(no, null, SkydiveSignal.limits(no))
    }

    @Test fun aRefusalSaysTheStatusAndNeverThePage() {
        assertEquals(LiveFault.Kind.NO_ACCESS, SkydiveSignal.refusal(403, "").kind)
        assertEquals("HTTP 403 challenge", SkydiveSignal.refusal(403, "<html>blocked for you</html>").detail)
        assertEquals(LiveFault.Kind.BUSY_ACCOUNT, SkydiveSignal.refusal(429, "").kind)
        assertEquals("HTTP 400 bad_offer", SkydiveSignal.refusal(400, """{"error":{"code":"bad_offer","message":"secret"}}""").detail)
    }
}
