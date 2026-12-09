package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.S
import android.util.Base64
import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.cmd.CommandSpec
import com.kilon.agentvscreen.cmd.NativeOffloadResult
import com.kilon.agentvscreen.cmd.ShotStore
import com.kilon.agentvscreen.host.quiet
import com.kilon.agentvscreen.tr
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dual-stack Model Context Protocol over Streamable HTTP:
 *  - Modern stateless `2026-07-28` (`server/discover`, SEP-2243 headers, `io.modelcontextprotocol/tasks`, chunked SSE)
 *    handled by [McpModern] / [McpProtocol] / [McpTasks].
 *  - Legacy `initialize`-based revisions (`2025-06-18`, `2025-03-26`, `2024-11-05`) kept compatible in full here.
 */
internal object Mcp {
    private val VERSIONS = McpProtocol.LEGACY_VERSIONS
    private const val PREFIX = "vscreen_"

    private fun lineTool() = JSONObject()
        .put("name", "vscreen")
        .put("description", tr(S.mcp_operates_apps_on_the_phone) + AgentGuide.loop())
        .put("inputSchema", JSONObject()
            .put("\$schema", "https://json-schema.org/draft/2020-12/schema")
            .put("type", "object")
            .put("properties", JSONObject()
                .put("command", JSONObject().put("type", "string").put("description", tr(S.mcp_what_follows_vscreen_e_g)))
                .put("session", JSONObject().put("type", "string").put("description", tr(S.mcp_optional_session_name_the_screen))))
            .put("required", JSONArray().put("command")))
        .put("annotations", McpProtocol.lineToolAnnotations())

    internal fun toolsList(): JSONArray = JSONArray(listOf(lineTool()) + typedTools())

    private fun typedTools(): List<JSONObject> = CommandSpec.commands.filterNot { it.hidden }.map { c ->
        JSONObject().put("name", PREFIX + c.name)
            .put("description", c.description)
            .put("inputSchema", CommandSpec.inputSchema(c))
            .put("annotations", McpProtocol.toolAnnotations(c))
    }

    /** Shared pre-auth check for /mcp used by both ApiServer and PublicServer. */
    fun preAuthCheck(r: ApiServer.Req): ApiServer.Resp? =
        if (r.path == "/mcp" && r.method != "POST") {
            ApiServer.Resp(405, "text/plain; charset=utf-8", "MCP: POST JSON-RPC".toByteArray(), mapOf("Allow" to "POST"))
        } else {
            null
        }

    /** Expose modern request detection for protocol tests. */
    internal fun isModern2026Request(r: ApiServer.Req, msg: JSONObject?): Boolean =
        McpProtocol.isModernRequest(r, msg)

    internal fun resolveToolArgv(p: JSONObject): List<String>? {
        val name = p.optString("name")
        val a = p.optJSONObject("arguments") ?: JSONObject()
        return when {
            name == "vscreen" -> ApiServer.splitCommand(a.optString("command").trim())
            name.startsWith(PREFIX) -> {
                val c = CommandSpec.of(name.removePrefix(PREFIX)) ?: return null
                CommandSpec.argvOf(c, a.opt("args")?.takeIf { it != JSONObject.NULL }?.toString(), a)
            }
            else -> null
        }
    }

    fun handle(server: ApiServer, r: ApiServer.Req): ApiServer.Resp {
        val body = r.bodyText.trim()
        if (body.startsWith("[")) {
            val arr = runCatching { JSONArray(body) }.getOrElse { return ApiServer.Resp.json(error(null, -32700, "parse error"), 400) }
            // A whole batch is never a short control. Individual commands acquire their
            // verified session wait budget in runFor before they execute.
            r.admit(HttpAdmission.Lane.NORMAL)?.let { return it }
            val anyModern = McpProtocol.isModernRequest(r, null) || (0 until arr.length()).any { McpProtocol.isModernRequest(r, arr.optJSONObject(it)) }
            if (anyModern) return McpModern.handleBatch(server, r, arr)
            val out = JSONArray()
            val afterSends = ArrayList<() -> Unit>()
            for (i in 0 until arr.length()) one(server, r, arr.optJSONObject(i), null) { fn -> fn?.let { afterSends += it } }?.let { out.put(it) }
            val after: (() -> Unit)? = if (afterSends.isEmpty()) null else ({ afterSends.forEach { quiet("mcp-after-send") { it() } } })
            return (if (out.length() == 0) ApiServer.Resp(202, "text/plain", ByteArray(0)) else ApiServer.Resp.json(out)).withAfterSend(after)
        }
        val msg = runCatching { JSONObject(body) }.getOrElse { return ApiServer.Resp.json(error(null, -32700, "parse error"), 400) }
        val params = msg.optJSONObject("params")
        val method = msg.optString("method")
        val lane = when (method) {
            "ping", "tasks/cancel", "tasks/get" -> HttpAdmission.Lane.CONTROL
            "tools/call" -> {
                val argv = params?.let(::resolveToolArgv)
                when {
                    argv == null -> HttpAdmission.Lane.NORMAL
                    r.accepts("text/event-stream") && params?.optJSONObject("_meta")?.has("progressToken") == true -> HttpAdmission.Lane.WAIT
                    else -> HttpAdmission.command(argv)
                }
            }
            // tasks/get leaves the reserve before an inline terminal payload is rendered.
            else -> HttpAdmission.Lane.NORMAL
        }
        r.admit(lane, if (lane == HttpAdmission.Lane.WAIT) server.sessionOf(r, params?.optJSONObject("arguments")) else null)?.let { return it }
        if (McpProtocol.isModernRequest(r, msg)) return McpModern.handleSingle(server, r, msg)

        // Legacy initialize-based MCP flow.
        val token = msg.optJSONObject("params")?.optJSONObject("_meta")?.opt("progressToken")
        if (msg.optString("method") == "tools/call" && token != null && token != JSONObject.NULL && r.accepts("text/event-stream")) return ApiServer.Resp.sse { em ->
            var n = 0
            var after: (() -> Unit)? = null
            val res = one(server, r, msg, { line ->
                quiet("mcp-progress") { em.send("message", JSONObject().put("jsonrpc", "2.0").put("method", "notifications/progress")
                    .put("params", JSONObject().put("progressToken", token).put("progress", ++n).put("message", line)).toString()) }
            }) { fn -> if (fn != null) after = fn }
            if (res != null) quiet("mcp-result") { em.send("message", res.toString()) }
            after?.let { quiet("mcp-sse-after-send") { it() } }
        }
        var after: (() -> Unit)? = null
        val res = one(server, r, msg, null) { fn -> if (fn != null) after = fn } ?: return ApiServer.Resp(202, "text/plain", ByteArray(0))
        val headers = if (msg.optString("method") == "initialize") mapOf("Mcp-Session-Id" to java.util.UUID.randomUUID().toString()) else emptyMap()
        return ApiServer.Resp.json(res, 200, headers).withAfterSend(after)
    }

