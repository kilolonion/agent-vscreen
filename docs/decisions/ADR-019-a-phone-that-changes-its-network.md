# ADR-019: The Phone Is Found by Its Token, Not by Its Address

- **Status**: Accepted
- **Scope**: `host/Ways.kt`, `host/LanFinder.kt`, `api/ApiServer.kt`, `assets/cli/vscreen.sh`, `ui/Networks.kt`, `api/AgentGuide.kt`
- **Builds on**: [ADR-018](ADR-018-networks-this-phone-listens-in.md)

## Context
A local address changes with the network. The agent's setup held one address, so each change meant a new setup. The CLI also sent its signed command to whatever answered at the saved address: the token did not leak, but the text of the command did, to any device that had been given that address since.

Looking for the phone by trying ports or a range of addresses was ruled out earlier: any program can claim to be Agent-VScreen, and a scan shows itself to a whole network.

## Decision
1. **Who answers is verified first.** Before a command goes to another device, `/v2/ping` is asked with a nonce. Only the holder of the token can answer, and nothing in the question or the answer reveals it. The question does not name the token either: whoever has the address now would learn who is looking for a phone, and could tell it is the same person elsewhere. Without a valid question the phone says only that something answers.
2. **The answer is bound to the address.** `here` covers the IP the phone was asked at. A device that passes the question on gets an answer that names the phone's address, not its own. An address the phone has named itself must pass this. One the user entered (a name, a forwarded port) may be unknown to the phone; there the token alone is enough.
3. **The phone says where else it is.** A signed `/v2/ways` lists its addresses, and after them the five local ones it had lately: a computer may not have asked while the phone was in a network it now returns to. Asking where the Gate listens makes it look again, so an address is part of the answer the moment the phone has it. A hash in a reply header tells the CLI when to fetch it again; the header is only a hint, the list is verified. The CLI keeps exactly this list, so a network the user has closed on the phone is no longer looked in.
4. **Those addresses are tried**, all at once, when the current one fails, and with them the computer's default gateway: on the phone's own hotspot, whose address is new each time, that is the phone. The first to prove itself ends the search. **A client that was set up over Tailscale never changes to the local network by itself**, because that one does not encrypt; the user's `vscreen move` allows it.
5. **Then the network is asked, once.** The question goes to a multicast group and is signed; only a phone that holds the token answers, and to anyone else it stays silent. Nothing in it names the token. The answer carries a proof and is still only a hint: step 1 follows. curl is all a computer has for this, so the question is a TFTP read request, which curl sends to a group and whose answer it takes from any address.
6. **The phone listens while the local network is open and the service runs.** Wi-Fi chips drop multicast to save power; the lock against that costs power for every packet of the network, so it is held for three minutes after a change of address and ten after a visit to the page, not for good. "Until every computer has the new address" was considered: with several computers it is never true, or true too early.
7. **If all that fails it takes one line.** The page copies `vscreen move <addresses>`. It holds no secret, and the CLI saves an address only after the phone has proved itself there, so a forged line does nothing.

## Consequences
- One more round trip per remote command.
- A saved address in a strange network may belong to someone else. That device sees one request with a nonce and a hash, different each time.
- Someone who records the setup over a local network and later gets hold of the one-time code can recover the token from the recording. The code should be treated as a secret even after use. Encryption ends this too.
- Encryption of the local network (TLS with the phone's key pinned at pairing) is the next step worth taking; it would also end the difference between networks that encrypt and those that do not.
- MCP clients keep one fixed address and do not follow. They cannot use the local network in any case.
- Asking the network fails where the access point keeps devices apart or drops multicast, where a VPN on the computer takes over its routes, and where the phone sleeps deeply. Then the line of step 7 is needed.
- The local network here is IPv4 with private addresses. Networks with IPv6 only are not supported.
- With a target SDK of 37 the app needs the permission `ACCESS_LOCAL_NETWORK` for both the page and the finder. The Gate runs as the shell, and its case has to be tried then.
- `.local` names were considered for finding the phone in a new network. Proxies that answer every name with an address of their own break them, and the resolvers of desktop systems differ. Not built.
