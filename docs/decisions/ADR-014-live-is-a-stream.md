# ADR-014: A Live Session Is a Stream, Not a Loop of Commands

- **Status**: Accepted
- **Scope**: `live/Live.kt`, `live/LiveHands.kt`, `live/LiveScreen.kt`, `live/LiveVoice.kt`, `live/LiveMarks.kt`, `live/LivePainter.kt`, `live/rtc/*`, `live/skydive/SkydiveWire.kt`, `core/VScreenDisplay.kt` (`FrameTap`), `core/VScreenTyping.kt` (`typeNow`)
- **Builds on**: [ADR-012](ADR-012-live-control-providers.md)

## Context
The first version worked and was slow: about 2.3 s from one tap to the next, of which the phone spent 0.08 s on the tap. The rest was the way from the screen to the model and back. `vscreen act` can afford to wait for a screen to settle and to read back what it did, because the agent thinks for seconds anyway. A realtime model stands still for exactly as long as the next picture takes.

What was found:
1. The frame pump converts one frame a second while no command runs, and a live session did not count as one. The last frame of a page change, the one the page stops on, fell to the 20 fps cap and then waited for that conversion. Until then the model was sent the middle of the change again and again. The user's own preview ended late in the same way.
2. WebRTC starts at 300 kbit/s and learns little about the line from a still screen, so a page change can take long to get through. This one is reasoned, not measured on a real line: over loopback, where nothing is lost and probing is quick, a new page reaches the other side's decoder in about 0.3 s with the old and the new limits alike.
3. The session said that it times its steps (`client_action_freshness`) and never sent the times.
4. A picture carried the time its encoding ended, not the time it was taken.
5. Marks were answered as done and drawn nowhere. The model looked for them in the video, drew them again, and told the user that they do not show.

## Decision
1. **Whoever watches live ends on the frame the screen ends on.** A `FrameTap` says how soon it would take a frame it passes over; the pump hands it that frame then. The full conversion for everyone else keeps its slow rate, so a live session adds no 14 MB bitmaps.
2. **The next picture comes quickly even when nothing changed**: every 100 ms for 1.5 s after a step, else every 250 ms (500 ms when the phone is warm).
3. **The line starts wide**: 2 Mbit/s, between 0.6 and 3.
4. **Every result carries the time its step was done**, on the same clock as the pictures, in seconds. Not when it began: an app answers when the finger lifts. The unit is not documented and open clients differ; read as anything larger, ours only makes pictures look newer, never makes the service wait.
5. **Nothing waits to see what a step did.** Typing is not read back, wheel turns that wait together become one movement, points of a drag go straight to the finger, records are written on another thread.
6. **The checks before paying stay as they were.** Only their time changes: what is under the pointer is read while the pointer is on its way.
7. **Marks and the pointer are part of the picture.** `LivePainter` draws them once for everyone: into the frames the model gets (`Stencil`, laid over the I420 planes, so a frame costs only the covered pixels) and over every window that shows the screen. Marks at a place go when the page is touched, scrolled or changed.
8. **A dropped connection is taken up again** by the same session, up to four times, with what was said so far. A task that was under way goes on from what the screen shows. Turning the microphone on in a written session uses the same way. A used-up allowance, a safety stop or a refused account ends the session.
9. **Check the target, not the age of the stream.** Keep sampled luminance before overlays, its capture time and screen identity across still repeats. For a press based on content older than our last input, compare the target patch with the latest one. A changed target retires that content and earlier dependent input, not the next frame or the second tap of a double tap.
10. **End the turn before uncovering its window.** A manual Stop fences Live input and hides its window without a persistent Stop lock. A passive end hides only a window covered by the session page and preserves takeover. The next worker waits for the old turn to release its finger and frame tap.
11. **What the model may not see is covered; the stream goes on.** While the user has the screen, or an app they closed to background operation is in front, no frame leaves the phone: a plain picture with a sentence stands in its place, so the model knows to wait or to go home. A command decided on that picture is refused. Afterwards it starts with a frame taken from then on, not one kept back. The app in front is looked up every 200 ms, so an app that opens a closed one can show it for that long.
12. **The user is heard from the tap on.** The microphone is ours (`LiveVoice`), not WebRTC's, whose recording thread asks us for sound instead. What is said while a connection is made, or made again, waits (20 s at most) and is sent at the pace of speech; pauses are shortened until nothing is behind. Never faster than speech: how the other side's buffer takes a burst is not known. Switched off, the microphone is followed by 1.5 s of silence, or the other side waits for the end of the sentence.
13. **Speech is not a turn.** The vendor decides by itself when it has heard enough and says nothing about it: no transcript, no start or end of speech. So nothing on the phone waits for the end of a sentence, and nothing is dropped because the user speaks; the model cancels its own steps. By habit it waits for a complete request, so a session by voice is told to begin with the first part it can act on and to take what follows as an addition or a correction. Steps that cannot be undone wait for the whole request.
14. **Opening an app is a step like any other**, not a wait. `VScreenShell.open` brings a task that is there to the front as it is, or gives the order to start and returns; where the app came up is checked afterwards. The long way (`doLaunch`) stays for what needs the screen rebuilt: an app of the other orientation, a fitted screen, a game. The home page works the same way, so "spotlight, name, return" no longer holds the worker for seconds.
15. **What the user cannot read, they see.** With no transcript, their loudness is what shows they were heard: a line that moves with the microphone and with the played voice, and a bubble with the shape of what was said. What the microphone hears while the model speaks counts as the model.

## Consequences
- The log line at the end of a session gives the time from a picture to the step decided on it, the time of a step, and the round trip (median / 9 of 10). These tell a slow line from a slow phone. Another line gives how long it took to connect and how much voice had waited.
- Speech over the model's own voice is sent, and the vendor may stop for it, but the page shows it only once the model is silent.
- What is left of the wait is the model's thinking and the user's line. The faster model tier costs more allowance.
- The model sees its pointer in the video, as it does on a desktop.
