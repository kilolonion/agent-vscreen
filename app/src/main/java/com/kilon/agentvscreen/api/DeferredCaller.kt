package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.host.Tailnet

/** Origin of an authenticated, deferred command. No socket, bearer, signing key or original HTTP body survives. */
internal class DeferredCaller(r: ApiServer.Req) {
    private val id = requireNotNull(r.auth).token.id
    private val keyDigest = Tokens.sha256(requireNotNull(r.auth).token.key)
    private val scopeCeiling = requireNotNull(r.auth).token.scopes
    private val signed = r.auth?.signed == true
    private val public = r.viaPublic
    private val client = r.publicClientId
    private val grant = r.publicGrantId
    private val scope = r.publicScope
    private val peer = r.peer
    private val net = r.net
    private val tailnetDigest = if (r.viaBuiltinTailnet) Tokens.sha256(Tailnet.secret) else null
    private val peerLabel = r.peerName
    private val source = r.headers["x-avs-public-src"]?.take(64)
    private val accessDigest = if (public) r.headers["authorization"]?.trim()
        ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()?.let(Tokens::sha256) else null

    fun liveToken(): Tokens.Token? {
        val t = Tokens.byId(id) ?: return null
        if (public != t.publicOnly || !scopeCeiling.containsAll(t.scopes) || keyDigest != Tokens.sha256(t.key)) return null
        if (tailnetDigest != null && tailnetDigest != Tokens.sha256(Tailnet.secret)) return null
        if (public && (accessDigest == null || !PublicOAuth.permitsDeferred(accessDigest, t, client, grant, scope))) return null
        return t
    }

    fun request(): ApiServer.Req? {
        val t = liveToken() ?: return null
        val headers = buildMap {
            if (source != null) put("x-avs-public-src", source)
            if (tailnetDigest != null) {
                put("x-vscreen-tailnet", Tailnet.secret)
                peerLabel?.let { put("x-vscreen-peer", it) }
            }
        }
        return ApiServer.Req("POST", "/mcp", emptyMap(), headers, ByteArray(0)).also {
            it.peer = peer; it.net = net; it.viaPublic = public; it.publicClientId = client; it.publicGrantId = grant; it.publicScope = scope
            it.auth = ApiServer.Auth(t, signed, null)
            it.deferredCaller = this
        }
    }
}
