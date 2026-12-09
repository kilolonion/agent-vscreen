package com.kilon.agentvscreen.host

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.api.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.kilon.agentvscreen.host.Readiness as R

class ConnectionChecklistTest {
    private val good = R.ConnectionFacts(
        R.Passive(emptyList()), foregroundAlive = true, onDemand = false,
        port = R.Port.LISTENING, pairing = R.Pairing.CONFIRMED,
        privilege = "READY", rootSleeping = false, capture = R.Capture.AVAILABLE,
    )

    private fun row(facts: R.ConnectionFacts, title: Int) = R.steps(facts).single { it.title == title }
    private fun check(facts: R.ConnectionFacts, title: Int, status: Int, cta: R.Next?) =
        assertEquals(R.Step(title, status, cta), row(facts, title))

    @Test fun checksAreOrderedAndOnlyActualSuccessMarksReady() {
        assertEquals(
            listOf(S.connection_status_app, S.connection_status_service, S.connection_status_port,
                S.connection_status_pairing, S.connection_status_privilege, S.connection_status_screen),
            R.steps(good).map { it.title },
        )
        assertEquals(S.connection_status_installed, row(good, S.connection_status_app).status)
        assertEquals(S.connection_status_local_listener, row(good, S.connection_status_port).status)
        assertEquals(S.connection_status_frame_seen, row(good, S.connection_status_screen).status)
        assertEquals(R.Next.PORT_HELP, row(good, S.connection_status_port).next)
        R.steps(good).filterNot { it.title == S.connection_status_port }.forEach { assertNull(it.next) }
    }

    @Test fun startupPortAndThermalFailuresChooseTheirOwnEntry() {
        check(good.copy(foregroundAlive = false, port = R.Port.NOT_BOUND), S.connection_status_service,
            S.connection_status_not_running, R.Next.SERVICE)
        check(good.copy(foregroundAlive = false, onDemand = true), S.connection_status_service,
            S.connection_status_standby, null)
        check(good.copy(passive = R.Passive(listOf("service_off"))), S.connection_status_service,
            S.connection_status_off, R.Next.SERVICE)
        check(good.copy(passive = R.Passive(listOf("thermal_stop"))), S.connection_status_service,
            S.connection_status_thermal, R.Next.THERMAL)
        check(good.copy(port = R.Port.NOT_BOUND), S.connection_status_port,
            S.connection_status_not_listening, R.Next.PORT)
        check(good.copy(passive = R.Passive(listOf("service_off"))), S.connection_status_port,
            S.connection_status_port_not_checked, null)
    }

    @Test fun pairingPrivilegeAndScreenFailuresUseSpecificKeys() {
        for ((pair, key, action) in listOf(
            Triple(R.Pairing.NONE, S.connection_status_not_paired, R.Next.ADD_AGENT),
            Triple(R.Pairing.PENDING, S.connection_status_code_pending, R.Next.PAIRING),
            Triple(R.Pairing.ISSUED, S.connection_status_token_issued, R.Next.PAIRING),
        )) {
            val f = good.copy(pairing = pair)
            check(f, S.connection_status_pairing, key, action)
            check(f, S.connection_status_screen, S.connection_status_screen_not_checked, null)
        }
        for ((state, key) in listOf(
            "NOT_INSTALLED" to S.connection_status_provider_missing,
            "NOT_RUNNING" to S.connection_status_provider_stopped,
            "NOT_AUTHORIZED" to S.connection_status_permission_missing,
            "unexpected" to S.connection_status_privilege_failed,
        )) {
            val f = good.copy(passive = R.Passive(listOf("no_privilege")), privilege = state)
            check(f, S.connection_status_privilege, key, R.Next.PRIVILEGE)
            check(f, S.connection_status_screen, S.connection_status_screen_not_checked, null)
        }
        check(good.copy(rootSleeping = true), S.connection_status_privilege, S.connection_status_root_standby, null)
        check(good.copy(passive = R.Passive(listOf("user_stopped"))), S.connection_status_screen,
            S.connection_status_agent_stopped, R.Next.SERVICE)
        check(good.copy(capture = R.Capture.NO_DISPLAY), S.connection_status_screen,
            S.connection_status_no_display, R.Next.SCREEN_HELP)
        check(good.copy(capture = R.Capture.WAITING), S.connection_status_screen,
            S.connection_status_no_frame, R.Next.SCREEN_HELP)
    }

    @Test fun credentialsAreNotAConnectionAndExpiredRevokedAndPublicRecordsDoNotCount() {
        fun token(id: String, key: String = "fixture", used: Long = 0, revoked: Boolean = false,
                  public: Boolean = false, expires: Long = 0) =
            Tokens.Token(id, "fixture", key, "look", 1, lastUsedAt = used, revoked = revoked,
                publicOnly = public, expiresAt = expires)
        val main = token(Tokens.MAIN)
        val pending = token("pending", key = "")
        val issued = token("issued")
        val revoked = token("revoked", used = 2, revoked = true)
        val expired = token("expired", used = 2, expires = 1)
        val public = token("public", used = 2, public = true)
        val current = listOf(main, revoked, expired, public)
        assertEquals(R.Pairing.NONE, R.pairing(current, setOf(revoked, expired, public)))
        assertEquals(R.Pairing.PENDING, R.pairing(current + pending, emptySet()))
        assertEquals(R.Pairing.ISSUED, R.pairing(current + pending + issued, emptySet()))
        assertEquals(R.Pairing.CONFIRMED, R.pairing(current + issued, setOf(issued)))
        assertEquals(R.Pairing.ISSUED, R.pairing(current + token("issued", key = "changed"), setOf(issued)))
        assertEquals(R.Pairing.CONFIRMED, R.pairing(listOf(token(Tokens.MAIN, used = 2)), emptySet()))
    }
}
