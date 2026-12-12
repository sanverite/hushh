package app.neel.messaging

import app.neel.identity.Fingerprint
import app.neel.identity.Group
import app.neel.identity.GroupInvite
import app.neel.identity.IdentityCore
import app.neel.identity.IdentityEvent
import app.neel.mesh.MeshCore
import app.neel.mesh.MeshEvent
import app.neel.mesh.Packet
import app.neel.mesh.Peer
import app.neel.mesh.PeerId
import app.neel.mesh.decodeUtf8OrNull
import app.neel.mesh.toHex
import app.neel.store.SealedStore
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
 * [newMessage] is called once for each new Direct or Group message and each new Group invite, never
 * for Nearby, with the chat it is in, for the notification and the in-app banner (FR-11);
 * [messagesExpired] when received messages were auto-deleted, to clear it.
 */
class Messaging(
    private val mesh: MeshCore,
    private val identity: IdentityCore,
    private val newMessage: (Chat) -> Unit = {},
    private val messagesExpired: () -> Unit = {},
) {
    private val _state = MutableStateFlow(MessagingState())
    val state: StateFlow<MessagingState> = _state.asStateFlow()

    private var store: SealedStore? = null
    private var settings = Settings()
    private var now = 0L

    /** When auto-delete last swept; null until the first tick, which sweeps at launch. */
    private var sweptAt: Long? = null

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

    /** Group conversations, by group ID in hex. Each is one stored record. */
    private val groupChats = mutableMapOf<String, GroupChat>()

    /**
     * Invites and key updates still to reach a member (FR-14): sent again on Peer reachable and
     * session ready, until a newer state replaces them or the member sends at that epoch. Stored.
     */
    private val deliveries = mutableListOf<GroupDelivery>()

    /**
     * Invites declined since launch, by group ID in hex. The creator's outbox sends one again until the
     * member sends at its epoch, which a decliner never does, so it would otherwise notify each time.
     */
    private val declined = mutableSetOf<String>()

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
            if (name.startsWith("$CONVERSATION-")) decode(Conversation.serializer(), bytes)?.let { conversations[it.fingerprint] = it }
            if (name.startsWith("$GROUP_CHAT-")) decode(GroupChat.serializer(), bytes)?.let { groupChats[it.id] = it }
        }
        records[GROUP_OUTBOX]?.let { decode(ListSerializer(GroupDelivery.serializer()), it) }?.let { deliveries += it }
        refreshGroups()
        _state.update {
            it.withSettings(settings).copy(conversations = conversations.toMap(), blocked = blocks.toSet())
        }
        refreshPeople()
    }

    fun tick(now: Long) {
        this.now = now
        if (sweptAt.let { it == null || now - it >= SWEEP_EVERY }) sweep()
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
                    pending(reachable).forEach {
                        attempts.remove(it.id)
                        attempt(reachable, it)
                    }
                    deliver(reachable)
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
            is MeshEvent.Connection -> _state.update { it.copy(connectedPhones = event.phones, catchingUp = event.catchingUp) }
            is MeshEvent.PacketReceived -> when (event.packet.type) {
                Packet.TYPE_NOISE_ENCRYPTED -> identity.decrypt(event.packet)?.let { receiveDirect(it.from, it.plaintext) }
                Packet.TYPE_GROUP_MESSAGE -> receiveGroup(event.packet)
                else -> receive(event.packet)
            }
            // Also a Peer who left, whose announce came with their caught-up posts (#84).
            is MeshEvent.PeerAnnounced -> nicknames[event.peerId] = event.nickname
        }
    }

    fun onIdentityEvent(event: IdentityEvent) {
        when (event) {
            is IdentityEvent.Verified -> refreshPeople()
            is IdentityEvent.Opened -> receiveDirect(event.message.from, event.message.plaintext)
            // Messages, invites and key updates that waited for the handshake go now.
            is IdentityEvent.SessionReady -> {
                pending(event.fingerprint).forEach { attempt(event.fingerprint, it) }
                deliver(event.fingerprint)
            }
            // An invite already waiting, sent again by the creator's outbox, notifies once.
            is IdentityEvent.GroupInvitePending -> {
                val id = event.groupId.toHex()
                val waiting = _state.value.invites.any { it.groupId.toHex() == id }
                refreshGroups()
                if (!waiting && id !in declined) newMessage(Chat.Invite(id))
            }
            is IdentityEvent.GroupStateChanged -> refreshGroups()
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

    /**
     * Creates a Group of this phone and [members] (2 to 63 people this phone knows) and invites
     * them, through the outbox. Returns the group ID, or null.
     */
    fun createGroup(name: String, members: List<Fingerprint>): ByteArray? {
        val id = identity.createGroup(name, members) ?: return null
        queueDeliveries(id, invited = members.toSet())
        refreshGroups()
        return id
    }

    fun joinGroup(groupId: ByteArray) {
        identity.joinGroup(groupId)
        refreshGroups()
    }

    /** Declines an invite: nothing is sent. */
    fun declineGroup(groupId: ByteArray) {
        declined += groupId.toHex()
        identity.declineGroup(groupId)
        refreshGroups()
    }

    /** Leaves a Group, as any member may: it and its messages are forgotten, and nothing is sent. */
    fun leaveGroup(groupId: ByteArray) {
        identity.leaveGroup(groupId)
        forgetGroup(groupId.toHex())
    }

    /** The creator adds someone: an invite to them and a key update to the rest, through the outbox. */
    fun addMember(groupId: ByteArray, member: Fingerprint): Boolean {
        if (!identity.addMember(groupId, member)) return false
        queueDeliveries(groupId, invited = setOf(member))
        refreshGroups()
        return true
    }

    /** The creator removes someone: a new key for the rest, through the outbox. They see nothing new. */
    fun removeMember(groupId: ByteArray, member: Fingerprint): Boolean {
        if (!identity.removeMember(groupId, member)) return false
        queueDeliveries(groupId, invited = emptySet())
        refreshGroups()
        return true
    }

    /** Sends a Group message, broadcast and sealed with the Group's key; it shows as sent ✓. Null if not a member or not valid. */
    fun sendGroup(groupId: ByteArray, text: String): GroupMessage? {
        val me = identity.me ?: return null
        if (text.isBlank() || bytesLeft(text) < 0) return null
        val sealed = identity.sealGroupMessage(groupId, text) ?: return null
        mesh.sendBroadcast(Packet.TYPE_GROUP_MESSAGE, sealed) ?: return null
        val message = GroupMessage(Uuid.random().toString(), null, me.nickname, text, now)
        saveGroupChat(groupId.toHex(), unread = false) { it + message }
        return message
    }

    /** The Group thread is on screen: its unread dot goes. */
    fun groupSeen(groupId: ByteArray) {
        val id = groupId.toHex()
        if (groupChats[id]?.unread == true) saveGroupChat(id, unread = false) { it }
    }

    /**
     * A Group message for a Group this phone is in, opened through Identity. Stored once by its ID;
     * messages older than 6 h are dropped (FR-14). A member who sends at the current epoch has the
     * key, so their invite or key update needn't go again.
     */
    private fun receiveGroup(packet: Packet) {
        val opened = identity.openGroupMessage(packet) ?: return
        val id = opened.groupId.toHex()
        if (deliveries.removeAll { it.group == id && it.member == opened.from.hex }) saveDeliveries()
        if (now - opened.timestamp > GROUP_MESSAGES_FOR) return
        if (groupChats[id]?.messages?.any { it.id == opened.messageId } == true) return
        // Received time, as for Direct Messages, so auto-delete doesn't depend on the sender's clock.
        val message = GroupMessage(opened.messageId, opened.from.hex, opened.nickname, opened.text, now)
        if (saveGroupChat(id, unread = true) { it + message }) newMessage(Chat.Group(id))
    }

    /** Outbox entries for a Group's current state to every other member: an invite to the [invited], a key update to the rest. */
    private fun queueDeliveries(groupId: ByteArray, invited: Set<Fingerprint>) {
        val group = identity.groups().find { it.id.contentEquals(groupId) } ?: return
        val id = groupId.toHex()
        val mine = identity.me?.let { Fingerprint.of(it.identity.noisePublicKey) }
        // A newer state replaces older entries, and someone removed gets none.
        deliveries.removeAll { it.group == id }
        for (member in group.members.map { it.fingerprint }.filter { it != mine }) {
            deliveries += GroupDelivery(id, member.hex, group.epoch, invite = member in invited, queuedAt = now)
        }
        saveDeliveries()
    }

    /** Sends [to] what the Group outbox holds for them; entries for an older epoch are dropped. */
    private fun deliver(to: Fingerprint) {
        val stale = mutableListOf<GroupDelivery>()
        for (delivery in deliveries.filter { it.member == to.hex }) {
            val group = identity.groups().find { it.id.toHex() == delivery.group }
            if (group == null || group.epoch != delivery.epoch) {
                stale += delivery
                continue
            }
            identity.groupStatePayload(group.id, delivery.invite)?.let { sendPayload(to, it) }
        }
        if (deliveries.removeAll(stale)) saveDeliveries()
    }

    /** Stores one record of [kind] for [id]; it throws if the write fails. */
    private fun putRecord(kind: String, id: String, text: String) {
        store?.let { it.put(it.recordName(kind, id.encodeToByteArray()), text.encodeToByteArray()) }
    }

    private fun saveDeliveries() {
        store?.put(GROUP_OUTBOX, json.encodeToString(ListSerializer(GroupDelivery.serializer()), deliveries).encodeToByteArray())
    }

    private fun saveGroupChat(id: String, unread: Boolean, change: (List<GroupMessage>) -> List<GroupMessage>): Boolean {
        val chat = GroupChat(id, change(groupChats[id]?.messages.orEmpty()), unread)
        try {
            putRecord(GROUP_CHAT, id, json.encodeToString(GroupChat.serializer(), chat))
        } catch (e: Exception) {
            return false
        }
        groupChats[id] = chat
        refreshGroups()
        return true
    }

    private fun forgetGroup(id: String) {
        if (groupChats.remove(id) != null) store?.let { it.delete(it.recordName(GROUP_CHAT, id.encodeToByteArray())) }
        if (deliveries.removeAll { it.group == id }) saveDeliveries()
        refreshGroups()
    }

    /** The Groups and invites as Identity has them, with each Group's messages. */
    private fun refreshGroups() {
        val groups = identity.groups()
        // A Group this phone was removed from is forgotten, with its messages.
        for (id in groupChats.keys.toList()) if (groups.none { it.id.toHex() == id }) forgetGroup(id)
        _state.update { it.copy(groups = groups, invites = identity.pendingInvites(), groupChats = groupChats.toMap()) }
    }

    /** "Too many unsent messages": 100 waiting for [to], or 1,000 in all. */
    fun outboxFull(to: Fingerprint): Boolean =
        pending(to).size >= MAX_UNSENT_PER_RECIPIENT || conversations.keys.sumOf { pending(it).size } >= MAX_UNSENT

    /** Messages to [to] still to send; one past its auto-delete time never goes, even between sweeps. */
    private fun pending(to: Fingerprint) = conversations[to]?.messages
        ?.filter { it.outgoing && it.status == Status.Pending && now - it.sentAt < settings.autoDelete.millis }.orEmpty()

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
                // bitchat's "[FAVORITED]:<npub>" and "[UNFAVORITED]:<npub>" markers are consumed, never shown.
                val marker = text.startsWith("[FAVORITED]") || text.startsWith("[UNFAVORITED]")
                if (!known && !marker) {
                    if (!save(from) { it + DirectMessage(id, outgoing = false, text, now, Status.Delivered) }) return
                    newMessage(Chat.Direct(from))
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
            putRecord(CONVERSATION, with.hex, json.encodeToString(Conversation.serializer(), conversation))
        } catch (e: Exception) {
            return false
        }
        conversations[with] = conversation
        _state.update { it.copy(conversations = conversations.toMap()) }
        if (old == null) {
            keepIdentity(with)
            refreshPeople()
        }
        return true
    }

    /**
     * Stars or unstars someone. Their Known Identity is kept in the store while starred, so they show,
     * away, after they leave and after a restart. Nothing is sent: Neel never sends bitchat's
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
        refreshPeople()
    }

    /** A Favourite, a blocked person or one with a conversation is kept in the store; anyone else only in memory. */
    private fun keepIdentity(fingerprint: Fingerprint) =
        identity.keep(fingerprint, fingerprint in favourites || fingerprint in blocks || fingerprint in conversations)

    /** The check Identity uses to drop Group invites. */
    fun isBlocked(fingerprint: Fingerprint) = fingerprint in blocks

    /**
     * Rebuilds People: everyone reachable now, then, away, Favourites and anyone not blocked with a
     * Direct Message conversation, so every conversation has a row to open it (#103). Also after a scan
     * changed Verified.
     */
    fun refreshPeople() {
        val reachable = _state.value.peers.mapNotNull { identity.fingerprintOf(it.id)?.let(::person) }
        val away = (favourites.keys + (conversations.keys - blocks)).filter { kept -> reachable.none { it.fingerprint == kept } }.map(::person).sortedBy { it.nickname }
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

    /** Settings → Keep relaying in background (Android, FR-13), or Stop in its notification. */
    fun setBackgroundRelay(on: Boolean) = changeSettings(settings.copy(backgroundRelay = on))

    /** Settings → Appearance; the UI switches at once. */
    fun setAppearance(appearance: Appearance) = changeSettings(settings.copy(appearance = appearance))

    /** Settings → Language; the UI switches at once. */
    fun setLanguage(language: Language) = changeSettings(settings.copy(language = language))

    /**
     * How long messages are kept (FR-9). Each message's expiry is its sent or received time plus the
     * period, so a change applies to every stored message, at once.
     */
    fun setAutoDelete(period: AutoDelete) {
        changeSettings(settings.copy(autoDelete = period))
        sweep()
    }

    /**
     * Drops expired messages, unsent ones included, so they are never sent, and expired Group
     * outbox entries, and rewrites the records they were in. At launch and every 60 s.
     */
    private fun sweep() {
        sweptAt = now
        val keepFrom = now - settings.autoDelete.millis
        var expiredIncoming = false
        for ((with, conversation) in conversations.toList()) {
            val (expired, kept) = conversation.messages.partition { it.sentAt <= keepFrom }
            if (expired.isEmpty()) continue
            expired.forEach { attempts.remove(it.id) }
            expiredIncoming = expiredIncoming || expired.any { !it.outgoing }
            if (kept.isEmpty()) {
                conversations.remove(with)
                store?.let { it.delete(it.recordName(CONVERSATION, with.hex.encodeToByteArray())) }
                keepIdentity(with)
                refreshPeople()
            } else {
                save(with) { kept }
            }
        }
        for ((id, chat) in groupChats.toList()) {
            val (expired, kept) = chat.messages.partition { it.sentAt <= keepFrom }
            if (expired.isEmpty()) continue
            expiredIncoming = expiredIncoming || expired.any { it.from != null }
            saveGroupChat(id, unread = chat.unread && kept.any { it.from != null }) { kept }
        }
        if (deliveries.removeAll { it.queuedAt <= keepFrom }) saveDeliveries()
        _state.update { it.copy(conversations = conversations.toMap()) }
        if (expiredIncoming) messagesExpired()
    }

    /** Start on the first-launch screen: it doesn't show again until a Panic Wipe. */
    fun start() = changeSettings(settings.copy(started = true))

    /** "Got it" on the notice that Nearby is public: it never shows again. */
    fun nearbyNoticeSeen() = changeSettings(settings.copy(nearbyNoticeSeen = true))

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
        val text = packet.payload.decodeUtf8OrNull() ?: return
        // Our own post, caught up after a restart: shown as ours, under the Nickname we have now.
        val me = identity.me
        if (me != null && PeerId.of(me.identity.noisePublicKey) == sender) {
            return add(NearbyPost(sender, null, me.nickname, text, packet.timestamp, now, isMine = true))
        }
        val nickname = nicknames[sender] ?: return
        add(NearbyPost(sender, identity.fingerprintOf(sender), nickname, text, packet.timestamp, now, isMine = false))
    }

    /**
     * Nearby is held in memory only and capped, so a busy crowd can't grow it without bound (FR-3).
     * In the order posts were written, so one caught up late still lands where it belongs.
     */
    private fun add(post: NearbyPost) {
        _state.update { it.copy(nearby = (it.nearby + post).sortedBy { p -> p.timestamp }.takeLast(MAX_NEARBY)) }
    }

    /** Keeps [new] settings, stored and shown. */
    private fun changeSettings(new: Settings) {
        settings = new
        saveSettings()
        _state.update { it.withSettings(new) }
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
        private const val GROUP_CHAT = "group-chat"
        private const val GROUP_OUTBOX = "group-outbox"
        const val GROUP_MESSAGES_FOR = 6 * 60 * 60 * 1_000L
        private const val SWEEP_EVERY = 60_000L
        const val MAX_UNSENT_PER_RECIPIENT = 100
        const val MAX_UNSENT = 1_000
        private val RESEND_AFTER = listOf(5_000L, 10_000L, 20_000L, 30_000L)
        private const val BURST = 20
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/** The short tag shown after a shared Nickname: the first 4 hex digits of the fingerprint (the Peer ID's start), "#3f9a". */
private fun tagOf(hex: String) = "#" + hex.take(4)

/** What the screens show. */
data class MessagingState(
    val nearby: List<NearbyPost> = emptyList(),
    val peers: List<Peer> = emptyList(),
    /** People: everyone reachable now, then, away, Favourites and anyone with a conversation (FR-6). */
    val people: List<Person> = emptyList(),
    val peerCount: Int = 0,
    /** Bluetooth on and allowed. */
    val radioOn: Boolean = true,
    /** Phones connected directly, and whether Nearby is still catching up from one that just connected. */
    val connectedPhones: Int = 0,
    val catchingUp: Boolean = false,
    /** Other phones can find this one. When not, it still connects out to them. */
    val discoverable: Boolean = true,
    /** Show "Keep Neel open in crowds" (iPhone only). */
    val keepOpenHint: Boolean = false,
    /** Whether first launch is done; null until the store is unlocked. */
    val started: Boolean? = null,
    /** Whether "Got it" was tapped on the notice that Nearby is public; null until the store is read. */
    val nearbyNoticeSeen: Boolean? = null,
    val autoDelete: AutoDelete = AutoDelete.Day,
    val language: Language = Language.System,
    val backgroundRelay: Boolean = true,
    val appearance: Appearance = Appearance.Dark,
    val conversations: Map<Fingerprint, Conversation> = emptyMap(),
    val blocked: Set<Fingerprint> = emptySet(),
    /** The Groups this phone is in, and invites waiting for Join or Decline. */
    val groups: List<Group> = emptyList(),
    val invites: List<GroupInvite> = emptyList(),
    /** Each Group's messages, by group ID in hex. */
    val groupChats: Map<String, GroupChat> = emptyMap(),
) {
    /** Nearby without blocked people's posts. They are kept, so unblocking shows them again. */
    val visibleNearby: List<NearbyPost> get() = if (blocked.isEmpty()) nearby else nearby.filter { it.fingerprint !in blocked }

    /** Nicknames two reachable people share: each gets a short tag from its fingerprint (FR-3). */
    val sharedNicknames: Set<String> = peers.groupBy { it.nickname }.filterValues { it.size > 1 }.keys

    /**
     * People in People with a received Direct Message not yet shown: its read receipt is sent when it
     * is. Someone without a row (away, not a Favourite) isn't counted, so the dot can always be cleared.
     */
    val unreadDirect: Set<Fingerprint> = people.map { it.fingerprint }
        .filter { person -> conversations[person]?.messages?.any { !it.outgoing && it.status != Status.Read } == true }.toSet()

    /** People's tab dot: an unread Direct or Group message, or an invite waiting. */
    val anyUnread: Boolean = unreadDirect.isNotEmpty() || invites.isNotEmpty() || groupChats.values.any { it.unread }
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
    val tag get() = tagOf(sender.hex)
}

/** Someone in People: reachable now, a Favourite, or both. */
data class Person(
    val fingerprint: Fingerprint,
    val nickname: String,
    val reachable: Boolean,
    val favourite: Boolean,
    val verified: Boolean,
) {
    val tag get() = tagOf(fingerprint.hex)
}

/** Where a new message arrived: a Direct Message thread, a Group, or an invite to one; Groups by group ID in hex. */
sealed interface Chat {
    data class Direct(val with: Fingerprint) : Chat

    data class Group(val id: String) : Chat

    data class Invite(val id: String) : Chat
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

/** A Group's messages, stored as one sealed record, and whether any arrived since it was last on screen. */
@Serializable
data class GroupChat(val id: String, val messages: List<GroupMessage>, val unread: Boolean)

/** A Group message. [from] is the sender's fingerprint in hex, null for this phone's own (shown as sent ✓). */
@Serializable
data class GroupMessage(val id: String, val from: String?, val nickname: String, val text: String, val sentAt: Long) {
    val tag get() = from?.let(::tagOf)
}

/** An invite or key update, at [epoch], still to reach [member] of [group] (hex); it expires with auto-delete from [queuedAt]. */
@Serializable
private data class GroupDelivery(val group: String, val member: String, val epoch: Long, val invite: Boolean, val queuedAt: Long)

/** How long messages are kept: 24 h unless changed in Settings (FR-9). */
enum class AutoDelete(val millis: Long) {
    Hour(60 * 60 * 1_000L),
    Day(24 * 60 * 60 * 1_000L),
    Week(7 * 24 * 60 * 60 * 1_000L),
}

@Serializable
private class FavouriteRecord(val fingerprint: String, val addedAt: Long)

@Serializable
private data class Settings(
    val started: Boolean = false,
    val nearbyNoticeSeen: Boolean = false,
    val autoDelete: AutoDelete = AutoDelete.Day,
    val language: Language = Language.System,
    val backgroundRelay: Boolean = true,
    val appearance: Appearance = Appearance.Dark,
)

/** The state showing [settings]. */
private fun MessagingState.withSettings(settings: Settings) = copy(
    started = settings.started,
    nearbyNoticeSeen = settings.nearbyNoticeSeen,
    autoDelete = settings.autoDelete,
    language = settings.language,
    backgroundRelay = settings.backgroundRelay,
    appearance = settings.appearance,
)

/** Light or dark: dark unless changed (design/BRIEF.md), or the phone's. */
enum class Appearance { System, Light, Dark }

/** The UI's language (FR-12): the phone's, or English or Hindi whatever the phone uses. */
enum class Language(val code: String?) { System(null), English("en"), Hindi("hi") }
