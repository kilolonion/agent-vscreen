package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr
import org.json.JSONArray
import org.json.JSONObject

/**
 * Single canonical English command table for CLI parsing, help text, MCP tool schemas/descriptions, and `docs/REFERENCE.md`.
 *
 * Progressive disclosure separation:
 *  - [summary]: one-line synopsis for CLI `quickHelp()`.
 *  - [toolDescription]: compact execution contract for MCP `tools/list` (uses [mcp] when supplied for heavy tools,
 *    otherwise falls back to [description]).
 *  - [body] / [help]: full L2 on-demand reference (`help <cmd>`, `help all`, `docs/REFERENCE.md`).
 */
internal object CommandSpec {
    enum class Kind { SWITCH, VALUE, DURATION }

    /** What a token must be allowed to do. LOOK ⊂ OPERATE ⊂ SYSTEM. */
    enum class Scope(val key: String) {
        LOOK("look"), OPERATE("operate"), SYSTEM("system");
        companion object { fun of(s: String?): Scope? = values().firstOrNull { it.key == s } }
    }

    class Opt(
        val name: String,
        val kind: Kind,
        private val argName: String?,
        val text: String,
        /** Still accepted so old callers do not break, but omitted from help and MCP schemas. */
        val deprecated: Boolean = false,
        /** Option may be supplied multiple times (MCP JSON Schema allows string or string[]). */
        val repeatable: Boolean = false,
    ) {
        val arg: String? get() = if (kind == Kind.SWITCH) null else (argName ?: "value")
        fun usage(): String = "--$name" + (arg?.let { " <$it>" } ?: "")
    }

    class Cmd(
        val name: String,
        val positional: String,
        val body: List<String>,
        val opts: List<Opt> = emptyList(),
        val scope: Scope = Scope.OPERATE,
        /** Works on the background screen: runs in the screen queue, one command at a time. */
        val screen: Boolean = true,
        /** May take long: `--async` returns a task id at once. */
        val long: Boolean = false,
        /** One-line synopsis for `quickHelp` and fallback description prefix. */
        private val sum: String = "",
        /** Optional compact L1.5 execution contract for MCP `tools/list` (heavy commands). */
        private val mcp: String = "",
        /** Per-call scope when it differs from [scope]. Null = [scope]. */
        val scopeOf: ((OffloadArgs) -> Scope)? = null,
        val scopeNote: String = "",
        /** True when a LOOK-callable command still triggers user-visible side effects (e.g. `elevate`). */
        val sideEffects: Boolean = false,
        /** Kept for CLI compatibility, omitted from MCP `tools/list` and help command lists. */
        val hidden: Boolean = false,
    ) {
        /** For MCP `readOnlyHint`: callable while looking only and changes nothing. */
        val readOnly: Boolean get() = scope == Scope.LOOK && !sideEffects
        fun scopeFor(args: OffloadArgs): Scope = scopeOf?.invoke(args) ?: scope
        val summary: String get() = sum.ifEmpty { body.firstOrNull().orEmpty() }

        /** Full L2 description (`summary` + `body`). */
        val description: String get() {
            val bodyText = body.joinToString("\n")
            return when {
                sum.isEmpty() || body.firstOrNull() == sum -> bodyText
                bodyText.isEmpty() -> sum
                else -> "$sum\n$bodyText"
            }
        }

        /** Compact L1.5 description for MCP `tools/list`. */
        val toolDescription: String get() = mcp.ifEmpty { description }

        /** Every option the command takes (its own, plus `--async` when [long]). */
        val allOpts: List<Opt> get() = if (long) opts + ASYNC else opts
        fun usageLine(): String = (name + " " + positional).trim() + allOpts.filter { !it.deprecated }.joinToString("") { " [${it.usage()}]" }
        fun help(): List<String> = buildList {
            add("  " + usageLine())
            body.forEach { add("        $it") }
            allOpts.filter { !it.deprecated }.forEach { add("        ${it.usage()}: ${it.text}") }
        }
    }

    /** An `act` that only looks: no steps or only waits, and nothing kept, saved, held, or rule-driven. */
    private fun looksOnly(a: OffloadArgs): Boolean {
        if (a.get("keep") != null || a.get("save") != null || a.hasFlag("hold") || a.getAll("on").isNotEmpty()) return false
        val body = a.positional.joinToString(" ").trim()
        if (body.isEmpty()) return true
        return runCatching { Steps.parseAll(body).all { it.kind == StepKind.WAIT || it.kind == StepKind.SLEEP } }.getOrDefault(false)
    }

    private val ASYNC = Opt(
        "async", Kind.SWITCH, null,
        "do not wait for it: returns a task id at once, fetch the result later with task <id> (for long operations or short connection timeouts)",
    )

