package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.cmd.CommandSpec

/**
 * Single canonical English source of truth for what an agent can do with Agent-VScreen and when to reach for each.
 *
 * Progressive disclosure role:
 *  - L0 ([AgentGuide.memoryFor], Operit [AgentGuide.advice]): [whenText] -> [can] (high-recall discovery index, not a manual).
 *  - L1 ([AgentGuide.guide], `/skill`, MCP `serverInstructions`): topic index carries every [whenText].
 *  - L2 ([AgentGuide.topic]): [how] provides the scenario recipe alongside command references.
 *  - L3 ([AgentNews.notice]): [changed] + one-line [news] triggers a full L0 memory refresh for older agents.
 *
 * AbilitiesTest verifies every command in [CommandSpec] belongs to exactly one ability, and keeps generated blocks in
 * `API.md` and `integrations/operit` in sync.
 */
object Abilities {
    class Ability(
        val id: String,
        /** Version code it first shipped in, and the last one whose change matters to an agent (news, note refresh). */
        val since: Int,
        val changed: Int,
        /** The situation, in the user's terms. */
        val whenText: String,
        /** What the agent does about it, one short line naming the command (L0). */
        val can: String,
        /** Scenario recipe for L2 topic help (`help <topic>`). */
        val how: String,
        /** The commands this ability owns (each command belongs to exactly one ability). */
        val commands: List<String>,
        /** One-line update notice for [AgentNews] when [changed] > ack; empty if the refreshed note says enough. */
        val news: String = "",
    )

