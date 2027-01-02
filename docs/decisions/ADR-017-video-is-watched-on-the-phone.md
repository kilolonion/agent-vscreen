# ADR-017: A Video Is Watched on the Phone, and Nothing Lasting Follows the Display's Rate

- **Status**: Accepted
- **Scope**: `cmd/VScreenVideo.kt`, `cmd/VideoTimes.kt`, `cmd/VScreenFrames.kt`, `core/PlayerSession.kt`, `core/Change.kt`, `ui/Look.kt`, `ui/Overlay.kt`
- **Builds on**: [ADR-014](ADR-014-live-is-a-stream.md)

## Context
An agent was seen watching a 4 minute tutorial with `act "wait 2s"` in a loop. In 224 s it got 31 pictures, one every 7.5 s, each a whole page in which the video was 469x206. Most subtitles were missed, and nothing told it how long the video was or which part mattered.

During the same task the floating window stood still for seconds while the main screen stayed smooth. The system's own count for the process: 114,767 frames in about 20 minutes, half of them drawn within 6 ms, and some 300 that took more than a second, with nearly none in between. In traces of the same load (Snapdragon 8 Elite, Android 17):

- The window drew at 105 frames a second. The picture in it has 20; the rest was the turning glow of its border, drawn for the edge tab as well.
- About one frame in a thousand waited 999 to 1,003 ms for the GPU. In that second the CPU was idle, and the GPU finished other apps' work within 11 ms. Only our window was affected.
- Text recognition runs below normal priority and was not in the way.

The fixed length points to a wait for a signal that is given up after a second, in the driver or the system. Which one is not known.

## Decision
1. **`video` is one command and one answer.** The phone plays, samples, reads and pauses. The whole course comes first (even jumps, one picture a part), then a stretch. Pictures are the contact sheets of `look --last`, cut to the video.
2. **The player is asked, not touched.** A media session says to the millisecond where it is and takes a place to go to. Only the shell or root may see it, so it is read in the screen service, for the package in front on our screen. Without one, the progress bar's own words give the time and a finger moves it.
3. **Times are the video's.** The player is asked once a second while it is watched, so loading and pauses do not count. Where a held finger is the only way to play faster, the session goes on counting at the old pace. The player's clock is read afterwards and the times are corrected; if it cannot be read, the reply says they are estimates.
4. **Where the video is** follows from what differs between places far apart in it.
5. **What is there all the time is no subtitle.** Readings of one line are merged; lines seen in most of them are said once.
6. **Anything that moves for as long as an agent works has a clock of its own** (`slowClock`, 12 steps a second). The edge tab is still. Fewer frames mean fewer of the one-second waits, and less heat.

## Consequences
- Speech is not heard. The loopback of `SilentRoute` could supply the sound without playing it aloud; recognising it needs a model of its own and is left for later.
- Protected videos stay black and are reported as such. Nothing is downloaded.
- A second process for the window was considered and rejected: the waits are not caused by load in ours.
