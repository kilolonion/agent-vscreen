package com.kilon.agentvscreen.live.skydive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.UserHold
import com.kilon.agentvscreen.host.quiet
import com.kilon.agentvscreen.live.LiveAccount
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveNet
import com.kilon.agentvscreen.live.LiveRoute
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Signing in with ChatGPT: OAuth with PKCE in the user's own browser, the way OpenAI's command-line client does it (its
 * public client id; the browser comes back to a port on this phone). The app never sees a password. The tokens are kept
 * encrypted with a key that cannot leave this phone, and never reach a log.
 */
internal object SkydiveAccount : LiveAccount {
    private const val CLIENT = "app_EMoamEEZ73f0CkXaXp7hrann"
    private const val ISSUER = "https://auth.openai.com"
    private const val PORT = 1455
    private const val BACK = "http://localhost:$PORT/auth/callback"
    private const val WAIT_MS = 5 * 60_000L
    private const val EARLY_MS = 60_000L
    private const val FILE = "live_skydive"
    private const val K_SESSION = "session"
    private const val KEY = "avs.live.skydive"
    private const val HOLD = "live-signin"

    private val _state = MutableStateFlow<LiveAccount.State>(LiveAccount.State.Out)
    override val state = _state.asStateFlow()

    /** What the token call needs back from the sign-in that is under way. */
    private class Attempt(val state: String, val verifier: String) {
        @Volatile var server: ServerSocket? = null
        @Volatile var done = false
    }
    @Volatile private var attempt: Attempt? = null

    class Credentials(val token: String, val account: String)
    const val PRO_500 = "promax"

    // ── signing in ────────────────────────────────────────────────────────

    override fun load(ctx: Context) {
        if (_state.value != LiveAccount.State.Out) return
        Thread({ quiet("skydive-account") { read(ctx)?.let { _state.value = signedIn(it) } } }, "vscreen-live-account").start()
    }

    override fun signIn(ctx: Context) {
        cancel()
        val app = ctx.applicationContext
        val a = Attempt(random(), random())
        attempt = a
        _state.value = LiveAccount.State.Waiting
        // The browser is in front meanwhile: without the service the system may freeze this process and the port with it.
        UserHold.acquire(app, HOLD)
        Thread({ listen(app, a) }, "vscreen-live-signin").apply { isDaemon = true }.start()
        val open = Intent(Intent.ACTION_VIEW, address(a)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(open) }.onFailure { end(a, LiveAccount.State.Failed(LiveFault(LiveFault.Kind.SIGN_IN, tr(S.live_no_browser)))) }
    }

    private fun address(a: Attempt): Uri = Uri.parse("$ISSUER/oauth/authorize").buildUpon()
        .appendQueryParameter("response_type", "code").appendQueryParameter("client_id", CLIENT).appendQueryParameter("redirect_uri", BACK)
        .appendQueryParameter("scope", "openid profile email offline_access").appendQueryParameter("state", a.state)
        .appendQueryParameter("code_challenge", text(MessageDigest.getInstance("SHA-256").digest(a.verifier.toByteArray())))
        .appendQueryParameter("code_challenge_method", "S256")
        .appendQueryParameter("id_token_add_organizations", "true").appendQueryParameter("codex_cli_simplified_flow", "true").build()

