# ADR-018: One Listener for Every Network, and No Secret on One That Does Not Encrypt

- **Status**: Accepted
- **Scope**: `core/Nets.kt`, `core/NetRelay.kt`, `core/Gate.kt`, `api/ApiServer.kt`, `api/OnboardingCodes.kt`, `api/ApiConfig.kt`, `host/Reach.kt`, `ui/Connect.kt`, `assets/cli/vscreen.sh`
- **Builds on**: [ADR-001](ADR-001-gate-accept-ack-and-wakeup.md)

## Context
Other devices could reach the phone over Tailscale, SSH or a public tunnel. People who already run EasyTier, or whose computer stands in the same room, had to add one of those. Listening on the system's Tailscale address was written twice, in the Gate and in the app, each with its own search, its own watch loop and its own rebinding.

EasyTier's Android app is a VpnService. It gives the phone an address in a virtual subnet and does not leave other apps out, so nothing of EasyTier is needed in this app. A local network differs in one thing that matters: anyone in it can read along.

## Decision
1. **A network is a `Net`** (`TAILSCALE`, `EASYTIER`, `LAN`). `Nets` says which addresses belong to it and which callers may come over it; `NetListeners` binds them and follows their changes. The Gate and the app use the same two.
2. **Only named interfaces count.** Tunnels for the virtual networks; Wi-Fi, hotspot, cable, USB and Bluetooth sharing for the local one. Nothing names a mobile interface, where carriers also use private ranges.
3. **The subnet is checked on a virtual network.** Linux accepts a packet for the tunnel's address on any interface, so someone on the same Wi-Fi could otherwise pass for a member.
4. **The Gate says which network a caller used** in the preface it already sends with its secret, and the server applies the rule of that network.
5. **No secret on a network that does not encrypt.** Requests over the local network are signed, and no setting changes that. A setup code is named by its hash, and the token comes back xored with a pad made from the code (140 random bits) and a nonce, with a proof. The CLI does this on every network when it can hash.
6. **Every network is off until the user opens it.** The Gate holds EasyTier and the local network whenever it runs; "Keep Tailscale online on demand" decides about Tailscale only. (Until 2.1.2-beta2's second test build that switch silently kept the other two out of the Gate: they slept with the service, and EasyTier without a tunnel was refused.)
7. **EasyTier beside another VPN runs without a tunnel.** Android allows one VPN at a time, and most people who need EasyTier also run a proxy. EasyTier's app has a "No TUN Mode" that builds no VPN and hands callers on to `127.0.0.1`. There they look like agents on this phone, so the Gate asks the kernel's socket table whose socket it is (`NetRelay`) and treats EasyTier's as another device. It is refused while the switch is off. Bundling or downloading `easytier-core` was considered: it costs 6 to 10 MB or a downloaded executable, and its upkeep, for what the app already does.

8. **Addresses are named by their link** (Wi-Fi, wired, USB, hotspot), Wi-Fi first and the hotspot last. A phone with its hotspot on has two local addresses, and a computer reaches only one of them. The setup message names the network, lists the other addresses, and no longer speaks of Tailscale for every remote address.

## Consequences
- Pictures, text and commands are readable on the local network. The app says so where it is turned on. TLS would need a certificate that each client trusts, which a phone with a changing address cannot offer simply.
- The install script is fetched in the clear, as any first contact is. Someone who can change traffic, not only read it, could replace it.
- MCP clients cannot sign and therefore cannot use the local network.
- Without a tunnel the phone shows no address for EasyTier, so the user enters it, and who called is not known. Devices of the network also reach the local services of other apps on the phone; the app says so.
- An `easytier-core` run in Termux is not recognised. Its calls name an address this phone does not answer to locally, and are refused.
- Devices behind an EasyTier subnet proxy keep their own address and are refused.
- The fallback for screen services that predate the one-call setup of the Gate is gone. They were refused at the handshake already.
