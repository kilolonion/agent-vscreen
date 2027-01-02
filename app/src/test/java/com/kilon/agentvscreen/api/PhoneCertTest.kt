package com.kilon.agentvscreen.api

import android.content.Context
import com.kilon.agentvscreen.core.Gate
import com.kilon.agentvscreen.core.GateSeal
import com.kilon.agentvscreen.core.Net
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** The local network is spoken to in TLS with this phone's own key, and in nothing else (ADR-020). */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class PhoneCertTest {
    private val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
    private val secret = "gate-" + "secret"
    private lateinit var server: ApiServer
    private var port = 0

    @Before fun setUp() {
        ApiConfig.init(ctx); Tokens.init(ctx)
        ApiConfig.openNet(Net.LAN, true)
        port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        server = ApiServer(ctx)
        assertTrue(server.startInternalForTests(port, secret))
    }

    @After fun tearDown() { server.stop(stopGate = false); ApiConfig.openNet(Net.LAN, false) }

    /** A caller from the local network, as the Gate hands it on. */
    private fun caller(): Socket = Socket("127.0.0.1", port).apply {
        soTimeout = 5_000
        assertTrue(GateSeal.isApp(this, GateSeal.key))
        getOutputStream().write("${Gate.NET_PREFACE_BYTE.toChar()}$secret 192.168.1.20 192.168.1.7 lan\n".toByteArray())
    }
    private fun ask(target: String) = "GET $target HTTP/1.1\r\nHost: 192.168.1.7:18765\r\nConnection: close\r\n\r\n".toByteArray()
    private fun InputStream.all() = runCatching { readBytes() }.getOrDefault(ByteArray(0)).toString(Charsets.UTF_8)

    private fun encrypted(raw: Socket, version: String): Pair<SSLSocket, X509Certificate> {
        var seen: X509Certificate? = null
        val any = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, a: String) = Unit
            override fun checkServerTrusted(c: Array<X509Certificate>, a: String) { seen = c[0] }
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val s = SSLContext.getInstance("TLS").apply { init(null, arrayOf(any), null) }.socketFactory.createSocket(raw, "192.168.1.7", port, true) as SSLSocket
        s.enabledProtocols = arrayOf(version)
        s.startHandshake()
        return s to seen!!
    }

    @Test fun aCallerFromTheLocalNetworkIsServedUnderThePinnedKey() {
        for (version in listOf("TLSv1.2", "TLSv1.3")) {
            val (s, cert) = encrypted(caller(), version)
            val spki = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
            assertEquals(version, PhoneCert.pin, "sha256//" + Base64.getEncoder().encodeToString(spki))
            s.getOutputStream().write(ask("/v2/ping"))
            val said = s.inputStream.all()
            assertTrue("$version: $said", said.startsWith("HTTP/1.1 200") && said.contains("agent-vscreen"))
            cert.verify(cert.publicKey)
            cert.checkValidity(Date(32_503_680_000_000L))
            assertTrue(cert.sigAlgName, cert.sigAlgName.contains("ECDSA", true))
        }
    }

    @Test fun whatIsNotEncryptedGetsNoAnswer() {
        caller().use { s ->
            s.getOutputStream().write(ask("/v2/ping"))
            val said = s.inputStream.all()
            assertFalse(said, said.contains("HTTP/") || said.contains("agent-vscreen"))
        }
    }

    /** The app on this phone and Tailscale, which encrypts by itself, are spoken to as before. */
    @Test fun nobodyElseNeedsTls() {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            assertTrue(GateSeal.isApp(s, GateSeal.key))
            s.getOutputStream().write("GET /v2/ping HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n".toByteArray())
            assertTrue(s.inputStream.all().startsWith("HTTP/1.1 200"))
        }
    }

    @Test fun theSetupMessagePinsTheKeyAndOnlyThere() {
        val code = "avc_" + "c".repeat(24); val lan = "https://192.168.1.7:18765"; val pin = PhoneCert.pin
        assertEquals("curl -fsSk --pinnedpubkey '$pin' $lan/cli | VSCREEN_URL=$lan VSCREEN_PIN='$pin' VSCREEN_CODE=$code sh -s -- install", ApiConfig.installLineForCode(lan, code))
        val http = AgentGuide.onboardHttpWithCode(lan, code)
        assertTrue(http, http.indexOf(pin) in 0 until http.indexOf("/v2/run"))
        for (other in listOf(ApiConfig.baseUrl, "http://100.64.0.9:18765")) assertFalse((ApiConfig.installLineForCode(other, code) + AgentGuide.onboardHttpWithCode(other, code)).contains("sha256//"))
    }
}
