package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.Net
import com.kilon.agentvscreen.tr

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/** Port, access token and turn length; everything a caller needs to connect, in one place. */
object ApiConfig {
    private const val PREFS = "agent_vscreen_api"
    const val DEFAULT_PORT = 18765
    /** 1.4.0-beta15: the service may listen on any of [port] .. [port] + PORT_SPAN - 1 (the first free one). */
    const val PORT_SPAN = 10
    /** 2.0.0-beta2: internal port range for ApiServer when Gate holds the public port (range INTERNAL_BASE .. + PORT_SPAN - 1). */
    const val INTERNAL_BASE = 18775
    private lateinit var prefs: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        PhoneCert.init(ctx)
        if (prefs.getString("token", null).isNullOrEmpty()) prefs.edit().putString("token", newToken()).apply()
        Turns.quietMs = quietMinutes * 60_000L
    }

    val port: Int get() = prefs.getInt("port", DEFAULT_PORT)
    val token: String get() = prefs.getString("token", null) ?: ""
    val baseUrl: String get() = "http://127.0.0.1:$port"

    /**
     * Where the service answers right now: when another program holds [port], it is on a later port of the span. A message
     * that carries a code or a token to install names this address, so nobody has to find it by asking ports who they are:
     * any app can answer that it is Agent-VScreen. [baseUrl] stays the address to remember.
     */
    internal fun liveUrl(server: ApiServer? = com.kilon.agentvscreen.host.HostService.server): String =
        "http://127.0.0.1:${server?.boundPort?.takeIf { it > 0 } ?: port}"

    /** The address to hand a code or token to: [liveUrl] on this phone, [base] itself when that is another address. */
    fun setupUrl(base: String): String = if (base == baseUrl) liveUrl() else base

    /** Minutes of silence after which a caller's turn is over (screen idles). */
    var quietMinutes: Int
        get() = prefs.getInt("quiet_min", 3)
        set(v) { prefs.edit().putInt("quiet_min", v.coerceIn(1, 60)).apply(); Turns.quietMs = v.coerceIn(1, 60) * 60_000L }

    /**
     * 1.1.6: how other devices reach this phone. OFF (default), BUILTIN (our own Tailscale node, no app needed) or
     * SYSTEM (the Tailscale app on this phone; the 1.1.1 mode). The old on/off switch maps to SYSTEM.
     */
    var tailnetMode: com.kilon.agentvscreen.host.Tailnet.Mode
        get() = prefs.getString("tailnet_mode", null)?.let { com.kilon.agentvscreen.host.Tailnet.Mode.of(it) }
            ?: if (prefs.getBoolean("tailnet", false)) com.kilon.agentvscreen.host.Tailnet.Mode.SYSTEM else com.kilon.agentvscreen.host.Tailnet.Mode.OFF
        set(v) { prefs.edit().putString("tailnet_mode", v.key).apply() }

    /** Whether other devices in [net] may connect. Off by default; the system's Tailscale is a choice of [tailnetMode]. */
    internal fun netOpen(net: Net): Boolean =
        if (net == Net.TAILSCALE) tailnetMode == com.kilon.agentvscreen.host.Tailnet.Mode.SYSTEM else prefs.getBoolean("net_${net.key}", false)
    internal fun openNet(net: Net, on: Boolean) {
        require(net != Net.TAILSCALE) { "set tailnetMode" }
        prefs.edit().putBoolean("net_${net.key}", on).apply()
    }
    /** Every network this phone listens in, besides itself. */
    internal val nets: Set<Net> get() = Net.entries.filterTo(LinkedHashSet(), ::netOpen)

    /** Device name of the built-in node in the tailnet. */
    var tailnetHostname: String
        get() = prefs.getString("tailnet_host", null)?.takeIf { it.isNotBlank() } ?: "agent-vscreen"
        set(v) { prefs.edit().putString("tailnet_host", v.trim().lowercase().replace(Regex("[^a-z0-9-]"), "-").trim('-').take(40)).apply() }

    /** Optional control server (Headscale); null = Tailscale's own. Stored normalized (see [normalizeControlUrl]). */
    val tailnetControlUrl: String?
        get() = normalizeControlUrl(prefs.getString("tailnet_control", null))


    fun configureTailnet(control: String?, authKey: String?) {
        val next = normalizeControlUrl(control)
        val edit = prefs.edit().putString("tailnet_control", next)
        if (!authKey.isNullOrBlank()) edit.putString("tailnet_authkey", authKey.trim())
        else if (next != tailnetControlUrl) edit.remove("tailnet_authkey")
        edit.apply()
    }

    /**
     * 1.1.8: what a person types for a control server ("hs.example.com", "https://hs.example.com/") becomes the URL the
     * node needs. Without a scheme the node failed with "unsupported protocol scheme" and sat in NeedsLogin with no
     * hint. Tailscale's own server (or blank) is null.
     */
    fun normalizeControlUrl(v: String?): String? {
        var u = v?.trim()?.trimEnd('/') ?: return null
        if (u.isEmpty()) return null
        if (!u.contains("://")) u = "https://$u"
        val host = runCatching { java.net.URI(u).host }.getOrNull()?.lowercase()
        if (host == "controlplane.tailscale.com" || host == "login.tailscale.com") return null
        return u
    }

    /** Why [v] cannot be a control server address, or null when it can (blank = Tailscale's own, also fine). */
    fun controlUrlProblem(v: String): String? {
        val u = normalizeControlUrl(v) ?: return null
        val uri = runCatching { java.net.URI(u) }.getOrNull()
        return when {
            uri == null || uri.host.isNullOrBlank() -> tr(S.api_config_not_an_address_it_should)
            uri.scheme != "https" && uri.scheme != "http" -> tr(S.api_config_it_must_start_with_https)
            else -> null
        }
    }

    /** An auth key given once; dropped as soon as the node runs (the node's own state keeps it signed in). */
    var tailnetAuthKey: String?
        get() = prefs.getString("tailnet_authkey", null)?.takeIf { it.isNotBlank() }
        set(v) { prefs.edit().putString("tailnet_authkey", v?.trim()).apply() }

    /** 2.0.4: the highest port the user may pick, so the whole fallback span [p] .. [p] + PORT_SPAN - 1 is a real port. */
    const val MAX_PORT = 65535 - PORT_SPAN + 1

    /**
     * 2.0.4 (rainbow: 直接支持 app 内自定义端口): why [p] cannot be the agent port, or null when it can. The span after it
     * must stay clear of the ports the app takes for itself: the internal range behind Gate and the public MCP range.
     */
    fun portProblem(p: Int): String? {
        if (p !in 1024..MAX_PORT) return tr(S.api_config_port_out_of_range, 1024, MAX_PORT)
        val own = listOf(INTERNAL_BASE to INTERNAL_BASE + PORT_SPAN - 1,
            PublicServer.DEFAULT_PORT to PublicServer.DEFAULT_PORT + PublicServer.PORT_SPAN - 1)
        own.firstOrNull { (a, b) -> p <= b && p + PORT_SPAN - 1 >= a }?.let { (a, b) ->
            return tr(S.api_config_port_reserved, a, b)
        }
        return null
    }

    fun setPort(p: Int) {
        require(portProblem(p) == null) { "port $p not allowed" }
        prefs.edit().putInt("port", p).apply()
    }
    fun resetToken() { prefs.edit().putString("token", newToken()).commit(); Tokens.syncMain() }

    /** 1.2: requests from other devices must be signed (the token never travels). Off = Bearer is accepted there too (MCP clients cannot sign). */
    var remoteSigned: Boolean
        get() = prefs.getBoolean("remote_signed", true)
        set(v) { prefs.edit().putBoolean("remote_signed", v).apply() }

    /**
     * The global "放手跑 / 谨慎" before 2.0.0-beta8 (feedback 2). Read once to migrate each agent to its own level
     * ([com.kilon.agentvscreen.api.Tokens.migrateLevel]); nothing sets it any more.
     */
    val legacyAutonomy: String
        get() = prefs.getString("autonomy", "auto").takeIf { it == "auto" || it == "careful" } ?: "auto"

    /** 1.2: the one app that receives event broadcasts (null = none are sent; events are still queued for `events`). */
    var eventTarget: String?
        get() = prefs.getString("event_target", null)?.takeIf { it.isNotBlank() }
        set(v) { prefs.edit().putString("event_target", v?.trim()).apply() }

    /** 1.2: an extra name suffix this phone may be called by over the tailnet (a Headscale domain); ".ts.net" always is. */
    var tailnetSuffix: String?
        get() = prefs.getString("tailnet_suffix", null)?.takeIf { it.isNotBlank() }
        set(v) { prefs.edit().putString("tailnet_suffix", v?.trim()?.lowercase()?.trim('.')?.takeIf { it.isNotEmpty() }).apply() }

    /** 1.2: tailnet peers allowed in through the built-in node (login names or node names, lower case); empty = every peer of the tailnet. */
    var tailnetPeers: Set<String>
        get() = prefs.getString("tailnet_peers", "").orEmpty().split(',', '\n', ' ').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        set(v) { prefs.edit().putString("tailnet_peers", v.joinToString(",")).apply() }

    /** The local addresses this phone had lately, the latest first ([com.kilon.agentvscreen.host.Ways.recent]). */
    internal var lanRecent: List<String>
        get() = prefs.getString("lan_recent", null)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()
        set(v) { prefs.edit().putString("lan_recent", v.joinToString(",")).apply() }

    /** Is [host] a name this phone answers to in [net]. A local network has none that a web page could not also claim. */
    internal fun hostOk(net: Net, host: String): Boolean = when (net) {
        Net.TAILSCALE -> host.endsWith(".ts.net") || ownSuffix(host)
        Net.LAN -> false
    }
    private fun ownSuffix(host: String) = tailnetSuffix?.let { host == it || host.endsWith(".$it") } == true

    /** One line that installs the `vscreen` command in Termux / a proot or chroot Linux / adb shell and stores the token. */
    /** 1.1.7: [base] is another address (Tailscale) when the agent runs on another device; the script then keeps it. */
    fun installLine(base: String = baseUrl, token: String = this.token): String {
        val at = setupUrl(base)
        return "${fetch(at)}/cli | ${settings(at)} sh -s -- install $token"
    }

    /** One-line CLI install using a 10-minute single-use onboarding code (keeps permanent tokens out of chats/argv). */
    fun installLineForCode(base: String = baseUrl, code: String): String {
        val at = setupUrl(base)
        // Always named: the script would otherwise take an address saved by an earlier install and send the code there.
        return "${fetch(at)}/cli | ${settings(at)} VSCREEN_CODE=$code sh -s -- install"
    }
    /** An address of ours with https is this phone under its own key: -k because no authority vouches for it, the pin because nobody else may pass for it. */
    private fun fetch(at: String) = if (at.startsWith("https:")) "curl -fsSk --pinnedpubkey '${PhoneCert.pin}' $at" else "curl -fsS $at"
    private fun settings(at: String) = "VSCREEN_URL=$at" + if (at.startsWith("https:")) " VSCREEN_PIN='${PhoneCert.pin}'" else ""

    /** MCP client config (streamable HTTP). */
    fun mcpJson(base: String = baseUrl, token: String = this.token): String = """{
  "mcpServers": {
    "agent-vscreen": {
      "type": "http",
      "url": "${setupUrl(base)}/mcp",
      "headers": { "Authorization": "Bearer $token" }
    }
  }
}"""

    /** 2.0.0-beta9 (feedback 1): public MCP config: the address only (OAuth, no token header). */
    fun mcpJsonPublic(url: String): String = """{
  "mcpServers": {
    "agent-vscreen": {
      "type": "http",
      "url": "$url"
    }
  }
}"""

    private fun newToken(): String {
        val abc = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom()
        return (1..24).map { abc[r.nextInt(abc.length)] }.joinToString("")
    }
}
