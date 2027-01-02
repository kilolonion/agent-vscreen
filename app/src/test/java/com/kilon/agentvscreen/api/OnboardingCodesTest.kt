package com.kilon.agentvscreen.api

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.PublicAccess
import com.kilon.agentvscreen.host.StrongConfirm
import com.kilon.agentvscreen.host.ThermalGuard
import com.kilon.agentvscreen.ui.MainActivity
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Tests for P1-2:
 * - Sensitive clipboard flag (`android.content.extra.IS_SENSITIVE`) and hidden preview
 * - 10-minute single-use onboarding codes (`avc_...`), FIFO cap, expiry, revocation
 * - `POST /v2/pair/exchange` on ApiServer only (never PublicServer), rejecting query params/GET/browser Origin/replays
 * - `AgentGuide.prompt()` never leaks `ApiConfig.token`; `onboardWithCode` / `onboardHttpWithCode` bilingual hygiene
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OnboardingCodesTest {

    private val ctx get() = RuntimeEnvironment.getApplication()
    private lateinit var tempDir: File
    private lateinit var apiServer: ApiServer
    private lateinit var pubServer: PublicServer
    private var fakeNow = 1_850_000_000_000L
    private val bridgeHeader = "test-bridge-" + "b".repeat(20)

    @Before
    fun setUp() {
        I18n.choice = I18n.Lang.ZH
        tempDir = File(ctx.filesDir, "p12-test-${System.nanoTime()}").apply { mkdirs() }
        ApiConfig.init(ctx)
        Tokens.init(ctx)
        AgentLedger.init(ctx)
        Audit.init(ctx)
        Audit.clear()
        StrongConfirm.resetForTests(File(tempDir, "approvals.json"))
        StrongConfirm.postNotification = false
        PublicOAuth.resetForTests(File(tempDir, "public_oauth.json"))
        PublicAccess.resetForTests()
        PublicAccess.postNotifications = false
        PublicAccess.startServerOnEnable = false
        OnboardingCodes.resetForTests()
        OnboardingCodes.clock = { fakeNow }
        ctx.getSharedPreferences("thermal_safety_v1", Context.MODE_PRIVATE).edit().putBoolean("locked", false).commit()
        ThermalGuard.init(ctx)
        apiServer = ApiServer(ctx)
        apiServer.failLimiter.resetForTests()
        apiServer.failLimiter.clock = { fakeNow }
        apiServer.failLimiter.sleepFn = {}
        pubServer = PublicServer(
            ctx = ctx,
            apiServer = apiServer,
            secretProvider = { bridgeHeader },
            baseProvider = { "https://phone.tail12345.ts.net" },
            wakeService = {},
        )
    }

    @After
    fun tearDown() {
        if (::pubServer.isInitialized) pubServer.stop()
        OnboardingCodes.resetForTests()
        PublicOAuth.resetForTests()
        PublicAccess.resetForTests()
        StrongConfirm.resetForTests()
        I18n.choice = I18n.Lang.ZH
        tempDir.deleteRecursively()
    }

    private fun localReq(
        method: String,
        target: String,
        body: String = "",
        extraHeaders: Map<String, String> = emptyMap(),
    ): ApiServer.Req {
        val headers = LinkedHashMap<String, String>()
        headers["host"] = "127.0.0.1:${ApiConfig.port}"
        headers["content-type"] = "application/json"
        extraHeaders.forEach { (k, v) -> headers[k.lowercase()] = v }
        val q = HttpCore.parseForm(target.substringAfter('?', ""))
        return ApiServer.Req(method, target, q, headers, body.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun onboardingCodesEnforceSingleUseTtlReissueAndFifoCap() {
        val c1 = OnboardingCodes.issue("tok001")
        assertTrue(c1.startsWith("avc_"))
        assertTrue(OnboardingCodes.looksLikeCode(c1))
        assertTrue(OnboardingCodes.hasActive("tok001"))

        // Reissuing for the same token invalidates the prior code immediately
        val c2 = OnboardingCodes.issue("tok001")
        assertNotEquals(c1, c2)
        assertNull("Previous code must be invalidated on reissue", OnboardingCodes.consume(c1))
        assertEquals("tok001", OnboardingCodes.consume(c2))
        assertNull("Code must be strictly single-use", OnboardingCodes.consume(c2))

        // TTL expiry (10 min)
        val c3 = OnboardingCodes.issue("tok002")
        fakeNow += OnboardingCodes.TTL_MS
        assertFalse(OnboardingCodes.hasActive("tok002"))
        assertNull("Expired code must not redeem", OnboardingCodes.consume(c3))

        // FIFO cap of 16 active codes
        val issued = (1..20).map { i -> "cap$i" to OnboardingCodes.issue("cap$i") }
        assertEquals(OnboardingCodes.MAX_ACTIVE, OnboardingCodes.activeCount())
        for (i in 0 until 4) {
            assertNull("Oldest code #$i should have been evicted", OnboardingCodes.consume(issued[i].second))
        }
        assertEquals("cap5", OnboardingCodes.consume(issued[4].second))
    }

    @Test
    fun exchangeEndpointActivatesPendingTokenOnceAndRejectsUnsafeCalls() {
        val pending = Tokens.createPending("Termux Bot", Tokens.CAREFUL)
        assertTrue(pending.isPending)
        assertNull("Pending token cannot authenticate before exchange", Tokens.byBearer("avs_${pending.id}_anything1234567890"))

        val code = OnboardingCodes.issue(pending.id)

        // 1) GET rejected -> 405
        assertEquals(405, apiServer.route(localReq("GET", "/v2/pair/exchange")).status)

        // 2) Query param rejected -> 400 (keeps code out of URL logs)
        val qResp = apiServer.route(localReq("POST", "/v2/pair/exchange?code=$code", """{"code":"$code"}"""))
        assertEquals(400, qResp.status)
        assertEquals("BAD_REQUEST", JSONObject(String(qResp.body)).getString("code"))
        assertTrue("Rejected query attempt must not consume code", OnboardingCodes.hasActive(pending.id))

        // 3) Browser Origin rejected -> 403
        val browserResp = apiServer.route(
            localReq("POST", "/v2/pair/exchange", """{"code":"$code"}""", mapOf("Origin" to "https://evil.example")),
        )
        assertEquals(403, browserResp.status)
        assertEquals("BROWSER_REFUSED", JSONObject(String(browserResp.body)).getString("code"))

        // 4) NEVER exposed on PublicServer -> 404
        val pubResp = pubServer.route(
            ApiServer.Req(
                "POST",
                "/v2/pair/exchange",
                emptyMap(),
                mapOf(
                    "host" to "phone.tail12345.ts.net",
                    "x-avs-public" to bridgeHeader,
                    "x-avs-public-src" to "198.51.100.7",
                ),
                """{"code":"$code"}""".toByteArray(),
            ),
        )
        assertEquals(404, pubResp.status)

        // 5) Valid POST /v2/pair/exchange succeeds once
        val okResp = apiServer.route(localReq("POST", "/v2/pair/exchange", """{"code":"$code"}"""))
        assertEquals(200, okResp.status)
        val okJson = JSONObject(String(okResp.body))
        assertTrue(okJson.getBoolean("ok"))
        val rawTok = okJson.getString("token")
        assertTrue(rawTok.startsWith("avs_${pending.id}_"))
        assertEquals(pending.id, okJson.getString("token_id"))
        assertEquals(Tokens.CAREFUL, okJson.getString("level"))

        // Permanent token now authenticates and cannot be re-activated
        val live = Tokens.byBearer(rawTok)
        assertNotNull(live)
        assertEquals(pending.id, live!!.id)
        assertFalse(live.isPending)
        assertNull("Already-activated token cannot be activated again", Tokens.activateWithSecret(pending.id))

        // 6) Replay of the same code returns 401 CODE_INVALID_OR_EXPIRED
        val replayResp = apiServer.route(localReq("POST", "/v2/pair/exchange", """{"code":"$code"}"""))
        assertEquals(401, replayResp.status)
        assertEquals("CODE_INVALID_OR_EXPIRED", JSONObject(String(replayResp.body)).getString("code"))

        // Audit logs must NEVER contain raw code or raw token
        val auditText = Audit.tail(20).joinToString("\n") { it.toString() }
        assertTrue(auditText.contains("onboard_code_exchanged"))
        assertFalse("Raw onboarding code leaked to audit", auditText.contains(code))
        assertFalse("Raw permanent token leaked to audit", auditText.contains(rawTok))

        // Revoking a pending token also invalidates its onboarding code
        val pending2 = Tokens.createPending("Revoked Bot", Tokens.FREE)
        val code2 = OnboardingCodes.issue(pending2.id)
        Tokens.revoke(pending2.id)
        assertFalse(OnboardingCodes.hasActive(pending2.id))
        val revokedResp = apiServer.route(localReq("POST", "/v2/pair/exchange", """{"code":"$code2"}"""))
        assertEquals(401, revokedResp.status)
        assertEquals("CODE_INVALID_OR_EXPIRED", JSONObject(String(revokedResp.body)).getString("code"))
    }

    private fun lanReq(method: String, target: String, body: String = "", headers: Map<String, String> = emptyMap(), net: com.kilon.agentvscreen.core.Net = com.kilon.agentvscreen.core.Net.LAN, peer: String = "192.168.1.20", host: String = "192.168.1.7") =
        localReq(method, target, body, mapOf("host" to "$host:${ApiConfig.port}") + headers).also { it.peer = java.net.InetAddress.getByName(peer); it.net = net; it.local = "192.168.1.7" }
    private fun codeOf(r: ApiServer.Resp) = JSONObject(String(r.body)).optString("code")

    /** What the CLI does with the answer (`unseal` in vscreen.sh), which tools/cli tests against the same sums. */
    private fun unseal(code: String, nonce: String, sealed: String): String {
        val k = Tokens.sha256("$code\nseal"); val pad = (0..3).joinToString("") { Tokens.sha256("$k\n$nonce\n$it") }
        return sealed.chunked(2).mapIndexed { i, h -> (h.toInt(16) xor pad.substring(i * 2, i * 2 + 2).toInt(16)).toChar() }.joinToString("")
    }

    @Test
    fun theLocalNetworkNeverCarriesACodeOrAToken() {
        val lan = com.kilon.agentvscreen.core.Net.LAN; val et = com.kilon.agentvscreen.core.Net.EASYTIER
        val pending = Tokens.createPending("Laptop", Tokens.CAREFUL); val code = OnboardingCodes.issue(pending.id)
        ApiConfig.openNet(lan, false)
        assertEquals("off by default", "NOT_ALLOWED", codeOf(apiServer.route(lanReq("GET", "/v2/ping"))))
        try {
            ApiConfig.openNet(lan, true)
            assertEquals(200, apiServer.route(lanReq("GET", "/v2/ping")).status)
            assertEquals("another network stays closed", "NOT_ALLOWED", codeOf(apiServer.route(lanReq("GET", "/v2/ping", net = et))))
            assertEquals("not from outside", "NOT_ALLOWED", codeOf(apiServer.route(lanReq("GET", "/v2/ping", peer = "8.8.8.8"))))
            assertEquals("no name but the address", "BAD_HOST", codeOf(apiServer.route(lanReq("GET", "/v2/ping", host = "phone.ts.net"))))

            val plain = apiServer.route(lanReq("POST", "/v2/pair/exchange", """{"code":"$code"}"""))
            assertEquals("SEALED_ONLY", codeOf(plain)); assertTrue("the code can still be used", OnboardingCodes.hasActive(pending.id))
            val nonce = "0123456789abcdef0123"
            val sealed = JSONObject(String(apiServer.route(lanReq("POST", "/v2/pair/exchange", """{"id":"${Tokens.sha256(code)}","nonce":"$nonce"}""")).body))
            assertFalse(sealed.has("token"))
            val token = unseal(code, nonce, sealed.getString("sealed"))
            assertEquals(pending.id, Tokens.byBearer(token)?.id); assertFalse("not in the answer in any form", sealed.toString().contains(token.substringAfterLast('_')))
            val k = Tokens.sha256("$code\nseal"); assertEquals(Tokens.sha256("$k\n$nonce\n$token\n$k"), sealed.getString("proof"))
            assertEquals("once", "CODE_INVALID_OR_EXPIRED", codeOf(apiServer.route(lanReq("POST", "/v2/pair/exchange", """{"id":"${Tokens.sha256(code)}","nonce":"$nonce"}"""))))

            // A token sent as it is: refused whatever the switch says, while EasyTier, which encrypts, follows the switch.
            ApiConfig.openNet(et, true); ApiConfig.remoteSigned = false
            val bearer = mapOf("authorization" to "Bearer $token")
            assertEquals("SIGNATURE_REQUIRED", codeOf(apiServer.route(lanReq("GET", "/v2/ready", headers = bearer))))
            assertEquals(200, apiServer.route(lanReq("GET", "/v2/ready", headers = bearer, net = et)).status)
            ApiConfig.remoteSigned = true
            assertEquals("SIGNATURE_REQUIRED", codeOf(apiServer.route(lanReq("GET", "/v2/ready", headers = bearer, net = et))))
            val t = Tokens.byBearer(token)!!; val time = (System.currentTimeMillis() / 1000).toString()
            val signed = mapOf("x-vscreen-key" to t.id, "x-vscreen-time" to time, "x-vscreen-nonce" to "nonce0123456", "x-vscreen-sign" to
                Tokens.sha256("${t.key}\n$time\nnonce0123456\nGET\n/v2/ready\n${Tokens.sha256("")}\n${t.key}"))
            assertEquals("signed comes in", 200, apiServer.route(lanReq("GET", "/v2/ready", headers = signed)).status)
        } finally { ApiConfig.openNet(lan, false); ApiConfig.openNet(et, false); ApiConfig.remoteSigned = true }
    }

    @Test
    fun aCallHandedOnByEasyTierCountsAsAnotherDevice() {
        val et = com.kilon.agentvscreen.core.Net.EASYTIER
        val (tok, token) = Tokens.activateWithSecret(Tokens.createPending("Relay", Tokens.CAREFUL).id)!!
        fun relayed(host: String, h: Map<String, String> = emptyMap()) = lanReq("GET", "/v2/ready", headers = h, net = et, peer = "127.0.0.1", host = host).also { it.local = "127.0.0.1" }
        try {
            ApiConfig.openNet(et, true)
            val r = relayed("10.126.126.2"); assertTrue(r.remote); assertEquals("easytier", r.peerName)
            val bearer = mapOf("authorization" to "Bearer $token")
            assertEquals("signed like from any other device", "SIGNATURE_REQUIRED", codeOf(apiServer.route(relayed("10.126.126.2", bearer))))
            assertEquals("whatever it says it asked for", "SIGNATURE_REQUIRED", codeOf(apiServer.route(relayed("127.0.0.1", bearer))))
            ApiConfig.remoteSigned = false
            val ok = relayed("10.126.126.2", bearer); assertEquals(200, apiServer.route(ok).status)
            assertEquals("a deferred run keeps where it came from", et, DeferredCaller(ok).request()?.net)
            assertEquals("BAD_HOST", codeOf(apiServer.route(relayed("evil.example", bearer))))
            ApiConfig.openNet(et, false)
            assertEquals("NOT_ALLOWED", codeOf(apiServer.route(relayed("10.126.126.2", bearer))))
            ApiConfig.easytierIp = "8.8.8.8"; assertNull(ApiConfig.easytierIp); ApiConfig.easytierIp = "10.126.126.2"; assertEquals("10.126.126.2", ApiConfig.easytierIp)
        } finally { ApiConfig.openNet(et, false); ApiConfig.remoteSigned = true; ApiConfig.easytierIp = null; Tokens.revoke(tok.id) }
    }

    @Test
    fun publicOnlyTokenCannotBeActivatedWithSecret() {
        val pubTok = Tokens.createPublic("Cloud Client", "operate")
        assertFalse(pubTok.isPending)
        assertNull(Tokens.activateWithSecret(pubTok.id))
    }

    @Test
    fun agentGuideNeverEmbedsMainTokenInPromptAndFormatsCodeOnboardingCleanly() {
        val fullwidth = Regex("[\\u3001-\\u301F\\uFF01-\\uFF60]")
        val mainToken = ApiConfig.token
        val sampleCode = "avc_" + "a".repeat(24)
        assertTrue(mainToken.isNotBlank())

        for (lang in listOf(I18n.Lang.ZH, I18n.Lang.EN)) {
            I18n.choice = lang
            val promptText = AgentGuide.prompt(skill = false)
            assertFalse("prompt() must never leak ApiConfig.token ($lang)", promptText.contains(mainToken))
            assertFalse("guide() must never leak ApiConfig.token ($lang)", AgentGuide.guide().contains(mainToken))

            val cliMsg = AgentGuide.onboardWithCode("http://127.0.0.1:18765", sampleCode)
            assertTrue(cliMsg.contains("VSCREEN_CODE=$sampleCode"))
            assertFalse(cliMsg.contains(mainToken))

            val httpMsg = AgentGuide.onboardHttpWithCode("http://100.64.0.9:18765", sampleCode)
            assertTrue(httpMsg.contains("/v2/pair/exchange"))
            assertTrue(httpMsg.contains(sampleCode))
            assertFalse(httpMsg.contains(mainToken))

            if (lang == I18n.Lang.EN) {
                assertFalse("EN prompt has fullwidth punctuation", fullwidth.containsMatchIn(promptText))
                assertFalse("EN onboardWithCode has fullwidth punctuation", fullwidth.containsMatchIn(cliMsg))
                assertFalse("EN onboardHttpWithCode has fullwidth punctuation", fullwidth.containsMatchIn(httpMsg))
            }
        }
    }

    /** Any app can answer /v2/ping as "agent-vscreen": the message itself must say where the code goes, and nobody may search. */
    @Test
    fun codeMessagesNameOneAddressAndNeverSendTheAgentLooking() {
        val code = "avc_" + "b".repeat(24)
        val local = ApiConfig.baseUrl
        val tail = "http://100.64.0.9:18765"
        for (base in listOf(local, tail)) for (text in listOf(AgentGuide.onboardWithCode(base, code), AgentGuide.onboardHttpWithCode(base, code))) {
            // The part before the long-term note is what handles the code.
            val steps = text.substringBefore("long-term memory")
            assertFalse("must not ask ports who they are:\n$steps", steps.contains("/v2/ping"))
            assertFalse("must not send the agent to the port rule, which needs a token:\n$steps", steps.contains("port rule"))
            assertFalse("must not offer a port range:\n$steps", steps.contains("${ApiConfig.port}-"))
            assertEquals("one address only:\n$steps", setOf(base), Regex("http://[0-9.]+:\\d+").findAll(steps).map { it.value }.toSet())
        }
        assertEquals("curl -fsS $tail/cli | VSCREEN_URL=$tail VSCREEN_CODE=$code sh -s -- install", ApiConfig.installLineForCode(tail, code))
    }

    @Test fun permanentTokenInstallNeverInheritsAnOldAddress() {
        val at = ApiConfig.setupUrl(ApiConfig.baseUrl)
        assertEquals("curl -fsS $at/cli | VSCREEN_URL=$at sh -s -- install fixture", ApiConfig.installLine(token = "fixture"))
    }

    /** Another program holds the set port: the message names the port the service moved to. */
    @Test
    fun codeMessagesFollowTheServiceToAnotherPort() {
        val taken = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val srv = ApiServer(ctx)
        try {
            srv.start(taken.localPort)
            assertTrue("moved on from the taken port", srv.boundPort > taken.localPort)
            assertEquals("http://127.0.0.1:${srv.boundPort}", ApiConfig.liveUrl(srv))
            assertEquals(ApiConfig.baseUrl, ApiConfig.liveUrl(null))
            val field = HostService::class.java.getDeclaredField("server").apply { isAccessible = true }
            val previous = field.get(null)
            try {
                field.set(null, srv)
                val at = ApiConfig.liveUrl(srv)
                assertTrue(ApiConfig.installLine(token = "fixture").contains("VSCREEN_URL=$at "))
                assertTrue(AgentGuide.onboardHttp(token = "fixture").contains("POST $at/v2/run"))
                assertTrue(ApiConfig.mcpJson(token = "fixture").contains("$at/mcp"))
                assertTrue(ApiConfig.mcpJson("http://100.64.0.1:1234", "fixture").contains("http://100.64.0.1:1234/mcp"))
            } finally { field.set(null, previous) }
        } finally {
            srv.stop(); taken.close()
        }
    }

    @Test
    fun mainActivityCopyMarksSensitiveClipboardExtra() {
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val cm = act.getSystemService(ClipboardManager::class.java)!!

        act.copy("Token", "avs_test_" + "z".repeat(20), sensitive = true)
        val sensitiveClip = cm.primaryClip
        assertNotNull(sensitiveClip)
        assertEquals(true, sensitiveClip!!.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false))

        act.copy("Note", "plain non-sensitive text", sensitive = false)
        val plainClip = cm.primaryClip
        assertNotNull(plainClip)
        assertFalse(plainClip!!.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true)
    }
}
