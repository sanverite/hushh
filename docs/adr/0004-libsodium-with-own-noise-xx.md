---
status: accepted
date: 2026-12-05
---

# libsodium primitives with our own Noise XX handshake

No maintained Noise library runs on both iOS and Android. We therefore use libsodium for the primitives (X25519, Ed25519, ChaCha20-Poly1305 IETF, XChaCha20-Poly1305, SHA-256, HMAC) and write only the Noise_XX_25519_ChaChaPoly_SHA256 handshake and transport state machine ourselves, once in shared code, following the Noise spec and bitchat iOS (public domain). First decided in 2026-11; re-derived and reconfirmed on 2026-12-05 (#25, #28).

**Requirements**: NFR-4 (bitchat interop), NFR-1 (privacy and security), FR-4 (Direct Messages), FR-14 (Groups) (see [architecture.md](../architecture.md#requirements))

## Considered Options

- **libsodium, Noise written once**: one audited implementation of every primitive on both platforms; the same library also seals the store (ADR-0007). The Noise state machine is under 300 lines (`identity/Noise.kt`) and is checked against the published Noise test vectors (cacophony's), because a mismatch fails silently on the wire (NFR-4).
- **Each platform's native crypto (CryptoKit, Tink or BouncyCastle)**: rejected; two implementations of every call and of Noise, two places to drift from bitchat.
- **A Noise library**: rejected; noise-java is Java-only and nothing maintained covers iOS.

The Kotlin binding is `ionspin/kotlin-multiplatform-libsodium` (0.9.6 in the repo). It calls itself experimental and releases rarely; if it stalls, we replace it with our own thin binding to the dozen libsodium functions Neel uses, without changing this decision.
