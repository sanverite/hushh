# Stack

Choices that are easy to reverse. Decisions that are hard to reverse are ADRs in [adr/](adr/). Requirement ids are in [architecture.md](architecture.md).

| Choice | Alternatives | Why | Requirements | Date | Status |
|---|---|---|---|---|---|
| One Mesh core shared by iOS and Android, behind a native radio adapter per platform | Mesh written twice in Swift and Kotlin, as bitchat does | Relay, routing and damping rules exist once, so platforms cannot drift; language decided in #28 | NFR-4, NFR-8, NFR-2 | 2026-12-04 | accepted |
| Mesh core is a single-threaded state machine; time arrives as `tick(now)` | Coroutines or threads with locks inside the core | No races on the busiest path; tests drive time without fakes | NFR-2, NFR-5 | 2026-12-04 | accepted |
| Deduplicate by bitchat's 16-byte sync packet ID, kept 5 min, up to 32,000 IDs | bitchat's 1,000-entry, 5-min cache with a separate dedup key | bitchat's cap forgets a packet after ~20 s at the 1,000-Peer burst, so copies are relayed again; one ID serves dedup and catch-up | NFR-8, NFR-6 | 2026-12-04 | accepted |
| Per-Link send queue in five priority classes, ≈ 32 KB, packets dropped after 5 s | bitchat's 1 MB queue without public/private priority | Keeps Direct Messages within NFR-5 under load and drops Nearby first as NFR-8 asks | NFR-8, NFR-5 | 2026-12-04 | accepted |
