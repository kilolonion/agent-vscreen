package com.kilon.agentvscreen.host

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONObject
import com.kilon.agentvscreen.core.StateRevision

/**
 * Is this process really kept alive while it sits in the background?
 *
 * Not a Minis question: inside Minis the screen lived in the agent app itself, which the user keeps in front. Here the
 * agent is in front and we are always in the background, so everything depends on two things the system may refuse:
 *  - the foreground service (a background start of it can be rejected; then nothing keeps the process running);
 *  - the vendor's own background manager (MagicOS / EMUI / MIUI …) may still freeze us. A frozen process keeps its
 *    listening socket, so the kernel accepts the agent's connection and the request just hangs until the user opens
 *    the app — the "a command takes tens of seconds / only finishes when I switch to the app" symptom.
 *
 * Freezes are measured, not guessed: a 1 s ticker compares [SystemClock.uptimeMillis] gaps (uptime stops in deep
 * sleep, so a sleeping phone does not count; a frozen process with the CPU running does).
 *
 * 1.1.6: only freezes while the screen is on count against the setup ("screen-on freezes"). Vendor ROMs freeze even
 * allowed apps for a while after the screen goes off (screen-off power saving); nobody is driving the phone then, and
 * counting those made 系统后台管理 light up again every time the user came back to the app.
 *
 * 2.0.5: only freezes while the service keeps the process running as a foreground service count against the setup
 * ([countsAgainstSetup]). On demand the service sleeps between agent turns; the process is then an ordinary cached app,
 * and the system freezing it is expected and harmless (the helper wakes it for the next request). Counting those made
 * 「系统已冻结后台运行」 show for users who had allowed everything, and nothing could clear it. The warning also clears
 * when the fix grants every exemption ([markHandled]) and when no new screen-on freeze came for [FRESH_MS].
 */
object Liveness {
    @Volatile var foreground = false; private set
    @Volatile var foregroundError: String? = null; private set
    @Volatile var freezes = 0; private set
    @Volatile var lastFreezeAt = 0L; private set        // elapsedRealtime
    @Volatile var lastFreezeMs = 0L; private set
    @Volatile var longestFreezeMs = 0L; private set
    @Volatile var lastFreezeWall = 0L; private set     // currentTimeMillis
    /** 1.1.6: freezes while the screen stayed on (these hang a user's agent; screen-off ones do not count). */
    @Volatile var screenOnFreezes = 0; private set
    @Volatile var lastScreenOnFreezeWall = 0L; private set
    @Volatile var lastScreenOnFreezeMs = 0L; private set
    /** Screen-on freezes since the user last opened the background settings page (or since start). */
    @Volatile var screenOnFreezesSinceVisit = 0; private set
    /** The ticker already announced that the last screen-on freeze went stale (so the banner re-reads once). */
    @Volatile private var staleAnnounced = false
    @Volatile private var pm: android.os.PowerManager? = null
    @Volatile private var app: Context? = null
    fun init(ctx: Context) {
        app = ctx.applicationContext; pm = ctx.getSystemService(android.os.PowerManager::class.java)
        watchNetwork(ctx.applicationContext)
    }

    /**
     * 1.3.0: whether the system blocks this app's network while the process keeps running. A vendor background
     * manager can cut an app's network in the background instead of freezing it; the process then looks alive (no
     * freeze is measured) while the Tailscale node loses its relay. Android reports that block to the app itself
     * (onBlockedStatusChanged), so it is measured, not guessed.
     */
    @Volatile var netBlocked = false; private set
    @Volatile var netBlocks = 0; private set
    /** Blocks that began while the user was out of the app (what makes other devices lose the phone). */
    @Volatile var netBlocksAway = 0; private set
    @Volatile var lastNetBlockMs = 0L; private set
    @Volatile private var netBlockedAt = 0L
    @Volatile private var netWatching = false

