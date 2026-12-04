# Architecture

hushh is being redesigned from requirements up (started 2026-12-04). The product and the constraints below are fixed. Every stack choice is re-derived from the requirements: ADR-0003 (Kotlin Multiplatform) and ADR-0004 (libsodium with own Noise XX) are under review until this document reconfirms or supersedes them.

## Constraints

| ID | Constraint | Source | Reason |
|---|---|---|---|
| C-1 | Native mobile app, not a PWA | ADR-0001 | [ADR-0001](adr/0001-native-app-not-pwa.md): browsers cannot advertise or accept BLE connections |
| C-2 | Own code, wire-compatible with bitchat (packet format, Noise_XX_25519_ChaChaPoly_SHA256, service UUIDs) | ADR-0002 | [ADR-0002](adr/0002-own-code-bitchat-wire-compatible.md): a Mesh is only useful with enough Peers, so hushh joins bitchat's from day one |
| C-3 | Apache-2.0; may copy bitchat iOS (public domain), never bitchat-android (GPL-3.0) | LICENSE, CLAUDE.md | GPL code cannot be relicensed under Apache-2.0 |
| C-4 | Product scope: Nearby, Direct Messages, Groups, People and Favourites, Verify by QR, Panic Wipe, auto-delete, English and Hindi, iOS and Android | GLOSSARY.md, design/BRIEF.md, design/exports/ | Settled product design; Groups added 2026-12-04 (screens not yet designed) |

## Requirements

### Functional

| ID | Requirement | Number |
|---|---|---|
| FR-1 | On first launch, generate an Identity and a random Nickname, with no account; the Nickname is editable | — |
| FR-2 | Discover Peers over BLE and show how many are reachable | — |
| FR-3 | Post to and read Nearby (public, every Peer in the Mesh). Nearby is held in memory only and lost when the app is killed | — |
| FR-4 | Send and receive Direct Messages, end-to-end encrypted, with pending, delivered and read status. A message to an away Identity waits in the sender's outbox and is sent when that Identity is reachable again; other Peers do not store it | — |
| FR-5 | Relay other Peers' packets, including bitchat packet types hushh does not show, without being able to read Direct Messages | — |
| FR-6 | Favourite an Identity; People lists "nearby now" and "Favourites" (shown away when out of range) | — |
| FR-7 | Verify an Identity in person by QR code | — |
| FR-8 | Block an Identity: hide its Nearby posts and drop its Direct Messages locally. Its packets are still relayed | — |
| FR-9 | Auto-delete stored messages after 1 h, 24 h (default) or 7 days | — |
| FR-10 | Panic Wipe, from a 2 s hold on the logo or from Settings, leaves the app indistinguishable from a fresh install | — |
| FR-11 | Notifications never show sender or message text | — |
| FR-12 | UI in English and Hindi | — |
| FR-13 | Android keeps relaying in the background through a foreground service the user can turn off; iOS relays as far as the OS allows | — |
| FR-14 | Groups: private, end-to-end encrypted conversations of 3 or more Identities, using bitchat's Private Groups protocol. Anyone in People can be added; the Group warns while any member is unverified. Only the creator adds or removes members; anyone can leave. Messages older than 6 hours are dropped, so members away longer miss them, and Group info says so | Up to 64 members, both joining and creating |

**Out of scope**: internet or Nostr transport, geohash channels, images, files, voice and board posts, and storing or carrying courier envelopes for away recipients. Their bitchat packets are relayed (FR-5) but not shown.

### Non-functional

Ranked: when two conflict, the higher one wins. There is no server and no telemetry, so every number is checked in field tests on real phones.

| ID | Requirement | Number |
|---|---|---|
| NFR-1 | Privacy and security: relays cannot read Direct Messages or Groups; nothing readable remains in app storage after Panic Wipe; no metadata leaks beyond what bitchat's wire format (C-2) forces | 0 recoverable message text, keys or Identity after wipe |
| NFR-2 | Delivery rate across the Mesh | ≥ 95% of Direct Messages and Nearby posts arrive across a 5-phone chain (4 hops) |
| NFR-3 | Battery while relaying in the background (Android, screen off, ~4,000 mAh mid-range phone) | ≤ 3% per hour |
| NFR-4 | Interop with bitchat | 100% of bitchat iOS golden-byte cases pass; Nearby, Direct Messages and Groups work both ways with the current bitchat iOS release; re-checked monthly and before every release |
| NFR-5 | Latency of a Direct Message until shown delivered | p95 < 2 s at 1 hop, < 10 s at 4 hops |
| NFR-6 | Low-end devices: Android 8.0+ with 2 GB RAM, iOS 16+ | Cold start to Nearby < 2 s on a 2 GB Android phone |
| NFR-7 | Panic Wipe speed | UI back to first launch < 1 s after the hold completes, on a low-end Android phone |
| NFR-8 | Mesh capacity: usable at the design point and during bursts; under overload Nearby posts are dropped before Direct Messages and Group messages | 500 Peers normal, 1,000 Peers in a burst (see Capacity estimates) |

## Capacity estimates

There is no server, so the limit is the BLE radio of each phone. Nearby posts and Group messages are flooded: every Peer forwards each one once to each direct neighbour. Load per phone therefore grows with the size of the Mesh, not with a person's contacts.

```
per-phone radio load ≈ P × r × S × k
```

| Input | Value | Basis |
|---|---|---|
| P, Peers in one Mesh (within 7 hops) | 500 design point, 1,000 burst | 10,000-person protest, ~5% running hushh or bitchat |
| r, flooded messages per Peer | Nearby 6/h normal, 30/h burst; Groups 10/h | Assumed; Direct Messages (20/h) are routed, not flooded |
| S, packet size on air | 512 B | bitchat pads text packets to fixed block sizes |
| k, direct BLE neighbours | 5 | Working number; the real per-platform connection limit is checked in the stack phase |

Normal, P = 500, r = 16/h = 0.0044/s:

```
unique traffic  = 500 × 0.0044 × 512 B ≈ 1.1 KB/s
through radio   = 1.1 KB/s × 5 links   ≈ 5.7 KB/s
```

Burst, P = 1,000, r = 40/h = 0.011/s:

```
unique traffic  = 1,000 × 0.011 × 512 B ≈ 5.7 KB/s
through radio   = 5.7 KB/s × 5 links    ≈ 28 KB/s
```

Practical BLE throughput is roughly 5–20 KB/s per link. The normal case fits with headroom. A 1,000-Peer burst is at the edge of a link's capacity, so deduplication, dropping old packets under load and per-Peer rate limits are required (NFR-8).

**Groups**: a Group message is flooded once whatever the Group's size, so member count does not change message load. Only a key change costs one Noise packet per member, at most 64. The creation cap is therefore 64, the same as bitchat.

**Storage per phone**: only Direct Messages and Group messages are stored, for at most 7 days: 500 messages/day × 7 days × 1 KB ≈ 3.5 MB. Any embedded database handles this; partitioning and scale do not apply. Storage is chosen for encryption at rest and wipe speed (NFR-1, NFR-7).
