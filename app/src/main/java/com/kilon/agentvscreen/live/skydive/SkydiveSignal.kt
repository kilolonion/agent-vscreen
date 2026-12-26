package com.kilon.agentvscreen.live.skydive

import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.live.Live
import com.kilon.agentvscreen.live.LiveAllowance
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveRoute
import com.kilon.agentvscreen.live.LiveSpec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.HttpsURLConnection

/** Read at most [limit] bytes, including on Android 11 and 12 where InputStream.readNBytes is absent. */
internal fun InputStream.readReply(limit: Int): String = use { stream ->
    val bytes = ByteArray(limit)
    var size = 0
    while (size < limit) {
        val n = stream.read(bytes, size, limit - size)
        if (n <= 0) break
        size += n
    }
    bytes.decodeToString(0, size)
}

/** The one call that opens a Skydive session: our WebRTC offer and what kind of computer this is, for its answer. */
internal object SkydiveSignal {
    private const val ADDRESS = "https://chatgpt.com/realtime/sd"
    private const val USAGE = "https://chatgpt.com/backend-api/wham/usage?source=skydive"
    private const val CHECK_MS = 15_000L
    /** This app under its own name, never a first-party client's. */
    val AGENT = "Agent-VScreen/${BuildConfig.VERSION_NAME}"

    class Answer(val session: String, val sdp: String)
    /** The token was refused: worth one more try with a fresh one. */
    class Expired : Exception()

    /** What the model is told about this screen: it thinks in desktop gestures, this says what they do here. */
    private val CONTEXT = """
        You control an Android phone screen by touch and see it as live video. Coordinates are pixels of the video. The screen is yours alone: the user does something else on their own screen meanwhile and watches you in a small window.
        Click to tap, double-click to double-tap, right-click to long-press. Drag to select or swipe between pages. Scroll with the wheel; hold Ctrl and scroll or press Ctrl +/- to zoom at the pointer. Escape is Android's Back.
        To open an app, press the spotlight hotkey: the home screen opens, ready to type. Type the app's name and press return.
        No menu bar, dock or notification shade. Tap a field, then type. Use arrows, Return, Tab, Delete and Ctrl+A/C/V/X/Z in text.
        Work in one flow: act as soon as the picture shows what you need, chain targets you already see on the same page, and do not sleep for a page that is already there. After a step that changes the page, aim again from the new picture. Watch a few pictures before repeating a tap. If two tries change nothing, try another way.
        Answer and report in the user's language with a short label. To explain or point something out, draw on the screen and do not tap. Drawings lie over the video and go away when the page is touched or scrolled.
        Payments and steps that cannot be undone are confirmed by the user on the phone; wait for the picture to change.
    """.trimIndent()
    /** Added when the user can be heard. The model gets their voice as it comes, but by habit waits for the end of a request. */
    private val HEARD = """
        The user talks to you while you work. Do not wait for them to finish: as soon as the first part of a sentence names something you can do, such as an app to open, start with it, and go on as the rest comes. Whatever they say later adds to the request or corrects it: change course at once from where the screen is now, without asking and without starting over. Only a step that cannot be undone, like sending, buying or deleting, waits until the request is complete.
    """.trimIndent()
    private const val HISTORY = 4_000

    /** [CONTEXT], and what was said before when a dropped connection is taken up again. */
    internal fun context(history: List<Live.Line>, heard: Boolean = false): String {
        val start = if (heard) "$CONTEXT\n$HEARD" else CONTEXT
        val said = history.filter { it.text.isNotEmpty() }.mapNotNull { l -> when (l.who) { Live.Who.USER -> "User: "; Live.Who.MODEL -> "You: "; Live.Who.NOTE -> null }?.plus(l.text) }
        return if (said.isEmpty()) start else "$start\nThis goes on with an interrupted session. So far:\n" + said.joinToString("\n").takeLast(HISTORY)
    }

