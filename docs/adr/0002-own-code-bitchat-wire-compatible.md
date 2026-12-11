---
status: accepted
date: 2026-11-20
---

# Own codebase, wire-compatible with bitchat

We write our own code under our own name, but speak bitchat's BLE wire protocol (packet format, Noise_XX_25519_ChaChaPoly_SHA256, service UUIDs). A mesh is only useful when enough nearby phones run it, and compatibility lets hushh users relay for, and chat with, existing bitchat users from day one. We deliberately do not fork bitchat's code or branding, to keep a distinct identity and avoid inheriting its codebase. The cost is that bitchat's protocol changes become ours to track.

## Consequences

- bitchat has no version handshake. Features are gated by the packet version byte and a capability bitmask in announcements, so compatibility means matching a specific subset of message types, not "the whole protocol".
- bitchat drops packets of message types it does not know instead of relaying them (verified against bitchat iOS 180d429, 2026-12-03, and still so at 1c782c1, 2026-12-08, and 5f88c6c, 2026-12-10; older releases such as 04995f6 relayed them). A hushh-only message type therefore stops at the first bitchat Peer, so new features use bitchat's existing types wherever one fits.
