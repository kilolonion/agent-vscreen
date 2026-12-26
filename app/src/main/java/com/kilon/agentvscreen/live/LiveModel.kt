package com.kilon.agentvscreen.live

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

/**
 * Realtime control: a model watches the background screen as a video and drives it as it goes, instead of one command
 * per look. Everything in this package outside a vendor's own folder is vendor-neutral (ADR-012): a vendor only turns
 * its wire format into these types and these types back into its wire format. What reaches the screen, and what is
 * asked of the user first, is decided here, the same for every vendor.
 */

/** One axis of a pointer move, in the pixels of the picture the vendor was shown. */
sealed interface Axis {
    data class To(val at: Double) : Axis
    data class By(val delta: Double) : Axis
}

/** What a realtime model can ask of the screen. A vendor with other gestures decodes them into a list of these. */
sealed interface LiveCommand {
    /** The pointer goes there. With a finger down ([Down]) this drags. */
    data class Move(val x: Axis, val y: Axis) : LiveCommand
    /** A tap where the pointer is. */
    data object Tap : LiveCommand
    data object LongPress : LiveCommand
    data object Down : LiveCommand
    data object Up : LiveCommand
    /** A named key, or (with no name) the finger if down, otherwise the modifiers. */
    data class Release(val key: String? = null) : LiveCommand
    data class Hold(val key: String) : LiveCommand
    data class Press(val key: String, val character: String) : LiveCommand
    /** The content moves by this many picture pixels; positive shows what is further down / right. */
    data class Scroll(val dx: Int, val dy: Int) : LiveCommand
    /** The same with a flick: the page glides on. */
    data class Fling(val dx: Int, val dy: Int) : LiveCommand
    /** Two fingers around the pointer: over 1 brings closer. */
    data class Pinch(val scale: Float) : LiveCommand
    /** A key or shortcut in the words `vscreen act "key …"` uses ("back", "enter", "ctrl+a"). */
    data class Key(val key: String) : LiveCommand
    data class Type(val text: String) : LiveCommand
    data class Pause(val ms: Long) : LiveCommand
    /** The app list, this screen's home ([com.kilon.agentvscreen.ui.LiveHomeActivity]). */
    data object Home : LiveCommand
    /** An app by its name or package. */
    data class Open(val app: String) : LiveCommand
    /** A tap on what these words are written on. */
    data class TapText(val text: String) : LiveCommand
    /** A mark over the screen, or words for the user, in the pixels of the picture ([LiveMark]). Reaches no app. */
    data class Draw(val mark: LiveMark) : LiveCommand
    /** Take away the mark [id], or all of them. */
    data class Erase(val id: String?) : LiveCommand
    /** Rub out what was drawn within [r] pixels of [along]. */
    data class Rub(val along: List<Spot>, val r: Float) : LiveCommand
    /** A question the model wants the user's yes to before it goes on. */
    data class Ask(val text: String) : LiveCommand
    /** What it works on now, in a few words. */
    data class Title(val text: String) : LiveCommand
    /** The model is done with what it was told; the session stays open. */
    data object Finish : LiveCommand
    /** The model ends the session. */
    data object HangUp : LiveCommand
}

/**
 * One command as the vendor numbers it: what it stands for here ([commands]; empty: nothing we can do, it is answered as
 * failed) and the stamp of the picture it was decided on ([LiveScreen.find]).
 */
class LiveStep(
    val id: String, val stamp: Long?, val commands: List<LiveCommand>,
    /** The vendor's own word for it, for the log. */
    val name: String = "",
    /** How old that picture was when this arrived: the whole way there and back, the model's thinking included. */
    val ageMs: Long? = null,
)

enum class LiveOutcome {
    DONE,
    /** Not carried out because the screen or who controls it is no longer what the model saw. */
    STALE,
    /** Refused or impossible. */
    FAILED,
    /** The user was asked and said no, or did not answer. */
    DENIED, UNANSWERED,
}

/** Why a session could not start or ended early. [detail] is a short technical fact (an HTTP status), never a token or a page. */
class LiveFault(val kind: Kind, val detail: String? = null) : Exception(kind.name + (detail?.let { ": $it" } ?: "")) {
    enum class Kind {
        SIGN_IN, NO_ACCESS, BUSY_ACCOUNT,
        /** Not reached at all. */
        NETWORK,
        /** Reached, but not served from where this phone's traffic comes out (region, or an address it does not trust). */
        EXIT,
        /** Connected, but picture and sound do not get through (UDP, mostly). */
        MEDIA,
        REJECTED, PROTOCOL, VIDEO, SCREEN, SAFETY
    }

    /** In the user's language: what happened. What to do about it is the page's part (ui/LiveHelp.kt). */
    val text: String get() = when (kind) {
        Kind.SIGN_IN -> tr(S.live_fault_sign_in)
        Kind.NO_ACCESS -> tr(S.live_fault_no_access)
        Kind.BUSY_ACCOUNT -> tr(S.live_fault_busy_account)
        Kind.NETWORK -> tr(S.live_fault_network)
        Kind.EXIT -> tr(S.live_fault_exit)
        Kind.MEDIA -> tr(S.live_fault_media)
        Kind.REJECTED -> tr(S.live_fault_rejected)
        Kind.PROTOCOL -> tr(S.live_fault_protocol)
        Kind.VIDEO -> tr(S.live_fault_video)
        Kind.SCREEN -> detail ?: tr(S.live_fault_screen)
        Kind.SAFETY -> tr(S.live_fault_safety)
    }
}
