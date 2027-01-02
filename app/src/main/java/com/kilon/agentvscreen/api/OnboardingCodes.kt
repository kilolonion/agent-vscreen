package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.core.Clock
import java.security.SecureRandom

/**
 * Short-lived, single-use onboarding codes (`avc_...`) for local and Tailscale agents (P1-2).
 *
 * Keeps permanent `avs_...` tokens out of chat logs, shell command histories, and `/proc/<pid>/cmdline`:
 * the user shares a 10-minute code, and the agent exchanges it once via `POST /v2/pair/exchange`
 * (mounted ONLY on [ApiServer], never on [PublicServer]) to receive and persist its permanent token locally.
 *
 * Security invariants:
 * - Stored strictly in memory (never written to disk); process restart invalidates pending codes.
 * - Only SHA-256 hashes of codes are retained in memory (no plaintext map).
 * - Single-use atomic removal on [consume]; expired or replayed codes are rejected.
 * - Bounded to [MAX_ACTIVE] concurrent codes (FIFO eviction) and 1 code per [tokenId].
 */
object OnboardingCodes {
    const val PREFIX = "avc_"
    const val TTL_MS = 10 * 60_000L
    const val MAX_ACTIVE = 16
    private const val RANDOM_LEN = 24
    private const val ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private data class Entry(
        val tokenId: String,
        val expiresMonoAt: Long,
        val expiresAt: Long,
        /** Made from the code and kept in its place; not derivable from the hash it is found by. */
        val sealKey: String,
    )

    private val rng = SecureRandom()
    private val active = LinkedHashMap<String, Entry>()

    @Volatile internal var clock: () -> Long = Clock::monoMs

    /** True when [raw] matches the `avc_<alphanumeric>` onboarding code shape. */
    fun looksLikeCode(raw: String?): Boolean {
        val t = raw?.trim() ?: return false
        if (!t.startsWith(PREFIX)) return false
        val body = t.removePrefix(PREFIX)
        return body.length in 16..64 && body.all { it.isLetterOrDigit() }
    }

    /** Issue a fresh 10-minute single-use code for [tokenId], replacing any earlier active code for that token. */
    @Synchronized
    fun issue(tokenId: String): String {
        val now = clock()
        pruneExpiredLocked(now)
        active.entries.removeAll { it.value.tokenId == tokenId }
        while (active.size >= MAX_ACTIVE) {
            val oldest = active.entries.iterator().next().key
            active.remove(oldest)
        }
        val raw = PREFIX + randomBody()
        val hash = Tokens.sha256(raw)
        active[hash] = Entry(tokenId = tokenId, expiresMonoAt = now + TTL_MS, expiresAt = Clock.wallMs() + TTL_MS, sealKey = Tokens.sha256("$raw\nseal"))
        return raw
    }

    /**
     * Atomically validate and consume [rawCode]. Returns the bound `tokenId` on success,
     * or `null` if malformed, unknown, expired, or already redeemed.
     */
    @Synchronized
    fun consume(rawCode: String?): String? = rawCode?.trim()?.takeIf(::looksLikeCode)?.let { take(Tokens.sha256(it))?.tokenId }

    /**
     * Redeem the code whose hash is [id], for a network where others can read along: neither the code nor the token is
     * sent. [seal] answers with the token so that only the holder of the code can read it. Null as for [consume].
     */
    @Synchronized
    internal fun consumeHashed(id: String): Redeemed? = id.lowercase().takeIf { it.length == 64 }?.let(::take)?.let { Redeemed(it.tokenId, it.sealKey) }
    internal class Redeemed(val tokenId: String, private val key: String) {
        /** [token] xor sha256hex(K \n nonce \n 0), sha256hex(K \n nonce \n 1)… as bytes, in hex; K = sha256hex(code \n "seal"). */
        fun seal(token: String, nonce: String): String {
            val b = token.toByteArray(Charsets.US_ASCII)
            val pad = (0..b.size / 32).joinToString("") { Tokens.sha256("$key\n$nonce\n$it") }
            return b.indices.joinToString("") { "%02x".format((b[it].toInt() and 0xff) xor pad.substring(it * 2, it * 2 + 2).toInt(16)) }
        }
        /** Shows that the answer is this phone's and was not changed on the way. */
        fun proof(token: String, nonce: String): String = Tokens.sha256("$key\n$nonce\n$token\n$key")
    }

    private fun take(wantHash: String): Entry? {
        val now = clock()
        pruneExpiredLocked(now)
        var matchedKey: String? = null
        for (k in active.keys) {
            if (ApiServer.constTimeEq(k, wantHash)) {
                matchedKey = k
            }
        }
        val key = matchedKey ?: return null
        val entry = active.remove(key) ?: return null
        return entry.takeIf { it.expiresMonoAt > now }
    }

    /** Revoke any active onboarding code for [tokenId]. */
    @Synchronized
    fun revokeForToken(tokenId: String) {
        active.entries.removeAll { it.value.tokenId == tokenId }
    }

    /** Whether [tokenId] currently has an unexpired onboarding code. */
    @Synchronized
    fun hasActive(tokenId: String): Boolean {
        pruneExpiredLocked(clock())
        return active.values.any { it.tokenId == tokenId }
    }

    /** Expiration timestamp (epoch ms) of the active onboarding code for [tokenId], if any. */
    @Synchronized
    fun expiresAt(tokenId: String): Long? {
        pruneExpiredLocked(clock())
        return active.values.firstOrNull { it.tokenId == tokenId }?.expiresAt
    }

    @Synchronized
    internal fun activeCount(): Int {
        pruneExpiredLocked(clock())
        return active.size
    }

    @Synchronized
    internal fun resetForTests() {
        active.clear()
        clock = Clock::monoMs
    }

    private fun pruneExpiredLocked(now: Long) {
        active.entries.removeAll { it.value.expiresMonoAt <= now }
    }

    private fun randomBody(): String =
        (1..RANDOM_LEN).map { ALPHABET[rng.nextInt(ALPHABET.length)] }.joinToString("")
}