    val commands: List<Cmd> = listOf(
        Cmd(
            name = "launch",
            positional = "<app name|package>",
            body = listOf(
                "open an app (if not found, apps <keyword>). By default the screen fits the app; --keep switches to the existing page without rebuilding.",
                "Returns four blocks; [Done] also lists the notes, saved segments, saved icons and before/after steps kept for this app.",
            ),
            opts = listOf(
                Opt("landscape", Kind.SWITCH, null, "build the screen in landscape"),
                Opt("portrait", Kind.SWITCH, null, "build the screen in portrait"),
                Opt("restart", Kind.SWITCH, null, "cold start (stops the app first)"),
                Opt("user", Kind.VALUE, "id", "the copy of a dual app, as apps lists it (com.example@999: --user 999, or that whole name)"),
                Opt("asked", Kind.SWITCH, null, "the user is using this app on the main screen and has agreed when asked"),
                Opt("keep", Kind.SWITCH, null, "keep the screen's orientation and size as they are: no rebuild and no fitting it to the app (also when the app is not on it yet); an existing page of it is brought back. Not with --landscape/--portrait/--restart"),
            ),
            long = true,
            sum = "open an app and return the screen now",
        ),
        Cmd(
            name = "act",
            positional = "[\"step; step; …\"]",
            body = listOf(
                "do a stretch of steps (up to 40, separated by ; or newlines), returns four blocks. No steps = take a look (waits for the picture to settle, up to 3 s).",
                "steps:",
                "  tap <target> | press <target> [duration, e.g. 1.2s; a bare number is ms] | swipe x1 y1 x2 y2 [duration] | drag x1 y1 x2 y2 [x3 y3 …] [duration]",
                "  closed-loop gestures (judge while holding): press <target> hold until <cond> [max] (default 5s, max 10s) | drag x1 y1 x2 y2 […] [duration] hold until <cond> [max] | drag x1 y1 x2 y2 seek until <cond> [max] (2-point line in small steps, default 15s, max 30s); text:/gone: inside hold/seek must include in x1,y1,x2,y2; no swipe … until — use repeat { swipe … } until text:…",
                "  scroll up|down|left|right [#N | x y] | type <text> | type+ <text> (append) | type \"<text>\" slow [200ms] (one character at a time) | key <name> | key ctrl+a (shortcut: ctrl/shift/alt + key) | back | enter",
                "  Typing: type any text (Chinese, emoji too); the phone picks the way: accessibility write -> keys for ASCII -> clipboard paste (the phone writes the clipboard as the system shell and restores the user's clip, whatever is in front and whether the screen is on). Do not use your own clipboard or adb input, and do not ask the user to bring an app to the front or keep the screen on. type replaces what the box holds, type+ appends. If the box shows the text but the app did not accept it (submit says empty): type \"<text>\" paste (the app's own paste); for ASCII also type \"<text>\" keys; type \"<text>\" a11y uses accessibility only",
                "  wait <condition> [or <condition>] [max duration] | wait 2s | use <segment> [values…] [from N] | check \"<what to look at>\" [unless <condition>] (pauses with CHECKPOINT and storyboard so you can inspect and continue via use … from N)",
                "  target = x y | #N (number in the last [Now] list) | icon:<name> (a thing without words saved with note icon; supports +dx,+dy; refused, not guessed, when it cannot be told which one it is) | text on the screen (exact match first, then contains; a single number = tap that number on the screen)",
                "  words may hold * (any characters; the whole text must match: *Wi-Fi* holds Wi-Fi), in text:/gone: conditions too; words@N = the N-th place from the top (@-1 the last); words +dx,+dy = the point that far beside them (an icon, a switch); coordinates may be shares of the screen, 50% 80% (same place on any screen size)",
                "  flow: try <step> | try { steps } (not found or not as expected: skip and go on) | if <condition> [max] { … } [else { … } | else <step>] (the screen as it is, waits up to 1.5 s by default) | repeat 3 { … } | repeat [at most, max 50] { … } until <condition> (checked after each round, default 10, max 50). Braces may span lines and nest",
                "  keys: back enter tab del space esc search menu up down left right paste copy cut page_up page_down, or the numeric keycode of a key apps get (none the phone itself takes: home, volume, media, calls)",
                "After each action you may add until <condition> [or <condition>] [max duration, default 5s] (until text: must match text that newly appears after the action; text already on screen beforehand does not count); without it the picture is awaited to settle (up to 3 s; a picture left with only a small looping animation counts as settled); if after that wait (settled or timed out) it matches the picture before the action, it looks up to 1.5 s longer (not for type, edit keys or the in-between steps of --fast), timing from when the action finished: a change then is waited out and said as \"the screen changed late, X after the action, and settled at Y\" (or \"was still changing when time was up at Y\"); a --stop condition met meanwhile stops the stretch there, skips the rest and gives no NO_CHANGE; only a picture still unchanged is \"the screen did not change\" (NO_CHANGE: no change was seen in that time).",
                "conditions: text:<word> (newly appearing after action; * may match zero chars: 9* also matches 9%) | gone:<word> | icon:<name> | gone:icon:<name> | change[:x1,y1,x2,y2] | still[:region] (no motion at all) | stable (settled, small looping animation allowed) | color:x,y=#RRGGBB[~tolerance] | app:<package or screen name>",
                "A step that does not reach what it expects stops the stretch there, skips the rest, and the result is a failure (exit code 1, outcome=missed/refused):",
                "  until timed out; text not found on the screen; the same text in several places (AMBIGUOUS, every place is listed with its point: use coordinates); the element of #N is no longer where it was (STALE_ELEMENT);",
                "  type found no focused input box, or your text is not in the box afterwards. Tap the input box before type; in [Now] it is marked \"input focused\".",
                "Buttons that actually spend money (pay, place order, transfer) and apps the user set to \"confirm every time\" (plus the classes this agent's permission table sets to \"Ask me\", such as irreversible or sensitive actions): the phone asks the user, and the step is done only after the user allows it; classes set to \"Not allowed\" return SCOPE_DENIED (waits up to 60 s; no answer is CONFIRM_PENDING: tell the user to allow it on the phone, then send again).",
                "e.g. act \"tap Search; type headphones; key enter until text:All\"",
                "     act \"tap icon:play until gone:icon:play\"",
                "     act \"drag 300 900 800 900\" --watch 2s",
                "     act \"drag 200 1500 540 600 hold until color:540,600=#4CAF50 2s\"",
                "     act \"drag 100 800 980 800 seek until text:70 in 400,600,700,700\"",
                "     act \"press 540 1600 hold until text:9* in 300,1400,800,1500 8s\"",
                "     act --on \"text:Promo => tap 980,420\" \"tap OK until text:Done\"",
                "     act --on \"text:Tap me => tap Tap me x3\" --watch 10s",
                "     act \"tap Start until text:Running\" --hold",
                "     act --stop \"text:In stock\" --keep notify --for 2h",
            ),
            opts = listOf(
                Opt("stop", Kind.VALUE, "condition", "watched for the whole stretch; when met it stops and skips the rest"),
                Opt("on", Kind.VALUE, "cond => step", "short-range rule for this act only (1–3 rules, never persisted): when cond holds, run one step (tap / key back / scroll / wait duration only; optional x1–x3, default x1; cond cannot be stable / still; text: / gone: requires 2 consecutive independent readings with 500ms cooldown; rules never auto-confirm payments or ask-every-time apps)", repeatable = true),
                Opt("hold", Kind.SWITCH, null, "pause and verify the virtual screen's foreground app before sending the reply, resuming before the next command (max 120s, Android 14+ only; set default with note hold on). Note: starting on Android 15, pausing an actively refreshing app may cause the system to kill it; pausing only stops frame-timed apps (wall-clock apps skip ahead on resume) and active network connections may time out"),
                Opt("watch", Kind.DURATION, "duration", "keep looking this long after the steps (moving pictures); words are read as they change, not once the picture rests"),
                Opt("fast", Kind.SWITCH, null, "skip settle waits only between actions (games, rapid taps); the last step and each repeat iteration's until / settle wait still run"),
                Opt("bare", Kind.SWITCH, null, "this stretch skips the before/after steps kept for this app"),
                Opt("human", Kind.SWITCH, null, "human pacing: a random 0.2–2.6 s pause before each action, taps slightly off-centre inside the element, varied hold and swipe lengths, typing 1–3 characters at a time (for apps sensitive to machine timing; conditions are unchanged). To keep it on: note human on"),
                Opt("keep", Kind.VALUE, "notify|wake", "after this turn keep watching the --stop condition; when seen, notify the user (notify) or send the caller an event (wake, fetched with events), then end; survives a restart"),
                Opt("for", Kind.DURATION, "duration", "how long --keep watches (default 1 hour, at most 12 hours)"),
                Opt("save", Kind.VALUE, "name", "save these steps as a segment of this app, later: use <name>"),
                Opt("full", Kind.SWITCH, null, "always return a full reply this time; with no steps, replays the last act window with a full picture and all elements"),
                Opt("paused", Kind.SWITCH, null, "= --bare", deprecated = true),
                Opt("confirmed", Kind.SWITCH, null, "no longer has any effect: payment / irreversible steps are confirmed by the user on the phone", deprecated = true),
            ),
            long = true,
            sum = "run a stretch of steps on the screen (tap, swipe, type, wait) and return the screen now; no steps = look",
            mcp = "Run steps on the background screen; args is ONE semicolon-separated step string (max 40 steps; omit args to look). " +
                "Example: `tap Search until stable; type headphones until stable; key enter until text:All`. " +
                "Targets: screen text (`*wild*`, `Text@N`, `Text +dx,+dy`), `#N`, coords/`%`, or saved `icon:<name>`. " +
                "Write `until <cond>` on each action (`text:`, `gone:`, `icon:`, `gone:icon:`, `change`, `stable`, `app:`); failures stop and report `code`/`next`. " +
                "Payments and Ask-me actions require confirmation on the phone. " +
                "For closed-loop gestures, `try`/`if`/`repeat`, `check`, `use`, and key names, call `vscreen` with `command=\"help act\"`.",
            scopeOf = { a -> if (looksOnly(a)) Scope.LOOK else Scope.OPERATE },
            scopeNote = "an act with no steps, or only wait steps, needs just look",
        ),
        Cmd(
            name = "note",
            positional = "[text] | icon <name> #N|x1,y1,x2,y2 [desc] | icon <new name> icon:<old> | before \"<steps>\" | after \"<steps>\" | save <segment> \"<steps>\" | show <segment> | human on|off | reply quiet|full | hold on|off | delete <number|before|after|segment|icon:name>",
            body = listOf(
                "keep notes for the current app (no arguments = list notes, segments, icons and before/after steps). The next launch lists them, with who wrote each and for which app version.",
                "icon <name> #N [desc]: give a thing without words a name, by its number in [Now] or the number ask --area returns (a box x1,y1,x2,y2 works too). The words of its row are kept with it, so it is found again after scrolling; [Now] shows the name behind it, and tap/until/if icon:<name> use it. icon <new name> icon:<old> renames it, in the steps that use it too; note delete icon:<name> removes it.",
                "before / after: every act first does the before steps, and after acting and looking does the after steps (--bare skips them).",
                "e.g. for a picture that moves by itself (a game, a player) keep before = the steps that resume and after = the steps that pause, so it stands still while you think; for a popup shown on every visit keep before = the steps that close it.",
                "save: store or rewrite a segment without running it (taught lessons too); the steps are written as for act, with try / if / repeat, check, icon:<name>, * and @N; note lists each segment's full steps.",
                "show <segment>: display a saved segment's steps and its storyboard contact sheet when available.",
                "human on: every act on this app uses human pacing from now on (as act --human); off turns it off.",
                "reply quiet|full: save this agent's default reply mode (default quiet: short reply when expected; full: always return full four blocks); works without an open app.",
                "hold on|off: save whether this agent enables act --hold by default (default off, Android 14+ only; starting on Android 15, pausing an actively refreshing app may cause the system to kill it); works without an open app.",
            ),
            sum = "keep notes, saved segments, visual icons, before/after steps, or reply/hold defaults",
            mcp = "View or save shared notes, reusable segments, and textless visual icons for the current app (no args lists all). " +
                "Use `save <name> \"<steps>\"` for segments, `icon <name> #N [desc]` to name a button without words for `tap`/`until`/`if` `icon:<name>` (`delete icon:<name>` removes it), `show <name>` for steps + storyboard, or `before`/`after`/`human`/`reply`/`hold`. " +
                "Full reference: call `vscreen` with `command=\"help note\"`.",
        ),
        Cmd(
            name = "events",
            positional = "",
            body = listOf(
                "fetch events that watches (act --keep wake) sent when their condition was seen. Events are numbered and are deleted only at your next events call (nothing is lost if the connection drops in between).",
                "Without a running --keep wake watch in this session it does not wait and says so.",
            ),
            opts = listOf(
                Opt("wait", Kind.DURATION, "duration", "wait up to this long when there is none (default no wait, at most 120s)"),
                Opt("again", Kind.SWITCH, null, "return the previously fetched batch again"),
            ),
            scope = Scope.LOOK,
            screen = false,
        ),
        Cmd(
            name = "task",
            positional = "[task id] | cancel <task id> | recap | runs",
            body = listOf(
                "look at tasks started with --async: no argument lists this session's tasks; with a task id it returns the state, and the full result once finished; cancel stops it before its next step; runs lists this session's recent commands and their state (kept in memory only, cleared when the app restarts); recap summarizes this session's pages and steps without re-reading the screen (at most 600 chars).",
            ),
            opts = listOf(
                Opt("wait", Kind.DURATION, "duration", "wait up to this long while the task is unfinished (at most 120s)"),
            ),
            scope = Scope.LOOK,
            screen = false,
        ),
        Cmd(
            name = "tasks",
            positional = "",
            body = listOf(
                "list the app tasks on the screen now (the front one first): package, task id and whether it is in front. Use it to see whether the app is still there. Apps parked with handoff park are not on this screen and are not listed.",
            ),
            scope = Scope.LOOK,
        ),
        Cmd(
            name = "title",
            positional = "[text]",
            body = listOf(
                "show what you are doing on the floating window (up to 40 characters, for the user; no text = clear; cleared when this turn ends).",
            ),
            screen = false,
        ),
        Cmd(
            name = "permissions",
            positional = "",
            body = listOf(
                "this agent's permissions now: whether each class of action is allowed, confirmed each time or not allowed, when temporary allows end, which apps confirm every time, are blocked or read-only, and the fixed limits. Read it once before a task and plan by it; pass it on when the user asks. The phone checks every command against the same table before it runs.",
            ),
            scope = Scope.LOOK,
            screen = false,
            sum = "show this agent's permission settings",
        ),
        Cmd(
            name = "elevate",
            positional = "<class|level>",
            body = listOf(
                "ask the user ahead for more permission, with your reason: the phone shows a confirmation (notification -> fingerprint) and the user picks this turn, today or permanently. Classes caution/destroy/system/operate/rate, levels careful/free/free_system.",
                "A temporary permission ends by itself; payments cannot be asked for (each payment is confirmed on its own). A command that meets a Not allowed class brings up the same confirmation.",
            ),
            opts = listOf(
                Opt("why", Kind.VALUE, "reason", "why you need it (shown on the card, up to 120 characters)"),
                Opt("for", Kind.VALUE, "round|today|always", "the range you hope for (default round; the user may pick another)"),
            ),
            scope = Scope.LOOK,
            screen = false,
            sum = "ask the user for temporary or permanent extra permission (fingerprint on the phone)",
            sideEffects = true,
        ),
        Cmd(
            name = "done",
            positional = "",
            body = listOf(
                "this turn is finished: the screen pauses to save power at once, the page is kept 10 minutes, and other sessions can take over (without done, it ends after N quiet minutes, set in the app).",
                "When the service runs on demand: the screen closes in about 20 seconds together with its apps, then the service stops; the next command starts it again and you launch again. Hand a page meant for the user to the main screen with handoff out first.",
            ),
        ),
        Cmd(
            name = "keep",
            positional = "| off <name|all>",
            body = listOf(
                "list / stop watches that run after this turn (started with act --stop … --keep).",
                "See also act --hold (pause between turns): starting on Android 15, pausing an actively refreshing app may cause the system to kill it.",
            ),
            screen = false,
        ),
        Cmd(
            name = "stop",
            positional = "[package]",
            body = listOf("close the app on the screen."),
            opts = listOf(
                Opt("force", Kind.SWITCH, null, "stop the whole app (also on the main screen): the phone asks the user to confirm"),
            ),
            scopeOf = { a -> if (a.hasFlag("force")) Scope.SYSTEM else Scope.OPERATE },
            scopeNote = "--force needs system",
        ),
        Cmd(
            name = "release",
            positional = "",
            body = listOf("release the screen now and close its apps; this also ends the turn (no done needed). On demand, the service then stops by itself."),
        ),
        Cmd(
            name = "handoff",
            positional = "in [package] | out [package] | park <app> | unpark <app>",
            body = listOf(
                "in: move the app from the user's main screen to the background screen and carry on (returns four blocks; the phone asks the user to confirm); out: hand it back to the main screen when the user must act.",
                "handoff park <app>: move the app task to a hidden parking display; handoff unpark <app>: return it to the foreground. Look and act return APP_PARKED if the current target is still parked. Turn end, Stop or user takeover clears parked tasks.",
            ),
            opts = listOf(
                Opt("note", Kind.VALUE, "text", "what the notification to the user says on out"),
            ),
            scopeOf = { a -> if (a.positional.firstOrNull()?.lowercase() == "in") Scope.SYSTEM else Scope.OPERATE },
            scopeNote = "in needs system",
        ),
        Cmd(
            name = "sound",
            positional = "[list] | mute <app> | unmute <app> | plays <app> on|off | screen on|off",
            body = listOf(
                "app sound: list shows the apps silent now (and by whom), the ones currently heard, the ones muted by hand, the ones that keep sound on the screen, and whether screen muting is on; mute silences an app on every screen (until unmute); unmute gives its sound back; plays lets an app keep its sound on the screen; screen turns screen muting on or off. Sound already playing changes only when the app plays again.",
            ),
            scope = Scope.SYSTEM,
            screen = false,
            scopeOf = { a -> if ((a.positional.firstOrNull()?.lowercase() ?: "list") == "list") Scope.LOOK else Scope.SYSTEM },
            scopeNote = "list needs look only",
        ),
        Cmd(
            name = "ask",
            positional = "\"<question>\"",
            body = listOf(
                "ask the user on the phone (notification + the app's home page) and wait for the answer. Default --point: the user taps \"the one I mean\" on the screen's picture; you get the screen point and the element there (#N). Use it when a place is hard to put into words.",
                "An answer is information, not permission: payments still need the phone's confirmation.",
            ),
            opts = listOf(
                Opt("point", Kind.SWITCH, null, "tap once on the picture (default)"),
                Opt("area", Kind.SWITCH, null, "drag a box on the picture; returns the box and the elements in it"),
                Opt("field", Kind.SWITCH, null, "let the user confirm one result (supports labeled values, unlabeled value regions, and top/bottom page markers) without returning a full screenshot; when field.id is returned, re-read it with look --field <id> in the same session and display for up to 10 minutes"),
                Opt("choose", Kind.VALUE, "A|B|C", "choose one of 2–8 options"),
                Opt("text", Kind.SWITCH, null, "answer with a line of text"),
                Opt("wait", Kind.DURATION, "duration", "how long to wait (default 50s, at most 5m; no answer is ASK_PENDING, send the same ask again later for the answer)"),
            ),
            screen = false,
            long = true,
            sum = "ask the user on the phone; the user can tap what you mean on the screen's picture",
            mcp = "Ask the user on the phone and wait for their reply. Default taps a point on the live screen; set `area` for a box, `field` to confirm one result (labeled or unlabeled region) for re-reading via `vscreen_look` (`field`), `choose` for 2–8 options, or `text` for a line. " +
                "Answers are facts, not permission — payments still require phone confirmation.",
        ),
        Cmd(
            name = "teach",
            positional = "\"<what to show>\"",
            body = listOf(
                "ask the user to do it once on the background screen (a lesson): a request appears on the phone, the user takes over the screen, does it, reviews it, and it is saved as a segment of the app. Returns the segment name, steps, and a start-to-end storyboard contact sheet; then act \"use <name> <values>…\" runs it. Words the user typed become blanks {1} {2}… by default, and taps on saved icons record as tap icon:<name>.",
                "For flows that are hard to describe, keep failing, or the user knows better. Launch the app first, reset the page to a clean starting state (clear typed text, leftover results, dialogs), and look once before sending. After receiving a lesson, follow the reply's next to verify safely and refine; if use warns NOT_AT_START, check the storyboard and result before retrying or resetting.",
            ),
            opts = listOf(
                Opt("name", Kind.VALUE, "name", "suggested segment name (the user may change it)"),
                Opt("wait", Kind.DURATION, "duration", "how long to wait (default 50s, at most 5m; not done yet is ASK_PENDING, send the same teach again later for the result)"),
                Opt("again", Kind.SWITCH, null, "ask the user to show it again (without it, a teach that already has a result returns that result and does not ask again)"),
            ),
            screen = false,
            long = true,
            sum = "ask the user to show it once on the screen; saved as a segment you can replay",
            mcp = "Ask the user to demonstrate a hard or failing flow once on the background screen. Launch the app and reset to a clean starting state before calling. " +
                "Returns segment name, steps, and a start-to-end storyboard; follow the reply's `next` to verify (when safe to repeat) and refine (if `use` warns `NOT_AT_START`, it still runs — verify against the storyboard). " +
                "Full workflow: call `vscreen` with `command=\"help teach\"`.",
        ),
        Cmd(
            name = "live",
            positional = "[\"<task>\"] | stop",
            body = listOf(
                "hand a whole task to the realtime model the user is signed in to (OpenAI Skydive). It watches the background screen as a video and operates it by itself, then its closing words come back. Say what is wanted and what to report, not how to tap. What the screen shows goes to OpenAI and counts toward the user's own Skydive allowance, so keep small things for act.",
                "One task at a time, in a conversation of its own; the screen belongs to it meanwhile, and afterwards it is yours with the page left as it is (look with act without steps). With no argument: how your last task stands, or its result. stop ends it. Your permissions and the user's app rules hold for it too; payments and steps that cannot be undone are confirmed on the phone.",
            ),
            opts = listOf(
                Opt("app", Kind.VALUE, "app", "the app to begin in"),
                Opt("more", Kind.SWITCH, null, "go on with your last task: a correction while it works, the next step or an answer to its question afterwards (it remembers the conversation)"),
                Opt("wait", Kind.DURATION, "duration", "how long to wait for the result (default 50s, at most 5m; then LIVE_RUNNING, and live --wait 2m waits again)"),
            ),
            screen = false,
            long = true,
            sum = "hand a whole task to Skydive, the realtime model the user is signed in to, and get its answer",
            mcp = "Hand a whole task to Skydive (the user's own realtime model): it watches and operates the background screen by itself and its closing words come back. Say what is wanted and what to report. Omit `args` for the state or result of your last task; `stop` ends it.",
            scopeOf = { a -> if (a.positional.isEmpty()) Scope.LOOK else Scope.OPERATE },
            scopeNote = "without a task look is enough",
        ),
        Cmd(
            name = "schedule",
            positional = "[\"when\"] | off <name|all>",
            body = listOf(
                "book the times you will use the phone (for timed tasks): 3 minutes before each window the service is started, and the selected permission source (Shizuku or root) and the connection are checked; the user is notified if it is not ready, and the result is sent to this session as an event. With no argument: the schedules and whether it is ready now.",
                "Times: \"07:00\", \"07:00,19:30\", \"weekdays 08:30\", \"mon,wed,fri 21:00\", \"every 2h from 08:00 to 22:00\" (at least 30 minutes apart, at most 8 entries).",
            ),
            opts = listOf(
                Opt("name", Kind.VALUE, "name", "the schedule's name (the same name replaces it; default w1, w2…)"),
                Opt("for", Kind.DURATION, "duration", "how long each window stays up (default 10m, at most 30m)"),
            ),
            screen = false,
            sum = "book when a timed task will use the phone; it is started and checked before each time",
        ),
        Cmd(
            name = "status",
            positional = "",
            body = listOf("whether background operation works, the screen, permissions, app rules, watches running, commands in the queue."),
            scope = Scope.LOOK,
            screen = false,
        ),
        Cmd(
            name = "apps",
            positional = "[keyword]",
            body = listOf("installed apps and packages. A dual app (the phone's clone of an app) is listed as package@user; use that name everywhere an app is named."),
            scope = Scope.LOOK,
            screen = false,
        ),
        Cmd(
            name = "spots",
            positional = "[x1,y1,x2,y2]",
            body = listOf("find places without words: color spots (no model) and, with the icon detector on, buttons without words; lists them and a marked picture."),
            opts = listOf(Opt("color", Kind.VALUE, "#RRGGBB", "only this color")),
            scope = Scope.LOOK,
        ),
        Cmd(
            name = "look",
            positional = "[x1,y1,x2,y2]",
            body = listOf("ask for pictures: no argument is the screen now; a region zooms into it; --last/--from/--count looks back at the recording (one frame before each action, touches circled). Ask for more detail, another layout, no marks, or the next page. At most 8 pictures, about 3 MB a reply; --page for more."),
            opts = lookOpts() + Opt("field", Kind.VALUE, "id", "re-read one confirmed result using the field.id returned by ask --field (valid up to 10 minutes in the same session and display); cannot be combined with picture, region or replay options"),
            scope = Scope.LOOK,
        ),
        Cmd(
            name = "frames",
            positional = "",
            body = listOf("old form of look --last …: look back at the recording, by default the [Meanwhile] of the last reply."),
            opts = lookOpts(),
            scope = Scope.LOOK,
            hidden = true,
        ),
        Cmd(
            name = "zoom",
            positional = "x1,y1,x2,y2",
            body = listOf("old form of look x1,y1,x2,y2: zoom into a region (screen coordinates on the picture's edges)."),
            opts = listOf(
                Opt("scale", Kind.VALUE, "factor", "zoom factor (default follows the region size)"),
                detailOpt,
                marksOpt,
            ),
            scope = Scope.LOOK,
            hidden = true,
        ),
        Cmd(
            name = "collect",
            positional = "",
            body = listOf("scroll down page by page from here and collect every item (a card or list row is one item, deduplicated). Says when there is more above; --from-top goes to the top first."),
            opts = listOf(
                Opt("pages", Kind.VALUE, "count", "pages to go through at most (default 8, at most 40)"),
                Opt("from-top", Kind.SWITCH, null, "scroll back to the top of the page before collecting"),
                Opt("until", Kind.VALUE, "text", "stop when this text is seen"),
            ),
            long = true,
        ),
        Cmd(
            name = "video",
            positional = "[<from>-<to> | <length> | seek <time> | play | pause]",
            body = listOf(
                "watch the video on the screen: the phone plays it, looks and answers once. With no argument it goes through the whole video in 12 jumps (--count) and returns its length and a sheet with one picture and the words on it for each part: do this first, then pick the parts that matter.",
                "1:20-1:40 goes there and watches that stretch: a sheet of its scenes and the subtitles as lines with their times. 20s watches the next 20 seconds from here; without a player (an animation, a game, a page that moves) it films the screen. seek 1:20 goes to that moment and shows it. The video is paused afterwards, so nothing is missed while you think.",
                "Choose the pace: a stretch of 30s or more plays at 2x by itself, --speed 1 is for fast action, --every 0.2s takes pictures at a fixed rate (at least 0.1s apart) to see how something moves, --every 10s skims. Watch several short stretches rather than one long one. Full screen first gives larger pictures; turn danmaku off so they do not cover the subtitles. What is only spoken is not heard.",
            ),
            opts = listOf(
                Opt("every", Kind.DURATION, "interval", "one picture per interval (default: per scene)"),
                Opt("count", Kind.VALUE, "count", "at most so many pictures (12 parts, or 24 for a stretch; max 96)"),
                Opt("speed", Kind.VALUE, "factor", "0.25–4; held down for 2x where the player has no control for it"),
                Opt("detail", Kind.VALUE, "low|normal|high", "picture size"),
            ),
            long = true,
            sum = "watch a video: its whole course in one sheet, or a stretch with scenes and subtitles",
            mcp = "Watch the video on the screen in one call. No `args`: length and a picture per part (first). `1:20-1:40`: that stretch, scenes and timed subtitles. `20s`: from here. `seek 1:20`. Paused afterwards; speech is not heard.",
        ),
        Cmd(
            name = "fix",
            positional = "[code]",
            body = listOf("fix the problems listed in status and give sound back to apps left silent; each is checked again afterwards and fixed is that check. Steps that change system settings or open a settings page on the main screen: the phone asks the user to confirm."),
            opts = listOf(
                Opt("open", Kind.SWITCH, null, "when the user must act by hand, open the page on the main screen"),
            ),
            scope = Scope.SYSTEM,
            screen = false,
        ),
        Cmd(
            name = "diag",
            positional = "",
            body = listOf("export a diagnostic bundle (versions, status, recent logs and swallowed exceptions; none of your typed text or screenshots) as text, to hand to the developer when something is wrong."),
            scope = Scope.LOOK,
            screen = false,
        ),
    )

