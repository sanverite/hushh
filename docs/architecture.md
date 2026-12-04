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

## Components

```mermaid
flowchart TB
    UI[UI] --> MSG[Messaging]
    MSG -->|send broadcast / send to Peer| CORE
    CORE -->|packet received, Peer reachable / gone, Peer count| MSG
    ID[Identity] -->|verify signature| CORE
    subgraph Mesh
        CORE[Mesh core: shared, single-threaded]
        CORE -->|advertise/scan, connect, write| RADIO{{radio seam}}
        RADIO -->|Link up/down, bytes received, write size, tick now| CORE
        RADIO --- IOS[CoreBluetooth adapter]
        RADIO --- AND[Android BLE adapter]
    end
```

Messaging, Identity and the UI are designed in #25–#28; only their edges to the Mesh are drawn here.

## Flows

### Direct Message across the Mesh

```mermaid
sequenceDiagram
    participant M as Messaging
    participant A as Mesh (sender)
    participant R as Relay Peer
    participant B as Mesh (recipient)
    M->>A: send to Peer B (opaque Noise bytes)
    alt B directly connected
        A->>B: on B's Link only
    else route known (≤ 4 hops, edges < 60 s old)
        A->>R: source-routed packet
        R->>B: next hop, or flood if next hop gone
    else no route, or route failed in last 60 s
        A->>R: flood
        R->>B: flood (TTL-1)
    end
    B->>M: packet received
    Note over M: no delivered receipt → outbox resends (Messaging, #26)
```

## Data model

### Mesh

All Mesh state is held in memory only. It is lost when the app is killed and rebuilt from new announces within seconds, so Panic Wipe has nothing to erase here and nothing about who was nearby reaches the disk (NFR-1, NFR-7). Favourites and the outbox are not Mesh state.

| Entity | Fields | Access pattern it serves |
|---|---|---|
| Link | link ID, role (we connected out, or they connected in), bound Peer ID, write size limit, signal strength, connected at | Send a packet on one Link or all; exclude the Link a packet arrived on; collapse two Links to the same Peer into one for sending |
| Peer entry | Peer ID, Nickname, Noise public key, signing public key (pinned at first valid announce), capabilities, last heard, direct or not, its announced neighbours (≤ 10) | Verify a packet's sender; count reachable Peers (FR-2); look up a Peer's keys for Direct Messages |
| Packet ID cache | 16-byte packet ID, first seen | "Have I seen this?" on every received packet |
| Catch-up store | packet ID, packet bytes, type, received at | Build the catch-up filter for a neighbour; return packets it is missing |
| Topology | two-way edges between Peer IDs, each with last confirmed time | Shortest path to a Peer for a source route |
| Fragment assembly | sender, fragment ID, total, fragments received, started at | Reassemble a packet larger than a Link's write size |

- **Packet ID**: the first 16 bytes of SHA-256 over type, sender ID, timestamp (big-endian) and payload, the ID bitchat uses for catch-up. It is the key for both the Packet ID cache and the catch-up store. TTL is not part of it, so a relayed copy has the same ID.
- **Packet ID cache** is sized by time, not count: entries live 5 minutes, at most 32,000 (≈ 0.5 MB). At the 1,000-Peer burst about 50 new packets/s arrive (≈ 11 posts plus ≈ 40 relayed announces), so bitchat's 1,000-entry cap would forget a packet after ~20 s while copies are still circling (NFR-8).
- **Catch-up store** holds Nearby posts, Group messages and the latest announce per Peer, for at most 6 hours, 1,000 messages and 8 MiB, matching bitchat. Peers that missed a broadcast, or Group members away for under 6 hours, get it from their neighbours (NFR-2, FR-14). It never holds Direct Messages.
- **Topology** comes from the neighbour list in verified announces; an edge counts only when both ends list each other, and is forgotten after 60 s. hushh source-routes its own Direct Messages over it: at most 4 intermediate hops, flooding for 60 s after a route fails, as bitchat does. Flooding Direct Messages instead would add ≈ 7 KB/s per phone at 500 Peers × 20/h (NFR-8, NFR-3, NFR-5).
- **Reachable** (FR-2): a Peer whose verified announce was heard in the last 60 s while this phone has at least one Link, as bitchat counts it.

