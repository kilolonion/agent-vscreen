# Changelog

Full release history follows newest first. See also [GitHub Releases](https://github.com/kilolonion/agent-vscreen/releases) and [中文版本记录](CHANGELOG.zh-CN.md).

## 2.1.2-beta2 (versionCode 128)

A test version. It adds a command for watching videos and connections over the local network, and fixes the floating window standing still while a task runs. Installs over 2.1.2-beta1; the first start replaces a running screen service.

### New

- **Watching a video**: with the new `video` command the phone plays it, takes the pictures and answers once. Without an argument it samples the whole video and returns its length with the picture and words of each part; `video 1:20-1:40` watches a stretch and returns its scenes in one sheet and the subtitles with their times; `video seek 1:20` goes to one moment. Stretches of 30 s or more play at 2x by default, and `--every 0.2s` takes pictures at a fixed interval for fast movement. The video is paused afterwards.
- Seeking and pausing go through the system's media session, or the progress bar where an app keeps none. `video 20s` films any moving page without a player. Speech is not recognised yet.

- **Connecting over the local network**: devices on the same Wi-Fi, wired network or phone hotspot can connect. It is off by default and never listens on the mobile network. The connection is encrypted with the phone's own key. The setup message contains its fingerprint, so the computer accepts this phone and no other device, from the download of the command on. Requests must be signed. MCP clients support neither; use Tailscale for them.
- **No new setup after a change of network**: the command line keeps the addresses the phone has given and switches by itself when the current one does not answer. In a network never used before it looks for the phone there. Where that fails, for example because the router keeps devices apart, tap "Update the agent's address" on the local network page and send the agent the one line it copies; it holds no token.
- Before a command goes to a phone elsewhere, the command line verifies who answers, so a device that has taken over the old address does not receive it.
- The local network page has a step-by-step setup guide. Local addresses say whether they belong to Wi-Fi, a wired network or the phone hotspot.
- A new agent can be given any of the open networks. `status` lists their addresses under `networks`.

### Performance

- The floating window and the edge tab no longer stand still for one to several seconds while a task runs: the glow of the border was redrawn at the display's refresh rate, about 100 frames a second. It now has 12, and the edge tab is not redrawn at all, which also reduces heat and battery use.
- Reading a page with a video or an animation on it takes less time.
- Diagnostics list how long each stage of reading the screen took.

## 2.1.2-beta1 (versionCode 127)

A test version. It rebuilds how input, connections and accessibility are managed, and adds support for dual apps. Installs over 2.1.1; the first start replaces a running screen service.

### New

- **Dual apps**: `apps` lists them (for example `com.example@999`); `launch`, `stop`, `handoff` and the other commands take that name, or use `launch <app> --user 999`. The app in front, handing over and task records tell the two copies apart, and the user's rule for an app holds for both, while a force stop and the silence on the background screen reach only the one meant. The dual apps of Xiaomi, OPPO, realme, OnePlus, vivo, Honor, Huawei, Samsung, Motorola (up to five copies), Meizu, Asus, LG, Nothing and stock Android are recognised, going by public material. Work profiles, second spaces and private spaces are not listed (#165).
- **When accessibility is on**: not turned on automatically, on while the background screen is in use, or always. In use, it is turned on when a task starts and off when it ends (#164).
- **How the floating window opens**: as the mini window, as a tab at the edge, or the way it was last left, in Settings > Floating window. The tab keeps its side and height (#166).

### Input

- An input is reported as done, not done, or unknown. An unknown one is no longer repeated or tried another way; it returns `INPUT_UNKNOWN`, and the agent decides after a look at the screen.
- The way an input takes is chosen before it is sent, by the same rule for `act` and Skydive: where touches do not get through, the control's own action first, then the phone is lit if the setting allows it.
- Some phones take about 5 s for every key event while locked. Further keys are now held back at once, text is written into the box directly, and the reply gives the number of events that went in (#164).
- `scroll` starts inside the list it is meant for, or near its target when the list cannot be read. It no longer lands on a tab bar, which switched the page.
- `key esc` that does nothing is no longer followed by Back; the reply says so instead.
- With human pacing on, pages whose input box cannot be read no longer receive only the first few characters.

### Connection

- Calls to the screen service are timed one by one, so one that hangs no longer blocks Stop, takeover or other commands. Commands with long output end again.
- The heartbeat checks whom the forwarding service serves and sets it up again when needed. Ports are no longer tested by connecting to them, which could wake the app.
- Stop and takeover hold across app restarts and delayed messages.

### Skydive

- Fixes the picture ending after a page change on some systems, which left the session without a reaction for a long time.

### Wording

- The interface and the in-app update history use one written style in all ten languages, and one name for each feature.
- What an agent passes on after a Stop names the buttons as the notification and the home page do.

## 2.1.1 (versionCode 126)

Stable release, summing up 2.1.1-beta1 to beta11 (codes 115–125). It adds Skydive realtime control, in-app updates and six interface languages, and improves device compatibility of the screen service, operation with the phone off and recognition accuracy. The signature is unchanged; it installs over 2.1.0 or any beta.

### New

- **Realtime control (experimental)**: OpenAI Skydive watches the background screen as video and operates it live, by text or voice, and takes corrections while it works. Sessions are kept and can be continued, and agents can hand over tasks with `vscreen live`. Requires a ChatGPT plan that includes Skydive.
- **In-app updates**: check, download, verify and install new versions, with background and resumable downloads and an option to skip a version.
- **Six interface languages**: Traditional Chinese, Korean, French, Brazilian Portuguese, Russian and Indonesian.
- **Storage management**: clear the cache, downloaded models and history by category.
- **Kernel-mode Tailscale**: System Tailscale recognises the `tailscale0` interface on rooted phones (#156, #159).
- **Text recognition frequency**: automatic, more often, or battery saving.

### Compatibility

- When Shizuku cannot start the screen service, a shell process starts it instead. This resolves start timeouts on some HyperOS, MediaTek, OPPO and realme phones; on failure, the diagnostics list the result of each stage (#146, #149, #150, #151, #155, #162).
- Fixes a black or unresponsive background screen with the phone off on some phones, and recognises systems that put it to sleep with the main screen (#158).
- Recognises when vivo / iQOO keeps apps from opening pages with the phone off, and wakes the phone first if the settings allow it (#160).
- Muting supports app clones and systems that drop the mute setting (Android 13 or later), and applies from the moment an app starts (#154).

### Reading and operating

- Fixes icon taps landing on another row after scrolling, outdated text in replies, and missed late errors.
- `until stable` no longer runs out on animated pages, and reading the screen no longer waits for background recognition (#161).
- Lessons keep buttons without words; icons, lessons and app notes are managed together.
- Less repeated recognition, and shorter command line and `launch` times.

### Handover and interface

- The floating window, full screen page, home page and Skydive page show the same state, and one tap hands everything back. The old page of an app that moved to the main screen is no longer shown or read.
- `APP_WITH_USER` is cleared once an app is closed, and `remote_down` is no longer reported while waking (#161).
- The full screen page has fewer buttons, keeps clear of cutouts and rounded corners, and adapts to landscape.

### Security

- Payment confirmation and app rules cover keys, swipes and drags; a confirm button applies only to the request shown.
- Onboarding codes go only to the address in the setup message, and tokens only to a service that has proved its identity. The privileged service verifies the app before forwarding requests.
- Remote requests can no longer pose as local ones; revoking a token takes effect at once.
- Nothing is recorded or read while the user has the screen; diagnostics are redacted.
- The built-in tunnel is built with Go 1.27.5, and cloudflared is updated to 2026.12.2.

### Known limits

- Starting the screen service on Android 17 / HyperOS 4 has not been confirmed on a device (#163).
- Some systems on Android 16 or later put the background screen to sleep with the main one; apps pause once the phone is locked.
- Skydive uses an unpublished interface, and its availability depends on OpenAI.

Thanks to [czxinchen](https://github.com/czxinchen), [nero5454](https://github.com/nero5454), [peter125816](https://github.com/peter125816), [wuli2291-netizen](https://github.com/wuli2291-netizen), [naiyeyue](https://github.com/naiyeyue), [anning94](https://github.com/anning94), [ethanpaolo](https://github.com/ethanpaolo) and [Mark-WenX](https://github.com/Mark-WenX) for reports and testing, [vifdiwxfs](https://github.com/vifdiwxfs) for kernel-mode Tailscale support, and [itzmarr](https://github.com/itzmarr) for the Indonesian draft.

## 2.1.1-beta11 (versionCode 125)

Fixes the screen service not starting on some phones. Skydive sees a new page sooner, and its session page and the full screen page are tidied. The signature is unchanged; it installs over 2.1.0 or any earlier beta.

- **The screen service starts on phones that are slow to start a process** (#162; thank you [czxinchen](https://github.com/czxinchen) for the detailed report). When Shizuku cannot start the service, a shell process does it instead, but that was given only 4 s. On some phones starting one process takes several seconds, so it failed every time. What counts now is the service connecting, with up to 20 s for this step. Whether this solves it on the reporter's phone is still to be confirmed.
- **No more 10 s wait when Shizuku's service crashes as it starts.** This is a known problem of Shizuku 13.6.0 on some MediaTek and OPPO-family phones ([Shizuku #1198](https://github.com/RikkaApps/Shizuku/issues/1198)). Once its process is seen to have ended, the shell process takes over at once.
- When the start fails, the diagnostics say how far it got and how long each step took, instead of only "no answer in 4000ms".
- **Skydive sees a new page sooner.** While the screen stood still, the encoder kept improving the picture until the line was full. The first picture of the next page was then so large that it had to queue. It now stops once the picture is clear. Measured on the phone itself (Qualcomm), a new page arrives in about 75 ms instead of 470, and on a slow line (1 Mbit/s) in 200 to 260 ms instead of 750 to 980. The model's own thinking time is unchanged.
- **Skydive is no longer pressed to act on half a sentence.** It often starts while you speak anyway, and pressed it could take half a request for the whole. Correcting it at any time still works.
- **What you said is shown more clearly.** Skydive gives no transcript; the text it returns is its own summary of what you said. It now stands in one bubble with the shape of your voice.
- **Session page with a landscape app**: the conversation uses the space under the picture instead of leaving it empty.
- **New microphone settings** on the Skydive page: use the channel the phone keeps for speech recognition, or switch off the filter for background sound.
- **The full screen page is tidied.** After you take over, only Back, the keyboard and "Hand back to agent" are at the bottom; delete and enter are on your own keyboard. Recording a lesson, turning the page and closing the screen are under "More" at the top right. The buttons at the top are larger and keep clear of the camera, a dynamic island and the rounded corners. When the page is turned, the buttons move to the side and the picture is larger. The question, lesson and confirmation pages keep clear of the camera in landscape too.
- The session diagnostics also show the delay of the line, how long pictures queued and how loud you were, to tell where the time goes.

## 2.1.1-beta10 (versionCode 124)

Fixes waits that ran out and slow reads on pages that never stand still, and apps that stayed "with the user" after they were closed. Recognises phones on which the background screen sleeps with the main one. Skydive tells you from the sounds around you. The signature is unchanged: install over 2.1.0 or an earlier beta.

- **`until stable` no longer runs out on pages that move all over** (#161; thank you [nero5454](https://github.com/nero5454) for the detailed report). Which areas move by themselves was worked out once, before the tap. On a page that had only just opened there was no answer yet and it was not asked again, so the wait timed out and the steps after it were not done. It is now worked out again while waiting. On a test page the wait went from 5 s (timed out) to 2.5 s; in the Pinduoduo orchard it takes 0.5 to 1 s. `launch` onto an animated home page could wait the full 10 s for the same reason. That is fixed too, and the reply then says "still changing" instead of "settled".
- **Reading the screen no longer waits for a background reading** (#161). On a page that keeps changing, an older picture was often still being read, and the reply had to wait for that before its own reading began. A background reading now gives way. On a test page full of text that moves all over, reading went from 3.3–7.8 s to 3.0–3.2 s. Such pages are still slower than ordinary ones, because all the words have to be read again each time.
- `vscreen diag` tells what slower readings spent their time on (the lines with `read for=`).
- **An app that was swiped away is no longer `APP_WITH_USER`** (#161). The mark was only cleared when the app was handed back. It is now cleared about 3 s after the app is gone from both screens, and the agent is told. A second copy opened on the background screen with the user's consent can be operated as well. A task list that cannot be read is not taken for a closed app.
- **`remote_down` is no longer reported right after waking** (#161). The built-in Tailscale needs a few seconds to connect after the phone wakes, and that counted as down. It is now reported only if it is still not connected after 15 s, and `fix` does not restart it while it is connecting.
- **An app you use on the main screen is shown as such everywhere.** Only the large floating window said so. The small one stayed on the page from before, and the full screen page and the home page did not check at all. The floating window (large, small and folded), the full screen page, the home page and the Skydive page now all say that the app is on your main screen, with a green border. The state has a new look: the app's icon slides from the background screen to the main one, so you can see where it went.
- **The floating window no longer goes white when an app moves to the main screen.** The system sends an empty picture when the app leaves. It was drawn at once, and over a white page the window seemed to vanish. The last picture now stays until it is known where the app went, and the new state fades in. With no app on it, the background screen reads "Nothing open here".
- **One tap on "Hand back to agent" is enough.** After taking over the background screen and then moving its app to the main screen, it took two: the first only moved the app, and the agent stayed blocked. If the system refuses to move it back, nothing changes and the reason is shown. A takeover also ends by itself when you close that app and nothing else is on the background screen, so the agent no longer waits for ever.
- **The page of an app that has left is no longer shown or read.** When an app moves to the main screen, the system often draws nothing new on the background one, so the floating window and the agent went on seeing its last page. It is now cleared; anything drawn afterwards is kept.
- **An agent stops when its app is taken to the main screen midway.** The remaining steps used to go to the empty background screen, and waits ran out. It now gets `APP_WITH_USER` at once. Skydive pauses too.
- For an app you opened on the background screen yourself, the button reads "Put back" and no longer mentions an agent, and there is no "Done with it?" notification.
- **Phones on which the background screen sleeps with the main one are recognised.** In later updates of Android 16 and in Android 17, the system may ignore the request for a display group of its own and put the background screen into the phone's. It then sleeps as soon as the phone is locked, and its apps pause. The app went on assuming that it could stay awake alone. It now goes by the group the system really gave: `own_power_group` in `status` is correct, and the phone is lit directly when needed. The limit is the system's: on these phones the main screen has to stay on for a task to go on.
- **Keeping the background screen awake with the phone off is more reliable.** After one failed renewal the next try came 15 s later, while a locked phone lets the screen sleep after 10 s; it is now tried again after 5 s. When a task began just as the last one ended, nothing might keep the screen awake; that is fixed. If the system refuses to wake it, the diagnostics say why.
- **Skydive tells you from the room.** Sounds that were not you speaking could keep it at "Listening" for a long time without doing anything. This is now judged on the phone ([Silero VAD](https://github.com/snakers4/silero-vad), MIT), and what is not you is sent as silence. It can still act while you speak, and the status shows what it is doing.
- **A Skydive session is shown in order of time.** Sentences close together become one, and in between it says how often it tapped or swiped. The session diagnostics also show how talking and acting went together.

## 2.1.1-beta9 (versionCode 123)

Fixes taps by icon that landed on another row after scrolling, and old words and late errors that an agent could miss. Lessons, icons and notes now work as one: a button without words that was shown once is recognised the next time. Reads the screen less often for the same result. The signature is unchanged: install over 2.1.0 or an earlier beta.

- **Taps by icon no longer land on another row.** A saved icon (`tap icon:name`) was first looked for near its old place, and anything roughly alike was taken for it. Measured in the system settings, 23 of 24 lookups after scrolling named another row or an icon that was not on the screen at all, and the tap was reported as done. The words of its row are now kept with an icon: they say which row, and a strict comparison of the picture confirms it. Without words the whole screen is compared. If several places look the same, the words beside it are others, it looks different or the same drawing is on another page, nothing is tapped and the possible places are listed. After a change of theme or a redesign an icon may have to be saved again.
- **A button without words shown in a lesson is kept as an icon.** Only its position was recorded before, which stopped working when the page changed. It is now cut from the picture just before the touch and saved with the lesson as "icon1", "icon2" and so on. It can be renamed before and after saving, and the steps that use it follow.
- **A small button at the end of a list row** (such as the bin of one file) is no longer recorded in a lesson as a tap on the whole row.
- **Icons are no longer kept apart from the rest.** On entering an app, or when stuck, the agent is told which icons are kept for it, those of the page first. One that is not recognised three times in a row where it should be is marked to be saved again. Icons that lessons use are not dropped when the limit is reached. An imported lesson that lacks icons does not start and says which ones; shared files still contain no icon pictures.
- **Saving an icon is simpler.** An agent can write its number, `note icon name #7`. An area the user boxes gets a number too, so there are no four coordinates to fill in.
- **The icon detector runs when it is needed**: in lessons, for `spots`, and on screens with hardly any text such as games and canvases. On ordinary pages it found little and took 0.1 to 0.7 s each time.
- **No more words from before.** Whether the picture had changed was judged on a very small copy of it, and if not, the words read last were used again. Another number, a switch or a whole line of text could pass for no change, so on pages that have words only in the picture, such as games and canvases, the agent went on getting the old ones. Now only the same pixels keep their words. Areas that move by themselves, such as a video, may differ, but not under words.
- **What comes late is told.** Some pages say that something worked and show an error half a second later. Only short replies looked on for 0.8 s, and a small message did not count as a change, so both kinds could miss it. Every reply that says "done" now looks on first, small changes of text are read again, and what "came up only after the last step was done" is said in words. Time the picture has already been still counts. With `--fast`, and on pages that move all over, long replies do not wait longer.
- **Less reading twice.** The screen was read as soon as it changed, often halfway through, and again when it had settled. It is now read when it rests, for which each app gets the time it usually takes, opening counted apart. The same 16 operations took about 31% fewer readings and 38% less reading time; the operations themselves take about as long as before. Waiting for given words and `--watch` still read at once.
- **The guide for agents asks for every known step in one command**, together with the answer to an ad or a permission request that can be foreseen, and for a look only where something has to be chosen. Compared on test pages with GPT-6.3 Astra (12 kinds of tasks, 23 pairs), a task took 4.0 turns on average instead of 4.8, and all were completed. Connected agents get it the next time they run `vscreen guide`.
- **New: Text recognition frequency** (Settings › Recognition and recording): automatic, more often, save battery.
- A page that moves all over is no longer read twice for one reply.
- On the Records page, the choice of agent is now at the end of the first heading, so the title stays in the middle when scrolled. Pages with long titles, such as tasks and routines, also center the folded title on the whole screen.
- After a tap that changes nothing, the extra time spent looking is now part of the step's `waited_ms`.

## 2.1.1-beta8 (versionCode 122)

Deals with taps that open nothing and muting that does not hold on vivo and iQOO phones, lets you switch icon models freely, and adds a Storage page. The signature is unchanged: install over 2.1.0 or an earlier beta.

- **vivo and iQOO: some apps opened no page with the phone off** (#160; thank you [nero5454](https://github.com/nero5454) for the careful comparison). While the phone is off, vivo's system refuses new pages to apps that may not show pages from the background, whichever screen they are on, and does not tell the app. Touches arrive and lists scroll; only what should open a page does nothing. Checked on the same model, a V2352A with OriginOS 6: with only that permission changed, pages stay shut when it is off and open when it is on. With "Wake when needed" the phone is now lit before the tap; otherwise a tap that led nowhere says why and what to change. Once the app has the permission, its pages open with the phone off and nothing has to be lit. All three were tested on that phone.
- `press` is held as long as it says. Presses of 100 to 300 ms were all held for 300 ms while the reply named the shorter time. Through accessibility, a `press` shorter than the system's long press is now a click, not a long click.
- `status.screen_off.app_opens_pages` (vivo and iQOO only) tells whether the app on the background screen may open pages while the phone is off, or `unknown` when the system will not say.
- **Another way to mute where the system does not keep the setting** (#154; thank you [peter125816](https://github.com/peter125816) for testing again and again). Systems such as vivo's accept the `PLAY_AUDIO` setting, report success and store nothing. When reading it back shows that, the app's sound is now routed to a channel nobody listens to, both what plays already and what it plays later. This covers automatic muting on the background screen and muting by hand, and needs Android 13 or later. It holds while Agent-VScreen's privileged service runs, and the sound comes back by itself when that ends; apps you muted by hand are muted again when it starts. Checked on a V2352A.
- **Black background screen with the phone off, now also on Android 13, 14 and the first releases of 15** (#158). beta7 covered only newer systems, which say that the background screen has gone to sleep. Earlier ones go on saying it is on when it sleeps with the phone, while an app opened there shows nothing but black, so "Wake when needed" did nothing. The system is now asked whether the screen is really awake: with "Wake when needed" the phone is lit first, and in the other modes the reply says why the picture is dark. A background screen with a display group of its own was never affected.
- **Muted from the first sound.** An app on the background screen used to be muted once its picture had settled, so what it played first came out of the phone, on every model. It is muted while it starts now. Apps opened by Skydive were not muted automatically before; they follow the same switch now.
- **"Heard now" lists apps again on Android 14 and later.** The system prints the audio format after the mute state; it was read as a reason for being muted, and the list stayed empty.
- **Switching icon models no longer downloads again.** Going back to the built-in model used to delete the large one. Now it is only a choice, and the download stays on the phone.
- **Round buttons on the home page stay round.** Take over, Stop and Release were as wide as the words under them, and the last one got what was left: with the longer words of Indonesian, French or Russian it became an oval, more so after Stop. They are equally wide now, and their words wrap or get smaller together.
- **A Storage page** (Settings › General) shows what takes space, clears the cache with one tap, and clears downloaded models, tasks, Skydive sessions and logs one by one. A running task, conversation or recording is left alone, and settings, tokens, routines and app notes are never part of it.

## 2.1.1-beta7 (versionCode 121)

Fixes the background screen staying black while the phone is off and update checks that stopped at an older version, and supports kernel-mode Tailscale. The signature is unchanged: install over 2.1.0 or an earlier beta.

- **"Wake when needed" works for the picture too** (#158, reported by [wuli2291-netizen](https://github.com/wuli2291-netizen); thank you). On later releases of Android 15 and on 16, a background screen that the system gives no display group of its own goes to sleep with the phone, and an app opened then showed nothing but black. The setting used to light the phone only when touch was blocked; now it does so when there is no picture, too, up to the lock screen and within the same limits on frequency and heat. Keeping a task alive or watching a page never lights the phone, so a screen you turned off stays off.
- **The background screen takes touches again after the phone has been off for a while.** On Android 13, 14 and the first releases of 15 it went on drawing, but the system dropped every touch on it, and those versions have no call to wake one screen. A wake lock bound to the background screen now does it, and the main screen stays off.
- `launch` says when the background screen had to be woken, and when it still sleeps, why and which setting helps.
- **Checking for updates always finds the newest version.** Once a new version had been found, Check for updates only opened that one again, most visibly after downloading a version without installing it. Now it asks every time, and a newer version takes the place of the older one and its package. The quiet check when the app is opened runs at most once an hour instead of once a day, and opening the notes from the home page checks again too.
- **Skip a version**, whether it is not downloaded yet, downloaded, or failed to. The home page stays quiet about that version and tells of the next one.
- **Kernel-mode Tailscale** (#156, #159 by [vifdiwxfs](https://github.com/vifdiwxfs)): System Tailscale mode now finds the `tailscale0` interface that `tailscaled` makes on a rooted phone. Only a point-to-point interface of exactly that name counts; request signing, the device list and lockout for remote access are unchanged.

## 2.1.1-beta6 (versionCode 120)

Six more languages, updates inside the app, and safer connections on the phone. The signature is unchanged: install over 2.1.0 or an earlier beta.

- **Six more languages**: Traditional Chinese, Korean, French, Brazilian Portuguese, Russian and Indonesian. Phones set to Taiwan, Hong Kong or Macau follow the system into Traditional Chinese. The language is chosen on a page of its own. The Indonesian texts began as a translation by [itzmarr](https://github.com/itzmarr); thank you.
- **Update inside the app.** The home page tells of a new version, with the notes of every version in between, in Chinese or English. The package is downloaded in the app, its SHA-256, name, version and signature are checked, and Android's installer takes over; nothing is installed silently. This needs the permission to install apps, which Android asks for the first time.
- **Downloads go on in the background.** Updates and the large icon model share one downloader. It shows its progress in the notification shade, goes on where it stopped, and tries several routes at once, also as the shell when your VPN leaves this app out. Opening the notes already makes the connection, so Update begins soon after the tap (0.4 s instead of 17.9 s on the same network).
- **Security.** Before the privileged service hands a local request to the app, whoever receives it must now answer a random question with the app's key. One fixed byte was enough before, so a malicious app on the phone could have taken the internal port while this app was not running and received requests with their access tokens. The forwarding for public MCP is protected the same way. We know of no case where this was used; if you had apps you do not trust on the phone, renew your tokens on the Tokens page.
- Fixed: a long status at the top of the home page ran under the power button. "App sound" said the opposite of what it does and is now "Mute apps".
- The icon model no longer lists ModelScope and Hugging Face, which never had the files.

## 2.1.1-beta5 (versionCode 119)

Fixes Skydive not starting on some phones in beta3 and beta4. The signature is unchanged: install over any earlier version.

- **Skydive begins on an empty background screen again (#157).** With no app there it opens its own app list first. The privileged service's list of allowed commands knew that page only by its full name, not by the short one that is sent, and refused it with "cannot start own package on non-0 display". This concerned Root, and phones where Shizuku does not run commands itself and the privileged service does. Thanks to [vifdiwxfs](https://github.com/vifdiwxfs) for finding and fixing it.

## 2.1.1-beta4 (versionCode 118)

Conversations with Skydive no longer break off, it remembers and goes on with earlier ones, and agents can give it tasks. The signature is unchanged: install over 2.1.0 or an earlier beta.

- **Skydive no longer drops you back to its start page in the middle of a conversation.** A written session ended after 60 idle seconds and took the page with it, and the moment in which the background screen is rebuilt for a landscape app could pass for you closing it. An idle disconnect, a dropped connection, the other side closing or Stop now leave you in the conversation, which says "Paused" or why it broke off, and goes on with what you say next. The back arrow leaves it. It is still there after the system has killed the app.
- **Skydive remembers what was said.** It leaves its memory with the client, and we did not keep it, so after a reconnect it often could not see the conversation. Each conversation's memory is now kept on the phone, given back with the next connection, and deleted with the session. When the service does not take it, the text of the conversation goes along instead.
- **Go on with an earlier conversation.** Continue in the session list takes the place of Do it again, and brings the memory of that conversation back.
- **Spoken words have text.** A voice bubble shows the words once Skydive has understood them.
- **Agents can give Skydive tasks.** New command `vscreen live "<task>"`: hand over the whole job and get the result back; `--more` adds to it or goes on in the same conversation, `stop` ends it. The task shows on the Skydive page with the agent's name. It runs under that agent's own permissions, never joins a conversation of yours, and lifts neither your Stop nor your takeover. "Let agents give it tasks" on the Skydive page turns it off.
- Fixed: the service refused our reports of steps that did not work out, and the model kept waiting for them. Its question before a decisive step was never shown. The last words it had not shown yet when it finished are no longer lost.

## 2.1.1-beta3 (versionCode 117)

Adds realtime control (experimental) and the fixes of a full security review. The signature is unchanged: install over 2.1.0 or an earlier beta.

- **Realtime control (experimental).** A Skydive page in the bottom bar: sign in with ChatGPT and OpenAI Skydive watches the background screen as video and drives it live. It taps, drags, zooms, types and uses shortcuts, listens to text or voice, and its marks and pointer show on the picture. Takeover, Stop, app rules and payment confirmation are those of every other agent; while you have the screen, or an app you set to Blocked is in front, no picture leaves the phone. It also works when your VPN leaves AVS out: this traffic then goes out through the privileged service. It uses an unpublished interface that may stop working, and the screen (and your voice) goes to OpenAI only while a session runs. Turn it off in Settings › Experimental.
  - It needs a ChatGPT plan that includes Skydive: Pro (outside the EEA, the UK and Switzerland) or Business Premium. OpenAI also lets Plus and Business Standard try it until January 2, 2027. The fastest speed is for Pro 500 only and not shown on other plans. An open microphone uses the allowance even while nobody speaks; muting stops that.
  - By voice it does not wait for the end of a sentence. Recording starts with the tap, so what you say while it connects arrives too; it begins with the first part it can act on, and what you say later adds to that or corrects it. The page moves with your real voice and the model's, keeps a voice bubble for what you said, and tells whether it listens, thinks, works or speaks.
  - Opening an app no longer waits for a still picture: one that is on the background screen comes back with its page, another is started and the session goes on at once.
- **Faster.** Each command of the command line starts dozens fewer processes (`title`: 330 ms before, 149 ms now, measured on a phone). `launch` has no fixed waits left, and an app found to be drawn at full size is not measured again at every launch. Screen reading remembers lines that did not change, also when they moved up with a scroll.
- **Public MCP is no longer marked experimental.** It is still off by default.
- **Muting the background screen covers cloned apps (#154).** Only the first user's copy was muted before. A mute the system keeps on the UID record alone is no longer taken for refused and undone. A mute that did not take now quotes the system's reply.
- Operit ToolPkg `2.1.1-beta3` requires the exact address in the same call as a one-time code, disables redirects and verifies the connection before saving. CLI code installs likewise require an explicit address. Copied setup commands name the active port even with a permanent token.

Security, from a full review before this release:

- **A remote request can no longer drop the mark that says where it came from.** A device on the private network could use a crafted header to pass as a caller on this phone, past the allow list and the limit on wrong tokens (a valid token was still needed). This was in the built-in Tailscale; Funnel and ngrok are hardened the same way.
- **The buttons of the confirmation page act only on the request it shows.** When that one ran out behind the lock screen while another was waiting, they acted on the other.
- **Paying is confirmed however it is pressed.** Enter or Space on a focused pay button, Enter in a text box of a checkout page, a swipe or drag that stays on the button, and a drag along a "slide to pay" slider are now treated like a tap.
- **Read-only and confirm-every-time apps can no longer be operated with keys.** Arrows, paging and Tab still work; any other key counts as input.
- **Only keys that apps receive.** A numeric key code can no longer take or end a call, mute the microphone, change the volume, control media or open an app on the main screen.
- **A look-only agent reaches the screen and nothing else.** An `act` that only waited still ran the before and after steps kept for the app; `events` handed it the events of the agent using the screen; and a look of its own changed what that agent's `#N` meant.
- **Nothing is recorded or read while you have the screen,** so the agent cannot look back at it afterwards; the same while an app you set to Blocked is in front. When an allowed app opens a blocked one by itself, the replies of `launch` and `handoff in` no longer show that page.
- **Revoking a token takes effect at once.** Its running command stops before the next step and the rest of its batch is not run; so does resetting the main token. The main token can no longer name another agent's session.
- **Diagnostics no longer carry what other apps said.** Notices any app on the phone popped up, which may hold a one-time code, went into the log and from there through `vscreen diag` to an agent or into an issue; they are no longer logged. `vscreen diag` also masks IP addresses, host names and mail addresses as the diagnostics page does, and `status` no longer tells cloud clients the tailnet's name, address and devices.
- **With Root, state files in `/data/local/tmp` are always made anew** and never written through a link someone left there.
- The built-in tunnels are compiled with Go 1.27.5 and an updated network library, with the standard library's security fixes. cloudflared is now 2026.12.2; it may first ask over HTTPS how to connect, and the page says so when that is blocked.

## 2.1.1-beta2 (versionCode 116)

Security beta that also carries the HyperOS fix from beta1, which was tagged but never published. Signature unchanged; can be installed over 2.1.0.

- **A one-time onboarding code goes only to the address in the setup message.** The Operit package and the CLI installer used to try local ports in turn and give the code to the first program that called itself `agent-vscreen`, so another app on the phone could pose as it and redeem the code first. The message copied from the app now names the address the service is really on, also after it moved to another port; the package needs the address together with the code and no longer tries ports.
- **After a port change, proof comes before the token.** The Operit package signs its requests on the same phone too and no longer sends the token; when another program takes the old port it looks again instead of reporting a bad token. The HTTP and MCP setup messages ask for proof that the port holds the token first.
- **The Operit package's `usage_advice` is in Chinese again** for Chinese users.

## 2.1.1-beta1 (versionCode 115)

Beta for the HyperOS Shizuku UserService timeout (#146 / #149 / #150 / #151). Signature unchanged; can be installed over 2.1.0.

- **Shell-process fallback for Shizuku display binding.** When same-user ADB Shizuku does not deliver the UserService Binder, the display service starts as a short-lived shell process and returns its Binder directly. Healthy devices keep the UserService path. A remembered shell preference falls back to UserService in the same attempt if PING fails. This beta still needs HyperOS device verification.

## 2.1.0 (versionCode 114)

Stable release uniting the 2.1.0 beta cycle (codes 110–113) with final UI alignment, progressive disclosure, display-binding reliability (#146 / #149), and real-device QA fixes.

- **Unified native light-purple Miuix UI & icon hierarchy.** Unified Home, Connect, Public Access, Settings, Fullscreen, Teach Review, Ask, Strong Confirm, and Floating Window; replaced indented radio rows with fixed-inset animated `SelectRow`, added soft-lavender `SettingsIconBadge` icons across config pages and real app icons in Sound & App Rules, fixed Public Access check-card layout, padding, and URL wrapping, and trimmed redundant secondary labels throughout.
- **On-Demand remote wake & lifecycle consistency (#145).** Privileged Gate (protocol 26) hosts Built-in Tailscale and Public MCP wake while On-Demand sleeps with single-owner switching; added Hide from Recents and unified per-entry close policies, manual agent-turn release/handover with `Turn`-identity isolation (no stale `BUSY` after handover), clean Always-On standby reset, and EOF disconnect forwarding across Gate (fresh daemon bound on upgrade to code 114).
- **Canonical English agent prompts & fine-grained progressive disclosure.** English single source of truth for agent prompts, specs, codes, watches, and events; added `help <cmd> --opt` and `help codes <CODE>`, behavior-triggered hints (`field`, `popup`, `segment`, `hold`, `bare` even alongside `[Kept]` recall), channel-specific picture-delivery guidance (CLI path / MCP inline `type: "image"` / HTTP URL), `<screen-data>` isolation on short diffs and region zooms, `(x,y)` coordinates in `AMBIGUOUS` candidates, and `INPUT_BLOCKED_SCREEN_OFF` when tapping a sleeping blocked screen.
- **Smart teach storyboards, visual icon library & non-blocking start checks.** Save cropped visual templates (`icon:<name>`) and preserve teach storyboards across `done`/`release`; numeric-keypad detection works with localized labels and live OCR, **warning (`NOT_AT_START`) with the full uncompacted storyboard (`vscreen_lesson_*.jpg`) instead of hard-blocking playback** so slightly different screens can still reuse segments; fixed stale motion masks hiding digits after relaunch.
- **Display-binding, diagnostic & OAuth hardening (#146 / #149).** Hardened `VScreenRemoteDisplay` binding lifecycle (`bindGen` coalescing, off-main `PING`, explicit reconnect bypass), strict `op 7 -> 6 -> 0` Gate fallback, async startup leftover-hold cleanup, real `PING` checks in `fix`, unreadable task-list handling, deferred Public OAuth grant creation, `McpDiag` wire diagnostics, and guided feedback with `CrashStore`.

## 2.1.0-beta4 (versionCode 113)

Privileged Gate On-Demand wake for Built-in Tailscale & Public MCP (#145), manual agent-turn release & standby reset, deferred Public OAuth grant creation & MCP wire diagnostics, redesigned Help page, and canonical English agent prompts with transport-aware progressive disclosure.

- **On-Demand Built-in Tailscale & Public MCP wake via Gate (#145).** Added two independent On-Demand wake toggles under Settings › General › Running & close behavior; the privileged Gate (protocol 26) allowlist-hosts `libtsbridge.so` / `libcloudflared.so` (with SELinux staging fallback, `tailscaled.state` Binder sync, and strict `APP / GATE` single-owner switching) to wake the sleeping app on remote or cloud requests.
- **Manual agent release, standby reset, and pill alignment.** Added manual turn-release/handover controls on Home and agent screens; stopping and returning to Always On atomically resets turns, open task entries, pending prompts, and overlay dock/mini state; fixed status-pill optical vertical alignment.
- **Deferred Public OAuth grant creation & `McpDiag` wire diagnostics.** Public OAuth creates token and grant records only after a verified `POST /oauth/token` PKCE exchange (eliminating orphan pairings when client callbacks fail); diagnostics record recent MCP handshakes and `content` block types/byte sizes.
- **Help page redesign & Settings declutter.** Replaced the wall-of-text Help page with 3 quick-action tiles, 4 grouped sections, and Miuix bottom sheets with direct setting jumps; updated stale help copy and trimmed redundant secondary labels.
- **Canonical English agent prompts & transport-aware progressive disclosure.** Removed the agent-reply-language setting and unified all agent prompts, command specs, codes, and API/MCP/CLI replies to English; added compact MCP `toolDescription` contracts for `act`/`note`/`teach`/`ask`, conditional MCP `guide` loading, deduplicated `teach` replies with safe-repeat and `NOT_AT_START` bounds, `changed = 113` ability refreshes for `ask`/`teach`/`notes`, remote HTTP `AgentNews` URL/signing preservation, and updated `vscreen.sh`, `API.md`, `docs/TASKS.md`, and ADRs.

## 2.1.0-beta3 (versionCode 112)

First public 2.1.0 pre-release: unified native light-purple Miuix design, Hide from Recents & per-entry close policies (#145), guided diagnostics & local auto-triage, visual icon library & smart teach storyboards, and hardened system-Tailscale On-Demand wake (PR #144).

- **Hide from Recents & unified close behavior (#145).** Added Hide from Recents and customizable policies for Recents swipe, notification close, and background-screen `×` under Settings › General › Running & close behavior; On-Demand `endRun` preserves local Gate wake and booked schedules, and `onTaskRemoved` is ignored when hidden from Recents so swiping into Recents during a manual launch never kills the screen.
- **Guided feedback, local auto-diagnosis, and crash trace persistence.** Replaced the cramped feedback dialog with a native Miuix page (`Route.Feedback`) featuring passive local triage (flagging Xiaomi/HyperOS Shizuku UserService timeouts, missing permissions, OS freezes, and recent crashes before filing), synchronous scrubbed fatal-crash persistence (`CrashStore`), deduplicated diagnostic headers, and readable English internal error logs instead of `<text N>` placeholders.
- **Per-app visual icon library, smart teach storyboards, and widened `ask --field` / `look --field`.** Save cropped visual templates for icon-only/game buttons (`tap|until|if icon:<name>`) with thumbnails in Records › Routines; routine recording preserves start & progress storyboards across `done`/`release` for initial-state verification; result selection supports 1-tap smart selection, bottom titles, and region values.
- **Unified native Miuix UI & Records › Routines redesign.** Unified Fullscreen, Teach Review, Ask, Strong Confirm, and Floating Window into native light-purple Miuix; added uniform soft-lavender icon badges across Settings; reorganized Records › Routines into per-app pages and Miuix bottom sheets; removed dead local/private query bloat.
- **System Tailscale On-Demand wake & same-IP VPN rebind (PR #144, thanks @issoso).** Added atomic `GATE op 7` configuration, enforced a single tailnet listener owner (`OFF / APP / GATE`), tracked actual bound ports and `ifIndex` / `NetworkHandle` rebinds, and brought Gate tailnet preface reads inside HTTP timeout and idle eviction accounting.
- **Reliability & thermal improvements.** Manual background-screen launch wakes On-Demand mode automatically; thermal stops pause watches instead of discarding them and resume after cooldown; fixed main-display `FLAG_SECURE` bleed, API 37 RGBX frame probing, On-Demand home self-wake, and beta update ordering.

## 2.0.4 (versionCode 95)

Stable release covering 2.0.4-beta1 to beta8 (code 87–94), plus:

- **Remote access follows the service in On demand** (#126): built-in Tailscale and public access are online while the service runs, and public access no longer keeps an On demand service running; opening the access, remote or public pages wakes the service so checks and pairing work; stopping the service no longer turns public access off; the public page shows when it is online and can switch to Always running or a schedule.
- **The local port stays up while On demand sleeps** (#135): the privileged helper has a `SLEEP` call (protocol 25) that releases all screens, gives back frozen apps and restores muted sound but keeps the process and Gate, so local MCP and HTTP clients wake the app instead of being refused; an older helper that does not know the call is ended as before.

Summary of the betas: change the agent port in the app, focused feedback with privacy-preserving diagnostics (beta1, #100, #102); connection status on Connect, pages updating on change, elapsed-time waits, multi-session and continuation fixes, append-only event journal and one task-lifecycle table (beta2, #105–#109); a cleaner Connect page and records filter (beta3, #111); public MCP dynamic client registration, kept notes and lessons recalled, faster CI (beta4, #113–#116); frames on demand, compressed replies and byte counts (beta5, #118, #119); dead picture feed reconnect, Samsung Wake when needed tip (beta6, #121, #122); Spanish interface, closed loops from the current picture, pages that forbid screenshots, CLI NOT_READY, reading models freed when idle (beta7, #125, #127–#130); muting checked against what is heard (beta8, #133). Details below.

## 2.0.4-beta8 (versionCode 94)

- **Muting is checked against what is heard** (#133): muting sets a system switch, and a track that is already playing may only follow it when the app plays again. The players in `dumpsys audio` are now read back: App sound lists what is heard now, marks an app that is muted but still playing (pause and play again in the app), and lists sound from another package such as a game runtime with its own uid, which can be muted there; manual mute and `sound mute` say when the playing track was not stopped; `sound list` adds `heard`.

## 2.0.4-beta7 (versionCode 93)

- **Spanish interface** (#127): the app can be shown in Spanish.
- **Closed loops start from the current picture** (#128): between commands the newest frame can be held back for up to a second; it is no longer dropped, each command and each closed-loop check (`until`) takes it first, and a pure-color hold keeps the last frame, so `press … hold until color:` right after the screen changed no longer lets go at once.
- **Pages that forbid screenshots are not a picture fault** (#129): a flat picture over a readable page is checked for a window that forbids screenshots (FLAG_SECURE); such a page is not reconnected or reported, and `look` says why the picture is black. Otherwise only the silent reconnect runs by itself; detaching the picture (the app pauses briefly) runs only as `fix picture_stuck`.
- **CLI: an unreachable phone gets no command** (#130): a connection that never came up within 5 s is reported as `NOT_READY … the command was not sent`, not `RESULT_UNKNOWN`; CI now runs the CLI tests.
- **Reading models are unloaded when idle, one screen helper** (#125): the reading models (PP-OCR, the element detector, ML Kit) are released after 5 minutes without use in every service mode; a new screen helper takes over the port and the old one exits, so the port stays 18765.

## 2.0.4-beta6 (versionCode 92)

- **Dead picture feed reconnects** (#122): when the background screen's picture stays one flat color for 20 s while accessibility still reads at least 3 texts, the capture surface is handed to the display again (as is, then detached and given back, at most 3 times) without rebuilding the screen, so the app keeps its page. `status` warns `picture_stuck`, `fix picture_stuck` reconnects at once, and the diagnostic counts reconnects and recoveries.
- **Samsung recommends Wake when needed** (#121): on Samsung phones Settings marks Wake when needed as recommended, and Keep on during tasks gets a hint that it can black out the background screen while the main screen is on; the diagnostic shows the One UI version and status lists the Samsung device tip.

## 2.0.4-beta5 (versionCode 91)

- **Frames on demand** (#118): between commands a background screen that keeps changing is converted about once a second (full rate during commands, takeover, lessons and boosts); the background reading no longer makes its own full-size copy; the PP-OCR sessions are closed when the service stops.
- **Compressed replies and byte counts** (#119): replies that leave the phone (tailnet, public) go gzip-compressed when the client accepts it (not streams, pictures, loopback or small replies); the diagnostic's load section lists replies and bytes sent per local / tailnet / public.

## 2.0.4-beta4 (versionCode 90)

- **Public MCP sign-in prefers dynamic registration** (#113, #114): authorization server metadata no longer advertises CIMD, so clients register through `registration_endpoint` and the phone needs no outbound request to the client's site. URL `client_id`s are still resolved; `grant_types`/`response_types` are intersected with what the server supports, and a redirected metadata URL gets a readable authorize page in zh/en/ja. The pairing card leads with Returns to.
- **Kept notes and lessons recalled** (#116): entering an app (however it was entered) lists its notes and lessons/segments with their calls in [Notes]; a lesson's start page suggests `use`; a stretch that goes wrong points at what is kept or at `teach`; `done` suggests a note after a step that worked only after a miss. `note` records the page it was written on.
- **Faster CI** (#115): the device build compiles only what the emulators install; natives are cached by source hash; emulator jobs retry once; docs-only changes skip the matrix; tag releases reuse main's CI and Device results for the same commit and only sign.

## 2.0.4-beta3 (versionCode 89)

- **Cleaner Connect page** (#111): connection checks fold into one status row (Normal / Waiting for an agent / N need attention) and only checks that need the user are listed; every check, the manual checks and Check again move to a Connection status page. Short settings-style states; the always-true app installation row is gone.
- **Records filter beside the title** (#111): list pages take a `titleEnd` control on the large title's line that moves into the bar when it folds; the agent filter uses it.
- **Smaller fixes** (#111): agents that never connected no longer show progress chips; generated task titles space Latin app names from Chinese text; consistent "agent" wording.

## 2.0.4-beta2 (versionCode 88)

- **Connection status on the Connect page** (#108): service, port, permission, pairing and background screen readiness, each tappable when not ready; `vscreen --check` and install messages come from the shared text table (Chinese and English).
- **Pages update when their data changes** (#107): Overview, Records and Schedules follow change signals instead of 2 s / 4 s polling and stop refreshing while not on screen; a 30 s pulse remains for settings without change callbacks.
- **Clock changes no longer bend waits** (#106): screen queue, confirmations, asks, async tasks, MCP tasks, pairing window and OAuth codes measure elapsed time; dates on the wire and on disk stay wall time.
- **Multi-session and continuation fixes** (#105): CLI pictures per connection and session; REST/MCP turn nested picture references into URLs / attachments; a phone approval starts the continuation; two connection slots reserved for control commands and per-session limits on long waits; `task runs`.
- **Event journal** (#108, #109): append-only journal with snapshots instead of rewriting `events.json`; same delivery rules; an unreadable store is quarantined and rebuilt.
- **Task lifecycle in one table** (#108): retention, capacity and cancellation for idempotent requests, async tasks and MCP tasks.

## 2.0.4-beta1 (versionCode 87)

- **Change the agent port in the app** (#102): Connect › On this phone edits the port (1024–65526, fallback span may not touch the internal 18775–18789 ranges); a running server and built-in Tailscale move to it at once. Agents already connected need the connect message copied again.
- **Feedback that helps find the problem** (#100): "Report on GitHub" first asks what kind of problem it is (battery or heat, an action did nothing, cannot connect, crash or freeze, something else) and one line on what happened; the line becomes the issue title, and the summary holds only the diagnostics for that kind, with only what is unusual (a healthy watchdog list and the raw liveness JSON are gone).
- **Diagnostics name busy processes**: which processes use the CPU (ours, anything shell or root started, anything hot), their average load, age and parent chain, marked ours / not ours; plus the battery, failed commands counted by verb and warnings and errors merged with counts.
- **More privacy in reports**: commands are listed by verb and outcome only, never their arguments; words in the log in non-Latin scripts and other apps' package and process names are masked; "Copy diagnostics" is redacted like the GitHub report.

## 2.0.3 (versionCode 86)

Stable release covering 2.0.3-beta1 to beta4 (code 82–85), plus:

- **The confirm button says why a touch was ignored** (#96, #98): when another app's window covers the strong-confirm button (L5, e.g. an eye-comfort filter) or the touch is not a finger on the touchscreen (L6), the button and page show the reason for 3 s and the audit log records `strong_confirm_obscured`; both protections are unchanged.

Summary of the betas: thermal protection follows system thermal status with dwell and auto-recovery, default Relaxed (beta1, #82); screen-off wakes only the background screen and less background load on animated screens (beta2, #89); Root on-demand standby and stricter screen-off touch checks (beta3, #90); the background screen stays awake while the phone is locked (beta4, #95). Details below.

## 2.0.3-beta4 (versionCode 85)

- **Background screen stays awake while the phone is locked** (#93, #94 by @mteam88): with the phone locked the keyguard cuts every display group's timeout to 10 s, so the background screen went dark between steps and then hit "Repeated display wake suppressed". While work is pending and the phone is locked, the privileged service now refreshes only the virtual display's own power group every 5 s (`IPowerManager.userActivity` by displayId, never display 0). Targeted wakes no longer spend the key-wake budget and have their own loose cap (10 per 2 min, 3 s apart). Service protocol 24.

## 2.0.3-beta3 (versionCode 84)

- **Root mode resumes after on-demand standby** (#85 by @issoso): an on-demand or service-off stop puts an authorized Root daemon in a `SLEEPING` phase instead of `IDLE`, so status no longer reports `NEED_PERMISSION`; wake, turn-on, service start, connect and `fix` restart it; a delayed on-demand shutdown no longer fires after switching back to Always running. `status` reports standby and does not start Root.
- **Screen-off touch checks** (#86 by @issoso): cached screen observations expire after 60 s and a positive one is forgotten on `launch`; a touch counts as reached only on a page/activity change, a 25% whole-screen change, a 3% change around the tap point (outside moving areas) or an 18% change for gestures, so carousels and countdowns no longer pass. An explicitly dropped touch or a zero-reaction tap is retried once (screen off: on the blocked route; phone on but locked: through an accessibility node action).

## 2.0.3-beta2 (versionCode 83)

- **Wake only the background screen while the phone is off** (#87, #88 by @zjc1772665101-source): in Wake when needed mode, a blocked touch first wakes only the virtual display's own power group (`IPowerManager.wakeUpWithDisplayId`), so the main screen stays off; the main-screen wake lock is the fallback where the system lacks the API or input does not recover within 0.8 s. Main-screen state now follows display 0. Steps report `via=wake_display`. Service protocol 23.
- **Less heat on animated and game screens** (#83): background OCR backs off on a picture that never settles while no command runs (up to one reading every 8 s); with background recording off, at most one frame a second is kept between commands; waits ask for every frame only in their first 1.5 s; frame comparison reads rows instead of single pixels.

## 2.0.3-beta1 (versionCode 82)

- **Thermal protection no longer stops on ordinary warmth**: the policy follows Android's own thermal status and thermal headroom first, with a smoothed battery temperature only as a safety net; every tier needs its condition to last (30–60 s) and leaves with a margin, so brief warmth or a single vendor "severe" report does nothing. Relaxed (default) throttles and pauses OCR only at critical status / 50 °C and stops at emergency or 55 °C held 60 s (immediately at shutdown / 58 °C); Standard throttles at severe status / 100% thermal load / 47 °C and stops at critical or 52 °C held 60 s. The stop clears by itself after 60 s cool (180 s after a repeat within 1 hour); a lock persisted by an earlier run only counts time since the phone was last hot. Settings › Thermal protection: Relaxed / Standard / Off; `thermal` adds `mode`, `headroom`, `limited`, `ocr_paused`.

## 2.0.2 (versionCode 81)

Stable release covering 2.0.2-beta1 to beta3 (code 78–80); code unchanged from beta3.

- **Handed-back apps return to full screen**: apps opened in a small window, split screen or picture-in-picture during a takeover are restored to full screen when they come back to the background screen; handing back from split screen moves only that app; an app moved to the phone screen from the full-screen page counts as yours; orientation syncs right after hand-back (beta1, #73).
- **Import and export**: routines, agent scripts, notes and habits can be shared to other devices, saved as files, or imported from files and other apps, with a preview and name-conflict choices before import (beta2, #76, #78).
- **On demand closes when done**: about 20 s after the agent finishes, the background screen and its apps close, then the service stops; takeover or viewing keeps it up, and Home and the notification say why; `release` also ends the turn (beta2, #77).
- **More reliable text input**: the screen service writes the clipboard as shell and pastes, so input works without the app in front, in web fields and with the screen off; screens without their own focus (below Android 14) get focus for keys and paste; `type "text" paste|keys|a11y` picks the method, `type+` appends (beta2, #79).
- **Overheat thresholds up 2 °C**: reduce load from 45 °C, pause OCR at 46 °C, auto stop at 47 °C (beta2, #75).
- **Screen-off touch delivery is checked, not assumed**: on systems that drop background-screen touches with the phone screen off (e.g. HyperOS 3.0), the first touch checks whether it was dropped and switches to accessibility or Wake when needed; Wake waits up to 5 s for the screen to become interactive; `act` without steps starts no turn; `status` adds `screen_off.input_via` (beta3, #80, issue #48).
- Japanese README (beta1).

## 2.0.1 (versionCode 77)

- **Stable release**: the 2.0.1-beta1 and 2.0.1-beta2 changes below, unchanged.

## 2.0.1-beta2 (versionCode 76)

- **Japanese UI, language follows the system**: added a Japanese UI (`assets/i18n/ja.json`, looked up by the English text); the default language follows the system (Japanese, Chinese, otherwise English).
- **Clearer, standard wording**: statuses, setting names and descriptions use standard system wording (service modes Always running / On demand / Off; states Running / Standby / Connected); routines, watches, setup messages and setup codes are named consistently across Chinese, English and Japanese.
- **Cleaner settings & consistent layout**: removed the duplicate Connect group from Settings and moved General before Recognition; shared `Edge` constants plus `DotLine`, `AvsField` and `SectionHeader` components align titles, edges, dotted cards, input fields and section entries across Home, Connect, Records and Settings; the home status pill folds to a dot on scroll; task details show only real frames.

## 2.0.1-beta1 (versionCode 75)

- **Long lists fold & UI fixes**: connected agents, tokens, temporary allowances, bookings, and watches show their first few rows when long; connected agents sort by most recently used; fixed `TaskTitleBar` collapsed placeholder dropping CJK font height metrics.
- **About & quick feedback**: new Settings > About row opening the GitHub repository, and one-tap redacted diagnostics reporting from the diagnostics page.
- **Token lifetime, optional one-time codes & sensitive clipboard**: new tokens are permanent by default, with 30 / 7 / 1-day expiry as options; for CLI, HTTP and Operit the wizard can instead issue memory-only 10-minute single-use `avc_...` codes for CLI (`VSCREEN_CODE`), HTTP, and Operit (`vscreen_configure`), redeemed via `POST /v2/pair/exchange` on local/Tailnet `ApiServer` only (never `PublicServer`); copied credentials and `VScreenTyping.pasteText` mark clipboard items with `android.content.extra.IS_SENSITIVE = true` and hide previews.
- **Public MCP pairing, OAuth 2.1 CIMD & per-pairing isolation**: pairing cards show the source address, and requests beyond the open-card limit queue (cap 32) and can be found by code; added an optional 3-minute strict pairing window and authenticated-only 24h idle close; added **OAuth CIMD** (`client_id_metadata_document_supported: true`) with SSRF IP filtering plus pinned-IP TLS transport using original hostname SNI/certificate verification (blocking DNS rebinding) and a clear "Verified metadata document domain" badge; every approved pairing creates an isolated `GrantRecord` and public token (even under a shared CIMD URL); persisted device-only clients across restarts; added RFC 9207 `iss`, 30s single-retry refresh rotation grace, and redacted public 500/502 errors.
- **Dual-stack MCP `2026-07-28`, `ext-tasks` & privileged/HTTP hardening**: full stateless MCP `2026-07-28` support (`server/discover` returning `supportedVersions` and `_meta serverInfo`, SEP-2243 header validation `-32020`, missing tasks capability `-32021`, unsupported version `-32022`, flat `CreateTaskResult` with `ttlMs`, inline terminal `result` on `tasks/get`, unified atomic `Phase` cancellation, safe multi-step `act` continuation preventing duplicate side effects) alongside legacy `initialize` compatibility; lookup-before-evict idempotency in `ApiServer`; `VScreenDisplayService` (protocol 19) caller UID enforcement on all transactions and pure-JVM `ExecAllowlist` with zero runtime `sh -c`; `HttpCore` monotonic deadlines, anti-smuggling checks, chunked SSE framing, and bounded 500-key rate limiting.
- **Payment confirmation & screen-text isolation**: apps evaluate payment context from the same live observation (`contextEls`) as the tapped target; `ScreenText` sanitization, `<screen-data>` fencing, and strict separation between platform `Note.system_text` and third-party `screen_excerpts`.
- **Screen-off routing, keep-awake, thermal protection & watchdogs (`#48`/`#60`/`#61`)**: added three-mode `PhoneScreenMode` and `InputReach`/`InputRoute` accessibility routing; `wakePhoneForInput` polls `InputReach.probeDirect` directly on the target virtual display and keeps plain `keepOnLock` strictly separate from `wakeInputLock`; passive read-only commands do not reopen turns; two-stage thermal hysteresis with persisted recovery baseline and toggleable hard-stop (`ThermalPage`); `LoopWatchdog` supervision for critical background loops in both app and privileged processes.
- **Android 16/17 compatibility, CI supply-chain gates**: three-tier dynamic discovery for Shizuku, Sui, AXManager, Nightzuku, Shevery, and compatible forks plus hardened API 36/37 Root fallback; isolated release signing keys to the tag-only `release` GitHub environment (no manual approval step), pinned Actions to 40-char SHAs, added `DocsSyncTest`, `check_aoci_coverage.py`, 10 ADRs, and eval required-task gating (`T14a..T16a`) with `--times`-aware `compare.py`.

## 2.0.0 (versionCode 74)

- **Keep screen on during tasks**: optional setting (off by default) preventing the phone screen from timing out while an agent task is running and releasing immediately when it ends.
- **Screen-off running on more phones**: refusing the always-unlocked display option no longer drops the background screen's own power group; diagnostics and status list any system-refused display options.

## 2.0.0-beta16 (versionCode 73)

- Cleaner `until text:` typing-wait diagnostics, leaner MCP `tools/list` (hiding deprecated `zoom`/`frames` aliases), shown-only `structuredContent` elements with structured byte metering, recent-5 segment listing on `launch`, OCR icon-noise absorption in clickable rows, `look --last` replay dedup matching `[Meanwhile]`, screen-scaled `spots`, compact `task recap`, English punctuation fixes, and two-tier soft OCR thermal throttling.

## 2.0.0-beta15 (versionCode 72)

- Live ticking countdowns on Waiting-for-you cards; turning the service Off ends the app process cleanly; clearer payment / temporary-allow / public no-system permission wording; improved `key esc` fallback, unconfirmed typing diagnostics, and trailing duration syntax for `swipe`/`drag`.

## 2.0.0-beta14 (versionCode 71)

- Full self-reported agent names preserved without 16-character truncation; annotated screenshots for Cloudflare Tunnel step 4 (Routes tab, Published application, Service URL form).

## 2.0.0-beta13 (versionCode 70)

- Inline public channel setup steps with deep links and official docs; top-of-screen bar when an agent waits for you (`user_on_phone` + `[Waiting for the user]` reply block); rewritten cloud agent onboarding covering web connectors, own MCP config, and RFC 8628 device flow.

## 2.0.0-beta12 (versionCode 69)

- Paste-and-save fields inline inside Cloudflare and ngrok setup steps; service Off stops public/remote access, schedules, and display service cleanly; thermal overheat protection; more reliable Back navigation, OCR stability, and `repeat N:` / unquoted offset step forms.

## 2.0.0-beta11 (versionCode 68)

- Agent elevation requests (`elevate` / `permissions`) with temporary or permanent fingerprint approval; Cloudflare Tunnel and ngrok public MCP channels with live self-test; RFC 8628 browserless device-code pairing; English agent replies by default (configurable in Settings › General); stricter payment checks on coordinate taps, mid-stretch rate checks, and effective public scope clamping.

## 2.0.0-beta10 (versionCode 67)

- Settings regrouped by Connections, Permissions, Background screen, Recognition & recording, General, Updates, and Records & diagnostics; standardized 6-row permission wording (App actions, Sensitive, Irreversible, Payments, System, High action rate).

## 2.0.0-beta9 (versionCode 66)

- Per-agent 6-row permission table (`Policy`: Look only / Steady / Easy / Full / Custom) where widening requires biometric confirmation and narrowing applies immediately; lighter one-tap confirmations for non-payment / non-widening prompts with this-turn / today ranges; 10-minute auth-code lifetime and source address in diagnostics.

## 2.0.0-beta8 (versionCode 65)

- Fixed built-in Tailscale (`GOOS=android`) missing the LocalAPI `cert/` route causing Funnel TLS handshake 404s, with active cert verification before reporting ready (`cert` intermediate state); reworked public access onboarding into a 5-item prerequisite checklist (`funnel-check`, one-tap fixes with `QueryFeature` URL / admin fallback + copyable `nodeAttrs`, auto-recheck on resume, once-only versioned risk consent); bucketed public rate limits and pairing caps by real client source (`ipn.FunnelConn.Src` → `X-AVS-Public-Src`, IPv4 `/32`, IPv6 `/64`) with coalesced pairing notifications; batched all unapproved strong-confirmation risk dimensions into one prompt with Standard (default) / Strict security levels, onboarding scope grant, and editable agent permissions; made `--hold` freeze and verify via `cgroup.events`/`wchan` before replying with upfront `HOLD_REFUSED` for system/persistent/IME/system-media processes and per-app circuit breaking; separated `until text:` timeout reasons (absent / pre-existing / `NOT_READ`); routed real Android Toast accessibility events into `Loud.TOAST` and removed OCR toast guessing; replaced open-loop `seek` with closed-loop numeric/adaptive search with start pre-check and per-read timeout; unified ONNX Runtime onto a shared non-spinning global pool with always-on 50-record diagnostics and 3-run detector verification sentinel; promoted peer connection methods, fixed display-cutout landscape floating window geometry, seamless fullscreen return, and mini-window toggles; added an in-app post-upgrade changelog bottom sheet shared with `AgentNews`; added `guide <topic>`, removed deprecated command suggestions, and excluded icon buttons from page titles.

## 2.0.0-beta7 (versionCode 64)

- Added public MCP access over official Tailscale Funnel (Headscale rejected upfront): dedicated loopback `PublicServer` (`127.0.0.1:18785`, constant-time `X-AVS-Public`, `/mcp` and OAuth 2.1 endpoints only), RFC 9728/8414/7591/8707 discovery and dynamic registration, PKCE S256 with 8-char pairing code and biometric/PIN strong confirmation (`system` never granted, hold-to-confirm disabled), 1 h access tokens and 30 d rotating refresh tokens with reuse full-revocation, risk warning flow, ongoing Off notification, 24 h idle auto-close, auto-reset on app update, and prompt-injection notice in core `guide`.

## 2.0.0-beta6 (versionCode 63)

- Added `StrongConfirm` and `StrongConfirmActivity` with `FLAG_SECURE`, `filterTouchesWhenObscured`, anti-tapjacking / anti-accessibility-click hardening, biometric/PIN verification (removing one-tap notification Allow buttons), multi-dimension `Risk` evaluation (`NEW_CLIENT`, `SCOPE_OPERATE`, `SCOPE_SYSTEM`, `HIGH_RISK`, `RATE`), and single-gate enforcement verified by `confirm_attack.py` emulator adversarial tests.

## 2.0.0-beta5

- Added `act --hold` and `note hold on|off` (Android 14+ post-reply app pause managed by the privileged Gate with automatic unhold before the next command, on timeout/takeover/release, or on app exit), short-range single-act rules `act --on "<cond> => <step>[ x1..x3]"` with shared persistence debounce and claimed BEFORE/AFTER windows, and first-line reply time hints (`X.Xs since last reply`) with a one-time `BEFORE` coaching note.

## 2.0.0-beta4

- Added closed-loop gestures (`press … hold until`, `drag … hold until`, `drag … seek until`) using existing `Probe` with region-only crop OCR (`readCrop`) and paused background OCR while fingers are down; added `GestureRecord` (pickup, follow, after-release `stayed`/`snapped_back`/`elsewhere`/`unknown`), `SNAP_BACK` loud reason, and fixed 4-cell drag strips in full replies.

## 2.0.0-beta3

- Added reply protocol v3 (`Loud`, short quiet replies when all actions meet expectations with escape hatches `act --full` / `note reply quiet|full` / auto-escalation, `PageBook` page cards, cropped change images at 960/360/640 px, event-based `[Meanwhile]` with toast and popup detection, 1200-token reply budget) and externalized session memory (turn counter, `task recap`, layered core + 8-topic `guide`).

## 2.0.0-beta2

- Added Gate in the privileged service process: holds the public loopback port and forwards raw TCP bytes to the app's internal port; wakes a frozen or force-stopped app within 3 s or returns `503 NOT_READY`, and cancels held agent fingers when heartbeats go stale.

## 2.0.0-beta1

- Added the evaluation harness (`:torture` 13 deterministic scenes and `tools/eval/` task runner) and reply cost metering (`meter` in JSON replies and step logs for characters, estimated tokens and image tokens), leaving text replies unchanged.

## On `main` since 1.4.2-beta3 (not released yet)

- **Fewer false "the screen did not change" from slow apps**: when the picture after an action's first wait still matches the one before, `act` looks up to 1.5 s longer (also for the last step under `--fast`). A late change is waited out and both moments are counted from the action: "the screen changed late, 2.0s after the action, and settled at 2.6s", or "… was still changing when time was up at 5.0s". A `--stop` condition met meanwhile stops the stretch at that step, without `NO_CHANGE`. "The screen did not change" (`NO_CHANGE`) now means no change was seen within that window, about 1.5 s later than before. If the screen changes only after the observation window closes, the step can still report `NO_CHANGE`; and the check compares a sampled picture, so it does not prove a tap missed.
- Step counts read "1 step", not "1 steps": Records, lessons, automations, `use` replies and "1 setup step left".

## What's new in 1.4.1

- **Schedules and watches per agent**: same names no longer overwrite each other; forgetting an agent clears its schedules and watches.
- **Steadier self-hosted Headscale**: the control server resolves even with a proxy such as FlClash on; public DNS is used only when every phone DNS is unreachable.
- **Shizuku**: diagnostics include Shizuku's version, permission and user state; the hint leads with the usual cause (Shizuku must be started again after a restart).
- Fixed Remote › Advanced not opening; schedules, watches and task ownership are more reliable; app data stays out of system backups.

## What's new in 1.4.0

- **A new app**: four tabs (Now, Connect, Records, Settings), each page with one main thing; explanations moved to second-level pages. Purple glass throughout.
- **Every agent on its own**: each connected agent gets its own token, records and saved steps; lessons are shared. One inbox on the home page collects what agents need from you, and notifications open the right page.
- **Teaching, rebuilt**: one lesson flow from the request to the saved segment, a record button that answers the agent's request, and a review pane beside the live screen. A repeated `teach` returns the saved lesson instead of asking again. Agents tidy the page back to its starting state before they ask.
- **Keyboard**: `key ctrl+a` / `shift+tab` / `alt+f4` combos; `type` at once or `type "…" slow` letter by letter. In full screen the keyboard button opens your own input method.
- **App sound**: Settings › App sound lists every silenced app and gives sound back; the `sound` command does the same for agents. Muting now sets both of Android's sound records, for phones that only check one of them.
- **`fix` repairs more**: silenced apps, a stopped foreground service, the built-in Tailscale; "fixed" is checked afterwards, not assumed.
- **Port taken**: when another app (or a clone-space copy) holds the port, the service takes the next free one and says who holds it; local agents find it by themselves and Tailscale forwards to it.
- **Smaller, faster reading**: PP-OCRv6 tiny detector + small recognizer (11.5 MB); `collect` skips search bars and keeps going to the real end; `repeat … until` judges the last look on what the screen shows now.

## What's new in 1.3.0

**One step language for scripts, saved segments and lessons**

- `*` in words is any characters: `tap *Bluetooth*` taps the item holding it, `wait text:Total*items`; `words@2` is the second place from the top, `@-1` the last. When the same words are in several places, the reply marks each with its `@N`.
- Flow: `try <step>` or `try { … }` (not found or not as expected: skip and go on); `if text:Close { tap Close } else { back }`; `repeat 3 { scroll down }`, `repeat { scroll down } until text:End`. Braces may span lines and nest. A mistake runs nothing and says how to write it.
- `note save <name> "steps"` stores or rewrites a segment without running it, taught ones too.
- **Human pacing**: `act --human`, or `note human on` to keep it for an app. A random pause before each action, taps slightly off-centre inside the element with uneven holds, varied swipe and drag durations and ends, typing 1–3 characters at a time. Waits and conditions are unchanged.

**You teach it, it asks you**

- **Teach it by doing it**: do it once on the background screen and it is saved as a segment agents can replay. Take over the screen, tap the record key in the bottom bar, work as usual and tap Done; the review page says where each step came from, lets you untick slips and name it. A tap on words becomes `tap <words>` (found again when the layout moves); only when no words name the place is it a point. Words that appear, or the app that comes up, after a step become its `until`, so the replay waits for the same result. Typed words become a blank `{1}` that agents fill with `use <name> <values>…`; passwords are never kept. Agents can ask for a lesson with `vscreen teach "what to show"`; "Show it" on the phone starts recording right away.
- **Show me**: `vscreen ask "Which one do you mean?"` puts the question on the phone; you tap the place on a picture of the background screen and the agent gets the point and the element there. Boxes, choices and text answers work too; with `--async` it waits until you answer.
- **Lessons are smoother**: "Show it" takes over and records at once, "Done" also hands the screen back. A tap on a search result after typing is kept as "the N-th item holding the typed value" (`tap *{1}*@2`), so replaying with another value taps by content, not by place. A saved lesson keeps one contact sheet of its key steps (red rings mark taps); agents get it with the teach reply and again with `note show <name>`. The app's Schedules & lessons page searches lessons, deletes several at once and shows blocks indented.
- **The floating window tells you when it has a question**: the folded tab turns into a violet question mark; expand it or go full screen and answer yes/no and choices right there.

**Seeing clearly, tapping right**

- **Checks judge only what came after the action**: `until text:…` counts words that appeared after the action, once the app reacted and the picture settled; when nothing changed, the reply says the app did not react.
- **Numbers belong to one page**: on a new page an old `#N` is `STALE_ELEMENT` and never lands on the same words there.
- **Areas that keep moving** (videos, live streams, carousels) are recognized: they no longer slow every step or list bullet comments as changes.
- **Seeing your own taps**: the [Meanwhile] sheet has a frame before each action with where it touched circled, and spare places show what actions led to. `vscreen frames` looks back at the recording: longer, denser or a given stretch.
- **One element per place**: OCR no longer repeats words the app's own elements carry; `collect` gathers by cards and keeps two columns apart, leaves tab bars out, and confirms the end with a second swipe elsewhere.
- **Word taps are faster**: `tap <words>` looks in the app's own elements first and needs no full-screen OCR when they settle it.
- **Time as it was spent**: every reply says how long the phone took and on what; the command and the liveness check go out together, and pictures are smaller.

**On call, or fully out of the way**

- **Schedules**: `vscreen schedule "weekdays 07:00"` books when an agent will use the phone; before each time the service is started and checked, and you are told in time if something blocks it. One-off bookings too (`today 10:30`). `ready` at the top of `status` says whether it can be used.
- **Always on / hidden / blocked**: the switch on keeps it running; off hides it (no notification, nothing in the background) while a local agent or a booking can still wake it, and it hides again afterwards; "Block agent access" is really off.
- **The background screen is muted**: its apps make no sound on the phone.
- **Main-screen notes only when we disturbed it**: you switching apps on the main screen is no longer reported.
- **Agents learn about app updates**: an agent's next use of vscreen shows what changed for it and asks it to refresh its note.

**Remote access that holds**

- **Built-in Tailscale**: one node at a time that lives and dies with the app's process, so a restart by the system no longer leaves the phone unreachable for minutes; the saved login is kept while the server cannot be reached ("dropped, reconnecting"), so you are not asked to log in again; "Connected" is the real link state, with the relay and how often it dropped.
- **A token is enough over the built-in Tailscale**: no signing, and MCP clients connect remotely as they are.
- **The CLI no longer hangs**: an unresponsive local app is woken and tried again; when the app restarts or stops answering for a minute during a command, the CLI stops and says why; a remote phone that does not answer is explained (hidden, blocked, offline, logged out). `VSCREEN_PROXY` sets a proxy.
- The log and `status` record why the previous app process ended, and when the app went to the background, was frozen or the node stalled.

**The app**

- The home page holds the switch, the screen, anything waiting for you and a set of tiles (Connect, Permissions, Screen & window, Schedules & lessons, Activity log, Setup), each with its one key fact; explanations sit behind "?". The app, the floating window and full screen share one violet glass look.
- **Check for updates**: "Check for updates" on the home list looks at the GitHub releases and shows what's new with a download link; the app also checks quietly at most once a day.
- The Shizuku grant button always answers: already granted, Shizuku not running, refused before or no dialog shown — each is said and leads you to the right place; the grant state is read again when you come back to the app.

Not verified on every phone: whether vendor background managers let exact alarms and the wake broadcast through for a frozen app; whether muting with `PLAY_AUDIO` works for every player on MagicOS.

## What's new in 1.2.0

This version rebuilds the command gate, the reply format, the security model and the guide for agents, and went through two real-phone regression rounds with [docs/TASKS.md](TASKS.md) (Honor Magic 7, MagicOS 11). The upgrade table from 1.1 is in section 9 of [API.md](../API.md).

- **Structured results**: every reply carries `ok`, `code` and `next` (look at the screen / fix the command / ask the user / retry later), plus each step's status, the screen's elements and the notes. A stretch that stops at a step is a failure; no reading text to find out. The new API is `/v2`; `/v1` is unchanged and stays for one more version.
- **One command table**: option checks, help, MCP tool schemas and the docs are generated from it. MCP has one tool per command besides `vscreen`.
- **More precise taps**: text that appears several times is listed with coordinates instead of tapping the first; a `#number` whose element moved away is not tapped at its old place; an action that changed nothing is flagged.
- **Shorter waits**: a page left with only a spinner or blinking cursor counts as settled. Perception is driven by new frames.
- **One input path**: taps, swipes and keys are injected by the display service; dumpsys parsing and shell `input` are gone.
- **A token per agent**: look-only / operate / everything, revoked separately, with separate sessions.
- **Signed requests**: from another device the token never travels, requests cannot be replayed or altered, and replies are verified. The CLI does it by itself.
- **The user confirms on the phone**: payment, irreversible steps, force-stop, taking an app off the main screen, and apps set to "ask every time". A flag added by the agent no longer counts. A trusted agent can be given 30 minutes without confirmations.
- **Activity log**: who ran which command, when, with what result. Typed text is recorded as a length only.
- **Harder to knock over**: connection cap, request size and time limits; a command stops when its caller disconnects; a resent request never runs twice; long work can run `--async` and be collected with `task`; commands queue.
- **Events are not lost**: kept until the next fetch, re-fetchable, stored on disk; watches resume after an app restart; the event broadcast goes only to an app you name.
- **A rewritten guide for agents**: built around one loop (look → act → check), with what to do next for each result code; `vscreen guide` is one page.

- **Hands-off by default**: Permissions in the app has two levels. The default, "hands-off", asks you on the phone only for the step that actually spends money (pay, place order, transfer, top up) and for apps you set to "ask every time"; "careful" also asks for irreversible buttons such as delete, steps toward a purchase, force-stop and taking an app off the main screen. The "clear" button next to an input box is no longer treated as irreversible.
- **A new page layout**: the home page goes Connect → Permissions → Settings → Activity log; permissions live in one place (level, app rules, tokens) and settings are grouped (floating window / background screen / reading and recording).
- **A smoother floating window**: its picture is scaled to the size shown at 20 frames a second (30 while you control the screen) instead of the agent's full-size frames; moving the window updates its position once per display frame, so it stays under the finger; after taking over, your finger reaches the screen as it moves, so lists follow it. A landscape screen opens almost as wide as the phone, and each orientation keeps its own size.
- **Look-only tokens can look**: their `act` (no steps or only waits) looks at the screen in use; `stop --force` and `handoff in` need the "everything" scope.
- **Numbers never point at the wrong element**: on one screen a number names one element; after a scroll the same element keeps its number and new ones get new numbers. A number whose element left the screen gives STALE_ELEMENT instead of tapping something else.
- **Floating window**: a landscape screen opens at about three quarters of the phone's width, and the whole window stays on screen when it appears or turns.