    private val byName: Map<String, Cmd> = commands.associateBy { it.name }
    fun of(name: String?): Cmd? = name?.let { byName[it] }

    /** Words the transport answers itself (no screen, no table entry needed for options). */
    val TRANSPORT_WORDS = setOf("guide", "remembered", "help")

    private val PASSIVE_ACT_FLAGS: Set<String> = setOf("full") + OffloadOutput.OUTPUT_FLAGS

    internal fun isPassiveReadOnly(argv: List<String>): Boolean {
        val sub = argv.firstOrNull()?.lowercase() ?: return true
        if (sub in TRANSPORT_WORDS || sub == "--help" || sub == "-h") return true
        if (argv.drop(1).any { it == "--help" || it == "-h" }) return true
        return when (sub) {
            "status", "diag", "apps", "permissions", "events" -> true
            "look", "zoom", "frames", "spots" -> true
            "task" -> argv.drop(1).firstOrNull { !it.startsWith("-") }?.lowercase() != "cancel"
            "sound" -> {
                val a1 = argv.drop(1).firstOrNull { !it.startsWith("-") }?.lowercase()
                a1 == null || a1 == "list"
            }
            "keep", "schedule", "live" -> argv.drop(1).none { !it.startsWith("-") }
            "act" -> argv.drop(1).all { a -> a.isBlank() || (a.startsWith("-") && a.trimStart('-').substringBefore('=') in PASSIVE_ACT_FLAGS) }
            else -> false
        }
    }

