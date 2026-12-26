package com.kilon.agentvscreen.live.skydive

import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.live.Axis
import com.kilon.agentvscreen.live.LiveCommand
import com.kilon.agentvscreen.live.LiveEvents
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveOutcome
import com.kilon.agentvscreen.live.LiveStep
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/**
 * Skydive's data channel: JSON events in, JSON events out. The protocol is not published; what is here was learned from
 * open clients of it (joyride, skyphone, Skydive-Android; all MIT). Pure, one thread.
 */
internal class SkydiveWire(
    private val send: (String) -> Unit, private val events: LiveEvents,
    /** How long ago the picture with this stamp was taken. */
    private val age: (Long) -> Long? = { null },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private var sessionId: String? = null
    private var active = false
    private var over = false
    private var batch = -1L
    /** A command announced and not yet complete: its type, the picture it names and what is visible already. */
    private class Coming(val type: String, val stamp: Long?, val draft: SkydiveDraft?)
    private val open = HashMap<String, Coming>()
    /** The instruction not yet acknowledged. */
    private var unheard: String? = null
    private val ignored = HashSet<String>()

    /** The id the signaling call answered with. */
    fun bind(id: String) { sessionId = id }

    fun say(text: String): String {
        val id = newId()
        unheard = id
        send(JSONObject().put("type", "input.text.append").put("source", "typed").put("text", text)
            .put("event_id", id).put("submission_id", newId()).toString())
        return id
    }

    /** Whether the instruction [eventId] is still without an answer. */
    fun waitsFor(eventId: String): Boolean = !over && unheard == eventId

    /**
     * [atSec]: when it was done, on the clock the pictures carry. We tell the service that we time our steps
     * (`client_action_freshness`), so it waits for a picture taken after this.
     */
    fun report(id: String, outcome: LiveOutcome, atSec: Double, modifiers: List<String> = emptyList()) {
        if (over) return
        val r = JSONObject().put("command_id", id).put("timestamp", atSec)
        when (outcome) {
            LiveOutcome.DONE -> r.put("status", "succeeded")
            LiveOutcome.STALE -> r.put("status", "skipped").put("code", "stale_context")
            LiveOutcome.FAILED -> r.put("status", "failed").put("code", "invalid_command")
            LiveOutcome.DENIED -> r.put("status", "failed").put("code", "denied")
            LiveOutcome.UNANSWERED -> r.put("status", "failed").put("code", "confirmation_timeout")
        }
        send(JSONObject().put("type", "computer.command.results").put("event_id", newId())
            .put("results", JSONArray().put(r)).put("held_modifiers", JSONArray(modifiers)).toString())
    }

    fun cleared() { if (active && !over) send(JSONObject().put("type", "annotations.clear").put("event_id", newId()).toString()) }

    fun close() {
        if (over) return
        over = true
        if (active) send(JSONObject().put("type", "session.close").put("event_id", newId()).toString())
    }

    private fun end(fault: LiveFault?) {
        if (over) return
        over = true
        events.ended(fault)
    }

    fun receive(text: String) {
        if (over) return
        try { event(JSONObject(text)) }
        catch (e: JSONException) { end(LiveFault(LiveFault.Kind.PROTOCOL, "JSON")) }
    }

    private fun event(e: JSONObject) {
        when (e.optString("type")) {
            "session.created" -> {
                if (active || e.optJSONObject("session")?.optString("id") != sessionId) return end(LiveFault(LiveFault.Kind.PROTOCOL, "session"))
                active = true
                events.ready()
            }
            "input.accepted" -> if (e.optString("client_event_id") == unheard) unheard = null
            "computer.commands" -> commands(e)
            "computer.safety.started" -> events.hold(true)
            "computer.safety.finished" ->
                if (e.optString("outcome") == "allowed") events.hold(false)
                else {
                    e.optString("explanation").takeIf { it.isNotBlank() && !e.isNull("explanation") }?.let(events::note)
                    end(LiveFault(LiveFault.Kind.SAFETY))
                }
            "computer.label.updated" -> {
                val l = e.opt("label")
                events.said((l as? JSONObject)?.optString("text") ?: l as? String ?: e.optString("title").ifEmpty { e.optString("text") })
            }
            "audio_clear" -> events.hush()
            // Offered none, so nothing here can answer one; the model is told, or it would wait.
            "tool.call" -> send(JSONObject().put("type", "tool.result.submit").put("event_id", newId()).put("call_id", e.optString("call_id"))
                .put("status", "failed").put("output", "No tools here.").toString())
            "error" -> {
                val x = e.optJSONObject("error") ?: e
                AppLogger.warning("Live", "skydive says: ${x.optString("code")} ${unnamed(x.optString("message"))}")
                val f = faultOf(x)
                // The rest is about one message of ours, not about the session, which goes on; an instruction that was not
                // taken is the exception: the user would wait for nothing.
                if (f.kind != LiveFault.Kind.REJECTED || !active || unheard != null) end(f)
            }
            "closed", "session.closed" -> end(null)
            // telemetry.*, and whatever is added next: nothing to do here, but good to know of.
            else -> e.optString("type").let { t -> if (ignored.size < 24 && WORD.matches(t) && ignored.add(t)) AppLogger.info("Live", "skydive event not used: $t") }
        }
    }

    private fun commands(e: JSONObject) {
        val n = e.optLong("batch_seq", -1)
        // Missing one would mean acting on half of what the model did.
        if (n < 0 || (batch >= 0 && n != batch + 1)) return end(LiveFault(LiveFault.Kind.PROTOCOL, "batch"))
        batch = n
        var ready = ArrayList<LiveStep>()
        fun revoke() { events.drop(ready); ready = ArrayList() }
        val updates = e.optJSONArray("updates") ?: return
        for (i in 0 until updates.length()) {
            val u = updates.getJSONObject(i)
            val id = u.optString("command_id").ifEmpty { return end(LiveFault(LiveFault.Kind.PROTOCOL, "command")) }
            val stamp = (u.opt("input_video_capture_ntp_ms") as? Number)?.toLong()
            when (u.optString("op")) {
                "begin" -> {
                    val type = u.optString("command_type")
                    val c = Coming(type, stamp, if (SkydiveDrawing.draws(type)) SkydiveDraft(type, u.optJSONObject("preview")) else null)
                    open[id] = c
                    events.coming()
                    c.draft?.mark(id)?.let { events.draft(id, stamp, it) }
                }
                "delta" -> open[id]?.let { c ->
                    if (c.draft?.add(u.optString("field"), u.opt("append")) == true) c.draft.mark(id)?.let { events.draft(id, c.stamp ?: stamp, it) }
                }
                "cancelled", "cancel" -> {
                    val c = open.remove(id)
                    if (c?.draft != null) events.draft(id, null, null)
                    if (c == null || c.type in PARTS) revoke()
                }
                "ready" -> {
                    val before = open.remove(id)
                    val c = u.optJSONObject("command")
                    val on = stamp ?: before?.stamp
                    // The question waits on the user, and with it everything behind it: this has to overtake it.
                    if (c?.optString("type") == "computer.confirm.cancel") revoke()
                    ready += LiveStep(id, on, c?.let { decode(it, id) }.orEmpty(), c?.let(::nameOf).orEmpty(), on?.let(age))
                }
            }
        }
        if (ready.isNotEmpty()) events.steps(ready)
    }

    /** For the log: the kind and, for a drawing, the names of its fields (its shapes vary); no content. */
    private fun nameOf(c: JSONObject): String {
        val type = c.optString("type").removePrefix("computer.").takeIf(WORD::matches) ?: return ""
        if (!SkydiveDrawing.draws(type)) return type
        return type + c.keys().asSequence().filter { it != "type" && WORD.matches(it) }.sorted().take(8).joinToString(",", "(", ")")
    }

    /** What [c] stands for here; empty: nothing we can do. */
    internal fun decode(c: JSONObject, id: String = ""): List<LiveCommand> = when (c.optString("type")) {
        "computer.move" -> aim(c)
        "computer.click" -> when (c.optString("button", "left")) {
            "left" -> aim(c, LiveCommand.Tap)
            "right" -> aim(c, LiveCommand.LongPress)
            else -> emptyList()
        }
        "computer.double_click" -> aim(c, LiveCommand.Tap, LiveCommand.Tap)
        "computer.drag" -> if (c.optString("button", "left") == "left") aim(c, LiveCommand.Down) else emptyList()
        "computer.release" -> when {
            c.optString("key").isNotEmpty() -> listOf(LiveCommand.Release(c.getString("key")))
            c.optString("button").isNotEmpty() -> aim(c, LiveCommand.Up)
            else -> aim(c, LiveCommand.Release())
        }
        "computer.scroll" -> aim(c, LiveCommand.Scroll(c.optInt("dx"), c.optInt("dy")))
        "computer.sleep", "computer.wait" -> listOf(LiveCommand.Pause(c.optLong("ms")))
        "computer.hold" -> if (c.optString("button") == "left") aim(c, LiveCommand.Down) else listOf(LiveCommand.Hold(c.optString("key")))
        "computer.press" -> listOf(LiveCommand.Press(c.optString("key"), c.optString("character")))
        "computer.hotkey" -> hotkey(c.optString("name"))
        "computer.text" -> c.optString("text").takeIf { it.isNotEmpty() }?.let { listOf(LiveCommand.Type(it)) }.orEmpty()
        "computer.long_press" -> aim(c, LiveCommand.LongPress)
        "computer.fling" -> aim(c).ifEmpty { if (c.isNull("x")) NOTHING else return emptyList() } + LiveCommand.Fling(c.optInt("dx"), c.optInt("dy"))
        "computer.pinch" -> aim(c, LiveCommand.Pinch(c.optDouble("scale", 1.6).toFloat()))
        "computer.back" -> listOf(LiveCommand.Key("back"))
        "computer.home", "computer.recents" -> listOf(LiveCommand.Home)
        "computer.launch_app", "computer.open_app" ->
            listOf("app", "package", "name").map { c.optString(it) }.firstOrNull { it.isNotBlank() }?.let { listOf(LiveCommand.Open(it)) }.orEmpty()
        "computer.tap_text", "computer.click_text" -> c.optString("text").takeIf { it.isNotBlank() }?.let { listOf(LiveCommand.TapText(it)) }.orEmpty()
        "computer.confirm" -> listOf("text", "title", "prompt").map { c.optString(it) }.firstOrNull { it.isNotBlank() }?.let { listOf(LiveCommand.Ask(it)) }.orEmpty()
        "computer.confirm.cancel" -> NOTHING
        // A closer look at a part of the screen: the pictures are all there is, and they are sharp enough to read.
        "computer.inspect" -> NOTHING
        "computer.task.activate", "computer.task.finish", "computer.task.dismiss" ->
            listOf("title", "text").map { c.optString(it) }.firstOrNull { it.isNotBlank() }?.let { listOf(LiveCommand.Title(it)) } ?: NOTHING
        "computer.annotations.clear", "computer.clear" -> listOf(LiveCommand.Erase(c.optString("drawing_id").ifEmpty { null }))
        "computer.stop" -> listOf(LiveCommand.Finish)
        "computer.hangup" -> listOf(LiveCommand.HangUp)
        else -> if (SkydiveDrawing.draws(c.optString("type"))) draw(c, id) else emptyList()
    }

    private fun draw(c: JSONObject, id: String): List<LiveCommand> = when {
        SkydiveDrawing.gesture(c) == "clear" -> listOf(LiveCommand.Erase(null))
        SkydiveDrawing.tool(c) == "bg" -> NOTHING
        SkydiveDrawing.tool(c) == "eraser" -> SkydiveDrawing.rubbed(c).let { (along, r) -> listOf(LiveCommand.Rub(along, r)) }
        else -> SkydiveDrawing.mark(id, c)?.let { listOf(LiveCommand.Draw(it)) }.orEmpty()
    }

    /** [then] at the place [c] names, or where the pointer is when it names none. Half a place is no place: nothing is done. */
    private fun aim(c: JSONObject, vararg then: LiveCommand): List<LiveCommand> {
        if (c.isNull("x") && c.isNull("y")) return then.toList()
        val x = c.optJSONObject("x")?.let(::axis) ?: return emptyList()
        val y = c.optJSONObject("y")?.let(::axis) ?: return emptyList()
        return listOf(LiveCommand.Move(x, y)) + then
    }

    private fun axis(o: JSONObject): Axis? = when {
        o.has("absolute") -> Axis.To(o.getDouble("absolute"))
        o.has("relative") -> Axis.By(o.getDouble("relative"))
        else -> null
    }

    companion object {
        private val WORD = Regex("[a-z0-9_.]{1,48}")
        /** A message of the service without what could name someone: anything with digits in it, or very long. */
        internal fun unnamed(text: String): String = text.take(300).split(Regex("\\s+")).joinToString(" ") { w -> if (w.length > 24 || w.any { it.isDigit() } || '@' in w || '/' in w) "#" else w }

        /** Done, with nothing to send to the screen. */
        private val NOTHING = listOf(LiveCommand.Pause(0))
        /** Pieces of one gesture: when one is taken back, the rest means something else. */
        private val PARTS = setOf("", "computer.move", "computer.drag", "computer.release", "computer.hold", "computer.confirm")

        /** A refusal in the service's words, by what it is about; its text may repeat the request, so it is not kept. */
        fun faultOf(e: JSONObject): LiveFault {
            val words = listOf("code", "type", "message").joinToString(" ") { e.optString(it) }.lowercase().replace('_', ' ').replace('-', ' ')
            val name = e.optString("code").ifEmpty { e.optString("type") }.takeIf { Regex("[a-z0-9_.]{1,48}").matches(it) }
            val kind = when {
                "unsupported country" in words || "country, region" in words -> LiveFault.Kind.EXIT
                listOf("entitle", "forbidden", "access denied", "not have access", "not enabled", "permission").any { it in words } -> LiveFault.Kind.NO_ACCESS
                listOf("rate limit", "quota", "usage limit", "too many").any { it in words } -> LiveFault.Kind.BUSY_ACCOUNT
                listOf("unauthorized", "token expired", "authentication").any { it in words } -> LiveFault.Kind.SIGN_IN
                else -> LiveFault.Kind.REJECTED
            }
            return LiveFault(kind, name)
        }
    }

    private fun hotkey(name: String): List<LiveCommand> = when (name.lowercase()) {
        "copy" -> key("ctrl+c")
        "cut" -> key("ctrl+x")
        "paste" -> key("ctrl+v")
        "select_all" -> key("ctrl+a")
        "undo" -> key("ctrl+z")
        "redo" -> key("ctrl+shift+z")
        "back" -> key("back")
        "home", "spotlight", "launchpad", "show_desktop", "mission_control", "app_switcher" -> listOf(LiveCommand.Home)
        else -> emptyList()
    }

    private fun key(k: String) = listOf(LiveCommand.Key(k))
}
