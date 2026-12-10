package app.hushh.identity

import app.hushh.mesh.LocalPeer
import app.hushh.mesh.MeshEvent
import app.hushh.store.SealedStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The Identity module (ADR-0005): the only owner of keys and the only code that signs. Runs on the
 * core thread. It is locked until [unlock] hands it the saved Identity, which happens once the
 * keystore can be read; while locked it has no keys, so the Mesh sends nothing of its own.
 *
 * It knows every Identity heard since launch and the ones Messaging keeps; only kept ones are
 * stored. A known Identity's signing key is pinned: an announce with another one is rejected.
 */
class IdentityCore {
    var me: Me? = null
        private set

    /** This phone as the Mesh announces it, or null while locked. */
    var self: LocalPeer? = null
        private set

    private var store: SealedStore? = null

    /** Every Identity heard since launch or kept in the store. */
    private val known = mutableMapOf<Fingerprint, KnownIdentity>()

    /** The Identities Messaging keeps (a Favourite, blocked, a Group member, or with stored messages): only these are stored. */
    private val kept = mutableSetOf<Fingerprint>()

    /** Unlocks with this phone's saved Identity, and loads the kept Known Identities from [store]. */
    fun unlock(me: Me, store: SealedStore? = null) {
        this.me = me
        self = LocalPeer(me.nickname, me.identity.noisePublicKey, me.identity.signingPublicKey)
        this.store = store
        for (record in store?.loadAll()?.get(PEOPLE)?.let(::decodePeople).orEmpty()) {
            val identity = KnownIdentity(record.noisePublicKey, record.signingPublicKey, record.nickname)
            known[identity.fingerprint] = identity
            kept += identity.fingerprint
        }
    }

    fun onMeshEvent(event: MeshEvent) {
        if (event !is MeshEvent.PeerAnnounced) return
        val heard = KnownIdentity(event.noisePublicKey, event.signingPublicKey, event.nickname)
        val before = known[heard.fingerprint]
        // A pinned signing key is never overwritten.
        if (before != null && !before.signingPublicKey.contentEquals(heard.signingPublicKey)) return
        if (before?.nickname == heard.nickname) return
        known[heard.fingerprint] = heard
        if (heard.fingerprint in kept) save()
    }

    /** The keys of an Identity heard since launch or kept in the store. */
    fun lookup(fingerprint: Fingerprint): KnownIdentity? = known[fingerprint]

    /** Messaging keeps a known Identity in the store, or lets it go back to memory only. */
    fun keep(fingerprint: Fingerprint, keep: Boolean) {
        if (fingerprint !in known) return
        if (if (keep) kept.add(fingerprint) else kept.remove(fingerprint)) save()
    }

    /** For the Mesh: the signing key pinned for a Noise key, if this Identity is known. */
    fun pinnedSigningKey(noisePublicKey: ByteArray): ByteArray? = known[Fingerprint.of(noisePublicKey)]?.signingPublicKey

    /** Signs packet bytes for the Mesh, which signs only while unlocked. */
    fun sign(data: ByteArray): ByteArray = checkNotNull(me) { "Identity is locked" }.identity.sign(data)

    fun verify(signature: ByteArray, data: ByteArray, signingKey: ByteArray) = Identity.verify(signature, data, signingKey)

    private fun save() {
        val records = kept.mapNotNull { known[it] }.map { PeopleRecord(it.noisePublicKey, it.signingPublicKey, it.nickname) }
        store?.put(PEOPLE, Json.encodeToString(ListSerializer(PeopleRecord.serializer()), records).encodeToByteArray())
    }

    private fun decodePeople(bytes: ByteArray): List<PeopleRecord>? = try {
        Json.decodeFromString(ListSerializer(PeopleRecord.serializer()), bytes.decodeToString())
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val PEOPLE = "people"
    }
}

/** Another Identity this phone knows: its keys, with the signing key pinned, and the last Nickname it announced. */
class KnownIdentity(val noisePublicKey: ByteArray, val signingPublicKey: ByteArray, val nickname: String) {
    val fingerprint = Fingerprint.of(noisePublicKey)
}

@Serializable
private class PeopleRecord(val noisePublicKey: ByteArray, val signingPublicKey: ByteArray, val nickname: String)