    /** Options every command takes (help, output shaping, reply language). */
    val GLOBAL_OPTIONS: Set<String> = setOf("help") + OffloadOutput.OUTPUT_FLAGS

    fun optionNames(sub: String): Set<String>? = of(sub)?.allOpts?.map { it.name }?.toSet()
    fun kindOf(sub: String, key: String): Kind? = of(sub)?.allOpts?.firstOrNull { it.name == key }?.kind
    val switches: Set<String> get() = commands.flatMap { it.allOpts }.filter { it.kind == Kind.SWITCH }.map { it.name }.toSet()
    val durations: Set<String> get() = commands.flatMap { it.allOpts }.filter { it.kind == Kind.DURATION }.map { it.name }.toSet()

    // ── help text ────────────────────────────────────────────────────────────

    private val head: String get() = tr(S.command_spec_vscreen_agent_vscreen_background_operati)

    private val rules: String get() = tr(S.command_spec_after_a_user_takeover_or)

    private const val LOOKUP = "One option or code: help act --hold / help codes <CODE>."

    /** `help all`. */
    fun fullHelp(): String = buildString {
        append(head).append('\n')
        commands.filterNot { it.hidden }.forEach { c -> c.help().forEach { append(it).append('\n') } }
        append("  guide\n        ").append(tr(S.command_spec_the_one_page_quick_usage)).append('\n')
        append("  help [all|codes|<topic>|<command>]\n        ").append(tr(S.command_spec_the_full_reference_the_code)).append(' ').append(LOOKUP).append('\n')
        append('\n').append(rules)
    }

