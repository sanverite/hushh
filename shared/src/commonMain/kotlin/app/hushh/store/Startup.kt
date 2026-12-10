package app.hushh.store

import kotlinx.io.files.Path

sealed interface Opened {
    class Ready(val store: SealedStore) : Opened

    /** The keystore can't be read yet (booted, not unlocked). Try again later; never create anything. */
    data object Locked : Opened
}

/**
 * Opens the store in [dir] with the data key from [keystore].
 *
 * With no key, any files left in [dir] can never be read again (an interrupted Panic Wipe, or a
 * lost key), so they are deleted before a new key is made: a new Identity is never written over them.
 * With a key but no files, the key is a leftover (iOS keeps Keychain items across uninstalls), so
 * every keystore item goes and the app starts as a fresh install (FR-10).
 */
fun openStore(keystore: Keystore, dir: Path): Opened = when (val key = keystore.load()) {
    is KeyResult.Present -> if (SealedStore.isEmpty(dir)) startFresh(keystore, dir) else Opened.Ready(SealedStore(dir, key.key))
    KeyResult.Unavailable -> Opened.Locked
    KeyResult.Absent -> startFresh(keystore, dir)
}

private fun startFresh(keystore: Keystore, dir: Path): Opened {
    SealedStore.deleteAll(dir)
    keystore.deleteAll()
    return Opened.Ready(SealedStore(dir, keystore.create()))
}
