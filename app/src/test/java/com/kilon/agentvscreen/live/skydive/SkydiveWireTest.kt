package com.kilon.agentvscreen.live.skydive

import com.kilon.agentvscreen.live.Axis
import com.kilon.agentvscreen.live.LiveCommand
import com.kilon.agentvscreen.live.LiveEvents
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveGesture
import com.kilon.agentvscreen.live.LiveMark
import com.kilon.agentvscreen.live.LiveOutcome
import com.kilon.agentvscreen.live.LiveStep
import com.kilon.agentvscreen.live.Shape
import com.kilon.agentvscreen.live.Spot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveWireTest {
    private class Heard : LiveEvents {
        var ready = 0; var dropped = 0; var ended = 0
        var fault: LiveFault? = null
        val steps = ArrayList<LiveStep>(); val said = ArrayList<String>(); val holds = ArrayList<Boolean>()
        override fun ready() { ready++ }
        override fun steps(batch: List<LiveStep>) { steps += batch }
        val revoked = ArrayList<String>()
        override fun drop(pending: List<LiveStep>) { dropped++; revoked += pending.map { it.id } }
        override fun hold(on: Boolean) { holds += on }
        override fun said(text: String) { said += text }
        val drafts = ArrayList<Pair<String, LiveMark?>>(); val notes = ArrayList<String>(); var hushed = 0
        override fun draft(id: String, stamp: Long?, mark: LiveMark?) { drafts += id to mark }
        override fun note(text: String) { notes += text }
        override fun hush() { hushed++ }
        var coming = 0
        override fun coming() { coming++ }
        override fun ended(fault: LiveFault?) { ended++; this.fault = fault }
    }

    private val sent = ArrayList<JSONObject>()
    private val heard = Heard()
    private var ids = 0
    private val wire = SkydiveWire({ sent += JSONObject(it) }, heard) { "id${++ids}" }

    private fun open() { wire.bind("s1"); wire.receive("""{"type":"session.created","session":{"id":"s1"}}""") }
    private fun batch(n: Int, vararg updates: String) = wire.receive("""{"type":"computer.commands","batch_seq":$n,"updates":[${updates.joinToString(",")}]}""")
    private fun ready(id: String, command: String, stamp: Long? = 5) =
        """{"op":"ready","command_id":"$id",${stamp?.let { "\"input_video_capture_ntp_ms\":$it," } ?: ""}"command":$command}"""
    private fun decode(command: String) = wire.decode(JSONObject(command))

    @Test fun aSessionIsReadyOnlyUnderItsOwnId() {
        open()
        assertEquals(1, heard.ready)
        val other = Heard()
        SkydiveWire({}, other).apply { bind("s1"); receive("""{"type":"session.created","session":{"id":"s2"}}""") }
        assertEquals(LiveFault.Kind.PROTOCOL, other.fault?.kind)
    }

    @Test fun aCommandIsAnnouncedBeforeItIsComplete() {
        open()
        batch(0, """{"op":"begin","command_id":"a","command_type":"computer.text"}""")
        assertEquals(1, heard.coming); assertTrue(heard.steps.isEmpty())
        batch(1, ready("a", """{"type":"computer.text","text":"hi"}"""))
        assertEquals(1, heard.coming); assertEquals(1, heard.steps.size)
    }

    @Test fun anInstructionWaitsUntilItIsAccepted() {
        open()
        val id = wire.say("open settings")
        assertEquals("open settings", sent.last().getString("text"))
        assertTrue(wire.waitsFor(id))
        wire.receive("""{"type":"input.accepted","client_event_id":"$id"}""")
        assertFalse(wire.waitsFor(id))
    }

    @Test fun onlyFinishedCommandsRunUnderThePictureTheyName() {
        open()
        batch(0, """{"op":"begin","command_id":"a","command_type":"computer.click","input_video_capture_ntp_ms":42}""", """{"op":"delta","command_id":"a"}""")
        assertTrue(heard.steps.isEmpty())
        batch(1, ready("a", """{"type":"computer.click","x":{"absolute":10},"y":{"absolute":20}}""", stamp = null))
        assertEquals(42L, heard.steps.single().stamp)
        assertEquals(listOf(LiveCommand.Move(Axis.To(10.0), Axis.To(20.0)), LiveCommand.Tap), heard.steps.single().commands)
    }

    @Test fun aMissingBatchEndsTheSessionInsteadOfActingOnHalf() {
        open()
        batch(0, ready("a", """{"type":"computer.stop"}"""))
        batch(2, ready("b", """{"type":"computer.click","x":{"absolute":1},"y":{"absolute":1}}"""))
        assertEquals(1, heard.steps.size)
        assertEquals(LiveFault.Kind.PROTOCOL, heard.fault?.kind)
    }

    @Test fun takingBackAPieceOfAGestureTakesBackTheRest() {
        open()
        batch(0, """{"op":"begin","command_id":"a","command_type":"computer.drag"}""", """{"op":"cancelled","command_id":"a"}""")
        assertEquals(1, heard.dropped)
        batch(1, """{"op":"begin","command_id":"b","command_type":"computer.label"}""", """{"op":"cancelled","command_id":"b"}""")
        assertEquals(1, heard.dropped)
    }

    @Test fun aClickGivenUpBeforeItWasReadyLeavesTheDragAlone() {
        open()
        batch(0, ready("a", """{"type":"computer.drag"}"""), """{"op":"begin","command_id":"b","command_type":"computer.click"}""",
            """{"op":"cancelled","command_id":"b"}""", ready("c", """{"type":"computer.release"}"""))
        assertEquals(0, heard.dropped)
        assertEquals(listOf("a", "c"), heard.steps.map { it.id })
    }

    @Test fun aCancellationInTheSameBatchCannotReissueWhatWasJustRevoked() {
        open()
        batch(0, ready("a", """{"type":"computer.drag"}"""), """{"op":"cancel","command_id":"a"}""",
            ready("b", """{"type":"computer.click"}"""))
        assertEquals(1, heard.dropped)
        assertEquals(listOf("b"), heard.steps.map { it.id })
        assertEquals(listOf("a"), heard.revoked)
    }

    @Test fun decodingAKeyDoesNotHoldItAndLeftHoldStartsADrag() {
        assertEquals(listOf(LiveCommand.Down), decode("""{"type":"computer.hold","button":"left"}"""))
        val press = """{"type":"computer.press","character":"c"}"""
        val before = decode(press)
        decode("""{"type":"computer.hold","key":"ctrl"}""")
        assertEquals(before, decode(press))
    }

    @Test fun aWheelCanNameAFractionalTarget() {
        val commands = decode("""{"type":"computer.scroll","x":{"absolute":1.25},"y":{"relative":-0.25},"dy":50}""")
        val move = commands.first() as LiveCommand.Move
        assertEquals(1.25, (move.x as Axis.To).at, 0.0)
        assertEquals(-0.25, (move.y as Axis.By).delta, 0.0)
        assertEquals(LiveCommand.Scroll(0, 50), commands.last())
    }

    @Test fun outcomesUseTheWordsTheServiceKnows() {
        open()
        val all = listOf(LiveOutcome.DONE, LiveOutcome.STALE, LiveOutcome.FAILED, LiveOutcome.DENIED, LiveOutcome.UNANSWERED)
        all.forEachIndexed { i, o -> wire.report("c$i", o, 12.5 + i) }
        val r = sent.takeLast(all.size).map { it.getJSONArray("results").getJSONObject(0) }
        assertEquals(listOf("succeeded", "skipped", "failed", "failed", "failed"), r.map { it.getString("status") })
        assertEquals(listOf("", "stale_context", "invalid_command", "denied", "confirmation_timeout"), r.map { it.optString("code") })
        assertEquals("the service waits for a picture taken after this", listOf(12.5, 13.5, 14.5, 15.5, 16.5), r.map { it.getDouble("timestamp") })
    }

    @Test fun wordsAppearAsTheyAreWritten() {
        open()
        batch(0, """{"op":"begin","command_id":"a","command_type":"computer.label","input_video_capture_ntp_ms":7}""")
        batch(1, """{"op":"delta","command_id":"a","field":"text","append":"剩余 "}""", """{"op":"delta","command_id":"a","append":"154 GB"}""")
        assertEquals(listOf("剩余 ", "剩余 154 GB"), heard.drafts.map { (it.second!!.shape as Shape.Words).text })
        batch(2, ready("a", """{"type":"computer.label","text":"剩余 154 GB"}"""))
        assertEquals(Shape.Words("剩余 154 GB"), (heard.steps.single().commands.single() as LiveCommand.Draw).mark.shape)
        batch(3, """{"op":"begin","command_id":"b","command_type":"computer.ink","preview":{"tool":"pen","color":"red"}}""", """{"op":"delta","command_id":"b","field":"points","append":["1,2","3,4"]}""", """{"op":"cancelled","command_id":"b"}""")
        assertEquals(Shape.Line(listOf(Spot(1f, 2f), Spot(3f, 4f))), heard.drafts[2].second!!.shape)
        assertEquals("b" to null, heard.drafts.last())
        assertEquals("a drawing given up takes nothing else back", 0, heard.dropped)
    }

    @Test fun anErrorAboutOneMessageDoesNotEndTheSession() {
        open()
        wire.receive("""{"type":"error","error":{"code":"invalid_value","message":"unknown field"}}""")
        assertEquals(0, heard.ended)
        wire.receive("""{"type":"error","error":{"code":"rate_limit_exceeded"}}""")
        assertEquals(LiveFault.Kind.BUSY_ACCOUNT, heard.fault?.kind)
        val deaf = Heard(); val w = SkydiveWire({}, deaf).apply { bind("s"); receive("""{"type":"session.created","session":{"id":"s"}}"""); say("open settings") }
        w.receive("""{"type":"error","error":{"code":"invalid_value"}}""")
        assertEquals("the user would wait for an instruction nobody took", LiveFault.Kind.REJECTED, deaf.fault?.kind)
    }

    @Test fun aQuestionTakenBackOvertakesTheAnswer() {
        open()
        batch(0, ready("q", """{"type":"computer.confirm","text":"Send it?"}"""))
        assertEquals(listOf(LiveCommand.Ask("Send it?")), heard.steps.single().commands)
        batch(1, ready("x", """{"type":"computer.confirm.cancel"}"""))
        assertEquals(1, heard.dropped)
    }

    @Test fun theModelsVoiceStopsWhenItIsTakenBack() { open(); wire.receive("""{"type":"audio_clear"}"""); assertEquals(1, heard.hushed) }

    @Test fun safetyPausesAndEitherGoesOnOrEnds() {
        open()
        wire.receive("""{"type":"computer.safety.started"}""")
        wire.receive("""{"type":"computer.safety.finished","outcome":"allowed"}""")
        assertEquals(listOf(true, false), heard.holds)
        wire.receive("""{"type":"computer.safety.finished","outcome":"blocked","explanation":"Not this one"}""")
        assertEquals(LiveFault.Kind.SAFETY, heard.fault?.kind)
        assertEquals(listOf("Not this one"), heard.notes)
    }

    @Test fun closingSaysGoodbyeOnceAndNothingAfter() {
        open()
        wire.close(); wire.close()
        assertEquals(1, sent.count { it.getString("type") == "session.close" })
        wire.report("a", LiveOutcome.DONE, 0.0)
        assertEquals("session.close", sent.last().getString("type"))
        wire.receive("""{"type":"closed"}""")
        assertEquals(0, heard.ended)
    }

    @Test fun unknownEventsAreIgnoredAndBrokenOnesEnd() {
        open()
        wire.receive("""{"type":"telemetry.whatever"}""")
        assertEquals(0, heard.ended)
        wire.receive("{")
        assertEquals(LiveFault.Kind.PROTOCOL, heard.fault?.kind)
    }

    @Test fun desktopGesturesBecomeFingers() {
        val at = LiveCommand.Move(Axis.To(1.0), Axis.By(-2.0))
        val xy = """"x":{"absolute":1},"y":{"relative":-2}"""
        assertEquals(listOf(at), decode("""{"type":"computer.move",$xy}"""))
        assertEquals(listOf(at, LiveCommand.LongPress), decode("""{"type":"computer.click","button":"right",$xy}"""))
        assertEquals(listOf(at, LiveCommand.Tap, LiveCommand.Tap), decode("""{"type":"computer.double_click",$xy}"""))
        assertEquals(listOf(at, LiveCommand.Down), decode("""{"type":"computer.drag",$xy}"""))
        assertEquals(listOf(at, LiveCommand.Release()), decode("""{"type":"computer.release",$xy}"""))
        assertEquals(listOf(at, LiveCommand.Up), decode("""{"type":"computer.release","button":"left",$xy}"""))
        assertEquals(listOf(LiveCommand.Release("ctrl")), decode("""{"type":"computer.release","key":"ctrl"}"""))
        assertEquals(listOf(LiveCommand.Scroll(0, 300)), decode("""{"type":"computer.scroll","dx":0,"dy":300}"""))
        assertEquals(listOf(LiveCommand.Home), decode("""{"type":"computer.hotkey","name":"spotlight"}"""))
        assertTrue(decode("""{"type":"computer.fold_paper"}""").isEmpty())
    }

    @Test fun aPressWithoutAPlaceIsAtThePointerAndHalfAPlaceIsNone() {
        assertEquals(listOf(LiveCommand.Tap), decode("""{"type":"computer.click"}"""))
        assertEquals(listOf(LiveCommand.Release()), decode("""{"type":"computer.release"}"""))
        for (t in listOf("click", "double_click", "drag", "release", "move")) assertTrue(t, decode("""{"type":"computer.$t","x":{"absolute":1}}""").isEmpty())
        assertTrue(decode("""{"type":"computer.click","x":{"absolute":1},"y":{"near":1}}""").isEmpty())
        assertTrue(decode("""{"type":"computer.move"}""").isEmpty())
    }

    @Test fun keysSpeakTheWordsOfAct() {
        val k = LiveGesture()
        fun press(key: String = "", character: String = "") = listOfNotNull(k.resolve(LiveCommand.Press(key, character)))
        assertEquals(listOf(LiveCommand.Key("back")), press("Escape"))
        assertEquals(listOf(LiveCommand.Key("enter")), press("return"))
        assertEquals(listOf(LiveCommand.Key("ctrl+a")), press("cmd+a"))
        assertEquals(listOf(LiveCommand.Home), press("command+space"))
        assertEquals(listOf(LiveCommand.Type("é")), press(character = "é"))
        assertTrue(press("hyper+a").isEmpty())
        k.resolve(LiveCommand.Hold("Meta_Left"))
        assertEquals(listOf(LiveCommand.Key("ctrl+c")), press(character = "C"))
        wire.report("hold", LiveOutcome.DONE, 1.0, k.held)
        k.resolve(LiveCommand.Release("cmd"))
        assertEquals("cmd", sent.last().getJSONArray("held_modifiers").getString(0))
        assertTrue(k.held.isEmpty())
        assertEquals(listOf(LiveCommand.Type("C")), press(character = "C"))
    }

    @Test fun whatTheServiceSaysIsLoggedWithoutNames() =
        assertEquals("Limit reached for # in # try again in # minutes", SkydiveWire.unnamed("Limit reached for user_8Abc12 in someone@example.com try again in 5 minutes"))

    @Test fun refusalsAreSortedByWhatTheUserCanDo() {
        fun kind(j: String) = SkydiveWire.faultOf(JSONObject(j)).kind
        assertEquals(LiveFault.Kind.BUSY_ACCOUNT, kind("""{"code":"rate_limit_exceeded"}"""))
        assertEquals(LiveFault.Kind.NO_ACCESS, kind("""{"message":"You do not have access to this feature"}"""))
        assertEquals(LiveFault.Kind.SIGN_IN, kind("""{"type":"unauthorized"}"""))
        assertNull(SkydiveWire.faultOf(JSONObject("""{"code":"has a Token: abc","message":"x"}""")).detail)
    }
}