    /** Commands kept only as old forms of another (listed once, at the end of the quick help). */
    internal val OLD_FORMS = mapOf("zoom" to "look x1,y1,x2,y2", "frames" to "look --last …")

    /** `help` (short), generated from the command table and step/condition enums. */
    fun quickHelp(): String = buildString {
        append(tr(S.command_spec_vscreen_agent_vscreen_operate_apps)).append('\n')
        for (c in commands) {
            if (c.hidden || c.name in OLD_FORMS) continue
            val use = (c.name + " " + c.positional).trim()
            append("  ").append(use.padEnd(24)).append("  ").append(c.summary.substringBefore(". ").trimEnd('.')).append('\n')
            if (c.name == "act") {
                append(tr(S.command_spec_steps)).append(Steps.STEPS_HELP).append('\n')
                append(tr(S.command_spec_target_x_y_n_number)).append(Steps.CONDS_HELP).append('\n')
                append("        ").append(c.allOpts.filter { !it.deprecated }.joinToString("  ") { it.usage() }).append('\n')
            }
        }
        append(tr(S.command_spec_old_forms)).append(OLD_FORMS.entries.joinToString("; ") { "${it.key} = ${it.value}" }).append('\n')
        append(LOOKUP).append('\n').append(tr(S.command_spec_success_is_in_the_exit))
    }

