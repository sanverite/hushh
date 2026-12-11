# Architecture

How Neel works inside: what it must do, how its parts fit together, what it stores, how messages move between phones, and what happens when things go wrong.

Neel was redesigned from requirements up (2026-12-04 to 2026-12-05). The product and the constraints below are fixed, and every stack choice is derived from the requirements. ADR-0003 (Kotlin Multiplatform) and ADR-0004 (libsodium with own Noise XX) were re-derived and reconfirmed on 2026-12-05.

## How to read this

The document is dense on purpose: every number and rule here is one the code follows. You don't need to read it top to bottom.

- **New to Neel?** Read [Components](#components) and [Flows](#flows) first, then the part you're working on. The words in capitals (Peer, Link, Relay, Nearby, Direct Message) are defined in [GLOSSARY.md](../GLOSSARY.md).
- **Each section starts with a short summary** in italics. The detail below it is for when you need it.
- **IDs in brackets** say why a rule exists:
  - **C-n** is a constraint (see [Constraints](#constraints)).
  - **FR-n** is a functional requirement, what the app does (see [Functional](#functional)).
  - **NFR-n** is a non-functional requirement, how well it does it (see [Non-functional](#non-functional)).
  - **#n** is a GitHub issue, and **ADR-n** a decision record in [adr/](adr/).
- **Book references** name the pattern a rule follows, by book and chapter:
  - **DDIA**: *Designing Data-Intensive Applications* (Kleppmann). Chapter 7 is transactions, chapter 11 stream processing.
  - **SRE**: *Site Reliability Engineering* (Google). Chapter 21 is handling overload.
  - **RI**: *Release It!* (Nygard). Chapter 5 is stability patterns.
  - **SDI1**: *System Design Interview*, volume 1 (Xu). Chapter 4 is rate limiting.
  - **SAHP**: *Software Architecture: The Hard Parts*. Chapter 6 is splitting data ownership.

**Contents**

1. [Constraints](#constraints): the fixed starting points
2. [Requirements](#requirements): what the app must do, and how well
3. [Capacity estimates](#capacity-estimates): how much traffic each phone carries
4. [Components](#components): the parts and how they talk
5. [Flows](#flows): a Direct Message across the Mesh, and Panic Wipe
6. [Data model](#data-model): what each part keeps, and where
7. [Communication](#communication): how packets and messages move
8. [Failure modes](#failure-modes): what happens when something is slow or down
9. [Adapter boundaries](#adapter-boundaries): where each platform plugs in
10. [Testing strategy](#testing-strategy): how each rule is checked
11. [Decisions](#decisions): where the reasons are recorded

## Constraints

*Four things that were decided before the design and that everything else must fit.*

| ID | Constraint | Source | Reason |
|---|---|---|---|
| C-1 | Native mobile app, not a PWA | ADR-0001 | [ADR-0001](adr/0001-native-app-not-pwa.md): browsers cannot advertise or accept BLE connections |
| C-2 | Own code, wire-compatible with bitchat (packet format, Noise_XX_25519_ChaChaPoly_SHA256, service UUIDs) | ADR-0002 | [ADR-0002](adr/0002-own-code-bitchat-wire-compatible.md): a Mesh is only useful with enough Peers, so Neel joins bitchat's from day one |
| C-3 | Apache-2.0; may copy bitchat iOS (public domain), never bitchat-android (GPL-3.0) | LICENSE, CLAUDE.md | GPL code cannot be relicensed under Apache-2.0 |
| C-4 | Product scope: Nearby, Direct Messages, Groups, People and Favourites, Verify by QR, Panic Wipe, auto-delete, English and Hindi, iOS and Android | GLOSSARY.md, design/BRIEF.md, design/exports/ | Settled product design; Groups added 2026-12-04, and their screens are now in design/exports/ |

## Requirements

*What the app does (FR) and how well it must do it (NFR). Rules elsewhere in this document cite these IDs.*

### Functional

| ID | Requirement | Number |
|---|---|---|
| FR-1 | On first launch, generate an Identity and a random Nickname, with no account; the Nickname is editable | — |
| FR-2 | Discover Peers over BLE and show how many are reachable | — |
| FR-3 | Post to and read Nearby (public, every Peer in the Mesh). Nearby is held in memory only and lost when the app is killed | — |
| FR-4 | Send and receive Direct Messages, end-to-end encrypted, with pending, delivered and read status. A message to an away Identity waits in the sender's outbox and is sent when that Identity is reachable again; other Peers do not store it | — |
| FR-5 | Relay other Peers' packets, including bitchat packet types Neel does not show, without being able to read Direct Messages | — |
| FR-6 | Favourite an Identity; People lists "nearby now" and "Away": Favourites and anyone with a Direct Message conversation, while out of range (#103) | — |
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

*Each phone's Bluetooth radio is the bottleneck. A normal crowd fits easily; a 1,000-person burst is at the edge, which is why the Mesh drops duplicates, sheds old packets and rate-limits senders.*

There is no server, so the limit is the BLE radio of each phone. Nearby posts and Group messages are flooded: every Peer forwards each one once to each direct neighbour. Load per phone therefore grows with the size of the Mesh, not with a person's contacts.

```
per-phone radio load ≈ P × r × S × k
```

| Input | Value | Basis |
|---|---|---|
| P, Peers in one Mesh (within 7 hops) | 500 design point, 1,000 burst | 10,000-person protest, ~5% running Neel or bitchat |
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

Practical BLE throughput is roughly 5–20 KB/s per link. The normal case fits with headroom. A 1,000-Peer burst is at the edge of a link's capacity, so deduplication, dropping old packets under load and per-Peer rate limits are required (NFR-8). `MeshPerformanceTest` feeds the real core 10× the burst, 500 packets/s with each Link's radio at 20 KB/s, and checks it stays within 20% of one core and under its memory caps; run it on a phone with `./gradlew :shared:connectedAndroidDeviceTest`.

**Groups**: a Group message is flooded once whatever the Group's size, so member count does not change message load. Only a key change costs one Noise packet per member, at most 64. The creation cap is therefore 64, the same as bitchat.

**Storage per phone**: only Direct Messages and Group messages are stored, for at most 7 days: 500 messages/day × 7 days × 1 KB ≈ 3.5 MB. Any embedded database handles this; partitioning and scale do not apply. Storage is chosen for encryption at rest and wipe speed (NFR-1, NFR-7).

## Components

*Three shared parts run together on one thread: the Mesh moves packets, Identity holds the keys and does all the crypto, and Messaging owns conversations. Anything that differs between iOS and Android plugs in through a small seam.*

```mermaid
flowchart TB
    UI[UI: Compose Multiplatform] -->|state, actions| MSG
    subgraph Core[Core thread: shared Kotlin, single-threaded, time via tick]
        MSG[Messaging] -->|send broadcast / send to Peer| CORE
        CORE -->|packet received, Peer reachable / gone, Peer count| MSG
        MSG -->|encrypt, decrypt, seal, open, Group changes| ID
        ID -->|session ready / failed, verified, invite, Group state| MSG
        ID[Identity] -->|sign, verify| CORE[Mesh core]
    end
    CORE -->|advertise/scan, connect, write| RADIO{{radio seam}}
    RADIO -->|Link up/down, bytes received, write size| CORE
    RADIO --- IOS[CoreBluetooth adapter]
    RADIO --- AND[Android BLE adapter]
    MSG --> STORE[Sealed store]
    ID --> STORE
    STORE --> FILES[(app files)]
    STORE --> KS{{keystore seam}}
    KS --- KC[iOS Keychain adapter]
    KS --- AK[Android Keystore adapter]
    MSG --> NOTE{{notification seam}}
    UI --> QR{{QR scanner seam}}
```

- **One thread, no locks:** Mesh, Identity and Messaging run on one core thread.
- **Loading** the store runs on a background thread, and its result comes back to the core thread as an event.
- **Writes** stay on the core thread: each replaces one small file atomically, and a failed write must be known at once (a Direct Message shows "Not sent").
- **Platform seams:** everything that differs per platform sits behind a seam (the hexagons) with one adapter per OS.

## Flows

*Two paths worth seeing end to end: how a Direct Message finds its way across phones, and what Panic Wipe does in what order.*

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
    else route known (up to 4 hops, edges under 60 s old)
        A->>R: source-routed packet
        R->>B: next hop, or flood if next hop gone
    else no route, or route failed in last 60 s
        A->>R: flood
        R->>B: flood (TTL-1)
    end
    B->>M: packet received
    Note over M: no delivered receipt → outbox resends (Messaging, issue 26)
```

### Panic Wipe

```mermaid
sequenceDiagram
    participant U as UI
    participant C as Core thread
    participant K as Keystore
    participant F as Files
    U->>C: 2 s hold completes
    C->>C: stop Mesh, drop Links, zero keys and clear all state in memory
    C->>K: delete data key and every app Keychain/Keystore item
    C->>U: cancel notifications, stop foreground service
    U->>U: show first launch (target under 1 s from the hold)
    C->>F: delete every file, preference and cache (in background)
    F-->>C: done
    C->>C: only now may a new Identity be created
```

Once the data key is gone, every file is unreadable, so the UI does not wait for the files to be deleted (NFR-7, NFR-1). If the app is killed before deletion finishes, the next launch finds files but no data key and finishes the wipe silently (FR-10).

## Data model

*The Mesh keeps everything in memory only, so nothing about who was nearby ever reaches the disk. Identity and Messaging keep a few small files, each sealed under one key that Panic Wipe deletes first.*

### Mesh

All Mesh state is held in memory only. It is lost when the app is killed and rebuilt from new announces within seconds, so Panic Wipe has nothing to erase here and nothing about who was nearby reaches the disk (NFR-1, NFR-7). Favourites and the outbox are not Mesh state.

| Entity | Fields | Access pattern it serves |
|---|---|---|
| Link | link ID, role (we connected out, or they connected in), bound Peer ID, write size limit, signal strength, connected at | Send a packet on one Link or all; exclude the Link a packet arrived on; collapse two Links to the same Peer into one for sending |
| Peer entry | Peer ID, Nickname, Noise public key, signing public key (pinned at first valid announce), last heard, its announced neighbours (≤ 10), when it last showed it decodes v2 packets | Verify a packet's sender; count reachable Peers (FR-2); look up a Peer's keys for Direct Messages; shortest path to a Peer for a source route |
| Packet ID cache | 16-byte packet ID, first seen | "Have I seen this?" on every received packet |
| Catch-up store | packet ID, packet, payload size (ages by the packet's timestamp) | Build the catch-up filter for a neighbour; return packets it is missing |
| Fragment assembly | sender, fragment ID, total, fragments received, started at | Reassemble a packet larger than a Link's write size |

- **Packet ID**: the first 16 bytes of SHA-256 over type, sender ID, timestamp (big-endian) and payload, the ID bitchat uses for catch-up. It is the key for both the Packet ID cache and the catch-up store. TTL is not part of it, so a relayed copy has the same ID.
- **Packet ID cache** is sized by time, not count: entries live 5 minutes, at most 32,000 (≈ 0.5 MB). At the 1,000-Peer burst about 50 new packets/s arrive (≈ 11 posts plus ≈ 40 relayed announces), so bitchat's 1,000-entry cap would forget a packet after ~20 s while copies are still circling (NFR-8).
- **Catch-up store** holds Nearby posts, Group messages and the latest announce per Peer, for at most 6 hours, 1,000 messages and 8 MiB, matching bitchat. A Peer's announce is kept for 60 s, or as long as any of their posts is, so a phone that joins after they left still learns the key that verifies those posts; an announce that arrives as a catch-up reply doesn't make its Peer reachable (#84). Peers that missed a broadcast, or Group members away for under 6 hours, get it from their neighbours (NFR-2, FR-14). It never holds Direct Messages.
- **Topology** is not stored separately: it comes from the neighbour lists in Peer entries. An edge counts only when both ends listed each other in an announce heard in the last 60 s, and a route only uses Peers seen decoding v2 packets (an announce with the capabilities TLV, or a v2 packet) in the last 60 s. Neel source-routes its own Direct Messages over it: at most 4 intermediate hops, flooding for 60 s after a route fails, as bitchat does. Flooding Direct Messages instead would add ≈ 7 KB/s per phone at 500 Peers × 20/h (NFR-8, NFR-3, NFR-5).
- **Reachable** (FR-2): a Peer whose verified announce was heard in the last 60 s while this phone has at least one Link, as bitchat counts it.

**Storage** (phase 5) does not apply to the Mesh: nothing is persisted, so engine, partitioning and transactions have no requirement to serve. Replication between phones is the catch-up store's anti-entropy exchange, and it is eventually consistent: a Peer converges on the broadcasts its neighbours hold within one 15 s round of meeting them.

### Identity and crypto

The key shapes are fixed by bitchat's wire format (C-2, checked against bitchat iOS 6ef4a26, 2026-12-04, and again at 5f88c6c, 2026-12-10): an Identity is an X25519 Noise static key pair plus an Ed25519 signing key pair, and both public keys travel in every announce.

| Entity | Fields | Lifetime | Access pattern it serves |
|---|---|---|---|
| Own Identity | Noise static key pair, Ed25519 key pair, Nickname | Created on first launch, kept until Panic Wipe. No backup, export, device linking or rotation | Sign announces and broadcasts; run Noise handshakes; build the QR code (FR-1, FR-7) |
| Known Identity | fingerprint, Noise public key, Ed25519 public key (pinned), last Nickname, verified (and when) | Persisted while it is a Favourite, Verified, blocked, a Group member or has stored messages; otherwise only in the Mesh's Peer table | Look up keys for a Direct Message or Group invite; show Verified; reject a changed signing key (FR-4, FR-7, FR-14) |
| Noise session | fingerprint, handshake state or the two transport cipher states, established at, message counters | Memory only. Started lazily on the first Direct Message or Group invite, renegotiated after 24 h, lost on app exit | Encrypt and decrypt Direct Messages, receipts, Group invites and key updates (FR-4, FR-14) |
| Group | group ID (16 bytes), name, creator fingerprint, admin fingerprints, roster (fingerprint, Ed25519 key, Nickname; ≤ 64), epoch, current key (32 bytes) | Persisted until the user leaves, is removed, or Panic Wipe | Seal and open Group messages; verify a state update's signer; warn while any member is unverified (FR-14) |

- **Fingerprint**: SHA-256 of the Noise static public key, 32 bytes. It is the key of every stored record that points at an Identity (favourite, verified, block, Group member, outbox entry). The 8-byte Peer ID (its first 8 bytes) exists only on the wire and in the Mesh's Peer table, because 64 bits can collide or be forged in an announce (NFR-1).
- **Pinning**: a Known Identity's Ed25519 key is pinned with its fingerprint. A later announce for the same fingerprint with a different signing key is rejected, never overwritten.
- **Group admins**: Neel only ever creates Groups in which the creator is the sole admin (FR-14). For Groups created by bitchat it stores the admin list and accepts state updates signed by any listed admin, so co-admin changes made in bitchat still reach Neel members (NFR-4). Crew Mode and Nostr routing fields are ignored.
- **Epochs**: only the current Group key is kept. Messages sealed under an older epoch are dropped. A member who sees a newer epoch than the one it holds sends bitchat's key-sync request to an admin. Forward secrecy wins over completeness, which FR-14 already accepts ("members away longer miss them").

**Storage** (NFR-1, NFR-7, FR-13; within NFR-6). Android 8's Keystore cannot hold Ed25519 or X25519 keys, and the iOS Secure Enclave holds only P-256, so the keys cannot stay inside platform hardware:

- **Wrapping key**: one random 256-bit key held by the Android Keystore or the iOS Keychain encrypts the own Identity's private keys and every Group key at rest. These are decrypted into memory at launch.
- **Accessibility**: usable after first unlock since boot, on this device only (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` on iOS; no user-authentication requirement on Android), and never included in iCloud or Android backups. Relaying and receiving with the screen off need the keys while the phone is locked (FR-13). Panic Wipe covers a seized phone that is still powered on.
- **Erase**: Panic Wipe deletes the wrapping key first, which makes everything it encrypted unreadable at once, and then deletes the files (a requirement on #27). On every launch where the app has no data of its own, Neel first deletes all its leftover Keychain items, because iOS keeps them across uninstalls (FR-10).
- **Atomicity**: a Group's state (key, epoch, roster, admins) is one record, replaced whole in one transaction. The first-launch Identity is one record; if it is missing or incomplete at launch, it is regenerated (DDIA 7).
- Replication and partitioning do not apply: there is no backup (one phone holds its Identity) and there are at most 64 Groups.

### Messaging

| Entity | Fields | Lifetime | Access pattern it serves |
|---|---|---|---|
| Nearby post | packet ID, sender fingerprint (Peer ID if the sender is not yet known), Nickname, text, received at | Memory only: the last 1,000 posts or 6 h, whichever is smaller | Show Nearby; hide posts from blocked Identities (FR-3, FR-8) |
| Conversation | fingerprint (Direct Message) or group ID (Group), last activity, unread count | Stored while it holds a message, a pending invite or an outbox entry | The chats list, newest first |
| Message | message ID (bitchat's UUID string), conversation, sender fingerprint, outgoing or incoming, text, sent at, status (pending, delivered, read; outgoing only), expires at | Stored until it expires (FR-9) | Show a conversation in order; update status by message ID; drop duplicates by message ID (FR-4, FR-14) |
| Outbox entry | message ID or (group ID, epoch), recipient fingerprint, attempts, next attempt at | Direct Message: until its delivered receipt arrives or it expires. Group state: until a newer state replaces it, the member sends a Group message at that epoch, or the auto-delete period passes | Resend when the recipient is reachable or a session becomes ready (FR-4, FR-14) |
| Favourite | fingerprint, added at | Until removed or Panic Wipe | People: "nearby now" and "Favourites" (FR-6) |
| Block | fingerprint | Until removed or Panic Wipe | Drop Direct Messages and invites, hide Nearby posts (FR-8) |

- **Message text limit**: 255 UTF-8 bytes in every composer. bitchat's Direct Message TLV has a one-byte length (bitchat iOS `PrivateMessagePacket`), and one limit everywhere keeps every text packet inside the 512 B block the capacity estimate assumes. That is about 255 English or about 85 Hindi characters; the composer shows the bytes left (FR-4, FR-12, NFR-4).
- The outbox stores no ciphertext: it points at a stored message or at a Group state, and each attempt asks Identity to encrypt it again under whatever session is current.
- Nearby is never stored (FR-3). The Mesh's catch-up store already repairs gaps.

### Device storage

One store holds everything that survives a restart: the own Identity, Known Identities, Favourites, Blocks, Groups and pending invites, conversations, messages, the outbox and settings. At ≈ 3.5 MB (Capacity estimates) it is loaded whole into memory at launch and written back record by record (NFR-6, NFR-7).

| File | Holds | Written |
|---|---|---|
| `identity` | own Identity, Nickname | First launch, Nickname change |
| `people` | Known Identities, Favourites, Blocks | On change |
| `settings` | auto-delete period, background relaying on or off, language | On change |
| `group-<n>` | one Group's state, or one pending invite | Whole, on every state change |
| `chat-<n>` | one conversation's messages and outbox entries | Whole, on every change |

- **Sealing**: each file is serialized, then sealed with XChaCha20-Poly1305 under the 32-byte data key, with a fresh random nonce and its own name as associated data, so a file cannot be swapped for another. It is written to a temporary file, flushed and renamed, so a crash leaves the old or the new version, never half of one (DDIA 7).
- **Names leak nothing**: `<n>` is HMAC-SHA-256 of the fingerprint or group ID under the data key, so a directory listing does not reveal who the phone talks to.
- **Data key**: random, 32 bytes. On iOS it is a Keychain item (`AfterFirstUnlockThisDeviceOnly`). On Android it is stored in a file encrypted by an AES-256-GCM key held in the Keystore. This is the "wrapping key" of Identity's storage decisions: deleting it makes every file unreadable.
- **Auto-delete** (FR-9): each message carries `expires at` (sent or received + the period). A sweep at launch and every 60 s drops expired messages and outbox entries and rewrites the affected files. Changing the period recomputes `expires at` for every stored message. Dropped messages may survive in flash as ciphertext under the live data key until Panic Wipe deletes that key; that is the accepted limit of auto-delete.
- Replication, partitioning and a query engine do not apply: one phone, ≈ 3.5 MB, every access pattern above is "load one conversation" or "scan everything once at launch".

## Communication

*The Mesh moves packets best effort and never retries; Messaging's outbox is the one place that retries, end to end. Broadcasts are flooded with bitchat's damping and repaired by catch-up; Direct Messages take the shortest known route.*

### Mesh

The Mesh is a best-effort, crypto-agnostic carrier. It owns Links, Relay, routing, fragments, the catch-up store and the Peer table.

- **No keys:** Identity (#25) gives it two functions, signing what this phone originates and verifying an Ed25519 signature, and keeps the private key. Noise handshakes and encrypted packets addressed to this phone pass through it as opaque bytes, so a Relay bug cannot touch keys (NFR-1, FR-5).
- **Interface to the rest of the app:** **send broadcast**, **send to Peer**, **packet received for this phone**, **Peer reachable / gone**, **Peer count**.
- **What goes up as packet received:** only what Messaging handles:
  - verified Nearby posts;
  - Noise handshakes and encrypted packets addressed to this phone, including ones rebuilt from fragments;
  - Group messages from any sender, since bitchat broadcasts those unsigned and the sender's signature is inside the ciphertext.
- **What stays in the Mesh:** sync requests, raw fragments and other bitchat-only types.

| Path | Delivery | How |
|---|---|---|
| Nearby post, Group message | Best effort, repaired by catch-up | Flooded with bitchat's damping (below); Peers missing it get it from a neighbour's catch-up store within 15 s of meeting |
| Direct Message, Noise handshake | Best effort per send; at-least-once end to end is Messaging's job | Sent only on the Peer's Link when directly connected; otherwise source-routed (≤ 4 intermediate hops) with flood fallback; held 60 s if this phone has no Link |
| Announce | Periodic | Every 4 s with no Links, 15 ± 4 s connected, 30 ± 8 s with ≥ 6 Links, as bitchat |
| bitchat types Neel does not show | Relay only | Relayed live after header checks: fresh timestamp (± 120 s), sender matches the Link, valid signature when the sender is known. Unknown types are dropped, as bitchat does (ADR-0002). Never stored for catch-up (NFR-6) |

The Mesh never acknowledges or retries per hop: bitchat relays would not send the acknowledgements, and retries live in one place. Messaging's outbox resends a Direct Message until its delivered receipt arrives, and receivers drop duplicates by message ID (NFR-2, NFR-5).

**Links** (NFR-3, NFR-8, NFR-6): each phone advertises and scans, and the core decides which devices to connect to, as radio commands.

- **Caps:** at most 6 outgoing Links (bitchat's cap, counting connects in flight) and at most 6 incoming, dropping the weakest when full. The cap is checked on a low-end Android phone in field tests.
- **Replacing a Link:** a device found while the outgoing Links are full replaces the weakest only if it is at least 10 dB stronger, so two similar devices don't swap back and forth. An incoming Link whose signal the adapter can't read counts as weakest.
- **Links the core didn't ask for** (iOS state restoration, background pending connects) are closed when 6 are already out.
- **Pace:** at most one connect per 0.5 s, as bitchat.
- **Two Links to one Peer** collapse to one for sending (the first that came up), and a packet is never sent back to the Peer it came from on its other Link.

**Relay damping** (NFR-8, NFR-3), copied from bitchat iOS's `RelayController` and `BLEFanoutSelector` (C-3):

- **TTL**: with ≥ 6 Links a relayed packet's TTL is capped at 5, except Noise handshakes and bitchat's fast directed types (below).
- **Delay**: a Noise handshake waits 10–35 ms. A directed noiseEncrypted, courierEnvelope, ping, pong, nostrCarrier or fragment waits 20–60 ms. A broadcast fragment waits 8–25 ms. Everything else, including other directed types, waits 10–40 ms (≤ 2 Links) up to 100–220 ms (≥ 10 Links).
- **Cancelling**: a scheduled broadcast Relay is cancelled when a copy arrives from another neighbour first (> 2 Links), except for fragments, nostrCarrier and voiceFrame, which catch-up cannot repair.
- **Subset**: a broadcast goes to a subset of about log2 of the Links, chosen deterministically from its packet ID. Announces, fragments, sync requests, nostrCarrier and voiceFrame go on every Link.
- **Directed packets** go only on the next hop's Link when there is one, and nowhere if that is the Link they arrived on; otherwise on every Link.

**Fragments** (NFR-6, NFR-1, NFR-4): a packet bigger than the smallest write size of the Links it goes on is split into bitchat fragments, the same set on each Link.

- **What gets split:** own sends, Relays, catch-up replies and held packets. Fragments are never split again. Until the radio adapter reports a Link's write size, it counts as 512 bytes.
- **What gets reassembled:** only fragments of types Neel shows (Nearby posts, Noise packets, Group messages), broadcast or addressed to this phone. The rebuilt packet must be the type its fragments claimed, passes the same timestamp, signature and duplicate checks as any packet, and gets TTL 0 so it is never relayed whole.
- **Everything else** is relayed fragment by fragment.
- **Fragments are unsigned**, so they are never delivered or stored for catch-up themselves. Their memory limits are under [Failure modes](#failure-modes).

**Catch-up sync** (NFR-2, FR-14), as bitchat iOS's `GossipSyncManager`:

- **Asking:** every 15 s, and 1 s after a Link comes up, the Peer on each Link gets a signed sync request (TTL 0, never relayed). It carries a Golomb-Rice filter of the packet IDs we hold: 400 bytes, 1% false positives, with a `since` cursor when they don't all fit. A Link whose Peer hasn't announced yet is asked unaddressed, as bitchat's rounds are: after the app restarts, iOS keeps the Bluetooth connection, so the other phone sees no new Link and may not announce for up to 19 s (#110).
- **Answering:** the Peer sends back what the filter lacks, as TTL 0 replies flagged so they are not relayed. A phone answers only the signed Peer bound to that Link, at most 8 times per 30 s.
- **Accepting old replies:** a reply older than the ± 120 s clock window is accepted only from a Link we asked in the last 30 s, and never from the future.
- **Own announce:** each announce this phone sends is kept in its catch-up store too, as bitchat does, so a phone that asks before hearing it live can still check its posts.
- **Own posts after a restart:** Nearby is in memory only, so our own posts come back only in a neighbour's catch-up reply. One signed by this phone is shown as ours, under our current Nickname, and kept to serve on (#113).
- **Posts before their author's announce:** a caught-up Nearby post whose author is still unknown is held for up to 30 s (at most 200) and shown once their announce arrives, live or caught up.

**Where Neel differs from current bitchat iOS** (checked at 5f88c6c, 2026-12-10, #88). These are deliberate, and neither breaks either side's decoding or signature checks:

- **Compression**: Neel compresses any payload of 100+ bytes whose bytes are under 90 % distinct, as bitchat 04995f6 and Android do. Since then iOS compresses fewer payloads under 512 bytes. iOS checks a signature against the bytes as received, but Android and older iOS re-encode with the old rule to check it, so the old rule is the one every Peer accepts.
- **Wire padding**: Neel pads Noise packets to 256, 512, 1,024 or 2,048 bytes with 16 bytes of headroom. iOS now pads to the next multiple of 256 with no headroom, but signs with the old rule, which is Neel's. Padding is stripped on receipt either way; a Neel frame is sometimes one size larger.
- iOS drops announces more than 15 minutes old, even in catch-up replies, so the announces Neel keeps with old posts (#84) help only Neel phones.

### Identity and crypto

**Ownership** (NFR-1, FR-4, FR-14; SAHP 6, ADR-0005). Identity is the only writer of keys and the only module that runs crypto: the own Identity, Known Identity pinning, Noise sessions, QR verification, and Group state (create, add, remove, rotate, and verifying incoming state against the admin list), plus sealing and opening Group messages. Messaging (#26) owns conversations: what to send to whom, the outbox, receipts and message text.

Interface to the rest of the app:

| Caller | Calls into Identity | Gets back |
|---|---|---|
| Mesh | `sign(packet bytes)`, `verify(signature, bytes, signing key)` | valid or not |
| Messaging | encrypt to fingerprint; seal for Group; create Group, add or remove member, leave | Noise or Group packet bytes for the Mesh, or "not ready" |
| Messaging | decrypt packet received for this phone; open Group message | plaintext and the verified sender fingerprint, or dropped; verification challenges and responses, Group invites, key updates and key-sync requests are handled inside Identity and never returned |
| Messaging, UI | start QR verification; my QR code | **session ready / failed**, **Identity verified**, **Group invite pending**, **Group state changed** |
| Identity | Messaging's "blocked?" check, given at start | Group invites from a blocked fingerprint are dropped silently; updates to a Group already joined still apply |

| Path | Delivery | How |
|---|---|---|
| Noise handshake | Best effort, at most one in flight per fingerprint | Started lazily when Messaging first encrypts to an Identity with no session; Identity returns "not ready" and emits **session ready** or **session failed**. bitchat's timeouts (10 s initiator, 20 s responder) and rate limits (10 per minute per Peer, 30 globally) |
| Direct Message plaintext waiting for a session | Not held by Identity | Messaging's outbox resends on **session ready**, so retries live in one place (ADR-0005) |
| Group invite and key update | At-least-once, end to end | Noise-encrypted to each member and carried by Messaging's outbox, so a member who is away gets the key when back in range. Duplicates are dropped by (group ID, epoch). A rotation costs one packet per remaining member, ≤ 63 |
| Group message | Best effort, repaired by catch-up | Sealed with the current epoch key, signed inside by the sender, flooded by the Mesh |
| QR verification | Request-response over Noise | Scan a QR (valid signature, timestamp ± 5 min) → `verifyChallenge` with a fresh nonce → Verified only on a `verifyResponse` signed by the QR's Ed25519 key, else failed; no answer in 20 s fails. A QR whose Ed25519 key differs from the one pinned for its fingerprint fails and clears Verified. Neel always answers bitchat's challenges |

- **Signing** (NFR-4, NFR-1, FR-5): every packet Neel originates is Ed25519-signed: announce, Nearby post, leave, Noise handshake and transport, Group message. bitchat drops unsigned Nearby posts from known Peers, and the Mesh's Relay rule checks signatures when the sender is known. The signature never covers TTL, so the packet ID stays stable across Relays. bitchat sends Noise handshake and transport packets unsigned, because Noise authenticates them, so the Mesh accepts a missing signature on those two types only; a signature that is present must still be valid.
- **QR format** (FR-7, NFR-4): bitchat's `bitchat://verify?v=1&noise=…&sign=…&nick=…&ts=…&nonce=…&sig=…`, with no `npub`, so each app scans the other's code. Verified is stored with the fingerprint and the pinned signing key, and is cleared if either one ever changes.
- **Group invites need consent** (FR-14, FR-8): an invite appears as "X added you to Y: Join / Decline", and its messages are not shown until the user joins. Declining is silent, because bitchat has no decline message; the creator's roster still lists the user. Invites from blocked Identities are dropped silently. bitchat joins automatically; Neel asks so that strangers in a crowd cannot push content onto a phone.

### Messaging

Messaging calls the Mesh (**send broadcast**, **send to Peer**) and Identity (encrypt, seal, Group changes) and owns the outbox, the only retry loop in the app (ADR-0005).

| Path | Delivery | How |
|---|---|---|
| Direct Message | At-least-once end to end, effectively-once on screen | Stored as pending and put in the outbox. Sent at once when the recipient is reachable and a session is ready; otherwise sent on **Peer reachable** or **session ready**. While reachable without a delivered receipt it is resent after 5, 10 and 20 s, then every 30 s. The receiver drops duplicates by message ID and answers every copy with a delivered receipt (`0x03`), so a lost receipt is repaired by the next resend (FR-4, NFR-2, NFR-5; DDIA 11) |
| Delivered receipt | Best effort | Sent for every copy received; never retried |
| Read receipt | Best effort | Sent once when the message is first shown on screen with the app in the foreground (`0x02`). If lost, the sender shows "delivered" |
| Nearby post | Best effort, repaired by catch-up | Signed broadcast (FR-3) |
| Group message | Best effort, repaired by catch-up | Sealed by Identity, flooded; no receipts, as bitchat. Messages whose inner timestamp is older than 6 h are dropped (FR-14) |
| Group invite and key update | At-least-once | Outbox entry per member, sent on each **Peer reachable** or **session ready** (see Identity and crypto) |

- **Favourites** (FR-6) are local only. Neel never sends bitchat's `[FAVORITED]` / `[UNFAVORITED]` text markers, because they tell the other person, and it consumes incoming ones without showing them.
- **Block** (FR-8): Direct Messages and invites from a blocked fingerprint are dropped before storing, with no delivered receipt; their Nearby posts are hidden when shown. The Mesh still relays them.
- **Notifications** (FR-11): one notification for Direct Messages, Group messages and Group invites, never Nearby. It says only the kind: "💬 New private message", "👥 New Group message" or "📩 New Group invite" (or the Hindi text), and the latest replaces the one before. Tapping it opens that chat: the app remembers which one in memory only, since the OS keeps notification contents outside the sealed store; if the app was closed meanwhile, it opens as usual. It names no sender, shows no text and no count, and is cleared when the app opens, on auto-delete and on Panic Wipe. With the app open, a banner shows instead, unless that chat is on screen: it names the sender or the Group ("New message from Asha", "Invite to Gate 3 crew"), never the text, and opens the chat when tapped (#101). People's tab and rows carry an unread dot, with no count (#100).

## Failure modes

*For each thing that can be slow, full, hostile or missing, what Neel does instead of breaking. The last column names the pattern (see the book key in [How to read this](#how-to-read-this)).*

### Mesh

| Dependency or condition | When slow or down | Pattern |
|---|---|---|
| A Link's radio throughput (5–20 KB/s) | Per-Link send queue in priority classes: (1) announces and own Noise handshakes, (2) Direct Messages, Group messages and relayed handshakes, (3) own Nearby posts, (4) relayed Nearby posts, (5) relayed bitchat types Neel does not show, (6) catch-up replies (the neighbour asks again in 15 s for what didn't fit). A packet's fragments are dropped together. Capped at ≈ 2 s of airtime, 32 KB; when full the oldest packet of the lowest class is dropped; any packet queued > 5 s is dropped. bitchat's 1 MB queue would hold a Direct Message ≈ 100 s behind Nearby traffic (NFR-5, NFR-8) | Load shedding by criticality, bounded queue (SRE 21, RI 5) |
| A Peer sending too much | Broadcasts from one sender (announces and fragments aside) are relayed through a token bucket: burst 10, refill 1 per 10 s; only relays that would go out spend a token, and a known Peer's signature keeps a forged sender ID from spending its tokens (360/h, against 6/h normal and 30/h burst). Raw input is capped at 20 KB/s per Link and dropped before parsing. bitchat's Noise limits apply unchanged: 10 handshakes/min and 100 messages/s per Peer, 30 and 500 globally (NFR-8, NFR-3, NFR-1) | Rate limiting per client (SDI1 4) |
| Connecting to a device | 8 s connect timeout; the device is ignored for 15 s after a timeout, 3 s after a disconnect, 30 s after its Link was dropped for a stronger device. Timeouts and back-off are bitchat's; driven by `tick` | Timeout plus per-device circuit breaker (RI 5) |
| A Link that stalls while connected | Queue not drained for 5 s → drop the Link and ignore the device for 30 s, freeing its slot (NFR-2, NFR-5) | Timeout, circuit breaker (RI 5) |
| Fragment reassembly | Only fragments whose original type Neel shows are reassembled: at most 16 at once, 1 MiB in total, 30 s each, oldest evicted. All other fragments are relayed one by one without reassembly (NFR-6, NFR-1) | Bulkhead on memory (RI 5) |
| Bluetooth off or permission revoked | Mesh reports off and drops every Link; Peer count reads 0; a packet sent to a Peer is held 60 s for the first Link to come up, nothing longer (Messaging's outbox holds unsent Direct Messages); announces at once when the radio returns | Degrade gracefully (RI 5) |
| iOS in the background | iOS hides the advertisement from Android scanners and throttles scanning. State restoration and pending connects to recently seen devices wake the app when they come near, as bitchat does (FR-13) | Degrade gracefully |
| Android with the screen off | The foreground service keeps Links relaying. Scanning is continuous only below 2 Links; otherwise 5 s on / 10 s off, 3 s on / 15 s off at ≥ 6 Links. bitchat scans continuously in the background, likely the largest battery cost. Tuned against NFR-3 in field tests | Degrade gracefully |

### Identity and crypto

| Dependency or condition | When slow or down | Pattern |
|---|---|---|
| Keystore unavailable (booted, not yet unlocked) | Identity reports itself locked: the Mesh relays other Peers' packets (verifying needs only public keys) but sends no announces and nothing of its own. Retried on unlock. Never regenerates: a new Identity is created only when no Identity record exists at all (FR-1, NFR-1) | Degrade gracefully (RI 5) |
| Wrapping key lost while app data remains | The data can never be decrypted, so Neel finishes a Panic Wipe silently and starts as a fresh install. It shows no message, because an interrupted Panic Wipe looks exactly the same and must stay indistinguishable from a fresh install (FR-10, NFR-1) | Fail cleanly, no half state |
| Stale Noise session (other phone restarted) | A handshake from a fingerprint that already has a session replaces the session once it completes. A message from a Peer with no session starts a new handshake within the rate limits. A message that fails to open is dropped and the session kept, as bitchat does: bitchat sends Noise packets unsigned, so dropping the session would let one forged packet end it. Messaging's outbox resends after **session ready**; Identity retries nothing (FR-4, NFR-2, NFR-5) | Retries in one place (ADR-0005) |
| Handshake floods | 10 handshakes per minute per Peer, 30 globally; 100 transport messages/s per Peer, 500 globally, as bitchat (NFR-8, NFR-3) | Rate limiting per client (SDI1 4) |
| Group abuse by strangers | At most 16 pending invites (oldest dropped; stored so they survive a restart) and 64 Groups. An admin answers at most one key-sync request per member per Group per minute, and only to roster members. Messages for an unknown group ID are relayed, never decrypted. A state naming a different creator for a known group ID is rejected (FR-14, NFR-1, NFR-3) | Rate limiting, bulkhead on storage (SDI1 4, RI 5) |
| Wrong phone clock (no time sync offline) | bitchat's windows are kept for interop (QR ± 5 min, packets ± 120 s, Group messages 6 h). A QR that fails only on its timestamp shows "Check both phones' clock" (FR-7, NFR-4) | Degrade gracefully |

### Messaging

| Dependency or condition | When slow or down | Pattern |
|---|---|---|
| Recipient away | The Direct Message waits in the outbox until the recipient is reachable or the message expires (FR-4, FR-9). At most 100 unsent messages per recipient and 1,000 in all; beyond that the composer refuses with "Too many unsent messages" instead of silently dropping (NFR-2) | Bounded queue, reject early (SRE 21) |
| A sender flooding Direct Messages | Above bitchat's Noise limits, Messaging stores at most 20 messages in a burst and 1 per second sustained from one fingerprint; extra messages are dropped without a delivered receipt, so an honest sender's outbox resends them later. Caps storage growth at ≈ 3.6 MB/h per abusive sender, cleared by auto-delete (NFR-8, NFR-6) | Rate limiting per client (SDI1 4) |
| Nearby overload | Memory holds the last 1,000 posts; the Mesh already sheds Nearby first (NFR-8) | Load shedding |
| A store write fails (disk full) | The outgoing message is shown as not sent and is not handed to the Mesh, so screen and storage never disagree | Fail fast |

### Device storage and Panic Wipe

| Dependency or condition | When slow or down | Pattern |
|---|---|---|
| App killed mid-write | Temporary file plus rename: the previous version survives (DDIA 7) | Atomic replace |
| A file fails to decrypt (corrupt flash) | That file is discarded and the rest of the store loads; a corrupt `identity` file counts as missing (a new Identity) | Bulkhead per file (RI 5) |
| App killed during Panic Wipe | Files without a data key: finish the wipe silently on next launch (FR-10) | Idempotent wipe |
| Store load at cold start on a 2 GB phone | Loaded on the IO thread while Nearby, which needs no storage, is already on screen (NFR-6) | Degrade gracefully |
| Data outside the app's files | iOS app-switcher snapshot: content is covered when the app resigns active. Android: recents screenshot disabled (`setRecentsScreenshotEnabled(false)` on 13+, `FLAG_SECURE` below, which also blocks screenshots). Composer fields ask the keyboard not to learn (`IME_FLAG_NO_PERSONALIZED_LEARNING`; autocorrect off on iOS) (NFR-1, FR-10) | Keep nothing outside the store |

## Adapter boundaries

*The exact interface each platform adapter implements. The shared code depends only on these ports, never on CoreBluetooth, Android BLE, the Keychain or the Keystore directly.*

### Mesh

| External technology | Port (what the Mesh core depends on) | Adapters |
|---|---|---|
| Bluetooth LE radio | Out: start (advertise and scan), connect to a device, write bytes to a Link, disconnect. In: radio on or off, device found (with signal strength), Link up/down (with role, write size limit and signal where known), a Link's write size changing, a write done (the adapter takes one write per Link at a time, so the core's per-Link queue decides what goes next), bytes received on a Link, `tick(now)` about every 100 ms. A Link is reported up before any bytes on it, and an incoming Link's ID never equals a device ID, since one device may hold a Link each way | CoreBluetooth (iOS, with state restoration); Android BLE (central, plus peripheral where the phone can advertise; connect-out only where it cannot) |

Two adapters vary across this seam, so it is a real one. The Mesh core is one module shared by both platforms: a single-threaded state machine that holds no locks and never reads the clock, so every input, including time, arrives as an event (NFR-4, NFR-8, NFR-2). This is a requirement on #28: the stack must run one Mesh core on iOS and Android.

### Identity, storage and the app shell

| External technology | Port (what shared code depends on) | Adapters |
|---|---|---|
| Platform keystore | Load the data key (returns the key, **unavailable** or **absent**); create it; delete every app secret, including leftover iOS Keychain items | iOS Keychain (`AfterFirstUnlockThisDeviceOnly`, no iCloud); Android Keystore (AES-256-GCM key wrapping the data key, no user authentication, excluded from backup) |
| File system | Read, write-then-rename and delete one file; list and delete everything | kotlinx-io on both platforms (one implementation, not a seam) |
| Notifications | Show one text (the kind of message); clear all | `UNUserNotificationCenter` (iOS); `NotificationManager` with one channel (Android) |
| Camera QR scanning | Start scanning → one decoded string; stop | AVFoundation metadata output (iOS); CameraX with ML Kit's bundled barcode model, which works offline (Android) |
| Background execution | Relaying on or off | Android foreground service of type `connectedDevice`, turned off from Settings (FR-13); iOS `bluetooth-central` and `bluetooth-peripheral` background modes with state restoration |

**Unavailable** and **absent** are different results, which is what keeps a locked phone from generating a new Identity (Failure modes). QR codes are drawn in shared code; only scanning needs the camera.

## Testing strategy

*Tests run the real code, with no mocks or simulators; time comes in through `tick(now)`. What automated tests can't prove (battery, real radios, crowds) is checked by hand on phones.*

### Mesh

Tests call the real Mesh core; no mocks, no radio simulator.

| Level | What it proves | Requirements |
|---|---|---|
| Unit, on the core | Every packet type, fragment, announce and catch-up filter matches bitchat iOS golden bytes; Relay, routing, rate-limit and queue rules hold | NFR-4, NFR-8, FR-5 |
| Multi-core | 3–5 real cores wired output-to-input in one test, with no loss or timing model: flooding stops, routes are found, catch-up fills gaps | NFR-2, FR-5 |
| Performance | The core processes ≥ 500 packets/s (10× the 1,000-Peer burst) within 20% of one CPU core on a low-end Android phone, staying under its memory caps | NFR-8, NFR-6, NFR-3 |
| Field, by hand | A 5-phone chain: delivery ≥ 95%, p95 latency < 2 s at 1 hop and < 10 s at 4 hops, battery ≤ 3%/h screen off; monthly and before each release, against the current bitchat iOS release | NFR-2, NFR-3, NFR-5, NFR-4 |

### Identity, Messaging and storage

The same rules as the Mesh: tests call the real code, with no mocks and no simulators. Time comes in through `tick(now)`, so timeouts, resends, rate limits and auto-delete are tested without fakes.

| Level | What it proves | Requirements |
|---|---|---|
| Unit | Noise XX passes the published Noise test vectors for `Noise_XX_25519_ChaChaPoly_SHA256`. Packet signing, QR canonical bytes, Group seal and open, and Group state signatures (v1, v2) match bitchat iOS byte for byte. For Groups these vectors are built by hand from bitchat's source, which publishes none. Outbox schedule, receipts, duplicate drop, Block and auto-delete follow the rules above | NFR-4, FR-4, FR-7, FR-9, FR-14 |
| Security | A tampered packet, a changed signing key, a takeover by another creator, an old-epoch message, a state from a non-admin, a stale QR and a bad challenge response are all rejected; a swapped or corrupted store file is refused | NFR-1 |
| Multi-core | Real Mesh, Identity and Messaging cores wired together: handshake; a Direct Message to an away Peer is delivered when it returns; Group create, add, remove and rotate; QR challenge and response | FR-4, FR-7, FR-14, NFR-2 |
| Panic Wipe | Run against the real store on a phone: after the wipe no file, preference, Keychain or Keystore item of the app remains, and a scan of the app's storage finds none of the key bytes or message text written before it. The UI returns to first launch in < 1 s on a low-end Android phone | NFR-1, NFR-7, FR-10 |
| Platform | The shared tests also run on the iOS simulator in CI, so the native libsodium build is exercised, not only the JVM one | NFR-4 |
| Field, by hand | Direct Messages, Groups and QR verification work both ways with the current bitchat iOS release; Hindi renders on a 2 GB Android phone and on iOS 16; cold start to Nearby < 2 s on a 2 GB phone; monthly and before every release | NFR-4, NFR-6, FR-12 |

## Decisions

*Where the reasons behind this design are written down.*

- ADRs: [docs/adr/](adr/). Stack: [ADR-0003](adr/0003-kotlin-multiplatform.md), [ADR-0004](adr/0004-libsodium-with-own-noise-xx.md). Mesh: [ADR-0005](adr/0005-mesh-best-effort-crypto-agnostic-carrier.md). Identity and storage: [ADR-0006](adr/0006-keys-and-data-sealed-under-one-keystore-key.md), [ADR-0007](adr/0007-sealed-file-store-not-sqlite.md). Groups: [ADR-0008](adr/0008-groups-follow-bitchat-admin-state.md)
- Smaller choices: [docs/stack.md](stack.md)
- Tunables copied from bitchat or set here (Link caps, TTL, Relay delays, timeouts, queue and cache sizes, scan duty cycle, handshake and outbox timings, rate limits) are recorded in the sections above and tuned in field tests.
