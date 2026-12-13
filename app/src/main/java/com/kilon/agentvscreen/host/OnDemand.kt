package com.kilon.agentvscreen.host

/**
 * 2.0.2-beta2 (rainbow: "按需运行目前只有按需启动"; the user picks on demand to save power and to have nothing held
 * while they are not looking, yet after the agent was done the screen, its apps and the service stayed up, and even an
 * agent that said `release` left the service waiting): the whole on-demand life cycle in one rule.
 *
 * Woken on demand, the service goes back in three steps, each as soon as nothing needs it:
 *  1. the agent's turn ends (`done`, `release`, or [com.kilon.agentvscreen.api.Turns.quietMs] without a command);
 *  2. the idle screen is closed with the apps on it after [SCREEN_GRACE_MS] (not the 10 minutes of always-on, which
 *     keeps the page for the next turn);
 *  3. the service stops [SLEEP_GRACE_MS] after the last call ([WAKE_GRACE_MS] after a wake no call followed yet), and
 *     the privileged screen service process with it. What wakes it stays: a local agent's command, a booked window.
 *
 * What keeps it up is said ([Keep]), on the home page and in the notification, so "running" is never unexplained. The
 * user holding the screen (takeover) always keeps it: nothing here closes a screen under the user's hand.
 *
 * 2.0.4 (rainbow: "按需开启…到底能不能开启公网，什么时候能开启"): remote ways in (built-in Tailscale, public access)
 * live inside the service, so on demand they are online exactly while the service runs and never keep it up by
 * themselves (public access used to: on demand then meant always running). See [Reach].
 */
object OnDemand {
    /** An idle screen on demand is closed this long after the turn on it ended (a follow-up command still finds it). */
    const val SCREEN_GRACE_MS = 20_000L
    /** The service sleeps this long after the last call once nothing else needs it. */
    const val SLEEP_GRACE_MS = 30_000L
    /** Woken with no call yet (the command that woke it is still on its way): wait at least this long. */
    const val WAKE_GRACE_MS = 60_000L
    /** How often the running service asks [why]. */
    const val CHECK_EVERY_MS = 10_000L

    /** Why the woken service stays up, most specific first. */
    enum class Keep { TAKEOVER, ASK, WATCH, TASK, WINDOW, USER, SCREEN, TURN, RECENT }

    data class Facts(
        val now: Long,
        val wokeAt: Long,
        val lastCallAt: Long,
        val screen: Boolean,
        val takeover: Boolean,
        val turn: Boolean,
        val windowOpen: Boolean,
        val liveAsk: Boolean,
        /** The user has a page open that needs the service: connection settings, public access, pairing ([UserHold]). */
        val userPage: Boolean,
        val watches: Boolean,
        val tasks: Boolean,
    )

    /** What keeps the service up, or null: it may stop now. */
    fun why(f: Facts): Keep? = when {
        f.takeover -> Keep.TAKEOVER
        f.liveAsk -> Keep.ASK
        f.watches -> Keep.WATCH
        f.tasks -> Keep.TASK
        f.windowOpen -> Keep.WINDOW
        f.userPage -> Keep.USER
        f.screen -> Keep.SCREEN
        f.turn -> Keep.TURN
        f.now - f.lastCallAt < SLEEP_GRACE_MS || f.now - f.wokeAt < WAKE_GRACE_MS -> Keep.RECENT
        else -> null
    }
}
