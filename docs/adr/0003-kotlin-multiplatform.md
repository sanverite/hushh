---
status: accepted
date: 2026-12-05
---

# Kotlin Multiplatform with Compose Multiplatform UI

We ship iOS and Android from one Kotlin Multiplatform codebase. The Mesh core, Identity and crypto, Messaging, the sealed store and Panic Wipe live in shared Kotlin and run on one core thread. The UI uses Compose Multiplatform. Only the platform seams are native: the Bluetooth radio, the keystore, notifications, camera QR scanning and background execution. First decided in 2026-11; re-derived from the requirements and reconfirmed on 2026-12-05 (#28).

**Requirements**: NFR-4 (bitchat interop), NFR-8 (Mesh capacity), NFR-2 (delivery rate), NFR-1 (privacy and security), NFR-6 (low-end phones), FR-12 (English and Hindi), FR-13 (background relaying) (see [architecture.md](../architecture.md#requirements))

## Considered Options

- **Kotlin Multiplatform, Compose Multiplatform UI**: the Mesh core, Noise and Group crypto exist once, so the two platforms cannot drift from bitchat or from each other (NFR-4, NFR-8). One UI keeps English and Hindi in one set of resources (FR-12). Compose Multiplatform for iOS has been stable since 1.8.0 (May 2025), and the repo already builds with 1.12.2 for iOS 16 and Android 8 (NFR-6).
- **Rust core with native SwiftUI and Jetpack Compose UIs**: rejected; it also gives one core, but adds a third language, an FFI layer and two UIs for a project written and maintained by one person with Claude Code.
- **Two native apps, as bitchat**: rejected; every security-critical path would be written twice.
- **Flutter or React Native**: rejected; their Bluetooth plugins are weak in the peripheral role, so the radio would be native anyway, behind an extra bridge.
- **KMP with separate SwiftUI and Compose UIs**: rejected for now; two UIs to translate and keep in step.

## Benchmark

Compose Multiplatform 1.8.0 release notes, "Compose Multiplatform for iOS is stable and production-ready" (JetBrains blog, May 2025). Cold start to Nearby < 2 s on a 2 GB Android phone is checked by hand before each release (NFR-6).
