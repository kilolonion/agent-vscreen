package com.kilon.agentvscreen.host

import android.content.Context
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.Net
import com.kilon.agentvscreen.tr

/** What the user calls it. */
internal val Net.label: String get() = if (this == Net.LAN) tr(S.reach_local_network) else title

/**
 * 2.0.4 (rainbow: "三个开启级别尤其是按需开启的设计不够闭环，例如到底能不能开启公网，什么时候能开启"): the one rule for
 * when each way in is online, under each service level. Every page, the notification and the diagnostics read it here
 * instead of deciding again.
 *
 * Two kinds of way in:
 *  - [Kind.WAKES]: something small stays listening while the service sleeps and wakes it on a request (this phone's
 *    loopback port: Gate, or the app's own server, or the CLI's wake broadcast).
 *  - [Kind.FOLLOWS_SERVICE]: lives inside the service (the built-in Tailscale node, the public tunnels and their
 *    server). While the service sleeps nothing of it listens, so nobody on another device can wake the phone.
 *
 * The levels:
 *  - Always running: every way that is open is online.
 *  - On demand: ways that wake are online; ways that follow the service are online while the service runs (a local
 *    command, a booked window, a watch or task, the user on a connection page) and never keep it running by themselves.
 *    To have them online at set times, book a window.
 *  - Off: nothing is online.
 *
 * A way's switch means "open" (allowed), not "running": changing the level never changes it.
 */
object Reach {
    /** [net]: the network this phone itself listens in for it. */
    internal enum class Way(val kind: Kind, val net: Net? = null) {
        LOCAL(Kind.WAKES),
        TAILSCALE_APP(Kind.FOLLOWS_SERVICE, Net.TAILSCALE),
        EASYTIER(Kind.FOLLOWS_SERVICE, Net.EASYTIER),
        LAN(Kind.FOLLOWS_SERVICE, Net.LAN),
        TAILSCALE_BUILTIN(Kind.FOLLOWS_SERVICE),
        PUBLIC(Kind.FOLLOWS_SERVICE),
    }

    enum class Kind { WAKES, FOLLOWS_SERVICE }

    /** ONLINE: should answer now. STANDBY: open, online once the service runs. CLOSED: not opened. OFF: service off. */
    enum class State { ONLINE, STANDBY, CLOSED, OFF }

    internal fun state(
        level: ServiceControl.State,
        way: Way,
        open: Boolean,
        serviceAlive: Boolean,
        wakesOnDemand: Boolean = (way.kind == Kind.WAKES),
    ): State = when {
        level == ServiceControl.State.BLOCKED -> State.OFF
        !open -> State.CLOSED
        wakesOnDemand -> State.ONLINE
        serviceAlive -> State.ONLINE
        else -> State.STANDBY
    }

    internal fun wakesOnDemand(ctx: Context, way: Way): Boolean = when (way) {
        Way.LOCAL -> true
        Way.TAILSCALE_APP -> Privileged.isReady() && CloseBehavior.onDemandSystemTailnetAllowed(ctx)
        Way.EASYTIER, Way.LAN -> Privileged.isReady()
        Way.TAILSCALE_BUILTIN -> Privileged.isReady() && CloseBehavior.wantsGateBuiltinTailnet(ctx)
        Way.PUBLIC -> Privileged.isReady() && CloseBehavior.onDemandKeepPublicMcp(ctx)
    }

    internal fun now(ctx: Context, way: Way): State =
        state(ServiceControl.now(ctx), way, open(way), HostService.isAlive, wakesOnDemand(ctx, way))

    private fun open(way: Way): Boolean = when (way) {
        Way.LOCAL -> true
        Way.TAILSCALE_APP, Way.EASYTIER, Way.LAN -> com.kilon.agentvscreen.api.ApiConfig.netOpen(way.net!!)
        Way.TAILSCALE_BUILTIN -> com.kilon.agentvscreen.api.ApiConfig.tailnetMode == Tailnet.Mode.BUILTIN
        Way.PUBLIC -> PublicAccess.enabled
    }

    /** Ways that follow the service are online "with the service" on demand, "any time" when always running. */
    fun onlineTime(level: ServiceControl.State): String = when (level) {
        ServiceControl.State.ON -> tr(S.reach_any_time)
        ServiceControl.State.HIDDEN -> tr(S.reach_with_service)
        ServiceControl.State.BLOCKED -> tr(S.automation_off)
    }

    fun label(s: State): String = when (s) {
        State.ONLINE -> tr(S.access_ready)
        State.STANDBY -> tr(S.reach_standby)
        State.CLOSED -> tr(S.access_off)
        State.OFF -> tr(S.access_blocked)
    }
}

/**
 * The user has a page open that needs the service running (connection status, Tailscale, public access, pairing): on
 * demand the service is woken for it and kept while the page is on screen ([OnDemand.Keep.USER]), so checks, self-tests
 * and pairing work without switching to always running.
 */
object UserHold {
    private val holds = java.util.Collections.synchronizedSet(HashSet<String>())

    val active: Boolean get() = AppFront.visible && holds.isNotEmpty()

    fun acquire(ctx: Context, tag: String) {
        holds += tag
        if (ServiceControl.now(ctx) == ServiceControl.State.HIDDEN && !HostService.isAlive) ServiceControl.wake(ctx, "user: $tag")
    }

    fun release(tag: String) { holds -= tag }
}