**Storage** (phase 5) does not apply to the Mesh: nothing is persisted, so engine, partitioning and transactions have no requirement to serve. Replication between phones is the catch-up store's anti-entropy exchange, and it is eventually consistent: a Peer converges on the broadcasts its neighbours hold within one 15 s round of meeting them.

## Communication

### Mesh

The Mesh is a best-effort, crypto-agnostic carrier. It owns Links, Relay, routing, fragments, the catch-up store and the Peer table. Identity (#25) gives it one capability, verifying an Ed25519 signature; Noise handshakes and encrypted packets addressed to this phone pass through it as opaque bytes, so a Relay bug cannot touch keys (NFR-1, FR-5).

Interface to the rest of the app: **send broadcast**, **send to Peer**, **packet received for this phone**, **Peer reachable / gone**, **Peer count**.

| Path | Delivery | How |
|---|---|---|
| Nearby post, Group message | Best effort, repaired by catch-up | Flooded with bitchat's damping (below); Peers missing it get it from a neighbour's catch-up store within 15 s of meeting |
| Direct Message, Noise handshake | Best effort per send; at-least-once end to end is Messaging's job | Sent only on the Peer's Link when directly connected; otherwise source-routed (≤ 4 intermediate hops) with flood fallback; held 60 s if this phone has no Link |
| Announce | Periodic | Every 4 s with no Links, 15 ± 4 s connected, 30 ± 8 s with ≥ 6 Links, as bitchat |
| bitchat types hushh does not show | Relay only | Relayed live after header checks: fresh timestamp (± 120 s), sender matches the Link, valid signature when the sender is known. Unknown types are dropped, as bitchat does (ADR-0002). Never stored for catch-up (NFR-6) |

The Mesh never acknowledges or retries per hop: bitchat relays would not send the acknowledgements, and retries live in one place. Messaging's outbox resends a Direct Message until its delivered receipt arrives, and receivers drop duplicates by message ID (NFR-2, NFR-5).

**Links** (NFR-3, NFR-8, NFR-6): each phone advertises and scans. It holds at most 6 outgoing Links (bitchat's cap) and accepts at most 6 incoming, dropping the weakest when full; the cap is checked on a low-end Android phone in field tests. Two Links to the same Peer collapse to one for sending.

**Relay damping** (NFR-8, NFR-3), copied from bitchat iOS (C-3): with ≥ 6 Links a relayed broadcast's TTL is capped at 5; each Relay waits a random 10–40 ms (≤ 2 Links) up to 100–220 ms (≥ 10 Links); a scheduled Relay is cancelled when a copy arrives from another neighbour first (> 2 Links); and a broadcast goes to a subset of Links chosen deterministically from its packet ID. Fragments, announces and directed packets skip the subset.

## Failure modes

### Mesh

| Dependency or condition | When slow or down | Pattern |
|---|---|---|
| A Link's radio throughput (5–20 KB/s) | Per-Link send queue in priority classes: (1) announces and Noise handshakes, (2) Direct Messages and Group messages, (3) own Nearby posts, (4) relayed Nearby posts, (5) relayed bitchat types hushh does not show. Capped at ≈ 2 s of airtime, 32 KB; when full the oldest packet of the lowest class is dropped; any packet queued > 5 s is dropped. bitchat's 1 MB queue would hold a Direct Message ≈ 100 s behind Nearby traffic (NFR-5, NFR-8) | Load shedding by criticality, bounded queue (SRE 21, RI 5) |
| A Peer sending too much | Broadcasts from one verified sender are relayed through a token bucket: burst 10, refill 1 per 10 s (360/h, against 6/h normal and 30/h burst). Raw input is capped at 20 KB/s per Link and dropped before parsing. bitchat's Noise limits apply unchanged: 10 handshakes/min and 100 messages/s per Peer, 30 and 500 globally (NFR-8, NFR-3, NFR-1) | Rate limiting per client (SDI1 4) |
| Connecting to a device | 8 s connect timeout; the device is ignored for 15 s after a timeout, 3 s after a disconnect, 30 s after a weak-signal drop, as bitchat | Timeout plus per-device circuit breaker (RI 5) |
| A Link that stalls while connected | Queue not drained for 5 s → drop the Link and ignore the device for 30 s, freeing its slot (NFR-2, NFR-5) | Timeout, circuit breaker (RI 5) |
| Fragment reassembly | Only fragments whose original type hushh shows are reassembled: at most 16 at once, 1 MiB in total, 30 s each, oldest evicted. All other fragments are relayed one by one without reassembly (NFR-6, NFR-1) | Bulkhead on memory (RI 5) |
| Bluetooth off or permission revoked | Mesh reports off; Peer count reads 0; nothing is queued in the Mesh (Messaging's outbox holds unsent Direct Messages); announces at once when the radio returns | Degrade gracefully (RI 5) |
| iOS in the background | iOS hides the advertisement from Android scanners and throttles scanning. State restoration and pending connects to recently seen devices wake the app when they come near, as bitchat does (FR-13) | Degrade gracefully |
| Android with the screen off | The foreground service keeps Links relaying. Scanning is continuous only below 2 Links; otherwise 5 s on / 10 s off, 3 s on / 15 s off at ≥ 6 Links. bitchat scans continuously in the background, likely the largest battery cost. Tuned against NFR-3 in field tests | Degrade gracefully |

## Adapter boundaries

### Mesh

| External technology | Port (what the Mesh core depends on) | Adapters |
|---|---|---|
| Bluetooth LE radio | Out: advertise and scan on/off, connect to a device, write bytes to a Link, disconnect. In: Link up/down (with role and device), bytes received on a Link, write size limit, `tick(now)` about every 100 ms | CoreBluetooth (iOS, with state restoration); Android BLE (central, plus peripheral where the phone can advertise; connect-out only where it cannot) |

Two adapters vary across this seam, so it is a real one. The Mesh core is one module shared by both platforms: a single-threaded state machine that holds no locks and never reads the clock, so every input, including time, arrives as an event (NFR-4, NFR-8, NFR-2). This is a requirement on #28: the stack must run one Mesh core on iOS and Android.

## Testing strategy

### Mesh

Tests call the real Mesh core; no mocks, no radio simulator.

| Level | What it proves | Requirements |
|---|---|---|
| Unit, on the core | Every packet type, fragment, announce and catch-up filter matches bitchat iOS golden bytes; Relay, routing, rate-limit and queue rules hold | NFR-4, NFR-8, FR-5 |
| Multi-core | 3–5 real cores wired output-to-input in one test, with no loss or timing model: flooding stops, routes are found, catch-up fills gaps | NFR-2, FR-5 |
| Performance | The core processes ≥ 500 packets/s (10× the 1,000-Peer burst) within 20% of one CPU core on a low-end Android phone, staying under its memory caps | NFR-8, NFR-6, NFR-3 |
| Field, by hand | A 5-phone chain: delivery ≥ 95%, p95 latency < 2 s at 1 hop and < 10 s at 4 hops, battery ≤ 3%/h screen off; monthly and before each release, against the current bitchat iOS release | NFR-2, NFR-3, NFR-5, NFR-4 |

## Decisions

- ADRs: [docs/adr/](adr/), Mesh: [ADR-0005](adr/0005-mesh-best-effort-crypto-agnostic-carrier.md)
- Smaller choices: [docs/stack.md](stack.md)
- Mesh tunables copied from bitchat or set here (Link caps, TTL, Relay delays, timeouts, queue and cache sizes, scan duty cycle) are recorded in the sections above and tuned in field tests.
