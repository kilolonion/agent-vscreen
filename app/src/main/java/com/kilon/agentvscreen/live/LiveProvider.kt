package com.kilon.agentvscreen.live

import android.content.Context
import com.kilon.agentvscreen.live.skydive.SkydiveProvider
import kotlinx.coroutines.flow.StateFlow

/**
 * A vendor of realtime screen control. To add one: implement this in a folder of its own and list it in
 * [LiveProviders]. It gets pictures from [LiveScreen], and answers through [LiveEvents]; it never touches the screen,
 * the guards or the page.
 */
interface LiveProvider {
    /** Stable, kept in settings and logs. */
    val id: String
    /** The product name, not translated. */
    val title: String
    /** Whether the user can talk to it. */
    val voice: Boolean
    /** Choices the page offers (model, effort…), remembered per vendor. */
    val options: List<LiveOption>
    val account: LiveAccount
    /** Every host it is reached at over HTTPS. */
    val hosts: List<String>

    /** Whether it can be reached and used by [route], without an account. Blocks a few seconds at most; throws [LiveFault]. */
    fun check(route: LiveRoute)

    /** What is left of the account's allowance; null when it does not say. Blocks; may throw [LiveFault]. */
    fun allowance(ctx: Context): List<LiveAllowance>? = null

    /** Have ready on the phone what a connection needs: the user is about to begin. Blocks. */
    fun warm(ctx: Context) {}

    /** Start connecting and return at once; the result comes as [LiveEvents.ready] or [LiveEvents.ended]. */
    fun connect(ctx: Context, spec: LiveSpec, screen: LiveScreen, events: LiveEvents): LiveLink
}

class LiveOption(val key: String, val title: () -> String, val choices: List<Choice>, val default: String) {
    /** [note]: what to know about it once it is picked. [open]: whether an account on this plan may use it; null: the plan is not known. */
    class Choice(val value: String, val note: (() -> String)? = null, val open: (String?) -> Boolean = { true }, val label: () -> String)

    fun choicesFor(plan: String?): List<Choice> = choices.filter { it.open(plan) }
}

/** One limit of an account: it covers [spanSec], [left] percent of it remain, and it starts over at [resetsAt] (wall clock, ms). */
class LiveAllowance(val spanSec: Long, val left: Double, val resetsAt: Long?)

class LiveSpec(
    /** The user's voice, and where the model's is told of; null: only written instructions. */
    val voice: LiveVoice?,
    val options: Map<String, String>,
    /** Whether the model may draw over the screen. */
    val marks: Boolean = true,
    /** What was said so far, when this goes on with an earlier connection the vendor no longer knows of. */
    val history: List<Live.Line> = emptyList(),
)

/** Signing in to a vendor. */
interface LiveAccount {
    sealed interface State {
        data object Out : State
        /** Waiting for the browser. */
        data object Waiting : State
        /** [name] and [plan] as the vendor tells them; may be missing. [planName]: what the vendor calls the plan to people. */
        data class In(val name: String?, val plan: String?, val planName: String? = plan) : State
        data class Failed(val fault: LiveFault) : State
    }
    val state: StateFlow<State>
    fun load(ctx: Context)
    /** Opens the vendor's own page in the browser. Call on the main thread, from a page the user is on. */
    fun signIn(ctx: Context)
    /** Finish with the address the browser ended on, for when it could not come back by itself. False: not such an address. */
    fun finishWith(ctx: Context, address: String): Boolean
    fun cancel()
    fun signOut(ctx: Context)
}

/** A running connection. Calls may come from any thread and do not block. */
interface LiveLink : AutoCloseable {
    fun say(text: String)
    fun mic(on: Boolean)
    /** Whether the model's voice is heard. */
    fun speaker(on: Boolean)
    /** The user took their marks away. */
    fun cleared()
    /** [atNs]: when it was done ([System.nanoTime]); the vendor tells by it which pictures show the result. */
    fun report(id: String, outcome: LiveOutcome, atNs: Long, modifiers: List<String>)
    /** The way to the vendor and back in ms, once known. */
    val rttMs: Int?
    override fun close()
}

/** What a vendor tells the session, from any thread, in wire order. */
interface LiveEvents {
    /** Connected: instructions are taken from now on. */
    fun ready()
    /** The model has begun to say what comes next. */
    fun coming() {}
    /** Commands that arrived together. They run in order; [LiveCommand.Finish] / [LiveCommand.HangUp] also cut short what earlier batches still have waiting. */
    fun steps(batch: List<LiveStep>)
    /** Everything waiting is off, including [pending] decoded earlier in the same batch. */
    fun drop(pending: List<LiveStep> = emptyList())
    /** The vendor checks something on its side ([on]) and wants nothing done meanwhile. */
    fun hold(on: Boolean)
    /** The model's words, when they come on their own and not as a [LiveCommand.Draw]. */
    fun said(text: String)
    /** The command [id] will draw [mark]; this much of it is there. [stamp]: of the picture it is drawn on. Null: it will not come. */
    fun draft(id: String, stamp: Long?, mark: LiveMark?)
    /** The vendor explains something to the user: why it refused a step. */
    fun note(text: String)
    /** The model took back what it was saying: what is still to be heard of it is dropped. The link does that itself. */
    fun hush() {}
    /** The connection is over. */
    fun ended(fault: LiveFault?)
}

object LiveProviders {
    val all: List<LiveProvider> = listOf(SkydiveProvider)
    fun byId(id: String?): LiveProvider = all.firstOrNull { it.id == id } ?: all.first()
}