    /** `help <command>`; null when there is no such command. */
    fun helpFor(name: String): String? = of(name)?.help()?.joinToString("\n")

    fun helpFor(name: String, opt: String): String? {
        val key = opt.removePrefix("--")
        val option = of(name)?.allOpts?.firstOrNull { !it.deprecated && it.name == key } ?: return null
        return "$name ${option.usage()}: ${option.text}"
    }

    // ── generated reference (docs/REFERENCE.md) and MCP schemas ──────────────

    fun markdown(): String = buildString {
        for (c in commands) {
            append("### `").append(c.usageLine()).append("`\n\n")
            c.body.forEach { l -> append(if (l.startsWith("  ") || l.startsWith("    ")) "    $l\n" else "$l\n") }
            val opts = c.allOpts.filter { !it.deprecated }
            if (opts.isNotEmpty()) { append("\n"); opts.forEach { append("- `").append(it.usage()).append("` ").append(it.text).append('\n') } }
            append("\nscope: `").append(c.scope.key).append("`")
            if (c.scopeNote.isNotEmpty()) append(" (").append(c.scopeNote).append(")")
            if (c.screen) append(tr(S.command_spec_runs_in_the_screen_queue))
            append("\n\n")
        }
    }

    /** JSON schema (2020-12) of one command's arguments as an MCP tool input: `args` plus one property per option. */
    fun inputSchema(c: Cmd): JSONObject {
        val props = JSONObject()
        val req = JSONArray()
        if (c.positional.isNotEmpty()) {
            val optional = c.positional.startsWith("[") || c.positional.startsWith("|")
            props.put(
                "args",
                JSONObject().put("type", "string").put(
                    "description",
                    tr(S.command_spec_one_string_not_an_array) + c.positional.replace("\"", "") +
                        (if (optional) tr(S.command_spec_optional) else ""),
                ),
            )
            if (!optional) req.put("args")
        }
        for (o in c.allOpts.filter { !it.deprecated }) {
            val prop = if (o.repeatable) {
                JSONObject()
                    .put(
                        "oneOf",
                        JSONArray()
                            .put(JSONObject().put("type", "string"))
                            .put(JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))),
                    )
                    .put("description", o.text)
            } else {
                JSONObject()
                    .put("type", if (o.kind == Kind.SWITCH) "boolean" else "string")
                    .put("description", o.text)
            }
            props.put(o.name.replace('-', '_'), prop)
        }
        props.put("session", JSONObject().put("type", "string").put("description", tr(S.command_spec_optional_session_name)))
        return JSONObject()
            .put("\$schema", "https://json-schema.org/draft/2020-12/schema")
            .put("type", "object")
            .put("properties", props)
            .also { if (req.length() > 0) it.put("required", req) }
    }

    private fun singleTextArg(s: String): String {
        val t = s.trim()
        if (t.length >= 2 && ((t.startsWith('"') && t.endsWith('"') && '"' !in t.substring(1, t.length - 1)) ||
                (t.startsWith('\'') && t.endsWith('\'') && '\'' !in t.substring(1, t.length - 1)))) {
            return t.substring(1, t.length - 1)
        }
        return t
    }

    fun argvOf(c: Cmd, args: String?, options: JSONObject?): List<String> {
        val out = arrayListOf(c.name)
        args?.takeIf { it.isNotBlank() }?.let { a ->
            when (c.name) {
                "act", "title", "launch" -> out += a
                "ask", "teach", "live" -> out += singleTextArg(a)
                else -> out += com.kilon.agentvscreen.api.ApiServer.splitCommand(a)
            }
        }
        if (options != null) for (o in c.allOpts) {
            val k = listOf(o.name, o.name.replace('-', '_')).firstOrNull { options.has(it) } ?: continue
            if (o.name == "field" && (c.name == "ask" || c.name == "look")) {
                val input = options.opt(k)
                val unset = input == null || input == org.json.JSONObject.NULL || input == false ||
                    (input is String && (input.isBlank() || input.equals("null", true) || input.equals("false", true)))
                when {
                    unset -> {}
                    c.name == "look" -> out += "--field=" + ((input as? String)?.takeUnless { it.startsWith("-") }.orEmpty())
                    input == true || (input is String && input.equals("true", true)) -> out += "--field"
                    else -> out += "--field="
                }
                continue
            }
            if (o.kind == Kind.SWITCH) {
                if (options.optBoolean(k, false)) out += "--${o.name}"
            } else {
                val v = options.opt(k)
                if (v is JSONArray) {
                    for (idx in 0 until v.length()) {
                        v.optString(idx).takeIf { it.isNotEmpty() && it != "null" }?.let { out += "--${o.name}"; out += it }
                    }
                } else {
                    v?.toString()?.takeIf { it.isNotEmpty() && it != "null" }?.let { out += "--${o.name}"; out += it }
                }
            }
        }
        return out
    }
}

