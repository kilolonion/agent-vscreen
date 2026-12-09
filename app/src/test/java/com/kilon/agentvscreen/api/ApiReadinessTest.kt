package com.kilon.agentvscreen.api

import android.app.Application
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.Readiness
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.host.ThermalGuard
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ApiReadinessTest {
    @Test fun signedReadinessDoesNotWakeOrRecordTokenUsageAndReturnsOnlyStatusCodes() {
        val ctx = RuntimeEnvironment.getApplication()
        ApiConfig.init(ctx); Tokens.init(ctx); ThermalGuard.init(ctx)
        val server = ApiServer(ctx)
        val (token, _) = Tokens.create("first connection fixture", "look")
        val path = "/v2/ready"
        val clock = (System.currentTimeMillis() / 1000L).toString()
        val nonce = "ReadinessFixture"
        val noBody = ByteArray(0)
        val started = HostService.isAlive
        val display = BackgroundOperation.currentDisplayId()
        assertEquals(Readiness.Pairing.ISSUED, Readiness.pairing(Tokens.list.value, Readiness.pairingChanges.value))
        assertEquals(401, server.route(ApiServer.Req("GET", path, emptyMap(), emptyMap(), noBody)).status)
        assertEquals(Readiness.Pairing.ISSUED, Readiness.pairing(Tokens.list.value, Readiness.pairingChanges.value))
        val req = ApiServer.Req("GET", path, emptyMap(), mapOf(
            "x-vscreen-key" to token.id,
            "x-vscreen-time" to clock,
            "x-vscreen-nonce" to nonce,
            "x-vscreen-sign" to ApiServer.signature(token.key, clock, nonce, "GET", path, noBody),
        ), noBody)
        val res = server.route(req)
        assertEquals(200, res.status)
        assertEquals(ApiServer.proof(token.key, nonce, res.body), res.headers["X-VScreen-Proof"])
        assertEquals(setOf("ok", "ready", "blocking"), JSONObject(String(res.body)).keys().asSequence().toSet())
        assertEquals(token.lastUsedAt, Tokens.byId(token.id)!!.lastUsedAt)
        assertEquals(started, HostService.isAlive)
        assertEquals(display, BackgroundOperation.currentDisplayId())
        assertEquals(Readiness.Pairing.CONFIRMED, Readiness.pairing(Tokens.list.value, Readiness.pairingChanges.value))
        assertEquals(401, server.route(ApiServer.Req("GET", path, emptyMap(), emptyMap(), noBody)).status)
        Tokens.revokeMany(setOf(token.id))
        assertEquals(Readiness.Pairing.NONE, Readiness.pairing(Tokens.list.value, Readiness.pairingChanges.value))
    }
}
