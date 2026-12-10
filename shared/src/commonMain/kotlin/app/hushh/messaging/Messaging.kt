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
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

/**
 * The Messaging module (#35): what the screens show, built from the Mesh core's and Identity's
 * events, and what they send. Runs on the core thread with them; time comes only through [tick].
 * [newMessage] is called once for each new Direct or Group message, never for Nearby, for the
 * notification (FR-11).
 */
class Messaging(private val mesh: MeshCore, private val identity: IdentityCore, private val newMessage: () -> Unit = {}) {
    private val _state = MutableStateFlow(MessagingState())
    val state: StateFlow<MessagingState> = _state.asStateFlow()

    private var store: SealedStore? = null
    private var settings = Settings()
    private var now = 0L

    /** Every Nickname heard, so a post still shows its sender after the Peer is gone. */
    private val nicknames = mutableMapOf<PeerId, String>()

    /** Starred people, by fingerprint, with when they were starred. Local only: nothing is ever sent (FR-6). */
    private val favourites = mutableMapOf<Fingerprint, Long>()

    /** Direct Message conversations, by the other person's fingerprint. Each is one stored record. */
    private val conversations = mutableMapOf<Fingerprint, Conversation>()

    /**
     * The outbox's schedule: for each pending message, by ID, how many times it was sent while its
     * recipient was reachable and when it goes next. A stored pending message is its outbox entry,
     * so the outbox survives a restart; the schedule starts again after one.
     */
    private val attempts = mutableMapOf<String, Pair<Int, Long>>()

    /** Blocked people, by fingerprint (FR-8). */
    private val blocks = mutableSetOf<Fingerprint>()

    /** Per-sender limit on Direct Messages: tokens left and when they were counted, by fingerprint. */
    private val buckets = mutableMapOf<Fingerprint, Pair<Double, Long>>()

    /** The keystore can be read: loads what Messaging stored. Without a [store], nothing is kept. */
    fun unlock(store: SealedStore?) {
        this.store = store
        val records = store?.loadAll().orEmpty()
        settings = records[SETTINGS]?.let(::decodeSettings) ?: Settings()
        for (favourite in records[FAVOURITES]?.let(::decodeFavourites).orEmpty()) favourites[Fingerprint(favourite.fingerprint)] = favourite.addedAt
        records[BLOCKS]?.let { decode(ListSerializer(String.serializer()), it) }?.forEach { blocks += Fingerprint(it) }
        for ((name, bytes) in records) {
            if (!name.startsWith("$CONVERSATION-")) continue
            val conversation = decode(Conversation.serializer(), bytes) ?: continue
            conversations[conversation.fingerprint] = conversation
        }
        _state.update { it.copy(nearbyNoticeSeen = settings.nearbyNoticeSeen, conversations = conversations.toMap(), blocked = blocks.toSet()) }
        refreshPeople()
    }

    fun tick(now: Long) {
        this.now = now
        resend()
        if (_state.value.nearby.firstOrNull()?.let { now - it.receivedAt > NEARBY_FOR } == true) {
            _state.update { state -> state.copy(nearby = state.nearby.filter { now - it.receivedAt <= NEARBY_FOR }) }
        }
    }

