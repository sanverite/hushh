package app.hushh.store

import app.hushh.mesh.Identity
import app.hushh.mesh.randomNickname
import kotlinx.io.files.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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

/** This phone's Identity and Nickname, as they were saved. */
class Me(val identity: Identity, val nickname: String)

/** Loads the saved Identity and Nickname, creating and saving new ones only when no Identity record exists. */
fun loadOrCreateMe(store: SealedStore): Me {
    val saved = store.loadAll()[IDENTITY]?.let { decode(it) }
    if (saved != null) return saved
    val me = Me(Identity.generate(), randomNickname())
    saveMe(store, me)
    return me
}

fun saveMe(store: SealedStore, me: Me) {
    val record = IdentityRecord(me.identity.noisePrivateKey(), me.identity.signingSecretKey(), me.nickname)
    store.put(IDENTITY, Json.encodeToString(IdentityRecord.serializer(), record).encodeToByteArray())
}

/** A record that doesn't parse counts as missing: a new Identity is made. */
private fun decode(bytes: ByteArray): Me? = try {
    val record = Json.decodeFromString(IdentityRecord.serializer(), bytes.decodeToString())
    Me(Identity.fromKeys(record.noisePrivateKey, record.signingSecretKey), record.nickname)
} catch (e: Exception) {
    null
}

private const val IDENTITY = "identity"

@Serializable
private class IdentityRecord(val noisePrivateKey: ByteArray, val signingSecretKey: ByteArray, val nickname: String)
