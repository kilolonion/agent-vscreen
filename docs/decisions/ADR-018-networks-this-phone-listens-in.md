# ADR-018: One Listener for Every Network, and No Secret on One That Does Not Encrypt

- **Status**: Accepted
- **Scope**: `core/Nets.kt`, `core/Gate.kt`, `api/ApiServer.kt`, `api/OnboardingCodes.kt`, `api/ApiConfig.kt`, `host/Reach.kt`, `ui/Connect.kt`, `assets/cli/vscreen.sh`
- **Builds on**: [ADR-001](ADR-001-gate-accept-ack-and-wakeup.md)

## Context
Other devices could reach the phone over Tailscale, SSH or a public tunnel. People whose computer stands in the same room had to add one of those. Listening on the system's Tailscale address was written twice, in the Gate and in the app, each with its own search, its own watch loop and its own rebinding.

A local network differs in one thing that matters: anyone in it can read along.

## Decision
1. **A network is a `Net`** (`TAILSCALE`, `LAN`). `Nets` says which addresses belong to it and which callers may come over it; `NetListeners` binds them and follows their changes. The Gate and the app use the same two.
2. **Only named interfaces count.** Tunnels for the virtual networks; Wi-Fi, hotspot, cable, USB and Bluetooth sharing for the local one. Nothing names a mobile interface, where carriers also use private ranges.
3. **The Gate says which network a caller used** in the preface it already sends with its secret, and the server applies the rule of that network.
4. **No secret on a network that does not encrypt.** Requests over the local network are signed, and no setting changes that. A setup code is named by its hash, and the token comes back xored with a pad made from the code (140 random bits) and a nonce, with a proof. The CLI does this on every network when it can hash.
5. **Every network is off until the user opens it.** The Gate holds the local network whenever it runs; "Keep Tailscale online on demand" decides about Tailscale only.
6. **Addresses are named by their link** (Wi-Fi, wired, USB, hotspot), Wi-Fi first and the hotspot last. A phone with its hotspot on has two local addresses, and a computer reaches only one of them. The setup message names the network, lists the other addresses, and no longer speaks of Tailscale for every remote address.

## Consequences
- Pictures, text and commands are readable on the local network. The app says so where it is turned on. TLS would need a certificate that each client trusts, which a phone with a changing address cannot offer simply.
- The install script is fetched in the clear, as any first contact is. Someone who can change traffic, not only read it, could replace it.
- MCP clients cannot sign and therefore cannot use the local network.
- The fallback for screen services that predate the one-call setup of the Gate is gone. They were refused at the handshake already.

## Not Included: EasyTier
It was built and taken out before any release. It needs a server with a public address or someone's shared node, and a VPN slot that most of its users already give to a proxy; running it without a tunnel needed the user to enter addresses by hand and exposed other apps' local services. The built-in Tailscale does the same with an account alone.
