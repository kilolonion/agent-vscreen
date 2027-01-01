# ADR-016: Input Is Sent Once, and Each Question Has One Place

- **Status**: Accepted
- **Scope**: `core/ServiceCalls.kt`, `core/InputReport.kt`, `core/InputReach.kt`, `core/InputRoute.kt`, `core/InputFence.kt`, `core/Control.kt`, `core/A11yTree.kt`, `core/VScreenTyping.kt`, `core/AppId.kt`, `api/ApiServer.kt`, `core/Gate.kt`, `host/A11y.kt`, `cmd/VScreenAct.kt`, `live/LiveHands.kt`
- **Builds on**: [ADR-001](ADR-001-gate-accept-ack-and-wakeup.md), [ADR-002](ADR-002-input-fence-epoch-and-takeover.md), [ADR-014](ADR-014-live-is-a-stream.md)

## Context
On a POCO F5 (HyperOS 3) every injected key took about 5 s while the phone was locked: 26 events, 132 s (#164). Around that, what we did about slow or lost answers was found to be spread out and in part harmful:

1. One call that hung took the whole connection with it: the calls behind it waited their full time, and among them the user's Stop and the Gate's heartbeat. A command whose output was longer than a pipe holds could not end at all.
2. An input whose outcome was not known was repeated: the same touch after a picture that did not change, a tap by accessibility after a tap that showed nothing, Back after an Esc, a paste after a paste. Each of these acts twice when the first one did work.
3. `act` and a realtime session had two notions of how input gets through, and only one of them knew about a dark phone.
4. Whether agents can connect was asked by connecting, and behind the Gate a connection is a request that wakes the app.
5. Four places wrote the system's list of accessibility services.
6. A dual app (#165) has the same package name as the user's own copy, so the two could not be told apart.

**Why a key takes 5 s.** `PhoneWindowManager.interceptKeyBeforeQueueing` runs before a key is queued. For a key to a display other than the one with the system's focus it calls `WindowManagerService.moveDisplayToTopIfAllowed`, which ends in `syncInputTransactions(true)`: wait until every animation has ended, for at most 5,000 ms. AOSP 14, 15 and the first 16 do it even when the display may not take the focus. Where an animation keeps running behind the lock screen, every press and every release waits. `ASYNC` injection does not help, as this comes first; touches do not go this way. Source reading fits the measured 5,092 ms per event; no stack trace from an affected phone has confirmed it yet.

## Decision
1. **Every call has its own deadline, and calls are judged by what is overdue now** (`ServiceCalls`). While a call to a binder is overdue, new ones to it are refused at once as *not sent*. Nothing is remembered as "stuck": when the call returns, so does the service. What must get through has threads of its own: a change of control apart from the Gate, and the heartbeat one at a time, as a service that hangs keeps every thread sent to it.
2. **Three answers: not sent, sent, unknown** (`Delivery`). Only *not sent*, which is certain, may be sent again or another way. *Unknown* goes to whoever decides: `act` ends with `INPUT_UNKNOWN` and shows the screen; a realtime model sees the screen anyway. For a touch, `act` goes on to look, as that answers the question.
3. **The way is chosen before the first event** (`InputRoute`), for `act` and a realtime session alike: the control itself by accessibility where touches do not get through or nobody can say, then the phone lit where the user allows it, then one touch. What a touch showed decides the next one, never a repetition.
4. **Keys and touches are known apart** (`InputReach.keysSlow`). After one event of a second or more no further key goes down, held keys come up cancelled, and the reply says how many events went in. From then on text goes into the box itself, Enter is the box's own action, and the paste key stands in for a shortcut.
5. **Control only moves forward.** The service refuses an older epoch and says which holds. What the app says is always what holds at that moment, not what held when the message was asked for, so a late "allow" cannot undo a Stop; a service that did not take it is told until it does. The epoch starts at the time since boot, which the service cannot outlive.
6. **The Gate says whom it serves.** The answer to a heartbeat holds the port it listens on and the one it forwards to. If they are not ours the server binds again. Nobody connects to a port to see whether it answers. A lost answer to a set-up is asked for once more; no second port is opened beside our own Gate.
7. **Accessibility has one owner** (`A11y`) and three modes: not turned on by the app, on while the background screen is in use, always. Turning on needs Shizuku or root; turning off is the service leaving by itself and needs nobody. A list that cannot be read is not written. A user who turns it off is obeyed.
8. **An app's name holds its copy** (`AppId`): `package`, or `package@user`. It is made where the task list is read and taken apart where a command is built, so everything between compares strings as before. Notes, orientation and the user's rule go by the package. Only users known to hold dual apps are looked at (`AppId.dualUsers`: Android's clone profile or a maker's flag for it, else a number a maker keeps for its dual apps, which Motorola does for five; no single bit counts alone, since makers use the same one for different things): apps of work profiles, second spaces, secure folders and private spaces are neither listed nor started or stopped by name. (An app of theirs that is in front on the main screen is still named there, as before.)

## Consequences
- An agent may get `INPUT_UNKNOWN` or `INPUT_BLOCKED_SCREEN_OFF` where the app used to try again by itself. It costs a look, and it cannot pay twice.
- The first slow key still costs up to 10 s; nothing tells beforehand.
- Sound is muted for every copy of a package together. When the user has one copy in front, the other one is not muted either.
- `am force-stop` without a user ends every copy of an app; it now always names one.
- The service's protocol went to 35, so the first start after the update replaces a running service.

The control lane, the deadlines per call, the strict reading of the accessibility list and the on-demand mode were first proposed by [issoso](https://github.com/issoso) in [#164](https://github.com/kilolonion/agent-vscreen/pull/164).
