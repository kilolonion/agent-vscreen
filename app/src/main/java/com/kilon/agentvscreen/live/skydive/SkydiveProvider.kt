package com.kilon.agentvscreen.live.skydive

import android.content.Context
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.live.LiveAccount
import com.kilon.agentvscreen.live.LiveAllowance
import com.kilon.agentvscreen.live.LiveEvents
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveLink
import com.kilon.agentvscreen.live.LiveNet
import com.kilon.agentvscreen.live.LiveOption
import com.kilon.agentvscreen.live.LiveOutcome
import com.kilon.agentvscreen.live.LiveProvider
import com.kilon.agentvscreen.live.LiveRoute
import com.kilon.agentvscreen.live.LiveScreen
import com.kilon.agentvscreen.live.LiveSpec
import com.kilon.agentvscreen.live.LiveWay
import com.kilon.agentvscreen.live.rtc.RtcPeer
import com.kilon.agentvscreen.tr
import java.util.concurrent.TimeUnit

/** OpenAI Skydive: a ChatGPT account, one HTTPS call, then WebRTC with the screen as video and commands as JSON. */
internal object SkydiveProvider : LiveProvider {
    override val id = "skydive"
    override val title = "Skydive"
    override val voice = true
    override val account: LiveAccount = SkydiveAccount
    override val hosts = listOf("auth.openai.com", "chatgpt.com")
    override fun check(route: LiveRoute) = SkydiveSignal.check(route)
    override fun allowance(ctx: Context): List<LiveAllowance>? {
        val route = LiveNet.route(ctx, this)
        val who = SkydiveAccount.credentials(ctx, route)
        val told = SkydiveSignal.usage(route, who) ?: return null
        // The token still names the old plan for a while after an upgrade.
        SkydiveSignal.planIn(told, who.account)?.let { SkydiveAccount.planIs(ctx, who.account, it) }
        return SkydiveSignal.limits(told)
    }
    override val options = listOf(
        LiveOption("model", { tr(S.live_speed) }, listOf(
            LiveOption.Choice("sd-fast") { tr(S.live_speed_fast) },
            // "Fastest is available only on Pro 500" (OpenAI's rate card); anyone else would be refused.
            LiveOption.Choice("sd-ultrafast", note = { tr(S.live_speed_cost) }, open = { it == null || it == SkydiveAccount.PRO_500 }) { tr(S.live_speed_fastest) },
        ), "sd-fast"),
        LiveOption("effort", { tr(S.live_effort) }, listOf(
            LiveOption.Choice("xlow") { tr(S.live_effort_least) },
            LiveOption.Choice("low") { tr(S.live_effort_low) },
            LiveOption.Choice("medium") { tr(S.live_effort_medium) },
            LiveOption.Choice("high") { tr(S.live_effort_high) },
        ), "low"),
    )

    override fun warm(ctx: Context) = RtcPeer.initialize(ctx)

    override fun connect(ctx: Context, spec: LiveSpec, screen: LiveScreen, events: LiveEvents): LiveLink =
        Link(ctx.applicationContext, spec, screen, events).also { it.open() }

    private class Link(private val ctx: Context, private val spec: LiveSpec, screen: LiveScreen, told: LiveEvents) : LiveLink, RtcPeer.Events {
        private val events: LiveEvents = object : LiveEvents by told { override fun hush() = peer.hush() }
        @Volatile private var clock: StampedEncoders? = null
        private val peer: RtcPeer = RtcPeer(ctx, screen, spec.voice, { real -> StampedEncoders(real, screen::book).also { clock = it } }, this)
        /** Only on the peer's thread. */
        private val wire = SkydiveWire(peer::send, events, age = { clock?.ageMs(it) })

        fun open() = peer.post {
            try {
                val route = LiveNet.route(ctx, SkydiveProvider)
                val offer = route.offer(peer.offer(relayed = route.way == LiveWay.SHELL))
                val a = try { SkydiveSignal.open(route, SkydiveAccount.credentials(ctx, route), offer, spec) }
                    catch (_: SkydiveSignal.Expired) {
                        try { SkydiveSignal.open(route, SkydiveAccount.credentials(ctx, route, renew = true), offer, spec) }
                        catch (_: SkydiveSignal.Expired) { throw LiveFault(LiveFault.Kind.SIGN_IN, "HTTP 401") }
                    }
                wire.bind(a.session)
                peer.answer(route.answer(a.sdp))
                peer.thread.schedule({ if (!peer.connected) events.ended(LiveFault(LiveFault.Kind.MEDIA, "WebRTC timeout")) }, MEDIA_MS, TimeUnit.MILLISECONDS)
            } catch (e: LiveFault) {
                if (e.kind == LiveFault.Kind.EXIT || e.kind == LiveFault.Kind.NETWORK) LiveNet.forget()
                events.ended(e)
            }
            catch (e: Exception) {
                AppLogger.warning("Live", "skydive connect: ${e.javaClass.simpleName}: ${e.message}")
                events.ended(LiveFault(LiveFault.Kind.PROTOCOL, e.javaClass.simpleName))
            }
        }

        override fun message(text: String) = wire.receive(text)
        override fun lost(why: String) = events.ended(LiveFault(if (peer.connected) LiveFault.Kind.NETWORK else LiveFault.Kind.MEDIA, "WebRTC $why"))

        override fun say(text: String) = peer.post {
            val id = wire.say(text)
            peer.thread.schedule({ if (wire.waitsFor(id)) events.ended(LiveFault(LiveFault.Kind.NETWORK, "timeout")) }, HEARD_MS, TimeUnit.MILLISECONDS)
        }

        override fun mic(on: Boolean) = peer.mic(on)
        override fun speaker(on: Boolean) = peer.speaker(on)
        override fun cleared() = peer.post { wire.cleared() }
        override fun report(id: String, outcome: LiveOutcome, atNs: Long, modifiers: List<String>) = peer.post {
            wire.report(id, outcome, clock?.seconds(atNs) ?: 0.0, modifiers)
        }
        override val rttMs: Int? get() = peer.rttMs
        override fun close() = peer.close { wire.close() }
    }

    /** An instruction the service has not acknowledged by then is lost with the connection; it is never sent twice. */
    private const val HEARD_MS = 15_000L
    /** By then a connection that works at all is there. */
    private const val MEDIA_MS = 25_000L
}
