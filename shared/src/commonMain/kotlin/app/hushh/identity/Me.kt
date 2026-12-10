package app.hushh.identity

import app.hushh.store.SealedStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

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

private val ADJECTIVES = listOf(
    "quiet", "brave", "swift", "calm", "bright", "gentle", "lucky", "clever",
    "sunny", "misty", "bold", "kind", "happy", "silent", "wild", "steady",
)
private val ANIMALS = listOf(
    "otter", "tiger", "sparrow", "panda", "falcon", "koala", "heron", "lynx",
    "dolphin", "fox", "owl", "peacock", "turtle", "wolf", "yak", "mongoose",
)

/** A random Nickname like "quiet-otter-42". */
fun randomNickname() = "${ADJECTIVES.random()}-${ANIMALS.random()}-${Random.nextInt(10, 100)}"
