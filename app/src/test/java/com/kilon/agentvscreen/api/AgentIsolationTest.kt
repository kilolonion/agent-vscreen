package com.kilon.agentvscreen.api

import android.app.Application
import android.content.Context
import com.kilon.agentvscreen.cmd.Call
import com.kilon.agentvscreen.cmd.NativeOffloadResult
import com.kilon.agentvscreen.host.StrongConfirm
import com.kilon.agentvscreen.host.ThermalGuard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An agent reaches only what is its own, and nothing any more once the user took its token back. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AgentIsolationTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private lateinit var server: ApiServer

    @Before fun setUp() {
        ApiConfig.init(ctx); Tokens.init(ctx)
        StrongConfirm.resetForTests(); StrongConfirm.postNotification = false
        ctx.getSharedPreferences("thermal_safety_v1", Context.MODE_PRIVATE).edit().putBoolean("locked", false).commit()
        ThermalGuard.init(ctx)
        server = ApiServer(ctx)
    }
    @After fun tearDown() { server.execOverride = null; StrongConfirm.resetForTests() }

    private fun request(tok: Tokens.Token, body: String = "{}", session: String? = null) =
        ApiServer.Req("POST", "/mcp", emptyMap(), buildMap { put("host", "127.0.0.1"); session?.let { put("x-vscreen-session", it) } }, body.toByteArray())
            .also { it.auth = ApiServer.Auth(tok, signed = false, nonce = null) }

    @Test fun theFirstAgentCannotNameAnothersSession() {
        val other = Tokens.createLevel("other", Tokens.FREE).first
        val main = Tokens.byId(Tokens.MAIN)!!
        assertEquals("${other.id}.default", server.sessionOf(request(other)))
        val reached = server.sessionOf(request(main, session = "${other.id}.default"))
        assertEquals("${other.id}_default", reached)
        assertEquals(Tokens.MAIN, Agents.ofSession(reached))
        for (own in listOf("default", "shop", "v1.2", "main.x")) assertEquals(own, server.sessionOf(request(main, session = own)))
    }

    @Test fun takingATokenBackStopsWhatRunsAndTheRestOfItsBatch() {
        val tok = Tokens.createLevel("batch", Tokens.FREE).first
        val ran = ArrayList<String>()
        var stopped = false
        server.execOverride = { argv, _ ->
            ran += argv.joinToString(" ")
            Agents.forget(ctx, tok.id) // the user, while the first command runs
            stopped = Call.current()!!.cancelled
            NativeOffloadResult(0, "done\n", "OK")
        }
        fun call(id: Int, cmd: String) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", "tools/call")
            .put("params", JSONObject().put("name", "vscreen").put("arguments", JSONObject().put("command", cmd)))
        val out = JSONArray(String(Mcp.handle(server, request(tok, JSONArray(listOf(call(1, "launch com.example.app"), call(2, "launch com.example.app"), call(3, "status"))).toString())).body))
        assertEquals(listOf("launch com.example.app"), ran)
        assertTrue("the one that was running", stopped)
        for (i in 1..2) assertEquals("BAD_TOKEN", out.getJSONObject(i).getJSONObject("result").getJSONObject("structuredContent").getString("code"))
    }

    @Test fun anotherAgentsWorkGoesOn() {
        val gone = Tokens.createLevel("gone", Tokens.FREE).first
        val stays = Tokens.createLevel("stays", Tokens.FREE).first
        server.execOverride = { _, _ ->
            Agents.forget(ctx, gone.id)
            NativeOffloadResult(0, if (Call.current()!!.cancelled) "cancelled" else "done", "OK")
        }
        assertEquals("done", server.runFor(request(stays), listOf("status"), "${stays.id}.default", null).first.output)
        assertNull(Tokens.byId(gone.id))
    }
}
