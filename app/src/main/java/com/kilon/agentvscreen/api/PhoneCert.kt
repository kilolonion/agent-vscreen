package com.kilon.agentvscreen.api

import android.content.Context
import android.util.Base64
import java.io.ByteArrayInputStream
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * This phone's own key for connections over a network that does not encrypt (ADR-020). No authority can vouch for a phone
 * whose address changes, so the setup message carries [pin], the hash of the public key, and the client accepts that key
 * and no other. Made once and kept with the app's data, like the tokens: clearing the data ends every pairing anyway.
 */
internal object PhoneCert {
    private const val PREFS = "agent_vscreen_tls"
    private const val HANDSHAKE_MS = 8_000
    private lateinit var app: Context

    private class Identity(val key: PrivateKey, val cert: X509Certificate)

    fun init(ctx: Context) { app = ctx.applicationContext ?: ctx }

    private val identity: Identity by lazy {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun kept(name: String) = Base64.decode(prefs.getString(name, null), Base64.NO_WRAP)
        runCatching { Identity(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(kept("key"))), parse(kept("cert"))) }.getOrNull()
            ?: make().also { prefs.edit().putString("key", Base64.encodeToString(it.key.encoded, Base64.NO_WRAP)).putString("cert", Base64.encodeToString(it.cert.encoded, Base64.NO_WRAP)).commit() }
    }

    /** What curl's `--pinnedpubkey` takes. */
    val pin: String by lazy { "sha256//" + Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(identity.cert.publicKey.encoded), Base64.NO_WRAP) }

    private val context: SSLContext by lazy {
        val store = KeyStore.getInstance("PKCS12").apply { load(null, null); setKeyEntry("phone", identity.key, CharArray(0), arrayOf(identity.cert)) }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
        SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
    }

    /** The encrypted side of [raw], of which nothing that belongs to TLS has been read yet. Throws when the other side does not agree. */
    fun accept(raw: Socket): SSLSocket {
        raw.soTimeout = HANDSHAKE_MS
        return (context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket).apply {
            useClientMode = false
            enabledProtocols = supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
            startHandshake()
        }
    }

    private fun parse(der: ByteArray) = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

    private fun make(): Identity {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        // Android has no API for a self-signed certificate outside its key store, which fails on some phones. This is all of one.
        val ecdsaSha256 = seq(byteArrayOf(0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x04, 0x03, 0x02))
        val name = seq(tlv(0x31, seq(byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03), tlv(0x0c, "Agent-VScreen".toByteArray()))))
        val serial = ByteArray(8).also { SecureRandom().nextBytes(it); it[0] = (it[0].toInt() and 0x3f or 0x40).toByte() }
        // Never out of date: the key is trusted for its hash, and a phone's clock may be wrong.
        val valid = seq(tlv(0x17, "200101000000Z".toByteArray()), tlv(0x18, "99991231235959Z".toByteArray()))
        val body = seq(tlv(0xa0, tlv(0x02, byteArrayOf(2))), tlv(0x02, serial), ecdsaSha256, name, valid, name, pair.public.encoded)
        val sign = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(body); sign() }
        return Identity(pair.private, parse(seq(body, ecdsaSha256, tlv(0x03, byteArrayOf(0) + sign))))
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun tlv(tag: Int, v: ByteArray): ByteArray {
        val length = if (v.size < 128) byteArrayOf(v.size.toByte()) else v.size.toBigInteger().toByteArray().dropWhile { it.toInt() == 0 }.toByteArray().let { byteArrayOf((0x80 or it.size).toByte()) + it }
        return byteArrayOf(tag.toByte()) + length + v
    }
}
