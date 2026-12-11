# Decisions (ADRs)

Each file records one decision that would be hard to reverse: what was decided, which options were weighed, and why the others lost. Smaller, easy-to-reverse choices are in [../stack.md](../stack.md).

To change one of these, open an issue first.

| ADR | Decision | In one line |
|---|---|---|
| [0001](0001-native-app-not-pwa.md) | Native app, not a PWA | A web page can't advertise or accept Bluetooth connections, so it can't join a mesh. |
| [0002](0002-own-code-bitchat-wire-compatible.md) | Own codebase, wire-compatible with bitchat | Our own code and name, but bitchat's protocol, so Neel and bitchat users reach each other from day one. |
| [0003](0003-kotlin-multiplatform.md) | Kotlin Multiplatform with Compose Multiplatform UI | One codebase for iOS and Android; only Bluetooth, keystore, notifications, camera and background running are native. |
| [0004](0004-libsodium-with-own-noise-xx.md) | libsodium primitives with our own Noise XX | No Noise library runs on both platforms, so libsodium does the crypto and we write the handshake once. |
| [0005](0005-mesh-best-effort-crypto-agnostic-carrier.md) | The Mesh is a best-effort, crypto-agnostic carrier | The Mesh holds no keys and never retries; Identity owns keys and Messaging owns retries. |
| [0006](0006-keys-and-data-sealed-under-one-keystore-key.md) | Everything sealed under one keystore-held key | Panic Wipe deletes that one key first, so everything becomes unreadable at once. |
| [0007](0007-sealed-file-store-not-sqlite.md) | A small sealed-file store instead of SQLite | A few encrypted files, loaded whole; nothing readable is left behind, not even file names. |
| [0008](0008-groups-follow-bitchat-admin-state.md) | Groups follow bitchat's admin-signed state | Groups work with bitchat's co-admins, keep only the current key, and ask before you join. |

The requirement IDs each ADR cites (FR-n, NFR-n) are listed in [../architecture.md](../architecture.md#requirements).
