package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

/**
 * Single canonical English table of every result and note code, with its meaning and structured [Next] move.
 * Powers `help codes`, structured note `advice`, and `docs/REFERENCE.md`.
 */
internal object Codes {
    enum class Next(val key: String) {
        LOOK("look"), FIX("fix_command"), PHONE("user_on_phone"), USER("ask_user"), WAIT("retry_later"), NONE("none")
    }

    class Code(val name: String, val next: Next, val text: String)

    val all: List<Code> = listOf(
        Code("OK", Next.NONE, "Done as expected."),
        // the step language
        Code("CHECKPOINT", Next.LOOK, "The run stopped at a check step for you to look at the screen: if it is right, go on with the command in the reply (use <name> … from N); if not, put it right first, then go on."),
        Code("STEP_MISSED", Next.LOOK, "A step was done but what it expected never came (until / wait timed out, typed text did not land). The stretch stopped there and skipped the rest. Look at the screenshot before deciding."),
        Code("NOT_READ", Next.LOOK, "Screen reading could not keep up during the wait (OCR busy or failed), so no post-action reading was captured; do not assume the text is absent — inspect the screenshot or retry shortly."),
        Code("NOT_FOUND", Next.LOOK, "The text, number or segment you named is not there. The reply lists similar text and input boxes with their points."),
        Code("AMBIGUOUS", Next.FIX, "The text you named is on the screen several times; nothing was tapped. The reply lists every place with its point: use coordinates or #N."),
        Code("CONTINUATION_SKIPPED", Next.LOOK, "Approved on the phone, but no safe continuation was available. Check the current result before requesting only the remaining action; do not replay the original command."),
        Code("STALE_ELEMENT", Next.LOOK, "The element #N pointed to is no longer where the last list had it (the page changed). Nothing was tapped. Look again and use the new numbers."),
        Code("OUT_OF_BOUNDS", Next.FIX, "The point is outside the screen."),
        Code("INVALID_STEP", Next.FIX, "A step is written wrong; nothing in the stretch ran."),
        Code("INVALID_ARGS", Next.FIX, "Bad arguments; the command did not run."),
        Code("GESTURE_NEEDS_UNTIL", Next.FIX, "Closed-loop gestures (hold / seek) require until <condition>; nothing in the stretch ran."),
        Code("GESTURE_NEEDS_AREA", Next.FIX, "text: / gone: conditions inside a closed-loop gesture must include a region (in x1,y1,x2,y2); nothing in the stretch ran."),
        Code("BAD_RULE", Next.FIX, "Bad short-range rule (--on); nothing in this act ran. Syntax: --on \"<cond> => <tap|key back|scroll|wait duration>[ x1..x3]\", at most 3 rules, condition cannot be stable / still."),
        Code("RULE_OFF", Next.NONE, "A short-range --on rule was disabled for the rest of this act (limit reached, app switched, target missing/ambiguous, or no visual change after running)."),
        Code("HOLD_UNSUPPORTED", Next.NONE, "This device or Android version does not support --hold (Android 14 / API 34+ required, or the system does not support am freeze); the app was not paused and the command ran normally."),
        Code("HOLD_REFUSED", Next.NONE, "Refused or failed to pause this app (system/persistent/IME/system media process, freeze could not be verified, or the system killed the app while pausing). The action itself completed normally."),
        Code("UNKNOWN_OPTION", Next.FIX, "The command has no such option; it did not run."),
        Code("UNKNOWN_COMMAND", Next.FIX, "No such command. Tapping, typing, swiping and waiting are all act steps."),
        Code("FOCUS_ELSEWHERE", Next.LOOK, "The focused input box is not where you just tapped; nothing was typed."),
        Code("TYPE_FAILED", Next.LOOK, "The text could not be sent."),
        Code("SNAP_BACK", Next.LOOK, "The dragged item snapped back to its starting position after release (may not have passed the trigger threshold or drop is not accepted)."),
        Code("NO_CHANGE", Next.LOOK, "The step was done but the picture did not visibly change afterwards (the tap may have missed, or nothing changes here)."),
        Code("UNPROVEN", Next.LOOK, "The step acted where the screen keeps moving by itself; the change afterwards may be only the animation and does not show the step worked. Check the picture."),
        Code("SCREEN_RESUMED", Next.LOOK, "The screen just resumed from its power-save pause; while paused the app was not in front and may have paused itself or shown a menu. Go by this reply's picture."),
        // user safety
        Code("NEEDS_CONFIRM", Next.PHONE, "The user must confirm this in Agent-VScreen on the phone (risk control, or a permission you asked for with elevate). This step was not done. The user may not have seen the notification: send them the line under [Waiting for the user], and once they say it's done, resend the exact same command."),
        Code("CONFIRM_PENDING", Next.PHONE, "This step needs the user's confirmation on the phone (payment / irreversible / an app set to ask every time / something that affects the main screen); the user has not answered and it was not done. The user may not have seen the notification: send them the line under [Waiting for the user], and once they say it's done, send this stretch again. A rule (--on) meeting such a button sends no request and aborts the act; then there is no [Waiting for the user] and the step is yours to do."),
        Code("USER_DENIED", Next.USER, "The user denied this step on the phone. Don't retry; ask the user what they want."),
        Code("CONFIRM_REQUIRED", Next.PHONE, "Same as CONFIRM_PENDING (old name)."),
        Code("APP_BLOCKED", Next.USER, "The user blocked background operation of this app. Don't get around it or enter the same app another way."),
        Code("APP_IN_USE", Next.USER, "The user is using this app on the main screen. Ask the user first; once they agree, launch --asked (a separate copy) or handoff in (from their page)."),
        Code("APP_WITH_USER", Next.USER, "The app you were using is with the user (main screen). Wait for the handback event, or launch another app."),
        Code("OCR_DOWN", Next.NONE, "Text recognition is unavailable (both engines failed): elements come from accessibility only, words on the picture may be missing; trust the screenshot."),
        Code("APP_PARKED", Next.FIX, "This app is parked on the parking display (a hidden display, not the screen): its page and logins are kept, but it is neither visible nor operable now. Bring it back with handoff unpark <app>, then carry on; the screen can hold another app meanwhile."),
        Code("APP_READ_ONLY", Next.USER, "The user set this app to read-only: you may look, scroll and go back, not tap / type / swipe."),
        Code("USER_TAKEOVER", Next.USER, "The user is operating the screen. Stop, tell the user, and wait for the hand-back (events --wait for handback); the screen and its page stay, don't release or launch again."),
        Code("THERMAL_STOP", Next.USER, "Overheating stopped background work. Do not retry; it resumes by itself after cooling, see thermal.retry_after_s or check status later."),
        Code("USER_STOPPED", Next.USER, "The user pressed \"Stop agent\". Everything is refused and only the user can lift it; pass on the line that says how."),
        Code("CONTROL_CHANGED", Next.LOOK, "The user took over, stopped or handed back the screen after this command arrived: the screen it was planned for may be gone, and the rest of its actions were not done. Look with act (no steps), then send what is needed for what you see."),
        Code("REREAD_REQUIRED", Next.LOOK, "The user just had the screen and the page may have changed; this was not done. Refused only this once: look with act (no steps), then send it again."),
        Code("HOST_RESTARTED", Next.LOOK, "The Agent-VScreen process restarted and the last task was cut off. This reply is the screen now; don't assume earlier steps completed."),
        Code("MAIN_SCREEN_CHANGED", Next.USER, "An app or task of ours came to the main screen and disturbed what the user is using. Stop and tell the user; take it back with handoff in. The user switching apps on the main screen is not reported."),
        Code("SCOPE_DENIED", Next.USER, "This token is not allowed to do this (the scope the user gave the token in the app)."),
        Code("PROTECTED_APP", Next.NONE, "This is Agent-VScreen itself, the launcher or system UI; it cannot be opened, moved, parked or stopped on the background screen."),
        // screen and connection
        Code("NO_SCREEN", Next.FIX, "There is no screen now: launch an app first."),
        Code("NO_APP", Next.FIX, "No such app, or no app on the screen. apps <keyword> finds packages."),
        Code("NO_PLAYER", Next.LOOK, "No player that says where it is and can be told where to go. Open the video itself and tap its picture so that the progress bar shows, or go there by hand; video 20s watches from here without a player."),
        Code("NO_FRAME", Next.WAIT, "The screen has no picture yet; try again shortly."),
        Code("NO_SESSION", Next.FIX, "The request names no session."),
        Code("BUSY", Next.WAIT, "The screen belongs to another session now. The reply says whose (owner) and when it frees up by itself (frees_in_s seconds; null while it is running a command)."),
        Code("QUEUE_TIMEOUT", Next.WAIT, "Earlier commands are still running; this one waited in the queue for over 60 s and did not run."),
        Code("CANCELLED", Next.NONE, "The caller disconnected or cancelled the task; the command stopped before its next step."),
        Code("CONNECTION_LOST", Next.USER, "The privileged background connection broke (Shizuku or the root service stopped); the screen and its app are gone, not because of your actions. Tell the user; launch again once it is back."),
        Code("NOT_CONNECTED", Next.USER, "The screen service cannot be used: Shizuku (or root) stopped or is not granted; the reply says which. Pass that line on to the user. A service that is merely off or hidden never reports this."),
        Code("DISABLED", Next.USER, "The user turned the Agent-VScreen service off."),
        Code("CREATE_FAILED", Next.USER, "The screen could not be created. status says why."),
        Code("STALE_SCREEN", Next.LOOK, "This action was meant for an older screen that has been rebuilt."),
        Code("NOT_SUPPORTED", Next.USER, "This phone cannot do this (the screen service is unavailable). See degraded in status."),
        Code("INPUT_FAILED", Next.LOOK, "The system did not accept the injected input; nothing was done."),
        Code("INPUT_UNKNOWN", Next.LOOK, "The input was sent, but only part of it is known to have arrived, or no answer came back. It may have worked. Look at the screen before you decide; sending it again could do it twice."),
        Code("INPUT_BLOCKED_SCREEN_OFF", Next.USER, "While the phone screen is off, the system blocks touch input on the background display. Use text-based tap, scroll, or typing instead, or ask the user to set 'When screen is off' to 'Wake when needed' in Settings, or turn the screen on."),
        // launch / handoff / stop
        Code("APP_NOT_FOUND", Next.FIX, "No launch entry for this package."),
        Code("APP_NOT_SUPPORTED", Next.FIX, "This app cannot open on the background screen (e.g. Agent-VScreen itself)."),
        Code("LAUNCH_FAILED", Next.LOOK, "The app did not start."),
        Code("LAUNCH_RESOLVER", Next.FIX, "It stopped on the system's \"Open with\" chooser: the package has no launcher entry."),
        Code("LAUNCHED_ON_MAIN_SCREEN", Next.USER, "The system opened the app on the main screen instead. Don't go on there; tell the user."),
        Code("LAUNCH_NOT_ON_TOP", Next.LOOK, "After starting, another app is in front on the screen."),
        Code("HANDOFF_NO_TASK", Next.USER, "There is no such app task to move on the main screen (or the background screen)."),
        Code("HANDOFF_DENIED", Next.USER, "The system did not let the app move between the screens."),
        Code("CLOSE_FAILED", Next.LOOK, "Could not close just the task on the screen."),
        Code("MAIN_SCREEN_TASK", Next.NONE, "This task is on the main screen; it was left alone."),
        Code("SCHEDULE_LIMIT", Next.FIX, "Too many schedules (8): remove one with schedule off."),
        Code("NOT_READY", Next.USER, "Agent-VScreen did not answer or is not ready (frozen by the system, service off, Shizuku / root not running). The CLI already tried to wake it once. Tell the user why; for timed tasks, book the time with schedule first."),
        Code("ASK_PENDING", Next.PHONE, "The question (or teach's request to demonstrate) is on the phone and the user has not done it yet. The user may not have seen the notification: send them the line under [Waiting for the user], and once they say it's done, send the same ask / teach again to get the result (valid for 10 minutes)."),
        Code("ASK_DECLINED", Next.USER, "The user chose not to answer. Don't ask the same again; go another way or tell the user where you stopped."),
        Code("USER_FEEDBACK", Next.USER, "The user did not answer the way you asked but said something instead (in feedback, verbatim). Most likely the question, the page or your reading was off: adjust to it; don't ask the same again."),
        Code("NOT_AT_START", Next.NONE, "The screen differs from where the lesson was recorded (page or starting input state), so the segment still ran. Compare [Now] and the attached storyboard to verify the result."),
        Code("LIVE_RUNNING", Next.WAIT, "Skydive is still at the task you gave it. live --wait 2m waits for its answer, live \"…\" --more adds to it, live stop ends it. Don't operate the screen meanwhile."),
        Code("LIVE_BUSY", Next.WAIT, "Skydive takes one task at a time and is busy with the user or another task. Do it yourself with act, or try later; a session of the user's is never yours to end."),
        Code("LIVE_OFF", Next.USER, "Skydive cannot be given tasks: the user is not signed in to it, or has not allowed it. Do the task yourself with act; tell the user only if they asked for Skydive."),
        Code("LIVE_STOPPED", Next.USER, "The task you gave Skydive was ended before it was done. Unless you ended it, the user did: don't start it again, ask what they want."),
        Code("LIVE_FAILED", Next.USER, "Skydive could not be reached or broke off; the reply says why. Look at the screen before doing the rest yourself: part of it may be done."),
        Code("KEEP_LIMIT", Next.FIX, "Too many watches at once: turn one off with keep off."),
        Code("TASK_NOT_FOUND", Next.FIX, "No such task id (results are kept 30 minutes). task lists this session's tasks."),
        Code("TASK_RUNNING", Next.WAIT, "The task is still running."),
        // transport
        Code("BAD_TOKEN", Next.USER, "The token is missing, wrong or was revoked by the user. Ask the user to copy the connect message again under Connect an agent in Agent-VScreen."),
        Code("CODE_INVALID_OR_EXPIRED", Next.USER, "The one-time onboarding code is invalid, expired (over 10 minutes), or already used. Ask the user to generate a new onboarding code under Connect in Agent-VScreen."),
        Code("BAD_SIGNATURE", Next.USER, "The request signature is wrong or the clocks differ too much (the CLI corrects its clock and retries once)."),
        Code("RATE_LIMITED", Next.WAIT, "This source kept using wrong tokens and is refused for a while."),
        Code("SERVER_BUSY", Next.WAIT, "Too many connections at once."),
        Code("BAD_HOST", Next.FIX, "The request's Host is not this phone's address or name."),
        Code("BAD_JSON", Next.FIX, "The request body is not valid JSON."),
        Code("BAD_REQUEST", Next.FIX, "The request is malformed."),
        Code("BROWSER_REFUSED", Next.NONE, "Requests from web pages are not accepted."),
        Code("METHOD", Next.FIX, "This address needs another HTTP method."),
        Code("NOT_ALLOWED", Next.USER, "Access from other devices is off or not signed in."),
        Code("NO_SHOT", Next.LOOK, "That screenshot is gone (only the last 300 are kept; they are cleared when the screen is released). Look again."),
        Code("PEER_DENIED", Next.USER, "This device is not on the user's allow list."),
        Code("REPLAYED", Next.FIX, "This signed request was already received once. Use a fresh nonce for every request."),
        Code("BODY_TOO_LARGE", Next.FIX, "The request body is too large (at most 1 MB)."),
        Code("HEADERS_TOO_LARGE", Next.FIX, "The request headers are too large."),
        Code("REQUEST_TIMEOUT", Next.WAIT, "The request did not arrive in time."),
        Code("SEALED_ONLY", Next.FIX, "On the local network the setup code is not sent as it is. Use the install command of the setup message; the code was not used up."),
        Code("SIGNATURE_REQUIRED", Next.USER, "Requests from other devices over the external Tailscale app, EasyTier or the local network must be signed (the vscreen CLI signs; through the built-in Tailscale none is needed). For clients that cannot sign, such as MCP, turn off \"signed requests only\" under Other devices in the app; over the local network signing is always required."),
        Code("TASK_STARTED", Next.NONE, "The task started; fetch its result with task <id>."),
        Code("TIME_SKEW", Next.USER, "The caller's clock is too far from the phone's, so the signature is not accepted. Fix the caller's clock."),
        Code("UNSUPPORTED_MCP_PROTOCOL", Next.FIX, "The requested MCP protocol revision is unsupported (supported: 2026-07-28, 2025-06-18, 2025-03-26, 2024-11-05); retry with a supported revision."),
        Code("OPERATION_FAILED", Next.LOOK, "It failed; the reply says why."),
        Code("INTERNAL_ERROR", Next.NONE, "Internal tool error. Send it to the developer (vscreen diag exports diagnostics)."),
    )

    private val byName = all.associateBy { it.name }
    fun of(code: String?): Code? = code?.let { byName[it] }
    fun next(code: String?): String = (of(code)?.next ?: Next.LOOK).key

    private fun Code.line() = "$name (${next.key})  $text"
    fun helpFor(code: String): String? = of(code.uppercase())?.line()

    /** `help codes`. */
    fun help(): String = buildString {
        append(tr(S.codes_codes_the_code_of_a))
        all.forEach { append("  ").append(it.line()).append('\n') }
    }

    fun markdown(): String = buildString {
        append("| code | next | meaning |\n|---|---|---|\n")
        all.forEach { append("| `").append(it.name).append("` | `").append(it.next.key).append("` | ").append(it.text.replace("|", "\\|")).append(" |\n") }
    }
}
