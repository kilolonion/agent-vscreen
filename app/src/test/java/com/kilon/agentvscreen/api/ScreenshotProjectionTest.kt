package com.kilon.agentvscreen.api

import android.app.Application
import android.content.Context
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.cmd.NativeOffloadResult
import com.kilon.agentvscreen.cmd.ShotStore
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.host.ThermalGuard
import com.kilon.agentvscreen.tr
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ScreenshotProjectionTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val first = "vscreen_projection_first.jpg"
    private val second = "vscreen_projection_second.jpg"
    private val missing = "vscreen_projection_missing.jpg"
    private fun ref(name: String) = ShotStore.REF + name

    private lateinit var server: ApiServer
    private lateinit var bearer: String
    private lateinit var data: JSONObject

    @Before
    fun setUp() {
        val files = ShotStore.dir(ctx)
        File(files, first).writeBytes(byteArrayOf(1, 2, 3))
        File(files, second).writeBytes(byteArrayOf(4, 5, 6))
        data = JSONObject()
            .put("screen", JSONObject().put("image", ref(second)))
            .put("frames", JSONArray()
                .put(JSONObject().put("n", 1).put("image", ref(first)))
                .put(JSONArray().put(ref(second)).put(JSONObject.NULL).put(true))
                .put(JSONObject().put("image", JSONObject.NULL)))
            .put("missing_image", ref(missing))
        ApiConfig.init(ctx)
        Tokens.init(ctx)
        bearer = Tokens.create("projection-local-test", "look").second
        Audit.init(ctx)
        ctx.getSharedPreferences("thermal_safety_v1", Context.MODE_PRIVATE).edit().putBoolean("locked", false).commit()
        ThermalGuard.init(ctx)
        server = ApiServer(ctx).apply {
            execOverride = { _, _ ->
                NativeOffloadResult(0, "${ref(missing)}\n${ref(first)}\n${ref(second)}", data = data)
            }
        }
    }

    @After
    fun tearDown() {
        server.execOverride = null
        listOf(first, second).forEach { File(ShotStore.dir(ctx), it).delete() }
    }

    @Test
    fun restUsesExistingAuthenticatedUrlsForObjectsArraysAndImagesWithoutChangingOriginal() {
        val target = "/v2/run"
        val req = ApiServer.Req("POST", target, emptyMap(),
            mapOf("host" to "127.0.0.1", "authorization" to "Bearer $bearer", "content-type" to "application/json"),
            """{"args":["frames"],"request_id":"projection-once"}""".toByteArray())
        val response = server.route(req)
        assertEquals(200, response.status)
        val body = JSONObject(response.body.decodeToString())
        val firstUrl = server.shotUrl(first, req)
        val secondUrl = server.shotUrl(second, req)
        assertEquals(firstUrl, body.getJSONArray("frames").getJSONObject(0).getString("image"))
        assertEquals(secondUrl, body.getJSONArray("frames").getJSONArray(1).getString(0))
        assertTrue(body.getJSONArray("frames").getJSONArray(1).isNull(1))
        assertTrue(body.getJSONArray("frames").getJSONArray(1).getBoolean(2))
        assertEquals(secondUrl, body.getJSONObject("screen").getString("image"))
        assertEquals(firstUrl, body.getJSONArray("images").getJSONObject(1).getString("full_url"))
        assertEquals(ref(first), data.getJSONArray("frames").getJSONObject(0).getString("image"))
        assertEquals(ref(second), data.getJSONObject("screen").getString("image"))
        val duplicate = JSONObject(server.route(req).body.decodeToString())
        assertTrue(duplicate.optBoolean("replayed"))
        assertEquals(firstUrl, duplicate.getJSONArray("frames").getJSONObject(0).getString("image"))
    }

    @Test
    fun mcpUsesExistingInlineAttachmentsAndAccurateNumbersForNestedPublicResult() {
        val content = """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"vscreen","arguments":{"command":"frames"}}}"""
        val req = ApiServer.Req("POST", "/mcp", emptyMap(), mapOf("host" to "fixture.invalid"), content.toByteArray())
            .apply {
                viaPublic = true
                publicScope = "look"
                // Start after PublicServer has authenticated. No new public /shot route is required.
                auth = ApiServer.Auth(Tokens.createPublic("projection-remote-test", "look"), false, null)
            }
        val response = Mcp.handle(server, req)
        assertEquals(200, response.status)
        val result = JSONObject(response.body.decodeToString()).getJSONObject("result")
        val attachments = result.getJSONArray("content")
        assertEquals(3, attachments.length())
        assertEquals("image", attachments.getJSONObject(1).getString("type"))
        assertEquals("AQID", attachments.getJSONObject(1).getString("data"))
        assertEquals("BAUG", attachments.getJSONObject(2).getString("data"))
        val structured = result.getJSONObject("structuredContent")
        val frames = structured.getJSONArray("frames")
        val firstLabel = tr(S.mcp_picture_attached, 1)
        val secondLabel = tr(S.mcp_picture_attached, 2)
        assertEquals(firstLabel, frames.getJSONObject(0).getString("image"))
        assertEquals(secondLabel, frames.getJSONArray(1).getString(0))
        assertTrue(frames.getJSONObject(2).isNull("image"))
        assertTrue(structured.isNull("missing_image"))
        assertEquals(secondLabel, structured.getJSONObject("screen").getString("image"))
        assertTrue(attachments.getJSONObject(0).getString("text").contains(firstLabel))
        assertFalse(structured.toString().contains(ShotStore.REF))
        assertFalse(structured.toString().contains("/v2/shot"))
        assertEquals(ref(second), data.getJSONArray("frames").getJSONArray(1).getString(0))
    }

}
