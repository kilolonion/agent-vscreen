# Agent-VScreen Command and Code Reference

> Generated from the command and code tables in the source; do not edit by hand.

## Commands

### `launch <app name|package> [--landscape] [--portrait] [--restart] [--user <id>] [--asked] [--keep] [--async]`

open an app (if not found, apps <keyword>). By default the screen fits the app; --keep switches to the existing page without rebuilding.
Returns four blocks; [Done] also lists the notes, saved segments, saved icons and before/after steps kept for this app.

- `--landscape` build the screen in landscape
- `--portrait` build the screen in portrait
- `--restart` cold start (stops the app first)
- `--user <id>` the copy of a dual app, as apps lists it (com.example@999: --user 999, or that whole name)
- `--asked` the user is using this app on the main screen and has agreed when asked
- `--keep` keep the screen's orientation and size as they are: no rebuild and no fitting it to the app (also when the app is not on it yet); an existing page of it is brought back. Not with --landscape/--portrait/--restart
- `--async` do not wait for it: returns a task id at once, fetch the result later with task <id> (for long operations or short connection timeouts)

scope: `operate` · runs in the screen queue

### `act ["step; step; …"] [--stop <condition>] [--on <cond => step>] [--hold] [--watch <duration>] [--fast] [--bare] [--human] [--keep <notify|wake>] [--for <duration>] [--save <name>] [--full] [--async]`

