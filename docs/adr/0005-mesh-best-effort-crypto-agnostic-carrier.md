---
status: accepted
date: 2026-12-04
---

# The Mesh is a best-effort, crypto-agnostic carrier

bitchat iOS runs Noise sessions, delivery acknowledgements and relaying inside one Bluetooth service. Neel splits them: the Mesh moves packets without retrying per hop and without holding any key, signing what it originates and verifying signatures through two functions Identity gives it; Messaging owns end-to-end retries and receipts, and Identity owns Noise sessions. A Relay bug then cannot leak a key, and retries live in one place.

**Requirements**: NFR-1 (privacy and security), FR-5 (relaying), NFR-2 (delivery rate), NFR-5 (latency), NFR-4 (bitchat interop) (see [architecture.md](../architecture.md#requirements))

## Considered Options

- **Best-effort carrier; retries end to end in Messaging; keys only in Identity**: keys have one owner (NFR-1); at-least-once delivery plus duplicate drop by message ID gives effectively-once delivery without anything bitchat relays would have to cooperate with (NFR-2, NFR-4).
- **Mesh runs Noise sessions too, as bitchat's BLEService does**: rejected; relay code and secrets in one module means a parsing bug in the busiest code path can reach key material.
- **Per-hop acknowledgements and retries in the Mesh**: rejected; bitchat relays never send them, and they double per-hop traffic against NFR-8.
