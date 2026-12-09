package com.kilon.agentvscreen.api

import android.app.Application
import com.kilon.agentvscreen.api.HttpAdmission.Lane.*
import com.kilon.agentvscreen.cmd.NativeOffloadResult
import com.kilon.agentvscreen.host.ThermalGuard
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/** Exercise production dispatch without opening a listener or driving a device. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AdmissionRoutingTest {
    private lateinit var api: ApiServer
    private lateinit var listener: HttpAdmission.Listener
    @Before fun setup() {
        val ctx = RuntimeEnvironment.getApplication()
        ApiConfig.init(ctx); Tokens.init(ctx); ThermalGuard.init(ctx)
        api = ApiServer(ctx)
        listener = api.admission.Listener(HttpCore.MAX_CONN)
    }
    private fun route(req: ApiServer.Req, run: () -> ApiServer.Resp): ApiServer.Resp {
        lateinit var res: ApiServer.Resp
        req.onConnection(listener) { res = run() }
        return res
    }
    private fun mcp(json: String, more: Map<String, String> = emptyMap()): ApiServer.Req =
        ApiServer.Req("POST", "/mcp", emptyMap(), more, json.toByteArray()).apply {
            auth = ApiServer.Auth(Tokens.byId(Tokens.MAIN)!!, false, null)
        }

    @Test fun reserveUsesTheDispatchedHealthOrRpcBodyAndDoesNotAdmitBatchesAsShort() {
        val busy = List(22) { listener.open(NORMAL)!! }
        try {
            val ping = ApiServer.Req("GET", "/v2/ping", emptyMap(), emptyMap(), byteArrayOf())
            assertEquals(200, route(ping) { api.route(ping) }.status)
            val help = ApiServer.Req("GET", "/v2/help", emptyMap(), emptyMap(), byteArrayOf())
            assertEquals(503, route(help) { api.route(help) }.status)
            val one = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
            val req = mcp(one)
            assertEquals(200, route(req) { Mcp.handle(api, req) }.status)
            val batch = mcp("[$one]")
            assertEquals(503, route(batch) { Mcp.handle(api, batch) }.status)
            val status = mcp("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"vscreen","arguments":{"command":"status"}}}""")
            api.execOverride = { _, _ -> NativeOffloadResult(0, "ok") }
            assertEquals(200, route(status) { Mcp.handle(api, status) }.status)
        } finally { busy.forEach { it.close() }; api.execOverride = null }
    }

    @Test fun restAndMcpUseTheSameAuthenticatedSessionAndRejectBeforeCallingTheHandler() {
        val tok = Tokens.byId(Tokens.MAIN)!!
        val key = HttpAdmission.Session(tok.id, "reading")
        val waits = List(2) { listener.open(WAIT, key)!! }
        val body = """{"args":["act"],"session":"reading"}"""
        val rest = ApiServer.Req("POST", "/v2/run", emptyMap(), mapOf("authorization" to "Bearer " + ApiConfig.token, "x-vscreen-session" to "other"), body.toByteArray())
        val rpc = mcp("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"vscreen","arguments":{"command":"act","session":"reading"}}}""", mapOf("x-vscreen-session" to "other"))
        try {
            val restBusy = route(rest) { api.route(rest) }
            assertEquals(503, restBusy.status); assertEquals("1", restBusy.headers["Retry-After"])
            assertEquals("SERVER_BUSY", JSONObject(String(restBusy.body)).getString("code"))
            assertEquals(503, route(rpc) { Mcp.handle(api, rpc) }.status)
        } finally { waits.forEach { it.close() } }
    }

    @Test fun streamingTicketSurvivesDispatchAndIsReturnedOnWriteFailure() {
        val key = HttpAdmission.Session(Tokens.MAIN, "s")
        val one = listener.open(WAIT, key)!!
        val r = mcp("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"vscreen","_meta":{"progressToken":"p"},"arguments":{"command":"status","session":"s"}}}""", mapOf("accept" to "text/event-stream"))
        try {
            r.onConnection(listener) {
                val res = Mcp.handle(api, r)
                assertNotNull(res.stream)
                assertNull(listener.open(WAIT, key))
                throw IOException("test transport disconnected before the response body")
            }
            fail("expected transport failure")
        } catch (_: IOException) { }
        try { listener.open(WAIT, key)!!.close() } finally { one.close() }
    }
}