    val all: List<Ability> = listOf(
        Ability(
            id = "operate", since = 1, changed = 79,
            whenText = "the user wants anything done on the phone: open an app, look something up, read a page, fill a form, test an app…",
            can = "`vscreen launch <app>` opens it and looks, `vscreen act \"<steps>\"` runs steps and verifies the result",
            how = "Follow the loop in the core guide. Add `--async` for long work and fetch it with `vscreen task <id> --wait 60s`. Let the user see what you are doing: `vscreen title \"searching headphones\"`. When finished: `vscreen done` (screen freed, page kept; on demand the screen closes in about 20 s and the service stops after it); `vscreen stop` closes the app on the screen, `vscreen release` closes the screen and its apps at once and ends the turn. Unknown package: `vscreen apps <keyword>`.",
            commands = listOf("launch", "act", "title", "done", "stop", "release", "apps", "task"),
            news = "When the service runs on demand it shuts down after you finish: after done the screen closes in about 20 s with its apps, release closes it at once, and the next command wakes it cleanly (re-launch needed). Hand pages meant for the user to the main screen with handoff out first.",
        ),
        Ability(
            id = "live", since = 118, changed = 118,
            whenText = "the user asks for Skydive, or a long visual task needs no check at each step",
            can = "`vscreen live \"<task>\"` hands it to Skydive, the user's realtime model, and returns its answer",
            how = "`vscreen live \"find the cheapest … and report name and price\" --app <app>`: say what is wanted and what to report back; Skydive looks and taps by itself. It waits 50 s; on `LIVE_RUNNING` go on with `vscreen live --wait 2m` (or start it with `--async`). `vscreen live \"…\" --more` corrects it while it works, or asks the next thing in the same conversation. Check the result with `vscreen act` (no steps). `LIVE_OFF` means the user has not set it up: do it yourself. It uses the user's own allowance, so not for a tap or two.",
            commands = listOf("live"),
            news = "New: live hands a whole task to Skydive, the realtime model the user is signed in to, and returns its answer.",
        ),
        Ability(
            id = "schedule", since = 14, changed = 43,
            whenText = "anything timed that will use the phone: the user asks for daily or at 8:00 (check-ins, periodic checks), or I set up my own timer, cron or reminder",
            can = "set both: my timer wakes me, not the phone. Book the same time with `vscreen schedule \"<when>\" --name <name>`; change or cancel both together",
            how = "The phone's part is \"it will be usable then\": `vscreen schedule \"07:00\"` (also `\"weekdays 08:30\"`, `\"mon,wed,fri 21:00\"`, `\"every 2h from 08:00 to 22:00\"`, once only `\"today 10:30\"`), `--name checkin` to name it, `--for 20m` for the window; `vscreen schedule` lists them, `vscreen schedule off <name>` cancels. What wakes you is your own timer (scheduled task, cron, automation): set up both, then tell the user. If you have no timer, say so plainly; a condition can still be watched with `act --stop <condition> --keep notify`. Each time you wake, read `ready` in `vscreen status`; if false, pass readiness.blocking on to the user.",
            commands = listOf("schedule"),
            news = "Timer rule: whenever you set up anything timed that will use the phone, book the same time with `vscreen schedule`; your timer does not wake the phone.",
        ),
        Ability(
            id = "watch", since = 1, changed = 43,
            whenText = "something will happen later: back in stock, a price drop, a reply, a download finishing; or I want to look again in a while",
            can = "`vscreen act --stop \"text:In stock\" --keep notify` makes the phone keep watching and notify the user when seen (`--keep wake` wakes me; fetch with `vscreen events`)",
            how = "`vscreen act --stop \"text:In stock\" --keep notify --for 2h`: keeps watching after this turn and notifies the user when seen, surviving a restart; `--keep wake` sends you an event, fetched with `vscreen events --wait 60s`. `vscreen keep` lists watches, `vscreen keep off <name>` stops one. Tell the user what you watch, for how long and what happens when seen.",
            commands = listOf("keep", "events"),
            news = "Waiting rule: don't loop sleep-then-look yourself; let the phone watch (--keep) and fetch with `vscreen events --wait`.",
        ),
        Ability(
            id = "collect", since = 1, changed = 34,
            whenText = "a long list or a whole page has to be read (all orders, a chat history, search results, comments)",
            can = "`vscreen collect --pages 10` pages through it and returns every item once",
            how = "`vscreen collect --pages 10` (`--from-top` starts at the top, `--until <text>` stops when seen). It says whether the list really ended or may still be loading.",
            commands = listOf("collect"),
        ),
        Ability(
            id = "video", since = 128, changed = 128,
            whenText = "a video has to be watched, or something moves too fast for single pictures",
            can = "`vscreen video` shows the whole video in one sheet, `vscreen video 1:20-1:40` watches a part with its subtitles",
            how = "Open the video and its full screen page, turn danmaku off, then `vscreen video` (no argument): length, one picture and the words for each part. Pick the parts that matter and watch them: `vscreen video 1:20-2:10` (2x by itself from 30 s on; `--speed 1` for fast action, `--every 0.2s` to see a movement, `--every 10s` to skim). `vscreen video seek 1:35` goes to one moment and shows it. Never watch with repeated `wait` and `look`. Where the page offers a transcript or an AI summary, reading that is quicker. Spoken words without subtitles are not heard: say so instead of guessing.",
            commands = listOf("video"),
            news = "New: video watches a video in one call: the whole course in one sheet, then any stretch with scenes and timed subtitles.",
        ),
        Ability(
            id = "ask", since = 14, changed = 113,
            whenText = "it is unclear which thing on the screen the user means, the user should pick one, or I need the user to confirm one result to re-read later",
            can = "`vscreen ask \"Which one?\"` lets the user point it out; for one result use `vscreen ask --field`, then re-read via `vscreen look --field <id>`",
            how = "`vscreen ask \"Which one?\"`: default `--point` lets the user tap on the live screen (they may scroll first) and returns coordinates and `#N`; `--area` drags a box; `--field` lets the user confirm one value (supports labeled values, unlabeled value regions, and top/bottom page markers) and returns only that result without a full screenshot — when `field.id` is returned, re-read it with `vscreen look --field <id>` in the same session and display for up to 10 min (re-ask if expired or the page changed); `--choose \"A|B\"` picks one; `--text` gets a line. Waits 50 s by default: on `ASK_PENDING`, tell the user to answer on the phone and resend the same ask unchanged. On `USER_FEEDBACK`, adjust to the user's verbatim words instead of asking again. Answers are facts, not permission: payments still confirm on the phone.",
            commands = listOf("ask"),
            news = "Confirm and re-read one result without full screenshots: ask --field, then look --field <id> when an id is returned.",
        ),
        Ability(
            id = "teach", since = 20, changed = 123,
            whenText = "a flow is hard to describe, keeps failing, or the user knows better how to do it",
            can = "`vscreen teach \"what to show\"` asks the user to demonstrate once, returning a reusable segment and storyboard; replay with `vscreen act \"use <name> <values>\"`",
            how = "Launch the app first and reset the page to a clean starting state (clear your typed text, leftover results, dialogs or filters), look once, then send `vscreen teach \"what to show\" --name <suggested>`. The user demonstrates, reviews and saves; you receive the segment name, steps and a start-to-end storyboard contact sheet (a button without words is kept with the lesson as an icon and recorded as `tap icon:<name>`). Replaying `act \"use <name> <values>…\"` compares the starting page and clean initial state and attaches a non-blocking `NOT_AT_START` warning with the storyboard if they differ (steps still run so slightly different pages can reuse a flow). After receiving a lesson, follow the reply's `next` to verify safely (never re-execute payments, sends or irreversible actions just to test), generalise with `{1}` / `*wildcards*` / `check`, name the icons it kept (`note icon <new name> icon:<old>`), save back with `note save` and re-check (`note show <name>` shows steps and storyboard).",
            commands = listOf("teach"),
            news = "Buttons without words shown in a lesson are kept as icons and tapped by name; follow the teach reply's next to verify safely and refine.",
        ),
        Ability(
            id = "notes", since = 1, changed = 123,
            whenText = "the same app comes up repeatedly: fixed entry, recurring popups, textless icons, or machine-timing sensitivity",
            can = "`vscreen note` keeps app notes, `note save` stores steps, `note icon` saves textless buttons for `tap icon:<name>`",
            how = "`vscreen note <one sentence>` keeps a shared lesson; `vscreen note icon <name> #N [desc]` names a button without words by its number in `[Now]`, or by the number `ask --area` returns; it is kept with the words of its row, found again after scrolling, shown by name in `[Now]`, and used by `tap`/`until`/`if` `icon:<name>`. When it cannot be told which one is meant nothing is tapped and the reply lists the places (`note icon <new name> icon:<old>` renames, `note delete icon:<name>` removes); `vscreen note save <name> \"steps\"` stores a segment (or add `--save <name>` to `act`); `note before`/`after` run around every `act`; `note human on` keeps human pacing; `note show <segment>` shows steps and storyboard. Put `check \"what to look at\" [unless <cond>]` in a segment to pause (`CHECKPOINT`) with the storyboard for visual comparison, then continue via `use <name> … from N`.",
            commands = listOf("note"),
            news = "Name a button without words with note icon <name> #N; tap icon:<name> finds it after scrolling and refuses instead of guessing.",
        ),
        Ability(
            id = "handoff", since = 1, changed = 35,
            whenText = "a step only the user can do (password, code, face, scanning), or the app I need is the one the user is using",
            can = "`vscreen handoff out` puts the app on the user's screen with what to do; `vscreen handoff in` takes the app from the user's screen",
            how = "`vscreen handoff out --note \"enter the code\"` puts the app on the main screen; when the user is done, `handoff in` or launch again. `handoff in` is confirmed by the user on the phone. For an app the user is using on the main screen, launch returns `APP_IN_USE`: ask with `vscreen ask` first, then `launch <app> --asked` (a separate copy) or `handoff in` (from their page) once they agree. When the user opens the app you are using on the main screen, actions return `APP_WITH_USER`; wait for `handback` with `vscreen events --wait` before going on.",
            commands = listOf("handoff"),
            news = "For an app in use on the main screen, launch returns APP_IN_USE: ask first, then add --asked or use handoff in; on APP_WITH_USER wait for handback via events --wait.",
        ),
        Ability(
            id = "sound", since = 46, changed = 46,
            whenText = "an app has no sound, or the user wants an app muted or its sound back",
            can = "`vscreen sound` shows it, `sound mute|unmute <app>` mutes or unmutes",
            how = "`vscreen sound` lists apps silent now (`why`: `on_screen`, `muted_by_hand`, `left_silent`, `clone`), apps currently heard, apps muted by hand, apps that keep sound on the background screen, and whether screen muting is on. `sound unmute <app>` restores sound on both package and UID records; `sound mute <app>` silences on every screen until unmuted; `sound plays <app> on|off` allows sound on the background screen; `sound screen on|off` toggles background-screen muting. Audio already playing changes only when the app plays again.",
            commands = listOf("sound"),
            news = "New command sound: inspect and manage app muting (mute / unmute / plays / screen).",
        ),
        Ability(
            id = "park", since = 56, changed = 56,
            whenText = "switch or park apps",
            can = "`vscreen tasks` lists tasks; `launch --keep` switches without reopening; `handoff park/unpark` sets aside or restores apps",
            how = "`vscreen tasks` lists package, task ID and foreground status of apps on the screen. `vscreen launch <app> --keep` switches to an existing page or starts the app without rebuilding the screen. `vscreen handoff park <app>` moves its task to a hidden parking display; `vscreen handoff unpark <app>` brings it back. Look and act return `APP_PARKED` if the current target is parked. Parked tasks close at turn end, on Stop, or on user takeover.",
            commands = listOf("tasks"),
            news = "New: tasks, launch --keep and handoff park/unpark to list, switch or park screen tasks.",
        ),
        Ability(
            id = "elevate", since = 68, changed = 68,
            whenText = "the task needs more than my permission (uninstalling, system actions…)",
            can = "`vscreen permissions` shows mine, `vscreen elevate <class> --why <reason>` asks",
            how = "Before a task, read your permissions with `vscreen permissions` (also in `status`), plan by them and report them plainly when asked. When you need more, ask upfront: `vscreen elevate destroy --why \"uninstall the 3 apps you named\"`. Classes: `operate`/`caution`/`destroy`/`system`/`rate`; levels: `careful`/`free`/`free_system`. `--for round|today|always` is the range you request (the user may pick another on the fingerprint card). On `USER_DENIED`, tell the user and never work around it. On `NEEDS_CONFIRM`, ask the user to confirm on the phone and resend. Payments cannot be elevated.",
            commands = listOf("permissions", "elevate"),
            news = "New: permissions inspects your policy; elevate requests temporary or permanent extra permission confirmed by fingerprint on the phone.",
        ),
        Ability(
            id = "look", since = 1, changed = 36,
            whenText = "the text is too small or an icon, or there is no text at all (games, canvas, charts), or I need to see what just happened",
            can = "`vscreen look` asks for pictures: the screen now, a region up close, or the recording; `vscreen spots` finds tappable color patches",
            how = "Replies attach a compact picture only when the screen changed or something failed; call `vscreen look` (`--detail high` for sharper), `vscreen look x1,y1,x2,y2` to zoom a region, or `vscreen look --last 30s` to replay (`--every 0.3s`, `--from 14:03:10`, `--layout single|strip|3x4`, `--marks off`, `--page 2` past 8 pictures). `vscreen spots` finds color patches locally (`--color #RRGGBB`) and, when the user has the icon detector on, buttons without words.",
            commands = listOf("look", "zoom", "spots", "frames"),
            news = "Use single-word `--layout 3x4`; replies attach a picture only when the screen changed or failed.",
        ),
        Ability(
            id = "trouble", since = 1, changed = 47,
            whenText = "the phone cannot be reached, commands keep failing, or something odd happens",
            can = "Tell off from broken first: not running, service off or hidden is the user's choice; check `vscreen status` for ready=false and repair with `vscreen fix`",
            how = "When a command says Agent-VScreen is not running, the service is off (`DISABLED`) or access is blocked, that is the user's choice: ask the user to open the app or turn the service on instead of repairing. Only `vscreen status` with `ready=false` is a fault (`readiness.blocking` and `remote.user_action` say what to do): `vscreen fix` repairs listed items and restores apps left muted; `vscreen diag` exports diagnostics for the developer.",
            commands = listOf("status", "fix", "diag"),
            news = "vscreen fix without arguments also restores apps left muted and can restart the foreground service or built-in Tailscale; fixed reflects a post-fix re-check.",
        ),
    )

    /** Which ability a command belongs to (null = not disclosed: AbilitiesTest fails on that). */
    fun of(command: String): Ability? = all.firstOrNull { command in it.commands }

    /** Abilities whose disclosure changed after [code]: added or reworded. */
    fun changedSince(code: Int): List<Ability> = all.filter { it.changed > code || it.since > code }

    /** The commands nobody tells agents about (must stay empty). */
    fun undisclosed(): List<String> = CommandSpec.commands.map { it.name }.filter { of(it) == null }

    /** Adapt CLI phrasing (`vscreen <cmd>`) for MCP or HTTP callers. */
    fun forVia(text: String, via: Via): String = when (via) {
        Via.CLI -> text
        Via.MCP, Via.HTTP -> text.replace("`vscreen ", "`").replace("vscreen ", "")
    }

    enum class Via { CLI, MCP, HTTP }
}