    private fun listen(app: Context, a: Attempt) {
        val server = try {
            ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 4) }
        } catch (e: IOException) {
            // Another app has the port (a command-line client signing in, say). The address can still be pasted by hand.
            AppLogger.warning("Live", "sign-in port: ${e.message}")
            return
        }
        a.server = server
        val w = Clock.Wait(WAIT_MS)
        try {
            server.use {
                while (!a.done) {
                    val left = w.remainingMs().takeIf { it > 0 } ?: throw SocketTimeoutException()
                    server.soTimeout = left.toInt()
                    server.accept().use { c -> request(c)?.let { target -> if (visit(app, a, Uri.parse("http://localhost$target"), c)) return } }
                }
            }
        } catch (e: SocketTimeoutException) { end(a, LiveAccount.State.Out) }
        catch (e: IOException) { if (!a.done) AppLogger.warning("Live", "sign-in wait: ${e.message}") }
    }

    /** The path a browser asks for, when it is ours. */
    private fun request(c: Socket): String? = runCatching {
        c.soTimeout = 3_000
        val line = StringBuilder()
        val input = c.getInputStream().buffered()
        while (line.length < 8_192) { val b = input.read(); if (b < 0 || b == '\n'.code) break; line.append(b.toChar()) }
        line.toString().trim().split(' ').takeIf { it.size == 3 && it[0] == "GET" && it[1].startsWith("/auth/callback?") }?.get(1)
    }.getOrNull()

    private fun visit(app: Context, a: Attempt, back: Uri, c: Socket): Boolean {
        val code = codeIn(back, a.state)
        val refused = back.getQueryParameter("state") == a.state && code == null
        if (code == null && !refused) return false
        val words = if (code != null) tr(S.live_sign_in_return) else tr(S.live_sign_in_refused)
        val page = """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Agent-VScreen</title>
            <body style="font:18px sans-serif;display:grid;place-items:center;height:90vh;margin:0;color:#5b4bd6">$words</body>""".toByteArray()
        quiet("signin-page") {
            c.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\nContent-Length: ${page.size}\r\n\r\n".toByteArray())
                write(page); flush()
            }
        }
        if (code == null) end(a, LiveAccount.State.Out) else finish(app, a, code)
        return true
    }

    private fun codeIn(u: Uri, state: String): String? =
        u.takeIf { it.isHierarchical && it.getQueryParameter("state") == state }?.getQueryParameter("code")?.takeIf { it.isNotBlank() }

    override fun finishWith(ctx: Context, address: String): Boolean {
        val a = attempt ?: return false
        val code = codeIn(Uri.parse(address.trim()), a.state) ?: return false
        Thread({ finish(ctx.applicationContext, a, code) }, "vscreen-live-signin").apply { isDaemon = true }.start()
        return true
    }

    private fun finish(app: Context, a: Attempt, code: String) {
        synchronized(a) { if (a.done) return; a.done = true }
        val next = try {
            val r = token(LiveNet.route(app, SkydiveProvider), mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to BACK, "code_verifier" to a.verifier))
            signedIn(keep(app, r, null))
        } catch (e: LiveFault) { LiveAccount.State.Failed(e) }
        catch (e: Exception) { AppLogger.warning("Live", "sign-in: ${e.javaClass.simpleName}"); LiveAccount.State.Failed(LiveFault(LiveFault.Kind.SIGN_IN)) }
        end(a, next)
    }

    private fun end(a: Attempt, next: LiveAccount.State) {
        a.done = true
        quiet("signin-port") { a.server?.close() }
        if (attempt !== a) return
        attempt = null
        UserHold.release(HOLD)
        _state.value = next
    }

    override fun cancel() { attempt?.let { end(it, LiveAccount.State.Out) } }

    override fun signOut(ctx: Context) {
        cancel()
        prefs(ctx).edit().clear().apply()
        quiet("signout-key") { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY) }
        _state.value = LiveAccount.State.Out
    }

    // ── the tokens ────────────────────────────────────────────────────────

    /** Valid credentials, renewed when they are about to run out or [renew]. Blocks; throws [LiveFault]. */
    @Synchronized fun credentials(ctx: Context, route: LiveRoute, renew: Boolean = false): Credentials {
        var s = read(ctx) ?: throw LiveFault(LiveFault.Kind.SIGN_IN)
        if (renew || s.getLong("expires") < Clock.wallMs() + EARLY_MS) {
            val r = try { token(route, mapOf("grant_type" to "refresh_token", "refresh_token" to s.getString("refresh"))) }
            catch (e: LiveFault) {
                if (e.kind == LiveFault.Kind.SIGN_IN) signOut(ctx)
                throw e
            }
            s = keep(ctx, r, s)
            _state.value = signedIn(s)
        }
        return Credentials(s.getString("access"), s.getString("account"))
    }

    /** The service says [account] is on [plan] now. */
    @Synchronized fun planIs(ctx: Context, account: String, plan: String) {
        val s = read(ctx)?.takeIf { it.optString("account") == account && it.optString("plan") != plan } ?: return
        seal(ctx, s.put("plan", plan))
        if (_state.value is LiveAccount.State.In) _state.value = signedIn(s)
    }

    private fun token(route: LiveRoute, fields: Map<String, String>): JSONObject {
        val body = (fields + ("client_id" to CLIENT)).entries.joinToString("&") { (k, v) -> "$k=${Uri.encode(v)}" }.toByteArray()
        // Right after the browser the network may still be closed to this app: names are not found for a moment.
        for (i in 0..4) try { return exchange(route, body) } catch (e: UnknownHostException) { if (i == 4) throw LiveFault(LiveFault.Kind.NETWORK); Thread.sleep(1_500) }
        throw LiveFault(LiveFault.Kind.NETWORK)
    }

    private fun exchange(route: LiveRoute, body: ByteArray): JSONObject {
        val c = route.open("$ISSUER/oauth/token")
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.setRequestProperty("User-Agent", SkydiveSignal.AGENT)
            c.outputStream.use { it.write(body) }
            val status = c.responseCode
            if (status != 200) throw refusedToken(status, c.getHeaderField("cf-mitigated"), runCatching { c.errorStream?.readReply(4_096) }.getOrNull().orEmpty())
            return JSONObject(c.inputStream.readReply(1 shl 17))
        } catch (e: UnknownHostException) { throw e }
        catch (e: IOException) { c.disconnect(); throw LiveFault(LiveFault.Kind.NETWORK) }
    }

    /** Why a token call did not succeed: the service's own error code, never the page or a token. */
    internal fun refusedToken(status: Int, challenge: String?, body: String): LiveFault {
        val f = SkydiveSignal.refusal(status, body, challenge != null)
        return if (status in 400..401) LiveFault(LiveFault.Kind.SIGN_IN, f.detail) else if (f.kind == LiveFault.Kind.NO_ACCESS) LiveFault(LiveFault.Kind.REJECTED, f.detail) else f
    }

    /** Store a token reply (its missing parts from [old]) and return what was stored. */
    private fun keep(ctx: Context, r: JSONObject, old: JSONObject?): JSONObject {
        val who = r.optString("id_token").takeIf { it.isNotEmpty() }?.let(::claims) ?: JSONObject()
        val auth = who.optJSONObject("https://api.openai.com/auth") ?: JSONObject()
        fun or(now: String, k: String) = now.ifEmpty { old?.optString(k).orEmpty() }
        val s = JSONObject().put("access", r.getString("access_token")).put("refresh", or(r.optString("refresh_token"), "refresh"))
            .put("account", or(auth.optString("chatgpt_account_id"), "account")).put("plan", or(auth.optString("chatgpt_plan_type"), "plan"))
            .put("name", or(who.optString("email"), "name")).put("expires", Clock.wallMs() + r.optLong("expires_in", 3_600) * 1_000)
        if (s.getString("account").isEmpty()) throw LiveFault(LiveFault.Kind.NO_ACCESS)
        seal(ctx, s)
        return s
    }

    private fun seal(ctx: Context, s: JSONObject) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = c.iv + c.doFinal(s.toString().toByteArray())
        prefs(ctx).edit().putString(K_SESSION, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    }

    private fun read(ctx: Context): JSONObject? {
        val sealed = prefs(ctx).getString(K_SESSION, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12)) }
            JSONObject(c.doFinal(sealed, 12, sealed.size - 12).decodeToString())
        } catch (e: Exception) {
            // The key does not move with a backup or a clone: what it sealed is of no use here.
            AppLogger.warning("Live", "account unreadable: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun signedIn(s: JSONObject): LiveAccount.State.In {
        val plan = s.optString("plan").ifEmpty { null }
        return LiveAccount.State.In(s.optString("name").ifEmpty { null }, plan, plan?.let(::planName))
    }

    /** As OpenAI's own clients name them. */
    internal fun planName(plan: String): String = when (plan) {
        "prolite" -> "Pro 100"
        "pro" -> "Pro 200"
        PRO_500 -> "Pro 500"
        "team", "self_serve_business_usage_based" -> "Business"
        "self_serve_business_prolite" -> "Business Premium"
        "business" -> "Enterprise"
        else -> plan.replace('_', ' ').replaceFirstChar(Char::uppercase)
    }

    /** The claims of a token that came straight from the issuer over TLS; only shown, so its signature is not checked. */
    internal fun claims(jwt: String): JSONObject? = runCatching {
        JSONObject(Base64.decode(jwt.split('.')[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP).decodeToString())
    }.getOrNull()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun random(): String = text(ByteArray(32).also { SecureRandom().nextBytes(it) })
    private fun text(b: ByteArray): String = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
