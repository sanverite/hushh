package app.hushh.store

/**
 * The platform keystore that holds the data key (ADR-0006). One adapter per OS: the Android
 * Keystore here, the iOS Keychain in #51.
 */
interface Keystore {
    fun load(): KeyResult

    /** Creates and keeps a new random 32-byte data key, replacing any old one, and returns it. */
    fun create(): ByteArray

    /** Deletes the data key and every other secret the app keeps in the keystore. */
    fun deleteAll()
}

sealed interface KeyResult {
    class Present(val key: ByteArray) : KeyResult

    /** No key exists: a fresh install, or one whose key was erased. */
    data object Absent : KeyResult

    /** A key may exist but can't be read yet, e.g. before the first unlock after a reboot. Never treat as absent. */
    data object Unavailable : KeyResult
}