    private fun watchNetwork(ctx: Context) {
        if (netWatching) return
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        netWatching = quiet("Liveness:net") {
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onBlockedStatusChanged(network: android.net.Network, blocked: Boolean) {
                    if (blocked == netBlocked) return
                    netBlocked = blocked
                    val away = AppFront.awayMs()
                    if (blocked) {
                        netBlocks++; if (away > 0) netBlocksAway++
                        netBlockedAt = SystemClock.elapsedRealtime()
                        AppLogger.warning("Liveness", "the system blocked this app's network (" +
                            (if (away > 0) "app in background ${away / 1000}s" else "app in front") + ", screen " + (if (interactive()) "on" else "off") + ")")
                    } else {
                        lastNetBlockMs = SystemClock.elapsedRealtime() - netBlockedAt
                        AppLogger.info("Liveness", "network unblocked after ${lastNetBlockMs / 1000}s")
                    }
                }
            })
            true
        } == true
    }

    private fun interactive(): Boolean = runCatching { pm?.isInteractive }.getOrNull() ?: true
    private var tickerHandle: com.kilon.agentvscreen.core.LoopWatchdog.Handle? = null

    private val changes = StateRevision()
    internal val revision = changes.changes

    @Synchronized fun foregroundOk() {
        if (foreground && foregroundError == null) return
        foreground = true; foregroundError = null
        changes.changed()
    }
    @Synchronized fun foregroundFailed(why: String) {
        if (foreground || foregroundError != why) {
            foreground = false; foregroundError = why
            changes.changed()
        }
        AppLogger.warning("Liveness", "not a foreground service: $why")
    }
    @Synchronized fun serviceGone() {
        if (!foreground) return
        foreground = false
        changes.changed()
    }

    @Synchronized fun start() {
        if (tickerHandle?.alive == true) return
        tickerHandle = com.kilon.agentvscreen.core.LoopWatchdog.process.startLoop(
            name = "vscreen-liveness",
            critical = true,
            priority = Thread.MAX_PRIORITY,
        ) { ctx ->
            var last = SystemClock.uptimeMillis()
            var wasOn = interactive()
            var wasKept = kept()
            var tick = 0
            while (ctx.active) {
                Thread.sleep(1_000)
                ctx.beat()
                if (tick++ % 30 == 0) quiet("Liveness:ways") { Ways.note() }
                quiet("Liveness:finder") { app?.let(LanFinder::tick) }
                val now = SystemClock.uptimeMillis()
                val gap = now - last - 1_000
                last = now
                val on = interactive()
                val isKept = kept()
                if (gap >= 3_000) {
                    freezes++; lastFreezeMs = gap; lastFreezeAt = SystemClock.elapsedRealtime(); lastFreezeWall = System.currentTimeMillis()
                    if (gap > longestFreezeMs) longestFreezeMs = gap
                    // On before and after the gap: the user was using the phone while we were frozen.
                    val screenOn = wasOn && on
                    val counts = countsAgainstSetup(wasOn, on, wasKept, isKept)
                    if (counts) noteScreenOnFreeze(gap, lastFreezeWall)
                    val why = when {
                        !screenOn -> "screen off: ignored for setup"
                        !counts -> "screen on, service asleep or not foreground: ignored for setup"
                        else -> "screen on"
                    }
                    AppLogger.warning("Liveness", "process was frozen for ${gap / 1000}s ($why, " +
                        (if (AppFront.visible) "app in front" else "app in background") + ")")
                }
                wasOn = on; wasKept = isKept
                announceStale(System.currentTimeMillis())
            }
        }
    }

    /** The service is up and runs as a foreground service: the process is meant to keep running. */
    private fun kept(): Boolean = HostService.isAlive && foreground

    /**
     * 2.0.5: whether a measured freeze says the background setting is wrong. Only when the screen stayed on and the
     * service kept the process running as a foreground service on both sides of the gap: a sleeping service (on demand)
     * or a failed foreground start (its own warning, not_foreground_service) leaves an ordinary background process
     * that the system is allowed to freeze.
     */
    internal fun countsAgainstSetup(screenOnBefore: Boolean, screenOnAfter: Boolean, keptBefore: Boolean, keptAfter: Boolean): Boolean =
        screenOnBefore && screenOnAfter && keptBefore && keptAfter

    /**
     * 2.0.5: a screen-on freeze older than this no longer holds the warning up by itself. A vendor manager that still
     * freezes the app does it again within minutes of the user leaving it, which brings the warning straight back.
     */
    internal const val FRESH_MS = 30 * 60_000L

    @Synchronized internal fun noteScreenOnFreeze(gap: Long, wallAt: Long) {
        screenOnFreezes++; screenOnFreezesSinceVisit++; lastScreenOnFreezeMs = gap; lastScreenOnFreezeWall = wallAt
        staleAnnounced = false
        changes.changed()
    }

    /** Once the last screen-on freeze goes stale, tell readers once, so the banner drops it without a restart. */
    private fun announceStale(nowWall: Long) {
        if (staleAnnounced || screenOnFreezes == 0 || nowWall - lastScreenOnFreezeWall < FRESH_MS) return
        synchronized(this) {
            if (staleAnnounced) return
            staleAnnounced = true
            changes.changed()
        }
    }

    private fun visitedAt(): Long = app?.let { prefs(it).getLong("vendor_bg_visited", 0L) } ?: 0L

    /**
     * The one answer to "is the background setting still a problem?", shared by the home banner, the setup item, the
     * notification and the agent's degraded list: a screen-on freeze measured after the user last went to the
     * background settings page. Going there clears it at once; only a new screen-on freeze brings it back.
     * (1.1.7 fix: the banner used a separate 10-minute window and so stayed up after the user had fixed the setting,
     * while the setup item already showed it done.)
     */
    fun frozenUnresolved(): Boolean =
        unresolved(screenOnFreezes, lastScreenOnFreezeWall, visitedAt(), System.currentTimeMillis())

    /** [frozenUnresolved] as a plain rule: a counted freeze, after the last time it was handled, and still fresh. */
    internal fun unresolved(count: Int, lastFreezeWall: Long, handledAt: Long, nowWall: Long): Boolean =
        count > 0 && lastFreezeWall > handledAt && nowWall - lastFreezeWall < FRESH_MS

    /** What the user should know, or null when all is well. */
    fun problem(): String? = when {
        !HostService.isAlive -> null
        !foreground -> run { val why = foregroundError ?: tr(S.liveness_unknown_reason); tr(S.liveness_the_service_could_not_become, why) }
        frozenUnresolved() -> tr(S.liveness_with_the_screen_on_the, screenOnFreezesSinceVisit, lastScreenOnFreezeMs / 1000) +
            tr(S.liveness_set_agent_vscreen_to_allow)
        else -> null
    }

    /** 2.0.0-beta2: Gate status JSON when Gate is active and the privileged service is connected, else null. */
    fun gateJson(): JSONObject? {
        if (HostService.server?.usingGate != true) return null
        val raw = com.kilon.agentvscreen.core.VScreenRemoteDisplay.gateStatusIfConnected() ?: return null
        return runCatching { JSONObject(raw).takeIf { it.optInt("port", 0) > 0 } }.getOrNull()
    }

    /**
     * 2.0.4 (issue #100): [json] in words, only what is unusual, for the feedback summary. The JSON listed every
     * healthy watchdog with a raw timestamp, which told the reader nothing.
     */
    fun brief(includeOcr: Boolean = true): String {
        val now = SystemClock.elapsedRealtime()
        val parts = ArrayList<String>()
        parts += if (foreground) "foreground service ok" else "NOT a foreground service (${foregroundError ?: "unknown"})"
        if (freezes > 0) parts += "frozen by the system $freezes× (last ${lastFreezeMs / 1000} s, ${(now - lastFreezeAt) / 60_000} min ago; longest ${longestFreezeMs / 1000} s" +
            (if (screenOnFreezes > 0) "; $screenOnFreezes with the screen on" else "") + (if (frozenUnresolved()) "; background setting not fixed" else "") + ")"
        if (netBlocks > 0) parts += "network blocked $netBlocks× ($netBlocksAway in background)" + if (netBlocked) ", blocked now" else ""
        ExitInfo.last?.let { parts += "previous exit: $it" }
        val deaths = com.kilon.agentvscreen.core.ThreadGuard.deaths
        if (deaths > 0) parts += "background thread deaths $deaths (last: ${com.kilon.agentvscreen.core.ThreadGuard.last})"
        val bad = com.kilon.agentvscreen.core.LoopWatchdog.process.unhealthyCriticalNames()
        if (bad.isNotEmpty()) parts += "unhealthy loops: " + bad.joinToString(", ")
        if (includeOcr) com.kilon.agentvscreen.core.VScreenOcr.selfTestStatusJson(app)
            .takeIf { it.optString("state") !in setOf("done", "idle", "running", "pending", "") }?.let { parts += "ocr self-test: $it" }
        return parts.joinToString("\n")
    }

    fun json(includeOcr: Boolean = true): JSONObject = JSONObject()
        .put("foreground_service", foreground)
        .put("foreground_error", foregroundError ?: JSONObject.NULL)
        .put("frozen_count", freezes)
        .put("last_frozen_s", if (freezes > 0) lastFreezeMs / 1000 else JSONObject.NULL)
        .put("last_frozen_ago_s", if (freezes > 0) (SystemClock.elapsedRealtime() - lastFreezeAt) / 1000 else JSONObject.NULL)
        .put("longest_frozen_s", if (freezes > 0) longestFreezeMs / 1000 else JSONObject.NULL)
        .put("frozen_screen_on_count", screenOnFreezes)
        .put("frozen_unresolved", frozenUnresolved())
        .put("keep_alive_window", Presence.up)
        .put("network_blocked", netBlocked)
        .put("network_blocked_count", netBlocks)
        .put("network_blocked_in_background", netBlocksAway)
        .put("last_network_block_s", if (netBlocks > 0) lastNetBlockMs / 1000 else JSONObject.NULL)
        .put("pid", android.os.Process.myPid())
        .put("previous_exit", ExitInfo.last ?: JSONObject.NULL)
        .put("background_thread_deaths", com.kilon.agentvscreen.core.ThreadGuard.deaths)
        .put("last_background_thread_death", com.kilon.agentvscreen.core.ThreadGuard.last ?: JSONObject.NULL)
        .put("swallowed_total", Swallowed.totalCount())
        .put("watchdogs", com.kilon.agentvscreen.core.LoopWatchdog.process.jsonArray())
        .put("gate", gateJson() ?: JSONObject.NULL)
        .also { if (includeOcr) it.put("ocr_selftest", com.kilon.agentvscreen.core.VScreenOcr.selfTestStatusJson(app)) }

    /**
     * Open the vendor page where an app is allowed to keep running in the background (launch manager / autostart);
     * fall back to the app's own settings page. Returns what was opened.
     */
    private val PAGES get() = listOf(
            tr(S.liveness_honor_app_launch) to ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            tr(S.liveness_huawei_app_launch) to ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            tr(S.liveness_xiaomi_autostart) to ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            tr(S.liveness_oppo_auto_launch) to ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            tr(S.liveness_vivo_high_background_power_use) to ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
        )

    /** This phone's own background manager page (Honor / Huawei / Xiaomi / OPPO / vivo …), or null on stock Android. */
    fun vendorPage(ctx: Context): String? = PAGES.firstOrNull { (_, cn) ->
        runCatching { ctx.packageManager.getActivityInfo(cn, 0); true }.getOrDefault(false)
    }?.first

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("agent_vscreen", Context.MODE_PRIVATE)

    /**
     * The vendor page cannot be read back, so the setup item counts as done once the user went there — and stops
     * counting as soon as a freeze is measured after that (the setting did not take, or was reset).
     */
    fun vendorSetupDone(ctx: Context): Boolean {
        if (app == null) init(ctx)
        return visitedAt() > 0L && !frozenUnresolved()
    }

    /**
     * 2.0.5: the frozen warning was dealt with (the user went to the background settings, or the fix granted every
     * exemption): it clears now, and only a new screen-on freeze brings it back. Before, only opening the settings page
     * from the app cleared it, so the home card's own fix button left it up until the app restarted.
     */
    fun markHandled(ctx: Context) {
        synchronized(this) {
            if (prefs(ctx).edit().putLong("vendor_bg_visited", System.currentTimeMillis()).commit()) {
                screenOnFreezesSinceVisit = 0
                changes.changed()
            }
        }
    }

    fun openBackgroundSettings(ctx: Context): String {
        markHandled(ctx)
        Tailnet.resetSilences()
        for ((label, cn) in PAGES) {
            val i = Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(i) }.isSuccess) return label
        }
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return tr(S.liveness_app_info_under_battery_choose)
    }
}