    /** null for notifications (no response). */
    private fun one(server: ApiServer, r: ApiServer.Req, m: JSONObject?, onStep: ((String) -> Unit)?, onAfterSend: (((() -> Unit)?) -> Unit)? = null): JSONObject? {
        if (m == null) return error(null, -32600, "invalid request")
        val id = m.opt("id")
        val method = m.optString("method")
        if (id == null || id == JSONObject.NULL) return null
        val p = m.optJSONObject("params") ?: JSONObject()
        return when (method) {
            "initialize" -> {
                val want = p.optString("protocolVersion")
                result(id, JSONObject()
                    .put("protocolVersion", if (want in VERSIONS) want else VERSIONS.first())
                    .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                    .put("serverInfo", JSONObject().put("name", "agent-vscreen").put("version", BuildConfig.VERSION_NAME))
                    .put("instructions", McpProtocol.serverInstructions()))
            }
            "ping" -> result(id, JSONObject())
            "tools/list" -> result(id, JSONObject().put("tools", toolsList()))
            "tools/call" -> {
                val argv = resolveToolArgv(p) ?: return error(id, -32602, "unknown tool ${p.optString("name")}")
                val a = p.optJSONObject("arguments") ?: JSONObject()
                val session = server.sessionOf(r, a)
                val reqId = p.optJSONObject("_meta")?.optString("requestId")?.trim()?.takeIf { it.isNotEmpty() }?.take(64)
                val (res, replayed) = server.runFor(r, argv, session, reqId, onStep)
                onAfterSend?.invoke(res.afterSend)
                result(id, toolResult(server, res, replayed, session))
            }
            "resources/list" -> result(id, JSONObject().put("resources", JSONArray()))
            "prompts/list" -> result(id, JSONObject().put("prompts", JSONArray()))
            else -> error(id, -32601, "method not found: $method")
        }
    }

    internal fun toolResult(server: ApiServer, res: NativeOffloadResult, replayed: Boolean, session: String?): JSONObject {
        val shots = ShotStore.refs(res.output)
        val sent = ImagePolicy.pick(res, shots)
        val content = JSONArray().put(JSONObject().put("type", "text"))
        val attachment = LinkedHashMap<String, String>()
        for (n in sent) {
            val f = ShotStore.file(server.ctxFiles(), ImagePolicy.sendName(server.ctxFiles(), res, n)) ?: continue
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
            // content[0] is the text, so the first attached image is content[1], i.e. picture 1.
            attachment[n] = tr(S.mcp_picture_attached, content.length())
            content.put(JSONObject().put("type", "image").put("mimeType", "image/jpeg").put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)))
        }
        val text = ShotStore.IN_TEXT.replace(res.output) { attachment[it.groupValues[1]] ?: ImagePolicy.leftOut() }
        content.getJSONObject(0).put("text", text)
        // MCP already sends inline images, including on public servers without a /shot route. Reuse the actual
        // attachment labels instead of leaking internal names, inventing URLs, or adding more image bytes.
        val structured = res.data?.let { projectShotRefs(it) { name -> attachment[name] ?: JSONObject.NULL } } ?: JSONObject()
        structured.put("ok", res.exitCode == 0).put("code", res.codeOrDefault).put("exit", res.exitCode)
            .put("next", if (res.exitCode == 0) "none" else com.kilon.agentvscreen.cmd.Codes.next(res.codeOrDefault))
            .put("returned_at", res.data?.optLong("returned_at")?.takeIf { it > 0L } ?: System.currentTimeMillis())
        if (replayed) structured.put("replayed", true)
        val meter = com.kilon.agentvscreen.core.Meter.of(
            text,
            com.kilon.agentvscreen.core.Meter.sentDimensions(server.ctxFiles(), res, sent),
            structured = structured.toString(),
        )
        structured.put("meter", meter.json())
        return JSONObject().put("content", content).put("structuredContent", structured).put("isError", res.exitCode != 0)
    }

    private fun result(id: Any, r: JSONObject) = McpProtocol.jsonRpcResult(id, r)
    private fun error(id: Any?, code: Int, msg: String) = McpProtocol.jsonRpcError(id, code, msg)
}
