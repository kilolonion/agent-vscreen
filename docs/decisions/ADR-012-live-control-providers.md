# ADR-012: Realtime Control: One Vendor-Neutral Session, Vendors as Adapters

- **Status**: Accepted; the Skydive adapter speaks an unpublished interface and is experimental
- **Scope**: `live/*`, `live/rtc/*`, `live/skydive/*`, `ui/LiveTab.kt`, `ui/LiveHomeActivity.kt`, `core/VScreenDisplay.kt` (`FrameTap`), `host/HostService.kt` (microphone type)

## Context
Agents drive the background screen by looking, thinking and sending a command. Realtime models (OpenAI Skydive is the first) watch the screen as a video and act as they go. More vendors will offer this, each with its own transport and gestures. The screen, the user's rules, takeover, records and heat limits must not be built again for each.

## Decision
1. **A live session is an ordinary turn.** `Live` owns the one screen under the reserved session `@live`, as `ManualScreen` does under its own. The floating window, takeover, Stop, task records, thermal limits and idle release therefore apply without special cases.
2. **A vendor is an adapter.** `LiveProvider` signs in, connects, and turns its wire format into `LiveCommand`s and `LiveOutcome`s back. It never touches the screen. `live/rtc` is a plain WebRTC peer that another vendor can reuse; one that uses something else implements `LiveLink` its own way. It also says what the page may offer: a choice that only some plans include (`LiveOption.Choice.open`) is not shown to an account on another plan, and a value kept from an earlier account falls back to the default. The plan is taken from the service's own reply, because a token still names the old one for a while after an upgrade.
3. **Rules are applied in one place.** `LiveHands` carries out every command under the same checks as `vscreen act`: control epoch, app rules, and confirmation on the phone before paying or an irreversible step, whether a finger or a key presses it (Enter or Space on what has the focus). Keys are named: the vendor cannot send a key code. The vendor's own safety check comes on top and replaces nothing.
4. **Commands belong to a picture.** Each picture sent is booked with its size, screen generation and control epoch. A command whose picture no longer fits is answered as stale, not carried out. The nearest picture counts: a service may go by its own clock, and demanding our exact stamp could refuse every command.
   When a session ends, the log says how many commands of each kind came and how they went, without content.
5. **Video comes from the existing frame path.** `VScreenDisplay.frameTap` hands over each composed frame before any bitmap is made. 544 px on the short side, both sides in whole 16s, at most 20 fps (10 when warm). How the model gets the frame the screen stops on, and gets it soon: [ADR-014](ADR-014-live-is-a-stream.md).
6. **The screen gets a home.** The phone's launcher cannot run on a virtual display, so `LiveHomeActivity` lists the apps there. It is reachable only for holders of `DUMP` (the shell) and closes itself on the phone's own display.
7. **ChatGPT sign-in happens in the user's browser** (OAuth with PKCE). Tokens are sealed with an Android Keystore key, excluded from logs, and removed on sign-out. The app names itself in its User-Agent.
8. **The page is on by default** and can be switched off in Settings > Experimental. Nothing connects before the user signs in and starts.

How a vendor is reached when the user's VPN leaves this app out: [ADR-013](ADR-013-live-network-way-out.md).

## Consequences
- Skydive can change or refuse this client at any time. Protocol surprises end the session with a stated reason; they are never guessed around.
- While a session runs, the screen's picture (and voice, if used) goes to the vendor. The page says so before sign-in. What the user does after taking over, and apps they closed to background operation, are not in it: [ADR-014](ADR-014-live-is-a-stream.md), 11.
- Native code finds its Java classes by name. The whole WebRTC library (`org.webrtc`, `org.jni_zero`) is kept from the shrinker, and CI compares the release APK with the unshrunk one (`check_native_classes.sh`); a unit test cannot see this.
- The vendor counts the time it listens, also in silence. An idle session by voice therefore ends after 3 minutes, and muting stops the sound within 1.5 s ([ADR-014](ADR-014-live-is-a-stream.md), 12).
- The WebRTC library adds about 12 MB of native code (arm64) before compression.
- Background OCR rests during a live session: the model reads the video itself.
