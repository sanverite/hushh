---
status: accepted
date: 2026-12-05
---

# A small sealed-file store instead of SQLite or SQLCipher

Everything Neel keeps (≈ 3.5 MB at most) lives in a handful of files, one per conversation or Group plus a few for the Identity, people and settings. Each file is sealed whole with XChaCha20-Poly1305 under the data key (ADR-0006) and replaced atomically by write-then-rename. The whole store is loaded into memory at launch. bitchat iOS stores its Groups and history the same way, as sealed files.

**Requirements**: NFR-1 (privacy and security), NFR-7 (Panic Wipe speed), NFR-6 (low-end phones), FR-9 (auto-delete), FR-10 (Panic Wipe) (see [architecture.md](../architecture.md#requirements))

## Considered Options

- **Sealed files, loaded whole**: nothing leaves the app unencrypted, file names included (HMAC under the data key), so nothing readable remains once the key is erased (NFR-1, NFR-7). It needs no new native library: the libsodium already used for Noise does the sealing. Loading ≈ 3.5 MB takes tens of milliseconds and runs while Nearby is already on screen (NFR-6). Every access pattern is "one conversation" or "everything at launch", so a query engine has nothing to do.
- **SQLCipher**: rejected; there is no official Kotlin Multiplatform support (only community drivers, which need auditing, and an iOS setup has been reported to leave the file unencrypted), and it adds a native library to both apps for queries Neel does not need.
- **Plain SQLite with encrypted text columns**: rejected; fingerprints, timestamps and indexes would stay readable, and journal and WAL pages leave remnants after deletion (NFR-1).

Trade-off accepted: changing one message rewrites its conversation's file (at most a few hundred KB). Auto-deleted messages can survive in flash as ciphertext under the live key until Panic Wipe erases that key.
