# ADR-020: The Local Network Is Encrypted with the Phone's Own Key

- **Status**: Accepted
- **Scope**: `api/PhoneCert.kt`, `api/ApiServer.kt`, `core/Gate.kt`, `core/Nets.kt`, `api/ApiConfig.kt`, `api/AgentGuide.kt`, `assets/cli/vscreen.sh`
- **Builds on**: [ADR-018](ADR-018-networks-this-phone-listens-in.md), [ADR-019](ADR-019-a-phone-that-changes-its-network.md)

## Context
Requests over the local network were signed but readable, and the install script was fetched in the clear: someone who can change traffic could replace it. A phone whose address changes cannot get a certificate that computers trust by themselves.

Every connection begins with a message the user carries from the phone to the agent. That message can name the phone's key.

## Decision
1. **In the local network it is TLS or nothing.** `Net.scheme` says so in one place. The port speaks no plain HTTP there. Tailscale encrypts by itself and keeps `http`.
2. **One key for each installation**, EC P-256, made when it is first needed and kept with the app's private data like the tokens. Not in the Android key store: it is slow and fails on some phones, and the tokens it would protect lie beside it. The certificate is a self-signed shell around the key and never runs out, since a phone's clock may be wrong.
3. **The setup message carries the pin**, `sha256//…` as curl takes it. The line fetches the script with `-k --pinnedpubkey`, so the first byte already comes from this phone, and the CLI keeps the pin. `-k` skips the authorities only; curl checks the pin all the same. Without a pin the CLI lets curl refuse the address.
4. **The pin also comes with the signed `/v2/ways`.** A client set up over Tailscale can then tell the phone in the local network too and may change to it, which ADR-019 had to forbid.
5. **TLS ends in the app, not in the Gate.** The Gate passes the bytes on and never has the key. It wakes the app only for a connection that begins as TLS does, and where it cannot, it closes the connection instead of answering in the clear.
6. **Requests stay signed.** A client that skips the pin would hand its token to whoever answers in the phone's place. The phone cannot see whether a client checked, so it does not take a bare token there.

## What It Replaced
The setup code was named by its hash and the token came back xored with a pad made from the code. The CLI marked whether it was allowed to enter the local network. Both are gone: the exchange is the same on every network.

## Consequences
- Pictures, text, commands, code and token are unreadable on the local network, and a device in between gets a failed handshake.
- A recording of the setup is of no use later, even with the code: TLS keys are not derived from it.
- A caller that connects to the port sees the same public key in every network and could recognise the phone by it. The port already answered with the app's name. Changing the key with the network would end the pairing.
- curl has to support pinning: OpenSSL, LibreSSL, GnuTLS and Schannel builds do, rustls builds do not. The CLI says so.
- A browser warns about the certificate. The guide says why.
- MCP clients neither sign nor pin and still cannot use the local network.
- Clearing the app's data makes a new key; the tokens are gone with it, so a new setup is due anyway.