do a stretch of steps (up to 40, separated by ; or newlines), returns four blocks. No steps = take a look (waits for the picture to settle, up to 3 s).
steps:
      tap <target> | press <target> [duration, e.g. 1.2s; a bare number is ms] | swipe x1 y1 x2 y2 [duration] | drag x1 y1 x2 y2 [x3 y3 …] [duration]
      closed-loop gestures (judge while holding): press <target> hold until <cond> [max] (default 5s, max 10s) | drag x1 y1 x2 y2 […] [duration] hold until <cond> [max] | drag x1 y1 x2 y2 seek until <cond> [max] (2-point line in small steps, default 15s, max 30s); text:/gone: inside hold/seek must include in x1,y1,x2,y2; no swipe … until — use repeat { swipe … } until text:…
      scroll up|down|left|right [#N | x y] | type <text> | type+ <text> (append) | type "<text>" slow [200ms] (one character at a time) | key <name> | key ctrl+a (shortcut: ctrl/shift/alt + key) | back | enter
      Typing: type any text (Chinese, emoji too); the phone picks the way: accessibility write -> keys for ASCII -> clipboard paste (the phone writes the clipboard as the system shell and restores the user's clip, whatever is in front and whether the screen is on). Do not use your own clipboard or adb input, and do not ask the user to bring an app to the front or keep the screen on. type replaces what the box holds, type+ appends. If the box shows the text but the app did not accept it (submit says empty): type "<text>" paste (the app's own paste); for ASCII also type "<text>" keys; type "<text>" a11y uses accessibility only
      wait <condition> [or <condition>] [max duration] | wait 2s | use <segment> [values…] [from N] | check "<what to look at>" [unless <condition>] (pauses with CHECKPOINT and storyboard so you can inspect and continue via use … from N)
      target = x y | #N (number in the last [Now] list) | icon:<name> (a thing without words saved with note icon; supports +dx,+dy; refused, not guessed, when it cannot be told which one it is) | text on the screen (exact match first, then contains; a single number = tap that number on the screen)
      words may hold * (any characters; the whole text must match: *Wi-Fi* holds Wi-Fi), in text:/gone: conditions too; words@N = the N-th place from the top (@-1 the last); words +dx,+dy = the point that far beside them (an icon, a switch); coordinates may be shares of the screen, 50% 80% (same place on any screen size)
      flow: try <step> | try { steps } (not found or not as expected: skip and go on) | if <condition> [max] { … } [else { … } | else <step>] (the screen as it is, waits up to 1.5 s by default) | repeat 3 { … } | repeat [at most, max 50] { … } until <condition> (checked after each round, default 10, max 50). Braces may span lines and nest
      keys: back enter tab del space esc search menu up down left right paste copy cut page_up page_down, or the numeric keycode of a key apps get (none the phone itself takes: home, volume, media, calls)
After each action you may add until <condition> [or <condition>] [max duration, default 5s] (until text: must match text that newly appears after the action; text already on screen beforehand does not count); without it the picture is awaited to settle (up to 3 s; a picture left with only a small looping animation counts as settled); if after that wait (settled or timed out) it matches the picture before the action, it looks up to 1.5 s longer (not for type, edit keys or the in-between steps of --fast), timing from when the action finished: a change then is waited out and said as "the screen changed late, X after the action, and settled at Y" (or "was still changing when time was up at Y"); a --stop condition met meanwhile stops the stretch there, skips the rest and gives no NO_CHANGE; only a picture still unchanged is "the screen did not change" (NO_CHANGE: no change was seen in that time).
conditions: text:<word> (newly appearing after action; * may match zero chars: 9* also matches 9%) | gone:<word> | icon:<name> | gone:icon:<name> | change[:x1,y1,x2,y2] | still[:region] (no motion at all) | stable (settled, small looping animation allowed) | color:x,y=#RRGGBB[~tolerance] | app:<package or screen name>
A step that does not reach what it expects stops the stretch there, skips the rest, and the result is a failure (exit code 1, outcome=missed/refused):
      until timed out; text not found on the screen; the same text in several places (AMBIGUOUS, every place is listed with its point: use coordinates); the element of #N is no longer where it was (STALE_ELEMENT);
      type found no focused input box, or your text is not in the box afterwards. Tap the input box before type; in [Now] it is marked "input focused".
Buttons that actually spend money (pay, place order, transfer) and apps the user set to "confirm every time" (plus the classes this agent's permission table sets to "Ask me", such as irreversible or sensitive actions): the phone asks the user, and the step is done only after the user allows it; classes set to "Not allowed" return SCOPE_DENIED (waits up to 60 s; no answer is CONFIRM_PENDING: tell the user to allow it on the phone, then send again).
e.g. act "tap Search; type headphones; key enter until text:All"
         act "tap icon:play until gone:icon:play"
         act "drag 300 900 800 900" --watch 2s
         act "drag 200 1500 540 600 hold until color:540,600=#4CAF50 2s"
         act "drag 100 800 980 800 seek until text:70 in 400,600,700,700"
         act "press 540 1600 hold until text:9* in 300,1400,800,1500 8s"
         act --on "text:Promo => tap 980,420" "tap OK until text:Done"
         act --on "text:Tap me => tap Tap me x3" --watch 10s
         act "tap Start until text:Running" --hold
         act --stop "text:In stock" --keep notify --for 2h

- `--stop <condition>` watched for the whole stretch; when met it stops and skips the rest
- `--on <cond => step>` short-range rule for this act only (1–3 rules, never persisted): when cond holds, run one step (tap / key back / scroll / wait duration only; optional x1–x3, default x1; cond cannot be stable / still; text: / gone: requires 2 consecutive independent readings with 500ms cooldown; rules never auto-confirm payments or ask-every-time apps)
- `--hold` pause and verify the virtual screen's foreground app before sending the reply, resuming before the next command (max 120s, Android 14+ only; set default with note hold on). Note: starting on Android 15, pausing an actively refreshing app may cause the system to kill it; pausing only stops frame-timed apps (wall-clock apps skip ahead on resume) and active network connections may time out
- `--watch <duration>` keep looking this long after the steps (moving pictures); words are read as they change, not once the picture rests
- `--fast` skip settle waits only between actions (games, rapid taps); the last step and each repeat iteration's until / settle wait still run
- `--bare` this stretch skips the before/after steps kept for this app
- `--human` human pacing: a random 0.2–2.6 s pause before each action, taps slightly off-centre inside the element, varied hold and swipe lengths, typing 1–3 characters at a time (for apps sensitive to machine timing; conditions are unchanged). To keep it on: note human on
- `--keep <notify|wake>` after this turn keep watching the --stop condition; when seen, notify the user (notify) or send the caller an event (wake, fetched with events), then end; survives a restart
- `--for <duration>` how long --keep watches (default 1 hour, at most 12 hours)
- `--save <name>` save these steps as a segment of this app, later: use <name>
- `--full` always return a full reply this time; with no steps, replays the last act window with a full picture and all elements
- `--async` do not wait for it: returns a task id at once, fetch the result later with task <id> (for long operations or short connection timeouts)

scope: `operate` (an act with no steps, or only wait steps, needs just look) · runs in the screen queue

### `note [text] | icon <name> #N|x1,y1,x2,y2 [desc] | icon <new name> icon:<old> | before "<steps>" | after "<steps>" | save <segment> "<steps>" | show <segment> | human on|off | reply quiet|full | hold on|off | delete <number|before|after|segment|icon:name>`

keep notes for the current app (no arguments = list notes, segments, icons and before/after steps). The next launch lists them, with who wrote each and for which app version.
icon <name> #N [desc]: give a thing without words a name, by its number in [Now] or the number ask --area returns (a box x1,y1,x2,y2 works too). The words of its row are kept with it, so it is found again after scrolling; [Now] shows the name behind it, and tap/until/if icon:<name> use it. icon <new name> icon:<old> renames it, in the steps that use it too; note delete icon:<name> removes it.
before / after: every act first does the before steps, and after acting and looking does the after steps (--bare skips them).
e.g. for a picture that moves by itself (a game, a player) keep before = the steps that resume and after = the steps that pause, so it stands still while you think; for a popup shown on every visit keep before = the steps that close it.
save: store or rewrite a segment without running it (taught lessons too); the steps are written as for act, with try / if / repeat, check, icon:<name>, * and @N; note lists each segment's full steps.
show <segment>: display a saved segment's steps and its storyboard contact sheet when available.
human on: every act on this app uses human pacing from now on (as act --human); off turns it off.
reply quiet|full: save this agent's default reply mode (default quiet: short reply when expected; full: always return full four blocks); works without an open app.
hold on|off: save whether this agent enables act --hold by default (default off, Android 14+ only; starting on Android 15, pausing an actively refreshing app may cause the system to kill it); works without an open app.

scope: `operate` · runs in the screen queue

### `events [--wait <duration>] [--again]`

fetch events that watches (act --keep wake) sent when their condition was seen. Events are numbered and are deleted only at your next events call (nothing is lost if the connection drops in between).
Without a running --keep wake watch in this session it does not wait and says so.

- `--wait <duration>` wait up to this long when there is none (default no wait, at most 120s)
- `--again` return the previously fetched batch again

scope: `look`

### `task [task id] | cancel <task id> | recap | runs [--wait <duration>]`

look at tasks started with --async: no argument lists this session's tasks; with a task id it returns the state, and the full result once finished; cancel stops it before its next step; runs lists this session's recent commands and their state (kept in memory only, cleared when the app restarts); recap summarizes this session's pages and steps without re-reading the screen (at most 600 chars).

- `--wait <duration>` wait up to this long while the task is unfinished (at most 120s)

scope: `look`

### `tasks`

list the app tasks on the screen now (the front one first): package, task id and whether it is in front. Use it to see whether the app is still there. Apps parked with handoff park are not on this screen and are not listed.

scope: `look` · runs in the screen queue

### `title [text]`

show what you are doing on the floating window (up to 40 characters, for the user; no text = clear; cleared when this turn ends).

scope: `operate`

### `permissions`

this agent's permissions now: whether each class of action is allowed, confirmed each time or not allowed, when temporary allows end, which apps confirm every time, are blocked or read-only, and the fixed limits. Read it once before a task and plan by it; pass it on when the user asks. The phone checks every command against the same table before it runs.

scope: `look`

### `elevate <class|level> [--why <reason>] [--for <round|today|always>]`

ask the user ahead for more permission, with your reason: the phone shows a confirmation (notification -> fingerprint) and the user picks this turn, today or permanently. Classes caution/destroy/system/operate/rate, levels careful/free/free_system.
A temporary permission ends by itself; payments cannot be asked for (each payment is confirmed on its own). A command that meets a Not allowed class brings up the same confirmation.

- `--why <reason>` why you need it (shown on the card, up to 120 characters)
- `--for <round|today|always>` the range you hope for (default round; the user may pick another)

scope: `look`

### `done`

this turn is finished: the screen pauses to save power at once, the page is kept 10 minutes, and other sessions can take over (without done, it ends after N quiet minutes, set in the app).
When the service runs on demand: the screen closes in about 20 seconds together with its apps, then the service stops; the next command starts it again and you launch again. Hand a page meant for the user to the main screen with handoff out first.

scope: `operate` · runs in the screen queue

### `keep | off <name|all>`

list / stop watches that run after this turn (started with act --stop … --keep).
See also act --hold (pause between turns): starting on Android 15, pausing an actively refreshing app may cause the system to kill it.

scope: `operate`

### `stop [package] [--force]`

close the app on the screen.

- `--force` stop the whole app (also on the main screen): the phone asks the user to confirm

scope: `operate` (--force needs system) · runs in the screen queue

### `release`

release the screen now and close its apps; this also ends the turn (no done needed). On demand, the service then stops by itself.

scope: `operate` · runs in the screen queue

### `handoff in [package] | out [package] | park <app> | unpark <app> [--note <text>]`

in: move the app from the user's main screen to the background screen and carry on (returns four blocks; the phone asks the user to confirm); out: hand it back to the main screen when the user must act.
handoff park <app>: move the app task to a hidden parking display; handoff unpark <app>: return it to the foreground. Look and act return APP_PARKED if the current target is still parked. Turn end, Stop or user takeover clears parked tasks.

- `--note <text>` what the notification to the user says on out

scope: `operate` (in needs system) · runs in the screen queue

### `sound [list] | mute <app> | unmute <app> | plays <app> on|off | screen on|off`

app sound: list shows the apps silent now (and by whom), the ones currently heard, the ones muted by hand, the ones that keep sound on the screen, and whether screen muting is on; mute silences an app on every screen (until unmute); unmute gives its sound back; plays lets an app keep its sound on the screen; screen turns screen muting on or off. Sound already playing changes only when the app plays again.

scope: `system` (list needs look only)

### `ask "<question>" [--point] [--area] [--field] [--choose <A|B|C>] [--text] [--wait <duration>] [--async]`

ask the user on the phone (notification + the app's home page) and wait for the answer. Default --point: the user taps "the one I mean" on the screen's picture; you get the screen point and the element there (#N). Use it when a place is hard to put into words.
An answer is information, not permission: payments still need the phone's confirmation.

- `--point` tap once on the picture (default)
- `--area` drag a box on the picture; returns the box and the elements in it
- `--field` let the user confirm one result (supports labeled values, unlabeled value regions, and top/bottom page markers) without returning a full screenshot; when field.id is returned, re-read it with look --field <id> in the same session and display for up to 10 minutes
- `--choose <A|B|C>` choose one of 2–8 options
- `--text` answer with a line of text
- `--wait <duration>` how long to wait (default 50s, at most 5m; no answer is ASK_PENDING, send the same ask again later for the answer)
- `--async` do not wait for it: returns a task id at once, fetch the result later with task <id> (for long operations or short connection timeouts)

scope: `operate`

### `teach "<what to show>" [--name <name>] [--wait <duration>] [--again] [--async]`

ask the user to do it once on the background screen (a lesson): a request appears on the phone, the user takes over the screen, does it, reviews it, and it is saved as a segment of the app. Returns the segment name, steps, and a start-to-end storyboard contact sheet; then act "use <name> <values>…" runs it. Words the user typed become blanks {1} {2}… by default, and taps on saved icons record as tap icon:<name>.
For flows that are hard to describe, keep failing, or the user knows better. Launch the app first, reset the page to a clean starting state (clear typed text, leftover results, dialogs), and look once before sending. After receiving a lesson, follow the reply's next to verify safely and refine; if use warns NOT_AT_START, check the storyboard and result before retrying or resetting.

- `--name <name>` suggested segment name (the user may change it)
- `--wait <duration>` how long to wait (default 50s, at most 5m; not done yet is ASK_PENDING, send the same teach again later for the result)
- `--again` ask the user to show it again (without it, a teach that already has a result returns that result and does not ask again)
- `--async` do not wait for it: returns a task id at once, fetch the result later with task <id> (for long operations or short connection timeouts)

scope: `operate`

### `live ["<task>"] | stop [--app <app>] [--more] [--wait <duration>] [--async]`

hand a whole task to the realtime model the user is signed in to (OpenAI Skydive). It watches the background screen as a video and operates it by itself, then its closing words come back. Say what is wanted and what to report, not how to tap. What the screen shows goes to OpenAI and counts toward the user's own Skydive allowance, so keep small things for act.
One task at a time, in a conversation of its own; the screen belongs to it meanwhile, and afterwards it is yours with the page left as it is (look with act without steps). With no argument: how your last task stands, or its result. stop ends it. Your permissions and the user's app rules hold for it too; payments and steps that cannot be undone are confirmed on the phone.

- `--app <app>` the app to begin in
- `--more` go on with your last task: a correction while it works, the next step or an answer to its question afterwards (it remembers the conversation)
- `--wait <duration>` how long to wait for the result (default 50s, at most 5m; then LIVE_RUNNING, and live --wait 2m waits again)
- `--async` do not wait for it: returns a task id at once, fetch the result later with task <id> (for long operations or short connection timeouts)

scope: `operate` (without a task look is enough)

### `schedule ["when"] | off <name|all> [--name <name>] [--for <duration>]`

book the times you will use the phone (for timed tasks): 3 minutes before each window the service is started, and the selected permission source (Shizuku or root) and the connection are checked; the user is notified if it is not ready, and the result is sent to this session as an event. With no argument: the schedules and whether it is ready now.
Times: "07:00", "07:00,19:30", "weekdays 08:30", "mon,wed,fri 21:00", "every 2h from 08:00 to 22:00" (at least 30 minutes apart, at most 8 entries).

- `--name <name>` the schedule's name (the same name replaces it; default w1, w2…)
- `--for <duration>` how long each window stays up (default 10m, at most 30m)

scope: `operate`

### `status`

whether background operation works, the screen, permissions, app rules, watches running, commands in the queue.

scope: `look`

### `apps [keyword]`

installed apps and packages. A dual app (the phone's clone of an app) is listed as package@user; use that name everywhere an app is named.

scope: `look`

### `spots [x1,y1,x2,y2] [--color <#RRGGBB>]`

find places without words: color spots (no model) and, with the icon detector on, buttons without words; lists them and a marked picture.

- `--color <#RRGGBB>` only this color

scope: `look` · runs in the screen queue

### `look [x1,y1,x2,y2] [--last <duration>] [--from <time>] [--to <time>] [--count <count>] [--every <interval>] [--page <page>] [--detail <detail>] [--layout <layout>] [--marks <on|off>] [--field <id>]`

ask for pictures: no argument is the screen now; a region zooms into it; --last/--from/--count looks back at the recording (one frame before each action, touches circled). Ask for more detail, another layout, no marks, or the next page. At most 8 pictures, about 3 MB a reply; --page for more.

- `--last <duration>` this long up to now (e.g. 30s, 2m)
- `--from <time>` start this long ago (20s) or at a clock time (14:03:10)
- `--to <time>` end this long ago or at a clock time (default now)
- `--count <count>` at most this many frames (default 12, at most 96)
- `--every <interval>` take one every interval (e.g. 0.5s), repeats left out
- `--page <page>` which page when there are more than 8 pictures
- `--detail <detail>` low, normal (default) or high
- `--layout <layout>` auto (default), single (one frame each), strip (6 in a row) or 3x4
- `--marks <on|off>` ruler and touch circles on the picture (default on)
- `--field <id>` re-read one confirmed result using the field.id returned by ask --field (valid up to 10 minutes in the same session and display); cannot be combined with picture, region or replay options

scope: `look` · runs in the screen queue

### `frames [--last <duration>] [--from <time>] [--to <time>] [--count <count>] [--every <interval>] [--page <page>] [--detail <detail>] [--layout <layout>] [--marks <on|off>]`

old form of look --last …: look back at the recording, by default the [Meanwhile] of the last reply.

- `--last <duration>` this long up to now (e.g. 30s, 2m)
- `--from <time>` start this long ago (20s) or at a clock time (14:03:10)
- `--to <time>` end this long ago or at a clock time (default now)
- `--count <count>` at most this many frames (default 12, at most 96)
- `--every <interval>` take one every interval (e.g. 0.5s), repeats left out
- `--page <page>` which page when there are more than 8 pictures
- `--detail <detail>` low, normal (default) or high
- `--layout <layout>` auto (default), single (one frame each), strip (6 in a row) or 3x4
- `--marks <on|off>` ruler and touch circles on the picture (default on)

scope: `look` · runs in the screen queue

### `zoom x1,y1,x2,y2 [--scale <factor>] [--detail <detail>] [--marks <on|off>]`

old form of look x1,y1,x2,y2: zoom into a region (screen coordinates on the picture's edges).

- `--scale <factor>` zoom factor (default follows the region size)
- `--detail <detail>` low, normal (default) or high
- `--marks <on|off>` ruler and touch circles on the picture (default on)

scope: `look` · runs in the screen queue

### `collect [--pages <count>] [--from-top] [--until <text>] [--async]`

scroll down page by page from here and collect every item (a card or list row is one item, deduplicated). Says when there is more above; --from-top goes to the top first.

- `--pages <count>` pages to go through at most (default 8, at most 40)
- `--from-top` scroll back to the top of the page before collecting
- `--until <text>` stop when this text is seen
- `--async` do not wait for it: returns a task id at once, fetch the result later with task <id> (for long operations or short connection timeouts)

scope: `operate` · runs in the screen queue

### `video [<from>-<to> | <length> | seek <time> | play | pause] [--every <interval>] [--count <count>] [--speed <factor>] [--detail <low|normal|high>] [--layout <layout>] [--async]`

watch the video on the screen: the phone plays it, looks and answers once. With no argument it goes through the whole video in 12 jumps (--count) and returns its length and a sheet with one picture and the words on it for each part: do this first, then pick the parts that matter.
1:20-1:40 goes there and watches that stretch: a sheet of its scenes and the subtitles as lines with their times. 20s watches the next 20 seconds from here; without a player (an animation, a game, a page that moves) it films the screen. seek 1:20 goes to that moment and shows it. The video is paused afterwards, so nothing is missed while you think.
Choose the pace: a stretch of 30s or more plays at 2x by itself, --speed 1 is for fast action, --every 0.2s takes pictures at a fixed rate (at least 0.1s apart) to see how something moves, --every 10s skims. Watch several short stretches rather than one long one. Full screen first gives larger pictures; turn danmaku off so they do not cover the subtitles. What is only spoken is not heard.

- `--every <interval>` one picture every so much of the video (default: every new scene)
- `--count <count>` at most this many pictures (default 12 parts for the whole video, 24 for a stretch, at most 96)
- `--speed <factor>` how fast it plays meanwhile, 0.25–4 (where the app has no such control the picture is held down, which most players answer with 2x)
- `--detail <low|normal|high>` low, normal (default) or high
- `--layout <layout>` auto (default), single, strip (6 in a row) or 3x4
- `--async` do not wait for it: returns a task id at once, fetch the result later with task <id> (for long operations or short connection timeouts)

scope: `operate` · runs in the screen queue

### `fix [code] [--open]`

fix the problems listed in status and give sound back to apps left silent; each is checked again afterwards and fixed is that check. Steps that change system settings or open a settings page on the main screen: the phone asks the user to confirm.

- `--open` when the user must act by hand, open the page on the main screen

scope: `system`

### `diag`

export a diagnostic bundle (versions, status, recent logs and swallowed exceptions; none of your typed text or screenshots) as text, to hand to the developer when something is wrong.

scope: `look`

## Result codes

| code | next | meaning |
|---|---|---|
| `OK` | `none` | Done as expected. |
| `CHECKPOINT` | `look` | The run stopped at a check step for you to look at the screen: if it is right, go on with the command in the reply (use <name> … from N); if not, put it right first, then go on. |
| `STEP_MISSED` | `look` | A step was done but what it expected never came (until / wait timed out, typed text did not land). The stretch stopped there and skipped the rest. Look at the screenshot before deciding. |
| `NOT_READ` | `look` | Screen reading could not keep up during the wait (OCR busy or failed), so no post-action reading was captured; do not assume the text is absent — inspect the screenshot or retry shortly. |
| `NOT_FOUND` | `look` | The text, number or segment you named is not there. The reply lists similar text and input boxes with their points. |
| `AMBIGUOUS` | `fix_command` | The text you named is on the screen several times; nothing was tapped. The reply lists every place with its point: use coordinates or #N. |
| `CONTINUATION_SKIPPED` | `look` | Approved on the phone, but no safe continuation was available. Check the current result before requesting only the remaining action; do not replay the original command. |
| `STALE_ELEMENT` | `look` | The element #N pointed to is no longer where the last list had it (the page changed). Nothing was tapped. Look again and use the new numbers. |
| `OUT_OF_BOUNDS` | `fix_command` | The point is outside the screen. |
| `INVALID_STEP` | `fix_command` | A step is written wrong; nothing in the stretch ran. |
| `INVALID_ARGS` | `fix_command` | Bad arguments; the command did not run. |
| `GESTURE_NEEDS_UNTIL` | `fix_command` | Closed-loop gestures (hold / seek) require until <condition>; nothing in the stretch ran. |
| `GESTURE_NEEDS_AREA` | `fix_command` | text: / gone: conditions inside a closed-loop gesture must include a region (in x1,y1,x2,y2); nothing in the stretch ran. |
| `BAD_RULE` | `fix_command` | Bad short-range rule (--on); nothing in this act ran. Syntax: --on "<cond> => <tap\|key back\|scroll\|wait duration>[ x1..x3]", at most 3 rules, condition cannot be stable / still. |
| `RULE_OFF` | `none` | A short-range --on rule was disabled for the rest of this act (limit reached, app switched, target missing/ambiguous, or no visual change after running). |
| `HOLD_UNSUPPORTED` | `none` | This device or Android version does not support --hold (Android 14 / API 34+ required, or the system does not support am freeze); the app was not paused and the command ran normally. |
| `HOLD_REFUSED` | `none` | Refused or failed to pause this app (system/persistent/IME/system media process, freeze could not be verified, or the system killed the app while pausing). The action itself completed normally. |
| `UNKNOWN_OPTION` | `fix_command` | The command has no such option; it did not run. |
| `UNKNOWN_COMMAND` | `fix_command` | No such command. Tapping, typing, swiping and waiting are all act steps. |
| `FOCUS_ELSEWHERE` | `look` | The focused input box is not where you just tapped; nothing was typed. |
| `TYPE_FAILED` | `look` | The text could not be sent. |
| `SNAP_BACK` | `look` | The dragged item snapped back to its starting position after release (may not have passed the trigger threshold or drop is not accepted). |
| `NO_CHANGE` | `look` | The step was done but the picture did not visibly change afterwards (the tap may have missed, or nothing changes here). |
| `UNPROVEN` | `look` | The step acted where the screen keeps moving by itself; the change afterwards may be only the animation and does not show the step worked. Check the picture. |
| `SCREEN_RESUMED` | `look` | The screen just resumed from its power-save pause; while paused the app was not in front and may have paused itself or shown a menu. Go by this reply's picture. |
| `NEEDS_CONFIRM` | `user_on_phone` | The user must confirm this in Agent-VScreen on the phone (risk control, or a permission you asked for with elevate). This step was not done. The user may not have seen the notification: send them the line under [Waiting for the user], and once they say it's done, resend the exact same command. |
| `CONFIRM_PENDING` | `user_on_phone` | This step needs the user's confirmation on the phone (payment / irreversible / an app set to ask every time / something that affects the main screen); the user has not answered and it was not done. The user may not have seen the notification: send them the line under [Waiting for the user], and once they say it's done, send this stretch again. A rule (--on) meeting such a button sends no request and aborts the act; then there is no [Waiting for the user] and the step is yours to do. |
| `USER_DENIED` | `ask_user` | The user denied this step on the phone. Don't retry; ask the user what they want. |
| `CONFIRM_REQUIRED` | `user_on_phone` | Same as CONFIRM_PENDING (old name). |
| `APP_BLOCKED` | `ask_user` | The user blocked background operation of this app. Don't get around it or enter the same app another way. |
| `APP_IN_USE` | `ask_user` | The user is using this app on the main screen. Ask the user first; once they agree, launch --asked (a separate copy) or handoff in (from their page). |
| `APP_WITH_USER` | `ask_user` | The app you were using is with the user (main screen). Wait for the handback event, or launch another app. |
| `OCR_DOWN` | `none` | Text recognition is unavailable (both engines failed): elements come from accessibility only, words on the picture may be missing; trust the screenshot. |
| `APP_PARKED` | `fix_command` | This app is parked on the parking display (a hidden display, not the screen): its page and logins are kept, but it is neither visible nor operable now. Bring it back with handoff unpark <app>, then carry on; the screen can hold another app meanwhile. |
| `APP_READ_ONLY` | `ask_user` | The user set this app to read-only: you may look, scroll and go back, not tap / type / swipe. |
| `USER_TAKEOVER` | `ask_user` | The user is operating the screen. Stop, tell the user, and wait for the hand-back (events --wait for handback); the screen and its page stay, don't release or launch again. |
| `THERMAL_STOP` | `ask_user` | Overheating stopped background work. Do not retry; it resumes by itself after cooling, see thermal.retry_after_s or check status later. |
| `USER_STOPPED` | `ask_user` | The user pressed "Stop agent". Everything is refused and only the user can lift it; pass on the line that says how. |
| `CONTROL_CHANGED` | `look` | The user took over, stopped or handed back the screen after this command arrived: the screen it was planned for may be gone, and the rest of its actions were not done. Look with act (no steps), then send what is needed for what you see. |
| `REREAD_REQUIRED` | `look` | The user just had the screen and the page may have changed; this was not done. Refused only this once: look with act (no steps), then send it again. |
| `HOST_RESTARTED` | `look` | The Agent-VScreen process restarted and the last task was cut off. This reply is the screen now; don't assume earlier steps completed. |
| `MAIN_SCREEN_CHANGED` | `ask_user` | An app or task of ours came to the main screen and disturbed what the user is using. Stop and tell the user; take it back with handoff in. The user switching apps on the main screen is not reported. |
| `SCOPE_DENIED` | `ask_user` | This token is not allowed to do this (the scope the user gave the token in the app). |
| `PROTECTED_APP` | `none` | This is Agent-VScreen itself, the launcher or system UI; it cannot be opened, moved, parked or stopped on the background screen. |
| `NO_SCREEN` | `fix_command` | There is no screen now: launch an app first. |
| `NO_APP` | `fix_command` | No such app, or no app on the screen. apps <keyword> finds packages. |
| `NO_PLAYER` | `look` | No player that says where it is and can be told where to go. Open the video itself and tap its picture so that the progress bar shows, or go there by hand; video 20s watches from here without a player. |
| `NO_FRAME` | `retry_later` | The screen has no picture yet; try again shortly. |
| `NO_SESSION` | `fix_command` | The request names no session. |
| `BUSY` | `retry_later` | The screen belongs to another session now. The reply says whose (owner) and when it frees up by itself (frees_in_s seconds; null while it is running a command). |
| `QUEUE_TIMEOUT` | `retry_later` | Earlier commands are still running; this one waited in the queue for over 60 s and did not run. |
| `CANCELLED` | `none` | The caller disconnected or cancelled the task; the command stopped before its next step. |
| `CONNECTION_LOST` | `ask_user` | The privileged background connection broke (Shizuku or the root service stopped); the screen and its app are gone, not because of your actions. Tell the user; launch again once it is back. |
| `NOT_CONNECTED` | `ask_user` | The screen service cannot be used: Shizuku (or root) stopped or is not granted; the reply says which. Pass that line on to the user. A service that is merely off or hidden never reports this. |
| `DISABLED` | `ask_user` | The user turned the Agent-VScreen service off. |
| `CREATE_FAILED` | `ask_user` | The screen could not be created. status says why. |
| `STALE_SCREEN` | `look` | This action was meant for an older screen that has been rebuilt. |
| `NOT_SUPPORTED` | `ask_user` | This phone cannot do this (the screen service is unavailable). See degraded in status. |
| `INPUT_FAILED` | `look` | The system did not accept the injected input; nothing was done. |
| `INPUT_UNKNOWN` | `look` | The input was sent, but only part of it is known to have arrived, or no answer came back. It may have worked. Look at the screen before you decide; sending it again could do it twice. |
| `INPUT_BLOCKED_SCREEN_OFF` | `ask_user` | While the phone screen is off, the system blocks touch input on the background display. Use text-based tap, scroll, or typing instead, or ask the user to set 'When screen is off' to 'Wake when needed' in Settings, or turn the screen on. |
| `APP_NOT_FOUND` | `fix_command` | No launch entry for this package. |
| `APP_NOT_SUPPORTED` | `fix_command` | This app cannot open on the background screen (e.g. Agent-VScreen itself). |
| `LAUNCH_FAILED` | `look` | The app did not start. |
| `LAUNCH_RESOLVER` | `fix_command` | It stopped on the system's "Open with" chooser: the package has no launcher entry. |
| `LAUNCHED_ON_MAIN_SCREEN` | `ask_user` | The system opened the app on the main screen instead. Don't go on there; tell the user. |
| `LAUNCH_NOT_ON_TOP` | `look` | After starting, another app is in front on the screen. |
| `HANDOFF_NO_TASK` | `ask_user` | There is no such app task to move on the main screen (or the background screen). |
| `HANDOFF_DENIED` | `ask_user` | The system did not let the app move between the screens. |
| `CLOSE_FAILED` | `look` | Could not close just the task on the screen. |
| `MAIN_SCREEN_TASK` | `none` | This task is on the main screen; it was left alone. |
| `SCHEDULE_LIMIT` | `fix_command` | Too many schedules (8): remove one with schedule off. |
| `NOT_READY` | `ask_user` | Agent-VScreen did not answer or is not ready (frozen by the system, service off, Shizuku / root not running). The CLI already tried to wake it once. Tell the user why; for timed tasks, book the time with schedule first. |
| `ASK_PENDING` | `user_on_phone` | The question (or teach's request to demonstrate) is on the phone and the user has not done it yet. The user may not have seen the notification: send them the line under [Waiting for the user], and once they say it's done, send the same ask / teach again to get the result (valid for 10 minutes). |
| `ASK_DECLINED` | `ask_user` | The user chose not to answer. Don't ask the same again; go another way or tell the user where you stopped. |
| `USER_FEEDBACK` | `ask_user` | The user did not answer the way you asked but said something instead (in feedback, verbatim). Most likely the question, the page or your reading was off: adjust to it; don't ask the same again. |
| `NOT_AT_START` | `none` | The screen differs from where the lesson was recorded (page or starting input state), so the segment still ran. Compare [Now] and the attached storyboard to verify the result. |
| `LIVE_RUNNING` | `retry_later` | Skydive is still at the task you gave it. live --wait 2m waits for its answer, live "…" --more adds to it, live stop ends it. Don't operate the screen meanwhile. |
| `LIVE_BUSY` | `retry_later` | Skydive takes one task at a time and is busy with the user or another task. Do it yourself with act, or try later; a session of the user's is never yours to end. |
| `LIVE_OFF` | `ask_user` | Skydive cannot be given tasks: the user is not signed in to it, or has not allowed it. Do the task yourself with act; tell the user only if they asked for Skydive. |
| `LIVE_STOPPED` | `ask_user` | The task you gave Skydive was ended before it was done. Unless you ended it, the user did: don't start it again, ask what they want. |
| `LIVE_FAILED` | `ask_user` | Skydive could not be reached or broke off; the reply says why. Look at the screen before doing the rest yourself: part of it may be done. |
| `KEEP_LIMIT` | `fix_command` | Too many watches at once: turn one off with keep off. |
| `TASK_NOT_FOUND` | `fix_command` | No such task id (results are kept 30 minutes). task lists this session's tasks. |
| `TASK_RUNNING` | `retry_later` | The task is still running. |
| `BAD_TOKEN` | `ask_user` | The token is missing, wrong or was revoked by the user. Ask the user to copy the connect message again under Connect an agent in Agent-VScreen. |
| `CODE_INVALID_OR_EXPIRED` | `ask_user` | The one-time onboarding code is invalid, expired (over 10 minutes), or already used. Ask the user to generate a new onboarding code under Connect in Agent-VScreen. |
| `BAD_SIGNATURE` | `ask_user` | The request signature is wrong or the clocks differ too much (the CLI corrects its clock and retries once). |
| `RATE_LIMITED` | `retry_later` | This source kept using wrong tokens and is refused for a while. |
| `SERVER_BUSY` | `retry_later` | Too many connections at once. |
| `BAD_HOST` | `fix_command` | The request's Host is not this phone's address or name. |
| `BAD_JSON` | `fix_command` | The request body is not valid JSON. |
| `BAD_REQUEST` | `fix_command` | The request is malformed. |
| `BROWSER_REFUSED` | `none` | Requests from web pages are not accepted. |
| `METHOD` | `fix_command` | This address needs another HTTP method. |
| `NOT_ALLOWED` | `ask_user` | Access from other devices is off or not signed in. |
| `NO_SHOT` | `look` | That screenshot is gone (only the last 300 are kept; they are cleared when the screen is released). Look again. |
| `PEER_DENIED` | `ask_user` | This device is not on the user's allow list. |
| `REPLAYED` | `fix_command` | This signed request was already received once. Use a fresh nonce for every request. |
| `BODY_TOO_LARGE` | `fix_command` | The request body is too large (at most 1 MB). |
| `HEADERS_TOO_LARGE` | `fix_command` | The request headers are too large. |
| `REQUEST_TIMEOUT` | `retry_later` | The request did not arrive in time. |
| `SIGNATURE_REQUIRED` | `ask_user` | Requests from other devices through the external Tailscale app must be signed (the vscreen CLI signs; through the built-in Tailscale none is needed). For clients that cannot sign, such as MCP: ask the user to turn off "signed requests only" under Other devices, or use the built-in Tailscale. |
| `TASK_STARTED` | `none` | The task started; fetch its result with task <id>. |
| `TIME_SKEW` | `ask_user` | The caller's clock is too far from the phone's, so the signature is not accepted. Fix the caller's clock. |
| `UNSUPPORTED_MCP_PROTOCOL` | `fix_command` | The requested MCP protocol revision is unsupported (supported: 2026-07-28, 2025-06-18, 2025-03-26, 2024-11-05); retry with a supported revision. |
| `OPERATION_FAILED` | `look` | It failed; the reply says why. |
| `INTERNAL_ERROR` | `none` | Internal tool error. Send it to the developer (vscreen diag exports diagnostics). |