    fun onMeshEvent(event: MeshEvent) {
        when (event) {
            is MeshEvent.PeerReachable -> {
                nicknames[event.peer.id] = event.peer.nickname
                identity.fingerprintOf(event.peer.id)?.let { reachable ->
                    // Back in range: pending messages go now, with the schedule started again.
                    pending(reachable).forEach { attempts.remove(it.id) }
                }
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
            is MeshEvent.PacketReceived -> if (event.packet.type == Packet.TYPE_NOISE_ENCRYPTED) {
                identity.decrypt(event.packet)?.let { receiveDirect(it.from, it.plaintext) }
            } else {
                receive(event.packet)
            }
            is MeshEvent.PeerAnnounced -> {}
        }
    }

    fun onIdentityEvent(event: IdentityEvent) {
        when (event) {
            is IdentityEvent.Verified -> refreshPeople()
            // Messages that waited for the handshake go now.
            is IdentityEvent.SessionReady -> pending(event.fingerprint).forEach { attempt(event.fingerprint, it) }
            else -> {}
        }
    }

    /**
     * Stores a Direct Message to [to] as pending, in the outbox, and sends it at once if they are
     * reachable; null if empty, too long, locked or the outbox is full. A message that couldn't be
     * stored is shown as not sent and never handed to the Mesh.
     */
    fun sendDirect(to: Fingerprint, text: String): DirectMessage? {
        if (identity.me == null || text.isBlank() || bytesLeft(text) < 0 || outboxFull(to)) return null
        val message = DirectMessage(Uuid.random().toString().uppercase(), outgoing = true, text, now, Status.Pending)
        if (!save(to) { it + message }) {
            val notSent = message.copy(status = Status.NotSent)
            val old = conversations[to] ?: Conversation(to.hex, person(to).nickname, emptyList())
            conversations[to] = old.copy(messages = old.messages + notSent)
            _state.update { it.copy(conversations = conversations.toMap()) }
            return notSent
        }
        if (reachable(to)) attempt(to, message)
        return message
    }

    /** "Too many unsent messages": 100 waiting for [to], or 1,000 in all. */
    fun outboxFull(to: Fingerprint): Boolean =
        pending(to).size >= MAX_UNSENT_PER_RECIPIENT || conversations.keys.sumOf { pending(it).size } >= MAX_UNSENT

    private fun pending(to: Fingerprint) = conversations[to]?.messages?.filter { it.outgoing && it.status == Status.Pending }.orEmpty()

    private fun reachable(fingerprint: Fingerprint) = _state.value.peers.any { it.id == fingerprint.peerId }

    /** The only retry loop in the app: while a recipient is reachable, resends after 5, 10 and 20 s, then every 30 s. */
    private fun resend() {
        for (to in conversations.keys.filter(::reachable)) {
            for (message in pending(to)) {
                val next = attempts[message.id]
                if (next == null || now >= next.second) attempt(to, message)
            }
        }
    }

    private fun attempt(to: Fingerprint, message: DirectMessage) {
        sendDirect(to, message)
        val made = (attempts[message.id]?.first ?: 0) + 1
        attempts[message.id] = made to now + RESEND_AFTER[minOf(made, RESEND_AFTER.size) - 1]
    }

    /**
     * Sends read receipts for [with]'s messages not yet marked read. The Thread screen calls it when
     * the messages are on screen with the app in the foreground. Best effort: sent once, never retried.
     */
    fun markRead(with: Fingerprint) {
        val unread = conversations[with]?.messages?.filter { !it.outgoing && it.status != Status.Read }.orEmpty()
        if (unread.isEmpty()) return
        for (message in unread) sendPayload(with, DirectPayload.receipt(DirectPayload.READ, message.id))
        val ids = unread.map { it.id }.toSet()
        save(with) { messages -> messages.map { if (it.id in ids) it.copy(status = Status.Read) else it } }
    }

    private fun sendDirect(to: Fingerprint, message: DirectMessage) {
        DirectPayload.message(message.id, message.text)?.let { sendPayload(to, it) }
    }

    /** Encrypts and sends a payload; with no session, Identity starts a handshake and the payload is not sent. */
    private fun sendPayload(to: Fingerprint, payload: ByteArray) {
        identity.encrypt(to, payload)?.let { mesh.sendToPeer(to.peerId, Packet.TYPE_NOISE_ENCRYPTED, it) }
    }

    /**
     * A Direct Message or receipt from [from]. A message is stored once, by its ID, and every copy
     * is answered with a delivered receipt, so a lost receipt is repaired by the sender's next resend.
     */
    private fun receiveDirect(from: Fingerprint, plaintext: ByteArray) {
        if (from in blocks) return
        val body = plaintext.copyOfRange(1, plaintext.size)
        when (plaintext[0].toInt()) {
            DirectPayload.PRIVATE_MESSAGE -> {
                // Extras from a flooding sender are dropped without a receipt; an honest sender's outbox resends them.
                if (!allowed(from)) return
                val (id, text) = DirectPayload.parseMessage(body) ?: return
                val known = conversations[from]?.messages?.any { it.id == id } == true
                if (!known) {
                    if (!save(from) { it + DirectMessage(id, outgoing = false, text, now, Status.Delivered) }) return
                    newMessage()
                }
                sendPayload(from, DirectPayload.receipt(DirectPayload.DELIVERED, id))
            }
            DirectPayload.DELIVERED, DirectPayload.READ -> {
                val id = body.decodeUtf8OrNull() ?: return
                val status = if (plaintext[0].toInt() == DirectPayload.READ) Status.Read else Status.Delivered
                val message = conversations[from]?.messages?.find { it.id == id && it.outgoing } ?: return
                // Read is never undone by a late delivered receipt.
                if (message.status >= status) return
                save(from) { messages -> messages.map { if (it.id == id) it.copy(status = status) else it } }
                attempts.remove(id)
            }
        }
    }

    /** At most 20 Direct Messages in a burst and 1 a second sustained from one fingerprint. */
    private fun allowed(from: Fingerprint): Boolean {
        val (tokens, at) = buckets[from] ?: (BURST.toDouble() to now)
        val available = minOf(BURST.toDouble(), tokens + (now - at) / 1_000.0)
        if (available < 1) {
            buckets[from] = available to now
            return false
        }
        buckets[from] = available - 1 to now
        return true
    }

    /**
     * Changes [with]'s conversation and stores it; false if it couldn't be stored. The other
     * person's Known Identity is kept with it, so the conversation can continue after a restart.
     */
    private fun save(with: Fingerprint, change: (List<DirectMessage>) -> List<DirectMessage>): Boolean {
        val old = conversations[with]
        val nickname = identity.lookup(with)?.nickname ?: old?.nickname.orEmpty()
        val conversation = Conversation(with.hex, nickname, change(old?.messages.orEmpty()))
        try {
            store?.put(store!!.recordName(CONVERSATION, with.hex.encodeToByteArray()), json.encodeToString(Conversation.serializer(), conversation).encodeToByteArray())
        } catch (e: Exception) {
            return false
        }
        conversations[with] = conversation
        if (old == null) keepIdentity(with)
        _state.update { it.copy(conversations = conversations.toMap()) }
        return true
    }

    /**
     * Stars or unstars someone. Their Known Identity is kept in the store while starred, so they show,
     * away, after they leave and after a restart. Nothing is sent: hushh never sends bitchat's
     * `[FAVORITED]` markers, which would tell them.
     */
    fun setFavourite(fingerprint: Fingerprint, favourite: Boolean) {
        if (favourite == fingerprint in favourites) return
        if (favourite) favourites[fingerprint] = now else favourites.remove(fingerprint)
        keepIdentity(fingerprint)
        val records = favourites.map { (fingerprint, addedAt) -> FavouriteRecord(fingerprint.hex, addedAt) }
        store?.put(FAVOURITES, json.encodeToString(ListSerializer(FavouriteRecord.serializer()), records).encodeToByteArray())
        refreshPeople()
    }

    /**
     * Blocks or unblocks someone. Their Direct Messages are then dropped before storing, with no
     * delivered receipt; their Group invites too, through Identity; their Nearby posts are hidden
     * when shown. The Mesh still relays their packets.
     */
    fun setBlocked(fingerprint: Fingerprint, blocked: Boolean) {
        if (blocked == fingerprint in blocks) return
        if (blocked) blocks += fingerprint else blocks -= fingerprint
        keepIdentity(fingerprint)
        store?.put(BLOCKS, json.encodeToString(ListSerializer(String.serializer()), blocks.map { it.hex }).encodeToByteArray())
        _state.update { it.copy(blocked = blocks.toSet()) }
    }

    /** A Favourite, a blocked person or one with a conversation is kept in the store; anyone else only in memory. */
    private fun keepIdentity(fingerprint: Fingerprint) =
        identity.keep(fingerprint, fingerprint in favourites || fingerprint in blocks || fingerprint in conversations)

    /** The check Identity uses to drop Group invites. */
    fun isBlocked(fingerprint: Fingerprint) = fingerprint in blocks

    /** Rebuilds People: everyone reachable now, then Favourites who are away. Also after a scan changed Verified. */
    fun refreshPeople() {
        val reachable = _state.value.peers.mapNotNull { identity.fingerprintOf(it.id)?.let(::person) }
        val away = favourites.keys.filter { favourite -> reachable.none { it.fingerprint == favourite } }.map(::person).sortedBy { it.nickname }
        _state.update { it.copy(people = reachable + away) }
    }

    /** Someone as People and the Thread screen show them, reachable or not. */
    fun person(fingerprint: Fingerprint): Person {
        val peer = _state.value.peers.find { it.id == fingerprint.peerId }
        val nickname = peer?.nickname ?: identity.lookup(fingerprint)?.nickname ?: conversations[fingerprint]?.nickname.orEmpty()
        return Person(fingerprint, nickname, reachable = peer != null, fingerprint in favourites, identity.isVerified(fingerprint))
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
        add(NearbyPost(PeerId(packet.senderId), null, nickname, text, packet.timestamp, now, isMine = true))
        return packet
    }

    private fun receive(packet: Packet) {
        if (packet.type != Packet.TYPE_MESSAGE) return
        val sender = PeerId(packet.senderId)
        val nickname = nicknames[sender] ?: return
        val text = packet.payload.decodeUtf8OrNull() ?: return
        add(NearbyPost(sender, identity.fingerprintOf(sender), nickname, text, packet.timestamp, now, isMine = false))
    }

    /** Nearby is held in memory only and capped, so a busy crowd can't grow it without bound (FR-3). */
    private fun add(post: NearbyPost) {
        _state.update { it.copy(nearby = (it.nearby + post).takeLast(MAX_NEARBY)) }
    }

    private fun saveSettings() {
        store?.put(SETTINGS, json.encodeToString(Settings.serializer(), settings).encodeToByteArray())
    }

    private fun decodeFavourites(bytes: ByteArray) = decode(ListSerializer(FavouriteRecord.serializer()), bytes)

    private fun decodeSettings(bytes: ByteArray) = decode(Settings.serializer(), bytes)

    private fun <T> decode(serializer: KSerializer<T>, bytes: ByteArray): T? = try {
        json.decodeFromString(serializer, bytes.decodeToString())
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
        private const val CONVERSATION = "conversation"
        private const val BLOCKS = "blocks"
        const val MAX_UNSENT_PER_RECIPIENT = 100
        const val MAX_UNSENT = 1_000
        private val RESEND_AFTER = listOf(5_000L, 10_000L, 20_000L, 30_000L)
        private const val BURST = 20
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
    val conversations: Map<Fingerprint, Conversation> = emptyMap(),
    val blocked: Set<Fingerprint> = emptySet(),
) {
    /** Nearby without blocked people's posts. They are kept, so unblocking shows them again. */
    val visibleNearby: List<NearbyPost> get() = if (blocked.isEmpty()) nearby else nearby.filter { it.fingerprint !in blocked }

    /** Nicknames two reachable people share: each gets a short tag from its fingerprint (FR-3). */
    val sharedNicknames: Set<String> = peers.groupBy { it.nickname }.filterValues { it.size > 1 }.keys
}

data class NearbyPost(
    val sender: PeerId,
    /** The sender's fingerprint, from their announce; null for this phone's own posts. */
    val fingerprint: Fingerprint?,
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

/** A Direct Message conversation, stored as one sealed record. */
@Serializable
data class Conversation(private val with: String, val nickname: String, val messages: List<DirectMessage>) {
    val fingerprint get() = Fingerprint(with)
}

/**
 * A Direct Message. Its ID is bitchat's UUID string. Outgoing: pending, then delivered, then read.
 * Incoming: delivered until its read receipt was sent.
 */
@Serializable
data class DirectMessage(val id: String, val outgoing: Boolean, val text: String, val sentAt: Long, val status: Status)

enum class Status {
    Pending,
    Delivered,
    Read,

    /** It couldn't be stored, so it was never sent. Shown until the app restarts. */
    NotSent,
}

@Serializable
private class FavouriteRecord(val fingerprint: String, val addedAt: Long)

@Serializable
private data class Settings(val nearbyNoticeSeen: Boolean = false)
