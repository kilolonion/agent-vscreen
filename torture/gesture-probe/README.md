# Gesture probe

A standalone Android test app for separating touch delivery, widget behavior, and visual observation. It does not inspect other apps. It has no network permission or service; the latest 32 trace entries stay in the current Activity and are cleared by **Reset** or leaving its process.

## Build

With the repository's Gradle wrapper, a Java 21 JDK, and an officially installed/licensed Android SDK (platform 37), run from the repository root:

```sh
./gradlew -p torture/gesture-probe assembleDebug
```

The APK is `torture/gesture-probe/build/outputs/apk/debug/gesture-probe-debug.apk`. Install it on your authorized test device, for example with `adb install -r <apk>`, and open **Gesture probe**. This standalone Gradle project is not registered in the main settings or included in the main APK.

Host-only test: `./torture/gesture-probe/run-jvm-tests.sh` (Java 21 JDK). An installed Eclipse compiler jar can be set as `ECJ_JAR=/absolute/path/ecj.jar` if the host only has a JRE. These tests cover the recorder, not Android input dispatch or screenshot reporting.

## Test protocol

Write down Android version/build, Agent-VScreen version, device/display, orientation, screen state, and system hold/slop shown at the top. Start each comparison with a still list and hit **Reset**. Start with your finger on the real Android device; then repeat on the owned fixture through the usual authorized Agent-VScreen controls. If comparing the physical screen to a virtual/secondary screen, keep results separate and get fresh positions for each screen. Use a fresh visible center, keep the original action text and response (including `via`, warnings and `changed` when rendered), and do not change any defaults or permissions to get a result.

| Case | What to do on the fixture | What to look for |
| --- | --- | --- |
| Short tap | Tap the middle of **Touch and hold area** once. | A complete down/up and one short-click callback. |
| Stationary long press | Hold the same center still, past the displayed hold threshold. Repeat through a fixed press (default and explicit 800ms; if the device hold preference exceeds that, run a separate longer control without changing preferences). | Long-click callback and down/up duration. A finger may produce MOVE rows; the fixed native input is expected to send no MOVE. Compare the actual sequence, not merely the requested duration. |
| Real motion | Use a short real drag/quick swipe on **Inertial list**. | MOVE/coalesced points and real scroll-state transitions. A fast enough release yields **fling**, then **idle**. |
| Changed selection | From A, tap **Recommendations** once. Repeat B → A. | Tab callback and the distinct selected page badge. A → B is deliberately a change within the same Activity, not navigation to another window. |
| No selection change | From B, tap **Recommendations** again. | Tab callback with **selection unchanged**, no new badge. This is a valid delivered click with the same selected content. |
| Busy scene | Repeat the changed and unchanged tab taps while the list is genuinely flinging; compare with idle. | Moving list alone does not prove a tab changed; use the badge and callback. |

For coordinate controls, replace `X Y` using the latest view in that session, for example `act "tap X Y"` or `act "press X Y 800ms"`. Do not reuse coordinates after a rotation or layout move. For a separate element control, use the current label or freshly observed element reference. If an already authorized call uses an accessibility action, a real callback may occur with **no** MotionEvent; do not manipulate screen state or permissions to force this path.

**Freeze readout** keeps recording while temporarily freezing the displayed counters and trace, so the recorder itself will not change more pixels during the observation. The page badge and scrolling list still update. Note the visible badge and the Agent-VScreen result **before** unfreezing. For a separate semantic check from A, use `until text:` with the unique string printed only in the B badge (the exact localized phrase, not the Recommendations button caption already present before the action) or do a fresh read after the action. Neither screen motion nor a button ripple proves selection.

Trace rows show `ACTION`, geometric initial area, down/event uptime, age at Activity dispatch, point ID/count, and window-relative pixel coordinates. The area describes the point, not which child consumed it. The final row summarizes elapsed event time, radial and per-axis excursions, MOVE count, and historical sample count for the original finger while tracked. MOVE rows are displayed at most once per 45 ms, but all delivered samples update the summary. The finite buffer may evict a long sequence's earliest rows; read each test before the next. Diagnostic controls are not logged as test gestures. System hold/slop are context for the stock fixture widgets, not claims about other apps' recognizers. This app cannot establish what Chrome or any other Activity received.
