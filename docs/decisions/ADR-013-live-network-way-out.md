# ADR-013: Realtime Vendors Are Reached Along the User's VPN, Tailscale Is Not

- **Status**: Accepted (`2.1.1`, protocol 27)
- **Scope**: `core/Egress.kt`, `live/LiveNet.kt`, `live/rtc/RtcPeer.kt`, `ui/LiveHelp.kt`, `core/VScreenDisplayService.kt` (`EGRESS`)

## Context
VPN apps on Android sort traffic by app (UID). The built-in Tailscale breaks inside a proxy VPN, so the app tells users to leave Agent-VScreen out of theirs. A realtime vendor may only be reachable through that VPN. Both live in one app, so no VPN setting serves both: the first user who tried Skydive got `403 unsupported_country_region_territory` after signing in, because the browser was inside the VPN and the app was not.

## Decision
1. **Split inside the app, not by the user.** Tailscale keeps going out as the app. A realtime vendor goes out as the shell, where our privileged service already runs and which proxy VPNs normally carry.
2. **Only when it applies.** The shell is tried first only while a VPN is on that leaves this app out (`Vpn.OUT`); the app's own way is second. With no VPN in sight the order is reversed (transparent proxies on rooted phones sort by app too, unseen). Inside a VPN the app's own way is the only one. The user's VPN is neither changed nor gone around.
3. **No open door.** `Egress` offers a CONNECT proxy to the hosts a vendor names (port 443, TLS end to end) and forwards to single public addresses, on loopback only. Unused for 60 s, closed.
4. **WebRTC through address rewriting.** Each candidate in the vendor's answer is replaced by a loopback port that stands for it. ICE passwords and DTLS fingerprints are not tied to addresses, so encryption stays end to end. In this mode WebRTC must be allowed to use loopback and its network monitor is off.
5. **Look, but do not make the user wait.** An empty request to both hosts at once shows whether this way out is served. It runs when the user taps sign in or turns to the input box, never by itself. A quick no stops the sign-in; a slow answer does not (one TLS handshake took 7 s on a real proxy node), it arrives while the user is in the browser. The connections are kept for the calls that follow.
6. **Every failure says what to do.** `EXIT` (region or untrusted address), `NETWORK` and `MEDIA` (UDP) lead to steps in the VPN app; account failures lead to the account. The exact code stays visible and can be copied.

## Alternatives
- Put the app back into the VPN: Tailscale drops every two minutes again.
- Ask for the proxy app's local port: manual, and HTTP proxies do not carry UDP.
- A second app with its own UID: another install and another grant.

## Consequences
- With "only proxy selected apps", the shell is not in the VPN unless the user adds `com.android.shell`; the guide says so.
- A vendor's media needs UDP through the proxy node. Its TCP addresses, if offered, are relayed as well.
- Regional terms of the vendor still apply to the user; the page says the interface is unpublished and may affect the account.
