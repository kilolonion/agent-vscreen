package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.host.AppLogger

/**
 * Probes whether a virtual display can receive injected input events while the phone's main screen is off.
 *
 * Some Android systems keep an `OWN_DISPLAY_GROUP` virtual display in `Display.STATE_ON` while still marking it
 * non-interactive in InputDispatcher when the main screen turns off, silently stripping `POLICY_FLAG_INTERACTIVE`
 * and `POLICY_FLAG_PASS_TO_USER` from injected touch events. Separating "display powered" from "input reachable"
 * lets the action router switch to accessibility node actions or report `INPUT_BLOCKED_SCREEN_OFF` instead of
 * failing blindly with `STEP_MISSED`.
 *
 * 2.0.2-beta3 (#48, HyperOS 3.0): reachability is decided from evidence, strongest first. Only InputDispatcher's own
 * list in `dumpsys input` can say "reachable" up front. The per-display power-group answer (`isInteractive`) can only
 * say "blocked": a ROM may keep the group awake and still drop every injected touch, so a `true` there is "unknown".
 * What actually happened to our own input fills the gap: a final event the system reports as dropped, or a touch after
 * which the picture did not change at all, marks the display blocked; a touch the app visibly reacted to marks it
 * reachable. What the picture showed is tested again after [OBSERVED_OK_MS]; a reported drop holds until the phone
 * screen comes back on.
 *
 * What was learned decides where the NEXT input goes ([InputRoute]). It is never a reason to send one again: a touch that
 * showed nothing may still have acted. Keys are kept apart from touches: a system that takes touches may need seconds for
 * every key ([keysSlow]).
 */
internal object InputReach {
    private const val TAG = "InputReach"

    enum class Reach(val key: String) {
        OK("ok"),
        BLOCKED("blocked"),
        UNKNOWN("unknown"),
    }

    data class ProbeResult(val reach: Reach, val via: String)

    private data class CacheKey(val displayId: Int, val screenOff: Boolean)
    private data class CachedProbe(val result: ProbeResult, val atMs: Long)
    private const val DISPATCHER_CACHE_MS = 1_000L
    private const val DUMPSYS_TIMEOUT_MS = 4_000L

    /** What our own input showed on a display while the phone screen was off. */
    private data class Observed(val reached: Boolean, val atMs: Long, val via: String)

    /**
     * What the picture showed (a touch that visibly reached the app, or one after which nothing changed) holds this
     * long, then the next touch tests again: a tap on a dead spot also changes nothing. A drop the system itself
     * reported holds until the phone screen comes on.
     */
    internal const val OBSERVED_OK_MS = 60_000L

    /** How long keys count as slow before one is tried again. */
    private const val SLOW_KEYS_MS = 10 * 60_000L

    private val observed = HashMap<Int, Observed>()
    /** When a key last took seconds on a display. */
    private val slowKeys = HashMap<Int, Long>()
    @Volatile internal var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    private val cache = HashMap<CacheKey, CachedProbe>()
    @Volatile private var last: ProbeResult = ProbeResult(Reach.OK, "n/a")

    // ICU-safe regex (no bare `{` or `}`): matches lines reporting non-interactive display sets in `dumpsys input`.
    private val NON_INTERACTIVE_LINE_RE =
        Regex("(?i)(?:display\\s+not\\s+interactive|non[-\\s]?interactive\\s+displays?)\\s*[:=]\\s*(.*)")
    private val NON_EMPTY_NONE_RE = Regex("(?i)^(?:none|<none>|empty|null)$")
    private val INT_RE = Regex("^\\d+$")