private val detailOpt = CommandSpec.Opt("detail", CommandSpec.Kind.VALUE, "detail", "low, normal (default) or high")
private val marksOpt = CommandSpec.Opt("marks", CommandSpec.Kind.VALUE, "on|off", "ruler and touch circles on the picture (default on)")
private fun lookOpts() = listOf(
    CommandSpec.Opt("last", CommandSpec.Kind.DURATION, "duration", "this long up to now (e.g. 30s, 2m)"),
    CommandSpec.Opt("from", CommandSpec.Kind.VALUE, "time", "start this long ago (20s) or at a clock time (14:03:10)"),
    CommandSpec.Opt("to", CommandSpec.Kind.VALUE, "time", "end this long ago or at a clock time (default now)"),
    CommandSpec.Opt("count", CommandSpec.Kind.VALUE, "count", "at most this many frames (default 12, at most 96)"),
    CommandSpec.Opt("every", CommandSpec.Kind.DURATION, "interval", "take one every interval (e.g. 0.5s), repeats left out"),
    CommandSpec.Opt("page", CommandSpec.Kind.VALUE, "page", "which page when there are more than 8 pictures"),
    detailOpt,
    CommandSpec.Opt("layout", CommandSpec.Kind.VALUE, "layout", "auto (default), single (one frame each), strip (6 in a row) or 3x4"),
    marksOpt,
    CommandSpec.Opt("big", CommandSpec.Kind.SWITCH, null, "same as --detail high", deprecated = true),
)