    internal fun body(sdp: String, spec: LiveSpec): JSONObject {
        val options = spec.options
        val computer = JSONObject().put("platform", "macos")
            .put("reasoning_effort", options["effort"] ?: "low")
            .put("command_extensions", JSONArray().put("confirm").put("hangup"))
            .put("timing", JSONObject().put("sleep_mode", "relative").put("client_monotonic", true).put("client_action_freshness", true))
            .put("keyboard", JSONObject().put("keys", JSONArray()).put("symbolic_hotkeys", JSONArray()))
            .put("drawing", JSONObject().put("supported", JSONArray(if (spec.marks) SkydiveDrawing.TOOLS else emptyList<String>())))
            .put("previews", JSONArray().put("label_text"))
        val session = JSONObject().put("type", "skydive").put("computer", computer).put("context", context(spec.history, heard = spec.voice != null)).put("input", JSONArray())
        options["model"]?.let { session.put("model", it) }
        return JSONObject().put("session", session).put("transport", JSONObject().put("type", "webrtc").put("dcid", 0).put("sdp", sdp))
    }

    fun open(route: LiveRoute, who: SkydiveAccount.Credentials, sdp: String, spec: LiveSpec): Answer {
        val c = route.open(ADDRESS)
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("User-Agent", AGENT)
            c.setRequestProperty("Authorization", "Bearer ${who.token}")
            c.setRequestProperty("ChatGPT-Account-ID", who.account)
            c.setRequestProperty("X-Skydive-Preview", "1")
            c.outputStream.use { it.write(body(sdp, spec).toString().toByteArray()) }
            val status = c.responseCode
            if (status == 401) throw Expired()
            if (status !in 200..299) throw refusal(status, said(c), c.getHeaderField("cf-mitigated") != null)
            return answer(c.inputStream.readReply(1 shl 17))
        } catch (e: IOException) { c.disconnect(); throw LiveFault(LiveFault.Kind.NETWORK) }
    }

    /**
     * Whether both hosts serve this way out: each is asked something empty, without an account, both at once. The region is
     * looked at before anything else, so "you left something out" is the good answer. The connections are left standing for
     * the calls that follow: a second handshake on a slow node costs as much as the first.
     */
    fun check(route: LiveRoute) {
        val asked = listOf("https://auth.openai.com/oauth/token", ADDRESS).map { a -> CompletableFuture<Unit>().also { f ->
            Thread({ try { ask(route, a); f.complete(Unit) } catch (e: Throwable) { f.completeExceptionally(e) } }, "vscreen-live-ask").apply { isDaemon = true }.start()
        } }
        for (f in asked) try { f.get(CHECK_MS, TimeUnit.MILLISECONDS) }
            catch (e: ExecutionException) { throw e.cause as? LiveFault ?: LiveFault(LiveFault.Kind.NETWORK, e.cause?.javaClass?.simpleName) }
            catch (e: TimeoutException) { throw LiveFault(LiveFault.Kind.NETWORK, "timeout") }
    }

    private fun ask(route: LiveRoute, address: String) {
        val c = route.open(address)
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 7_000; c.readTimeout = 12_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("User-Agent", AGENT)
            c.outputStream.use { it.write("{}".toByteArray()) }
            val status = c.responseCode
            val text = said(c)
            if (status == 403 || status >= 500) throw refusal(status, text, c.getHeaderField("cf-mitigated") != null)
                .let { if (it.kind == LiveFault.Kind.NO_ACCESS) LiveFault(LiveFault.Kind.EXIT, it.detail) else it }
        } catch (e: IOException) { c.disconnect(); throw LiveFault(LiveFault.Kind.NETWORK) }
    }

    /** What the service says about the account's plan and its Skydive allowance ([planIn], [limits]); null when it does not say. */
    fun usage(route: LiveRoute, who: SkydiveAccount.Credentials): String? {
        val c = route.open(USAGE)
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 7_000; c.readTimeout = 12_000
            c.setRequestProperty("User-Agent", AGENT)
            c.setRequestProperty("Authorization", "Bearer ${who.token}")
            c.setRequestProperty("ChatGPT-Account-ID", who.account)
            val status = c.responseCode
            if (status != 200) { said(c); AppLogger.warning("Live", "skydive allowance HTTP $status"); return null }
            return c.inputStream.readReply(1 shl 16)
        } catch (e: IOException) { c.disconnect(); throw LiveFault(LiveFault.Kind.NETWORK) }
    }

    /** The plan of [account], unless the reply is about another one. */
    internal fun planIn(text: String, account: String): String? = runCatching {
        val r = JSONObject(text)
        val whose = r.opt("account_id") as? String
        (r.opt("plan_type") as? String)?.takeIf { WORD.matches(it) && it != "unknown" && (whose == null || whose == account) }
    }.getOrNull()
    private val WORD = Regex("[a-z0-9_]{1,48}")

    /** The windows of the limit that is Skydive's own; the general one only when the reply is about Skydive. */
    internal fun limits(text: String): List<LiveAllowance>? = try {
        val r = JSONObject(text)
        val more = r.optJSONArray("additional_rate_limits")
        val named = r.optJSONObject("skydive_rate_limit") ?: (0 until (more?.length() ?: 0)).mapNotNull { more?.optJSONObject(it) }
            .firstOrNull { it.optString("limit_name").equals("skydive", true) || it.optString("metered_feature").equals("skydive", true) }
        val from = r.optString("source")
        val limit = when {
            named != null -> named.optJSONObject("rate_limit") ?: named
            from.isEmpty() || from.equals("skydive", true) -> r.optJSONObject("rate_limit")
            else -> null
        }
        listOf("primary_window", "secondary_window").mapNotNull { limit?.optJSONObject(it) }.mapNotNull { w ->
            val used = w.optDouble("used_percent").takeIf { it.isFinite() && it >= 0 } ?: return@mapNotNull null
            val at = w.optLong("reset_at")
            LiveAllowance(w.optLong("limit_window_seconds"), (100 - used).coerceIn(0.0, 100.0), if (at <= 0) null else if (at > 100_000_000_000L) at else at * 1000)
        }.ifEmpty { null }
    } catch (e: JSONException) { null }

    private fun said(c: HttpsURLConnection): String = runCatching { c.errorStream?.readReply(8_192) }.getOrNull().orEmpty()

    internal fun answer(text: String): Answer = try {
        val r = JSONObject(text)
        val a = Answer(r.getJSONObject("session").getString("id"), r.getJSONObject("transport").getString("sdp"))
        if (a.session.isBlank() || !a.sdp.startsWith("v=0")) throw LiveFault(LiveFault.Kind.PROTOCOL, "answer")
        a
    } catch (e: JSONException) { throw LiveFault(LiveFault.Kind.PROTOCOL, "answer") }

    /**
     * Why a call was refused. A region it does not serve, or a browser check in the way ([challenge]), is about where the
     * traffic comes out, not about the account. Any other 403 is said as it is: the reply does not tell which it means.
     */
    internal fun refusal(status: Int, text: String, challenge: Boolean = false): LiveFault {
        val e = runCatching { JSONObject(text).let { it.optJSONObject("error") ?: it.optJSONObject("detail") ?: it.optString("error").takeIf { s -> s.isNotEmpty() }?.let { s -> JSONObject().put("code", s) } ?: it } }.getOrNull()
        val told = e?.let(SkydiveWire::faultOf)
        val page = challenge || text.trimStart().startsWith("<")
        val name = told?.detail ?: "challenge".takeIf { page }
        AppLogger.warning("Live", "skydive HTTP $status ${name ?: "-"}")
        val kind = when {
            told?.kind == LiveFault.Kind.EXIT || status == 403 && page -> LiveFault.Kind.EXIT
            status == 403 -> LiveFault.Kind.NO_ACCESS
            status == 429 -> LiveFault.Kind.BUSY_ACCOUNT
            else -> told?.kind ?: LiveFault.Kind.REJECTED
        }
        return LiveFault(kind, listOfNotNull("HTTP $status", name).joinToString(" "))
    }
}
