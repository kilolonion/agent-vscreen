package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.tr

/**
 * Which way an input goes: as an event, as an accessibility action on the control itself, or after the phone was lit.
 * Decided once, before anything is sent, from what is known of the display ([InputReach]); `act` and a realtime session
 * ask the same question here. Nothing is sent a second way afterwards: an input whose outcome is not known may have acted.
 */
internal object InputRoute {
    enum class Kind {
        /** Element-targeted tap (by text or #N, without coordinate offset). */
        ELEMENT_TAP,
        /** Element-targeted long press (non-closed-loop). */
        ELEMENT_PRESS,
        /** Directional scroll. */
        SCROLL,
        /** Text entry into a focused input field. */
        TYPE,
        /** A key or a shortcut. Its node is the focused box, for Enter. */
        KEY,
        /** Coordinate tap/press, offset tap, swipe, drag, closed-loop hold/seek, or raw finger events. */
        POINT_OR_GESTURE,
    }

    enum class Route {
        /** As input events. */
        TOUCH,
        A11Y,
        WAKE_THEN_TOUCH,
        REFUSE,
    }

    /**
     * [hasNode]: a control that takes the action itself was found and verified. [dark]: the phone's screen is off; with it
     * lit (its lock screen shows) there is nothing to wake.
     */
    fun choose(reach: InputReach.Reach, kind: Kind, hasNode: Boolean, wakeEnabled: Boolean, dark: Boolean = true, keysSlow: Boolean = false): Route {
        val byKeys = kind == Kind.KEY || kind == Kind.TYPE
        return when {
            kind != Kind.POINT_OR_GESTURE && hasNode && (reach != InputReach.Reach.OK || byKeys && keysSlow) -> Route.A11Y
            reach == InputReach.Reach.OK || !dark -> Route.TOUCH
            wakeEnabled -> Route.WAKE_THEN_TOUCH
            // Nobody can say: it is sent once, and the picture afterwards tells where the next one goes.
            reach == InputReach.Reach.UNKNOWN -> Route.TOUCH
            else -> Route.REFUSE
        }
    }

    /** [choose] for the display as it is now. */
    fun of(displayId: Int, kind: Kind, hasNode: Boolean = false, reach: InputReach.Reach = InputReach.probe(displayId)): Route =
        choose(reach, kind, hasNode, VScreenStore.phoneScreenMode.value == VScreenStore.PhoneScreenMode.WAKE_WHEN_NEEDED, VScreenAwake.screenOff, InputReach.keysSlow(displayId))

    /**
     * Make [route] ready to send on: lights the phone for [Route.WAKE_THEN_TOUCH]. Returns what the reply names as the way
     * ("wake_display" | "wake"; null: nothing special).
     */
    @Throws(ActionError::class)
    fun open(displayId: Int, route: Route): String? = when (route) {
        Route.TOUCH, Route.A11Y -> null
        Route.WAKE_THEN_TOUCH -> VScreenAwake.wakeForInput(displayId).let { if (it.error != null) throw ActionError(BLOCKED, blockedText(it.error)) else it.via }
        Route.REFUSE -> throw ActionError(BLOCKED, blockedText())
    }

    const val BLOCKED = "INPUT_BLOCKED_SCREEN_OFF"

    fun blockedText(extra: String? = null): String =
        tr(S.vscreen_act_while_the_phone_screen_is) + if (extra.isNullOrBlank()) "" else tr(S.public_guide_text, extra)
}
