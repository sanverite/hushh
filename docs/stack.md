# Stack

Smaller choices that are easy to reverse, grouped by area. Each row says what was chosen, what else was considered, and why. Every choice here is accepted; when one changes, its row is updated.

Decisions that are hard to reverse are ADRs in [adr/](adr/). The requirement IDs (FR-n for what the app does, NFR-n for how well) are listed in [architecture.md](architecture.md#requirements).

## Mesh

How packets move between phones.

| Choice | Alternatives | Why | Requirements | Date |
|---|---|---|---|---|
| One Mesh core shared by iOS and Android, behind a native radio adapter per platform | Mesh written twice in Swift and Kotlin, as bitchat does | Relay, routing and damping rules exist once, so platforms cannot drift; language decided in #28 | NFR-4, NFR-8, NFR-2 | 2026-12-04 |
| Mesh core is a single-threaded state machine; time arrives as `tick(now)` | Coroutines or threads with locks inside the core | No races on the busiest path; tests drive time without fakes | NFR-2, NFR-5 | 2026-12-04 |
| Deduplicate by bitchat's 16-byte sync packet ID, kept 5 min, up to 32,000 IDs | bitchat's 1,000-entry, 5-min cache with a separate dedup key | bitchat's cap forgets a packet after ~20 s at the 1,000-Peer burst, so copies are relayed again; one ID serves dedup and catch-up | NFR-8, NFR-6 | 2026-12-04 |
| A Link's write size is 512 bytes until the radio adapter reports one; bigger packets go as bitchat fragments, and only shown types are reassembled (16 at once, 1 MiB, 30 s) | Reassemble every fragment, as bitchat; never fragment | 512 is bitchat's default; reassembling only what Neel shows bounds memory on a 2 GB phone while every fragment is still relayed | NFR-6, NFR-4, NFR-1 | 2026-12-07 |
| Per-Link send queue in five priority classes, ≈ 32 KB, packets dropped after 5 s | bitchat's 1 MB queue without public/private priority | Keeps Direct Messages within NFR-5 under load and drops Nearby first as NFR-8 asks | NFR-8, NFR-5 | 2026-12-04 |

## Identity and crypto

Keys, sessions, signing, verification and Groups.

| Choice | Alternatives | Why | Requirements | Date |
|---|---|---|---|---|
| Fingerprint (SHA-256 of the Noise static key) keys every stored record; the 8-byte Peer ID stays on the wire | Peer ID as the stored key | 64 bits can collide or be forged in an announce | NFR-1, FR-4, FR-14 | 2026-12-05 |
| Pin each Known Identity's Ed25519 key with its fingerprint; reject, never overwrite, a changed key | Trust the latest announce | A forged announce cannot take over a Favourite, a Verified Identity or a Group member | NFR-1, FR-7 | 2026-12-05 |
| Identity lives until Panic Wipe; no backup, export, device linking or rotation | bitchat's recovery kit and device linking | A copy of the keys outside the app breaks NFR-1; revisit if bitchat ships Peer ID rotation | FR-1, NFR-1 | 2026-12-05 |
| Noise sessions in memory only, started lazily, renegotiated after 24 h | Persisted sessions | Nothing for Panic Wipe to find; forward secrecy; a handshake is 3 small packets | NFR-1, NFR-7, FR-4 | 2026-12-05 |
| Identity runs on the Mesh core's thread; time via `tick(now)` | A separate crypto thread with locks | No locks on the per-packet path; < 1% of a core at the 1,000-Peer burst | NFR-8, NFR-4 | 2026-12-05 |
| Identity returns "not ready" while a handshake runs; Messaging's outbox resends on **session ready** | Identity queues plaintext | One retry loop, no second plaintext queue to bound and wipe | FR-4, NFR-2 | 2026-12-05 |
| Sign every packet Neel originates | Sign only announces and Nearby posts | bitchat drops unsigned posts from known Peers; ≈ 50 µs per packet | NFR-4, NFR-1 | 2026-12-05 |
| QR verification as bitchat: `bitchat://verify` code, then challenge and response over Noise | Mark Verified on scan alone | Proves, live, that the phone in front of you holds the key; either app scans the other's code | FR-7, NFR-4 | 2026-12-05 |
| Group invites need consent (Join / Decline); 16 pending at most | Auto-join, as bitchat | Strangers cannot push a Group onto a phone; declining is silent | FR-14, FR-8, NFR-1 | 2026-12-05 |
| An admin answers ≤ 1 key-sync request per member per Group per minute | Answer every request | Stops a member draining an admin's battery | NFR-3, FR-14 | 2026-12-05 |
| Keep bitchat's freshness windows (QR ± 5 min, packets ± 120 s, Groups 6 h); clock hint on a stale QR | A clock-sync protocol | Interop needs the same windows; there is no time source offline | FR-7, NFR-4 | 2026-12-05 |

## Messaging

Conversations, the outbox and notifications.

| Choice | Alternatives | Why | Requirements | Date |
|---|---|---|---|---|
| Composer limit of 255 UTF-8 bytes everywhere, with a byte counter | Split long messages; different limits per kind | bitchat's Direct Message TLV length is one byte; keeps packets in the 512 B block; ≈ 85 Hindi characters | NFR-4, FR-4, FR-12 | 2026-12-05 |
| Direct Message resend after 5, 10, 20 s, then every 30 s while reachable; on every **Peer reachable** and **session ready** | Exponential backoff without a ceiling | Keeps p95 delivery within NFR-5 when one packet is lost; cheap while the Peer is away because nothing is sent | FR-4, NFR-2, NFR-5 | 2026-12-05 |
| Outbox caps: 100 unsent per recipient, 1,000 in all; refuse when full | Drop the oldest silently | The sender always knows what was not sent | FR-4, NFR-2 | 2026-12-05 |
| Store ≤ 20 Direct Messages in a burst, 1/s sustained, per sender | Rely on Noise's 100 msg/s limit | Bounds storage growth from one abusive sender; honest senders' outboxes resend | NFR-8, NFR-6 | 2026-12-05 |
| Favourites are local only; bitchat's `[FAVORITED]` markers are consumed, never sent | Send markers, as bitchat | Favouriting someone tells them nothing | FR-6, NFR-1 | 2026-12-05 |
| One notification for Direct Messages and Groups only, saying only the kind: "💬 New private message", "👥 New Group message" or "📩 New Group invite" | Per-conversation notifications; one generic "New message" (until 2026-12-11) | FR-11 forbids sender and text; a count per sender would leak who; the kind tells the user what to open, and the lock screen learns only that one arrived | FR-11 | 2026-12-11 |

## Storage and Panic Wipe

What is kept on the phone, and how it is erased.

| Choice | Alternatives | Why | Requirements | Date |
|---|---|---|---|---|
| Store file names are HMAC-SHA-256 of the fingerprint or group ID | Plain IDs in file names | A directory listing does not reveal contacts | NFR-1 | 2026-12-05 |
| Auto-delete sweep at launch and every 60 s; changing the period recomputes every expiry | Expiry only on read | Messages go on time even if never opened | FR-9 | 2026-12-05 |
| Panic Wipe returns the UI after erasing keys and memory; files are deleted in the background; a new Identity waits for deletion | Delete everything before showing first launch | Meets < 1 s regardless of data size; files are unreadable once the key is gone | NFR-7, NFR-1, FR-10 | 2026-12-05 |
| Hide content outside the store: cover the iOS app-switcher snapshot, disable Android recents screenshots (`FLAG_SECURE` below Android 13), ask the keyboard not to learn, autocorrect off on iOS | Leave OS defaults | Snapshots and keyboard dictionaries live outside the app and survive Panic Wipe | NFR-1, FR-10 | 2026-12-05 |
| kotlinx.serialization (JSON) inside each sealed file | Hand-written binary format; protobuf | Simplest to evolve and debug; the seal hides it, so the format leaks nothing | NFR-1 | 2026-12-05 |
| kotlinx-io for file access in shared code | expect/actual per platform | One implementation of write-then-rename and wipe | NFR-1, NFR-7 | 2026-12-05 |

## App shell

Threads, languages, background running and QR codes.

| Choice | Alternatives | Why | Requirements | Date |
|---|---|---|---|---|
| One core thread for Mesh, Identity and Messaging; loading the store on a background dispatcher, writes on the core thread; UI observes state flows | Coroutines across many threads; every write in the background | No locks on shared state; time and loads arrive as events; each write replaces one small file atomically and a failed write is known at once ("Not sent") | NFR-2, NFR-5, NFR-6 | 2026-12-11 |
| Strings in Compose Multiplatform resources (`values`, `values-hi`), language switched in Settings; platform fonts for Devanagari | A translation library; bundled Noto fonts | Built in, no extra dependency; Devanagari rendering is checked on a 2 GB Android phone and iOS 16 in field tests, and fonts are bundled only if that fails | FR-12, NFR-6 | 2026-12-05 |
| Android foreground service of type `connectedDevice`, turned off in Settings; iOS `bluetooth-central` and `bluetooth-peripheral` background modes with state restoration | WorkManager; iOS background fetch | The only ways each OS keeps BLE running in the background | FR-13, NFR-3 | 2026-12-05 |
| QR drawn in shared code with qrcode-kotlin (MIT, its matrix only); scanned with AVFoundation (iOS) and CameraX with zxing-cpp (Apache-2.0, Android) | ML Kit's bundled barcode model (until 2026-12-12); ZXing on both | Built-in on iOS; zxing-cpp is open source, works offline, and reads a code on another phone's screen easily, so one build fits Google Play and F-Droid (#117) | FR-7 | 2026-12-12 |

## Releases

How builds reach phones.

| Choice | Alternatives | Why | Requirements | Date |
|---|---|---|---|---|
| One release key, held only in GitHub secrets and the maintainer's offline backup, signs every Android build: GitHub Releases, Google Play ("use my own key" in Play App Signing) and F-Droid if its build is reproducible (otherwise F-Droid signs with its own key) | A Google-generated Play key plus a separate sideload key | Installs from any source update each other, and a copy passed phone to phone can be checked against one published fingerprint | C-4, NFR-1 | 2026-12-12 |
| A `v*` tag builds, tests and signs the APK in CI and attaches it to a GitHub pre-release with its SHA-256 checksum; the tag must match `versionName` | Building releases by hand | Repeatable, and the checksum and certificate come from the same run | NFR-1 | 2026-12-12 |

## Testing

| Choice | Alternatives | Why | Requirements | Date |
|---|---|---|---|---|
| Shared tests run on the JVM and on the iOS simulator in CI | JVM only | Exercises the native libsodium build too | NFR-4 | 2026-12-05 |
