package app.hushh.messaging

import app.hushh.identity.Fingerprint
import app.hushh.identity.IdentityCore
import app.hushh.identity.IdentityEvent
import app.hushh.mesh.MeshCore
import app.hushh.mesh.MeshEvent
import app.hushh.mesh.Packet
import app.hushh.mesh.Peer
import app.hushh.mesh.PeerId
import app.hushh.mesh.decodeUtf8OrNull
import app.hushh.store.SealedStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The Messaging module (#35): what the screens show, built from the Mesh core's and Identity's
 * events, and what they send. Runs on the core thread with them; time comes only through [tick].
 */
class Messaging(private val mesh: MeshCore, private val identity: IdentityCore) {
    private val _state = MutableStateFlow(MessagingState())
    val state: StateFlow<MessagingState> = _state.asStateFlow()

    private var store: SealedStore? = null
    private var settings = Settings()
    private var now = 0L

    /** Every Nickname heard, so a post still shows its sender after the Peer is gone. */
    private val nicknames = mutableMapOf<PeerId, String>()

    /** Starred people, by fingerprint, with when they were starred. Local only: nothing is ever sent (FR-6). */
    private val favourites = mutableMapOf<Fingerprint, Long>()

    /** The keystore can be read: loads what Messaging stored. Without a [store], nothing is kept. */
    fun unlock(store: SealedStore?) {
        this.store = store
        val records = store?.loadAll().orEmpty()
        settings = records[SETTINGS]?.let(::decodeSettings) ?: Settings()
        for (favourite in records[FAVOURITES]?.let(::decodeFavourites).orEmpty()) favourites[Fingerprint(favourite.fingerprint)] = favourite.addedAt
        _state.update { it.copy(nearbyNoticeSeen = settings.nearbyNoticeSeen) }
        refreshPeople()
    }

    fun tick(now: Long) {
        this.now = now
        if (_state.value.nearby.firstOrNull()?.let { now - it.receivedAt > NEARBY_FOR } == true) {
            _state.update { state -> state.copy(nearby = state.nearby.filter { now - it.receivedAt <= NEARBY_FOR }) }
        }
    }

    fun onMeshEvent(event: MeshEvent) {
        when (event) {
            is MeshEvent.PeerReachable -> {
                nicknames[event.peer.id] = event.peer.nickname
                _state.update { state ->
                    state.copy(peers = (state.peers.filter { it.id != event.peer.id } + event.peer).sortedBy { it.nickname })
                }
                refreshPeople()
            }
            is MeshEvent.PeerGone -> {
                _state.update { state -> state.copy(peers = state.peers.filter { it.id != event.peerId }) }
                refreshPeople()
            }
            is MeshEvent.PeerCount -> _state.update { it.copy(peerCount = event.count) }
            is MeshEvent.Radio -> _state.update { it.copy(radioOn = event.on) }
            is MeshEvent.PacketReceived -> receive(event.packet)
            is MeshEvent.PeerAnnounced -> {}
        }
    }

    fun onIdentityEvent(event: IdentityEvent) {
        if (event is IdentityEvent.Verified) refreshPeople()
    }

    /**
     * Stars or unstars someone. Their Known Identity is kept in the store while starred, so they show,
     * away, after they leave and after a restart. Nothing is sent: hushh never sends bitchat's
     * `[FAVORITED]` markers, which would tell them.
     */
    fun setFavourite(fingerprint: Fingerprint, favourite: Boolean) {
        if (favourite == fingerprint in favourites) return
        if (favourite) favourites[fingerprint] = now else favourites.remove(fingerprint)
        identity.keep(fingerprint, favourite)
        val records = favourites.map { (fingerprint, addedAt) -> FavouriteRecord(fingerprint.hex, addedAt) }
        store?.put(FAVOURITES, json.encodeToString(ListSerializer(FavouriteRecord.serializer()), records).encodeToByteArray())
        refreshPeople()
    }

    /** Rebuilds People: everyone reachable now, then Favourites who are away. Also after a scan changed Verified. */
    fun refreshPeople() {
        val reachable = _state.value.peers.mapNotNull { peer ->
            val fingerprint = identity.fingerprintOf(peer.id) ?: return@mapNotNull null
            Person(fingerprint, peer.nickname, reachable = true, fingerprint in favourites, identity.isVerified(fingerprint))
        }
        val away = favourites.keys.filter { favourite -> reachable.none { it.fingerprint == favourite } }.map {
            Person(it, identity.lookup(it)?.nickname.orEmpty(), reachable = false, favourite = true, identity.isVerified(it))
        }.sortedBy { it.nickname }
        _state.update { it.copy(people = reachable + away) }
    }

    /** Whether other phones can find this one; the radio adapter knows, from whether it can advertise. */
    fun discoverable(can: Boolean) {
        _state.update { it.copy(discoverable = can) }
    }

    /** iPhones relay less in the background, so Nearby asks to keep the app open. Set by the iOS adapter. */
    fun keepOpenHint(show: Boolean) {
        _state.update { it.copy(keepOpenHint = show) }
    }

    /** "Got it" on the notice that Nearby is public: it never shows again. */
    fun nearbyNoticeSeen() {
        settings = settings.copy(nearbyNoticeSeen = true)
        saveSettings()
        _state.update { it.copy(nearbyNoticeSeen = true) }
    }

    /** Posts [text] to Nearby, signed through Identity, and shows it; null if empty, too long or locked. */
    fun post(text: String): Packet? {
        val nickname = identity.me?.nickname ?: return null
        if (text.isBlank() || bytesLeft(text) < 0) return null
        val packet = mesh.sendBroadcast(Packet.TYPE_MESSAGE, text.encodeToByteArray()) ?: return null
        add(NearbyPost(PeerId(packet.senderId), nickname, text, packet.timestamp, now, isMine = true))
        return packet
    }

    private fun receive(packet: Packet) {
        if (packet.type != Packet.TYPE_MESSAGE) return
        val sender = PeerId(packet.senderId)
        val nickname = nicknames[sender] ?: return
        val text = packet.payload.decodeUtf8OrNull() ?: return
        add(NearbyPost(sender, nickname, text, packet.timestamp, now, isMine = false))
    }

    /** Nearby is held in memory only and capped, so a busy crowd can't grow it without bound (FR-3). */
    private fun add(post: NearbyPost) {
        _state.update { it.copy(nearby = (it.nearby + post).takeLast(MAX_NEARBY)) }
    }

    private fun saveSettings() {
        store?.put(SETTINGS, json.encodeToString(Settings.serializer(), settings).encodeToByteArray())
    }

    private fun decodeFavourites(bytes: ByteArray): List<FavouriteRecord>? = try {
        json.decodeFromString(ListSerializer(FavouriteRecord.serializer()), bytes.decodeToString())
    } catch (e: Exception) {
        null
    }

    private fun decodeSettings(bytes: ByteArray): Settings? = try {
        json.decodeFromString(Settings.serializer(), bytes.decodeToString())
    } catch (e: Exception) {
        null
    }

    companion object {
        /**
         * Longest message, in UTF-8 bytes, in every composer: bitchat's Direct Message TLV has a
         * one-byte length. About 255 English or 85 Hindi characters.
         */
        const val MAX_MESSAGE_BYTES = 255

        /** How many more bytes [text] may grow by; negative when it is over the limit. */
        fun bytesLeft(text: String) = MAX_MESSAGE_BYTES - text.encodeToByteArray().size

        const val MAX_NEARBY = 1_000
        const val NEARBY_FOR = 6 * 60 * 60 * 1_000L
        private const val SETTINGS = "settings"
        private const val FAVOURITES = "favourites"
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/** What the screens show. */
data class MessagingState(
    val nearby: List<NearbyPost> = emptyList(),
    val peers: List<Peer> = emptyList(),
    /** People: everyone reachable now, then Favourites who are away (FR-6). */
    val people: List<Person> = emptyList(),
    val peerCount: Int = 0,
    /** Bluetooth on and allowed. */
    val radioOn: Boolean = true,
    /** Other phones can find this one. When not, it still connects out to them. */
    val discoverable: Boolean = true,
    /** Show "Keep hushh open in crowds" (iPhone only). */
    val keepOpenHint: Boolean = false,
    /** Whether "Got it" was tapped on the notice that Nearby is public; null until the store is read. */
    val nearbyNoticeSeen: Boolean? = null,
) {
    /** Nicknames two reachable people share: each gets a short tag from its fingerprint (FR-3). */
    val sharedNicknames: Set<String> = peers.groupBy { it.nickname }.filterValues { it.size > 1 }.keys
}

data class NearbyPost(
    val sender: PeerId,
    val nickname: String,
    val text: String,
    val timestamp: Long,
    val receivedAt: Long,
    val isMine: Boolean,
) {
    /** A short tag from the sender's fingerprint, whose first bytes are the Peer ID: "#3f9a". */
    val tag get() = "#" + sender.hex.take(4)
}

/** Someone in People: reachable now, a Favourite, or both. */
data class Person(
    val fingerprint: Fingerprint,
    val nickname: String,
    val reachable: Boolean,
    val favourite: Boolean,
    val verified: Boolean,
) {
    val tag get() = "#" + fingerprint.hex.take(4)
}

@Serializable
private class FavouriteRecord(val fingerprint: String, val addedAt: Long)

@Serializable
private data class Settings(val nearbyNoticeSeen: Boolean = false)
