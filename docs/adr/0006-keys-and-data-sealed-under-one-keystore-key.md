---
status: accepted
date: 2026-12-05
---

# Keys and stored data are sealed under one keystore-held key, and Panic Wipe erases that key first

The Identity's private keys, every Group key and every stored message are encrypted under one random 32-byte data key, and only the platform keystore holds that key: the iOS Keychain directly, or an Android Keystore key that wraps it. The keys themselves cannot live inside platform hardware, because Android 8's Keystore has no Ed25519 or X25519 and the Secure Enclave holds only P-256. Panic Wipe deletes the data key before anything else, which makes every file unreadable at once, so the UI can return to first launch without waiting for files to be deleted.

**Requirements**: NFR-1 (privacy and security), NFR-7 (Panic Wipe speed), FR-10 (Panic Wipe), FR-13 (background relaying), FR-1 (first-launch Identity), NFR-6 (low-end phones) (see [architecture.md](../architecture.md#requirements))

## Considered Options

- **One data key in the keystore, usable after first unlock, this device only**: one key to erase makes Panic Wipe fast whatever the data size (NFR-7). Usable while locked, so relaying and receiving work with the screen off (FR-13). Never in a backup (NFR-1). The keystore port tells "unavailable" (not yet unlocked) apart from "absent", so a locked phone never generates a new Identity (FR-1).
- **Keys inside the hardware keystore, never exported**: rejected; the curves bitchat's wire format fixes (C-2) are not supported on Android 8 (NFR-6) or in the Secure Enclave, and Noise needs raw keys in libsodium.
- **Usable only while unlocked, or behind biometrics**: rejected; Neel could not decrypt or answer handshakes in a pocket (FR-13, FR-4).
- **Keys and data unencrypted in the app sandbox, wipe by deleting files**: rejected; deleted files linger in flash, so NFR-1's "0 recoverable" cannot be met, and deleting many files is slower than deleting one key (NFR-7).

Because iOS keeps Keychain items across uninstalls, every launch with no app data first deletes leftover Keychain items (FR-10).
