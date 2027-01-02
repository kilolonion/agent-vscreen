package com.kilon.agentvscreen.host

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.api.ApiServer
import com.kilon.agentvscreen.api.PhoneCert
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.core.Net
import com.kilon.agentvscreen.core.Nets

/**
 * The addresses other devices reach this phone at now: one list for the pages, and for the CLI, which keeps it and finds
 * the phone again after a change of network (ADR-019).
 */
internal object Ways {
    /** What a local address of this phone is for: each link is of use only to those who are on it. Most useful first. */
    enum class LinkKind { WIFI, WIRED, USB, HOTSPOT }

    /**
     * [served]: this phone hands the network out itself. Recent Android (seen on 17) lists its own hotspot beside the networks
     * it joined, as Wi-Fi too; before, a network it hands out was not listed at all ([listed] false).
     */
    fun linkKind(iface: String, listed: Boolean, served: Boolean, wifi: Boolean): LinkKind = when {
        listOf("usb", "rndis", "ncm").any { iface.startsWith(it) } -> LinkKind.USB
        iface.startsWith("eth") -> LinkKind.WIRED
        listed && !served -> if (wifi) LinkKind.WIFI else LinkKind.WIRED
        else -> LinkKind.HOTSPOT
    }

    private fun linkKind(ctx: Context, l: ApiServer.Listening): LinkKind {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val caps = runCatching { cm.allNetworks.firstOrNull { n -> cm.getLinkProperties(n)?.linkAddresses.orEmpty().any { it.address.hostAddress == l.host } }?.let(cm::getNetworkCapabilities) }.getOrNull()
        return linkKind(l.iface, caps != null, caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK) == true, caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
    }

    /** Every address this phone has at this moment. */
    fun present(): Set<String> = Nets.links(ApiConfig.nets).filter { it.up }.flatMapTo(HashSet()) { l -> l.addresses.map { it.hostAddress.orEmpty() } }

    /** Where it listens, on addresses it still has; the local ones with their link, the phone's own hotspot last. Asks the Gate: not on the main thread. */
    fun listening(ctx: Context, server: ApiServer?, present: Set<String> = present()): List<Pair<ApiServer.Listening, LinkKind?>> =
        server?.listening().orEmpty().filter { it.host in present }.map { it to if (it.net == Net.LAN) linkKind(ctx, it) else null }.sortedBy { (_, k) -> k?.ordinal ?: -1 }

    /** Keep the local addresses this phone has now. A known network usually gives the same one again, and a computer may not have asked while the phone was in it. */
    fun note(now: List<String>) {
        val before = ApiConfig.lanRecent
        val after = recent(before, now)
        if (after != before) ApiConfig.lanRecent = after
    }

    /** [now] in front of what was there [before]; the same list while nothing changed. */
    fun recent(before: List<String>, now: List<String>): List<String> = if (before.take(now.size).toSet() == now.toSet()) before else (now + before).distinct().take(RECENT)
    private const val RECENT = 5

    /** The built-in node's address; it is no [Net]. */
    private fun builtin(): String? = Tailnet.status.value.takeIf { it.loggedIn && ApiConfig.tailnetMode == Tailnet.Mode.BUILTIN }?.ip

    /** What the CLI is given: a line with the hash it compares and the key this phone shows in a local network, then one address and its network per line: the current ones, then the local ones it had lately. */
    fun text(ctx: Context, server: ApiServer?): String {
        val now = listening(ctx, server)
        val before = if (Net.LAN in ApiConfig.nets) ApiConfig.lanRecent.map { "${Net.LAN.scheme}://$it:${now.firstOrNull { l -> l.first.net == Net.LAN }?.first?.port ?: ApiConfig.port}" to Net.LAN.key } else emptyList()
        return text(now.map { (l, _) -> l.url to l.net.key } + listOfNotNull(builtin()?.let { "http://$it:${ApiConfig.port}" to Net.TAILSCALE.key }) + before)
    }

    fun text(ways: List<Pair<String, String>>, pin: String = PhoneCert.pin): String = ways.distinctBy { it.first }.joinToString("") { (url, net) -> "$url $net\n" }.let { "ways ${Tokens.sha256(pin + it).take(16)} $pin\n$it" }
    fun hash(text: String): String = text.substringBefore('\n').split(' ')[1]

    /** The address of this phone that [r] was sent to, as far as the phone knows it; null for this phone itself and public access. */
    fun calledAt(r: ApiServer.Req): String? = when {
        r.viaPublic -> null
        r.viaBuiltinTailnet -> Tailnet.status.value.ip
        r.net != null -> r.local
        else -> null
    }

    /** What only the holder of [key] can say about [nonce], and only for the address it was asked at: another device that passes the question on gets an answer that names the phone's address, not its own. */
    fun here(key: String, nonce: String, address: String): String = Tokens.sha256("$key\n$nonce\nhere\n$address\n$key")
}