    /**
     * Pure parser for `dumpsys input` non-interactive display listings, e.g.:
     *  - `Display not interactive: {0, 37}` -> `setOf(0, 37)`
     *  - `Display not interactive: {}` / `none` -> `emptySet()`
     *  - missing line or unrecognized value format -> `null` (caller maps to [Reach.UNKNOWN])
     */
    internal fun parseNonInteractive(dump: String): Set<Int>? {
        for (rawLine in dump.lineSequence()) {
            val m = NON_INTERACTIVE_LINE_RE.find(rawLine) ?: continue
            val rhs = m.groupValues[1].trim()
            if (rhs.isEmpty()) return null
            if (NON_EMPTY_NONE_RE.matches(rhs)) return emptySet()
            val stripped = when {
                rhs.startsWith("{") && rhs.endsWith("}") -> rhs.substring(1, rhs.length - 1).trim()
                rhs.startsWith("[") && rhs.endsWith("]") -> rhs.substring(1, rhs.length - 1).trim()
                rhs.contains('{') || rhs.contains('}') || rhs.contains('[') || rhs.contains(']') -> return null
                else -> rhs
            }
            if (stripped.isEmpty() || NON_EMPTY_NONE_RE.matches(stripped)) return emptySet()
            val parts = stripped.split(',', ' ', '\t').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) return emptySet()
            val out = LinkedHashSet<Int>(parts.size)
            for (p in parts) {
                if (!INT_RE.matches(p)) return null
                val id = p.toIntOrNull() ?: return null
                out += id
            }
            return out
        }
        return null
    }

    @Volatile internal var interactiveProbe: (Int) -> Boolean? = { id ->
        VScreenRemoteDisplay.isDisplayInteractive(id)
    }
    @Volatile internal var dumpsysRunner: (Long) -> com.kilon.agentvscreen.host.ShizukuManager.ProcessResult? = { timeoutMs ->
        VScreenShell.run(arrayOf("dumpsys", "input"), timeoutMs)
    }

    /** Whether touches reach [displayId]. With the phone in use they do; with its lock screen lit they do unless one was seen not to. */
    fun probe(displayId: Int, force: Boolean = false): Reach = probeResult(displayId, force).reach

    /** Full probe result including the source mechanism (`isInteractive`, `dumpsys`, or `n/a`). */
    fun probeResult(displayId: Int, force: Boolean = false): ProbeResult {
        if (!VScreenAwake.screenOff) {
            val seen = observedFor(displayId)?.takeIf { !it.reached && VScreenAwake.phoneLocked() }
            return (seen?.let { ProbeResult(Reach.BLOCKED, it.via) } ?: ProbeResult(Reach.OK, "n/a")).also { last = it }
        }
        val key = CacheKey(displayId, true)
        if (!force) {
            val cached = synchronized(cache) {
                val hit = cache[key]
                when {
                    hit == null -> null
                    // Respect OBSERVED_OK_MS even on cached screen-reaction probes (without requiring force=true).
                    hit.result.via == "screen" && observedForLocked(displayId) == null -> { cache.remove(key); null }
                    // A virtual power group can fall asleep again with no main-screen broadcast.
                    hit.result.via == "dumpsys" && clock() - hit.atMs >= DISPATCHER_CACHE_MS -> null
                    else -> hit.result
                }
            }
            if (cached != null) return cached
        }
        return probeDirect(displayId)
    }

    /**
     * Directly probe whether [displayId] is interactive right now, bypassing the main-screen-on shortcut.
     * During a targeted wake, [dispatcherTimeoutMs] budgets the dump and requires fresh InputDispatcher evidence.
     */
    fun probeDirect(displayId: Int, dispatcherTimeoutMs: Long? = null): ProbeResult {
        val computed = probeScreenOff(displayId, dispatcherTimeoutMs)
        val key = CacheKey(displayId, VScreenAwake.screenOff)
        synchronized(cache) {
            cache[key] = CachedProbe(computed, clock())
            last = computed
        }
        AppLogger.info(TAG, "display=$displayId reach=${computed.reach.key} via=${computed.via}")
        return computed
    }

    /**
     * The question is whether InputDispatcher will deliver an injected event to [displayId], so its own view is asked
     * first: `dumpsys input` lists the displays it treats as non-interactive. The hidden PowerManager / IPowerManager
     * per-display call answers a different question (is the display's power group awake): a ROM can keep an
     * OWN_DISPLAY_GROUP display awake while InputDispatcher still drops its input (issue #60), so that call is only a
     * fallback when the dump has no readable line.
     */
    private fun probeScreenOff(displayId: Int, dispatcherTimeoutMs: Long?): ProbeResult {
        val dump = runCatching { dumpsysRunner(dispatcherTimeoutMs ?: DUMPSYS_TIMEOUT_MS) }.getOrNull()
        if (dump != null && dump.exitCode == 0) {
            val nonInteractive = parseNonInteractive(dump.stdout)
            if (nonInteractive != null) {
                // The window check only gates the short wait after a targeted wake; elsewhere a transition with no
                // touchable window yet must not read as "blocked" and refuse a coordinate gesture.
                val blocked = displayId in nonInteractive ||
                    (dispatcherTimeoutMs != null && hasTouchableWindow(dump.stdout, displayId) == false)
                return ProbeResult(if (blocked) Reach.BLOCKED else Reach.OK, "dumpsys")
            }
        }
        if (dispatcherTimeoutMs != null) return ProbeResult(Reach.UNKNOWN, "dumpsys")
        // 2.0.2-beta3 (#48): the power group asleep means input cannot get through; awake proves nothing.
        val interactive = runCatching { interactiveProbe(displayId) }.getOrNull()
        if (interactive == false) return ProbeResult(Reach.BLOCKED, "isInteractive")
        observedFor(displayId)?.let { o -> return ProbeResult(if (o.reached) Reach.OK else Reach.BLOCKED, o.via) }
        return ProbeResult(Reach.UNKNOWN, if (interactive == true) "isInteractive" else if (dump != null && dump.exitCode == 0) "dumpsys" else "n/a")
    }

    /** A display may become interactive before WindowManager restores its touchable windows. */
    private fun hasTouchableWindow(dump: String, displayId: Int): Boolean? {
        val displayField = ", displayId=$displayId, inputConfig="
        val regionField = ", touchableRegion="
        var sawWindow = false
        for (line in dump.lineSequence()) {
            val configStart = line.indexOf(displayField)
            if (configStart < 0 || regionField !in line) continue
            sawWindow = true
            if (line.substringAfter(regionField).startsWith("<empty>")) continue
            val config = line.substring(configStart + displayField.length).substringBefore(',')
            if (config.split('|').none { it.substringBefore('(').trim() in nonTouchableFlags }) return true
        }
        return if (sawWindow) false else null // Older or vendor-specific dumps may omit these fields.
    }

    private val nonTouchableFlags = setOf("NOT_VISIBLE", "NOT_TOUCHABLE", "NO_INPUT_CHANNEL", "DROP_INPUT")

    private fun observedForLocked(displayId: Int): Observed? {
        val o = observed[displayId] ?: return null
        if ((o.reached || o.via != "injection") && clock() - o.atMs > OBSERVED_OK_MS) { observed.remove(displayId); return null }
        return o
    }

    private fun observedFor(displayId: Int): Observed? = synchronized(cache) { observedForLocked(displayId) }

    /**
     * What our own touch on [displayId] showed while the phone was locked or dark: [reached] = the app visibly reacted,
     * false = the system dropped it or nothing at all changed. With the phone unlocked touches get through, and one that
     * showed nothing merely hit nothing.
     */
    fun noteObserved(displayId: Int, reached: Boolean, via: String) {
        if (!VScreenAwake.phoneLocked()) return
        synchronized(cache) {
            observed[displayId] = Observed(reached, clock(), via)
            cache.keys.removeAll { it.displayId == displayId }
        }
        AppLogger.info(TAG, "display=$displayId observed ${if (reached) "reached" else "dropped"} via=$via")
    }

    /** The one place the screen service's report on an input is learned from. */
    fun noteReport(displayId: Int, r: InputReport, touch: Boolean) {
        if (touch) { if (r.dropped) noteObserved(displayId, false, "injection"); return }
        if (r.sent == 0) return
        val slow = r.slowMs >= KeyRun.STALL_MS
        val was = synchronized(cache) { if (slow) slowKeys.put(displayId, clock()) else slowKeys.remove(displayId) }
        if (slow && was == null) AppLogger.warning(TAG, "display=$displayId keys take ${r.slowMs} ms each")
    }

    /**
     * Whether a key takes seconds on [displayId]. Before it queues a key for a display other than the one with the system's
     * focus, Android waits for every running animation to end, up to 5 s, for each press and each release (AOSP 14 to 16:
     * `interceptKeyBeforeQueueing` → `syncInputTransactions(true)`). On some systems one is always running while the phone
     * is locked. Touches and accessibility actions do not go that way.
     */
    fun keysSlow(displayId: Int): Boolean {
        val at = synchronized(cache) { slowKeys[displayId] } ?: return false
        if (clock() - at <= SLOW_KEYS_MS && VScreenAwake.phoneLocked()) return true
        synchronized(cache) { slowKeys.remove(displayId) }
        return false
    }

    /**
     * Clear positive `"ok (via screen)"` observations for [displayId] when launching another app on the same display,
     * so an earlier app's touch success does not mask a newly launched app's dropped touches.
     * Proven `BLOCKED` observations (both `"screen"` and `"injection"`) are preserved until expiry or screen-on.
     */
    fun forgetScreenOk(displayId: Int) = synchronized(cache) {
        val o = observed[displayId]
        if (o != null && o.via == "screen" && o.reached) {
            observed.remove(displayId)
            cache.keys.removeAll { it.displayId == displayId }
        }
    }

    /** The phone screen came on: what was learned while it was off no longer holds. */
    fun forgetObserved() = synchronized(cache) {
        observed.clear()
        cache.clear()
    }

    /** Invalidate cached results for [displayId], or all displays when null. */
    fun invalidate(displayId: Int? = null) = synchronized(cache) {
        if (displayId == null) cache.clear() else cache.keys.removeAll { it.displayId == displayId }
    }

    /** True when the latest probe reported [Reach.BLOCKED] (for UI recommendation hints). */
    fun lastBlocked(): Boolean = last.reach == Reach.BLOCKED

    /** Concise diagnostic line for `vscreen diag`. */
    fun diagSummary(displayId: Int?): String {
        val r = when {
            !VScreenAwake.screenOff -> displayId?.let { probeResult(it) } ?: ProbeResult(Reach.OK, "n/a")
            displayId != null -> synchronized(cache) { cache[CacheKey(displayId, true)]?.result } ?: last
            else -> last
        }
        return "${r.reach.key} (via ${r.via})" + if (displayId != null && keysSlow(displayId)) ", keys slow" else ""
    }

    /** Test-only injection hook to set a cached screen-off result without running shell/Binder. */
    internal fun seedForTest(displayId: Int, screenOff: Boolean, result: ProbeResult) = synchronized(cache) {
        cache[CacheKey(displayId, screenOff)] = CachedProbe(result, clock())
        last = result
    }

    internal fun resetForTest() {
        invalidate()
        synchronized(cache) {
            observed.clear()
            slowKeys.clear()
        }
        clock = { android.os.SystemClock.elapsedRealtime() }
        last = ProbeResult(Reach.OK, "n/a")
        interactiveProbe = { id -> VScreenRemoteDisplay.isDisplayInteractive(id) }
        dumpsysRunner = { timeoutMs -> VScreenShell.run(arrayOf("dumpsys", "input"), timeoutMs) }
    }
}
