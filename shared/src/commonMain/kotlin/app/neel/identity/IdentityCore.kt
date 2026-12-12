package app.neel.identity

import app.neel.mesh.LocalPeer
import app.neel.mesh.MeshEvent
import app.neel.mesh.Packet
import app.neel.mesh.PeerId
import app.neel.mesh.toHex
import app.neel.store.SealedStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The Identity module (ADR-0005): the only owner of keys and the only code that signs. Runs on the
 * core thread. It is locked until [unlock] hands it the saved Identity, which happens once the
 * keystore can be read; while locked it has no keys, so the Mesh sends nothing of its own.
 *
 * It knows every Identity heard since launch and the ones Messaging keeps; only kept ones are
 * stored. A known Identity's signing key is pinned: an announce with another one is rejected.
 *
 * Noise sessions (FR-4) are memory only, started lazily, one handshake in flight per Peer. It sends
 * handshake messages through [send] (the Mesh's send to Peer) and reports [IdentityEvent]s. It never
 * holds plaintext waiting for a session: Messaging's outbox resends after session ready. Time
 * arrives only through [tick].
 *
 * QR verification (FR-7) runs as bitchat: a scanned code starts a challenge over Noise, and the
 * person is Verified only on a response signed by the code's key. It always answers challenges.
 *
 * Groups (FR-14, ADR-0008) follow bitchat's Private Groups: admin-signed state sent as invites over
 * Noise, joined only with the user's consent, and messages sealed with the Group key. Each Group is
 * one record in the store.
 */
class IdentityCore(
    private val send: (to: PeerId, type: Int, payload: ByteArray) -> Unit = { _, _, _ -> },
    private val events: (IdentityEvent) -> Unit = {},
    /** Messaging's "blocked?" check: Group invites from these are dropped silently. */
    private val blocked: (Fingerprint) -> Boolean = { false },
) {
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

    /** A new Nickname, sent in the next announce. Saving it is the caller's. */
    fun rename(nickname: String) {
        val me = me ?: return
        this.me = Me(me.identity, nickname)
        self = LocalPeer(nickname, me.identity.noisePublicKey, me.identity.signingPublicKey)
    }

    /** Unlocks with this phone's saved Identity, and loads the kept Known Identities from [store]. */
    fun unlock(me: Me, store: SealedStore? = null) {
        this.me = me
        self = LocalPeer(me.nickname, me.identity.noisePublicKey, me.identity.signingPublicKey)
        this.store = store
        val records = store?.loadAll().orEmpty()
        for ((name, bytes) in records) if (name.startsWith("$GROUP-")) decodeGroup(bytes)?.let { groups[it.id.toHex()] = it }
        for (invite in records[INVITES]?.let(::decodeInvites).orEmpty()) invites[invite.groupId.toHex()] = invite
        for (record in records[PEOPLE]?.let(::decodePeople).orEmpty()) {
            val identity = KnownIdentity(record.noisePublicKey, record.signingPublicKey, record.nickname, record.verified)
            known[identity.fingerprint] = identity
            kept += identity.fingerprint
        }
    }

    private var now = 0L

    /** Established sessions, by the Peer ID they were made with. */
    private val sessions = mutableMapOf<PeerId, Session>()

    /** Handshakes in flight, at most one per Peer. */
    private val handshakes = mutableMapOf<PeerId, Handshake>()

    /** Messages that overtook the handshake completing their session, opened once it is (#132). */
    private val early = mutableMapOf<PeerId, MutableList<Packet>>()

    /** When handshakes started (ours or theirs) and transport messages arrived, for the rate limits. */
    private val handshakeTimes = mutableListOf<Pair<PeerId, Long>>()
    private val messageTimes = mutableListOf<Pair<PeerId, Long>>()

    private class Session(val transport: NoiseTransport, val remote: Fingerprint, val establishedAt: Long)

    /** [target] is who we meant to reach, when known: told of failure, and the only static key accepted. */
    private class Handshake(val noise: NoiseHandshake, val initiator: Boolean, val startedAt: Long, val target: Fingerprint?)

    /** Scanned codes waiting for a response: the code and our nonce. */
    private class PendingVerification(val qr: VerificationQr, val nonce: ByteArray, val startedAt: Long)

    /**
     * Noise payloads (challenges, invites, key updates) waiting for a handshake in flight, sent on
     * session ready and dropped if it fails. Memory only: a stopgap until Messaging's outbox (#26)
     * carries Group state at least once.
     */
    private val waiting = mutableMapOf<Fingerprint, MutableList<ByteArray>>()

    /** The Groups this phone is in, and invites waiting for Join or Decline, by group ID in hex. */
    private val groups = mutableMapOf<String, Group>()
    private val invites = mutableMapOf<String, GroupInvite>()

    /** When this phone last asked for each Group's key, and last answered each member's request, by group ID. */
    private val keySyncAsked = mutableMapOf<String, Long>()
    private val keySyncAnswered = mutableMapOf<Pair<String, Fingerprint>, Long>()

    private val mine get() = me?.let { Fingerprint.of(it.identity.noisePublicKey) }

    private val verifications = mutableMapOf<Fingerprint, PendingVerification>()

    /** Advances time: handshakes with no answer fail, 10 s as initiator and 20 s as responder. */
    fun tick(now: Long) {
        this.now = now
        for ((peer, handshake) in handshakes.toList()) {
            val timeout = if (handshake.initiator) INITIATOR_TIMEOUT else RESPONDER_TIMEOUT
            if (now - handshake.startedAt < timeout) continue
            handshakes.remove(peer)
            early.remove(peer)
            if (handshake.initiator) handshake.target?.let(::sessionFailed)
        }
        for ((fingerprint, pending) in verifications.toList()) {
            if (now - pending.startedAt < VERIFY_TIMEOUT) continue
            verifications.remove(fingerprint)
            events(IdentityEvent.VerificationFailed(fingerprint))
        }
        keySyncAnswered.entries.removeAll { now - it.value >= KEY_SYNC_EVERY }
    }

    fun onMeshEvent(event: MeshEvent) {
        if (event is MeshEvent.PacketReceived && event.packet.type == Packet.TYPE_NOISE_HANDSHAKE) receiveHandshake(event.packet)
        if (event !is MeshEvent.PeerAnnounced) return
        val heard = KnownIdentity(event.noisePublicKey, event.signingPublicKey, event.nickname)
        val before = known[heard.fingerprint]
        // A pinned signing key is never overwritten.
        if (before != null && !before.signingPublicKey.contentEquals(heard.signingPublicKey)) return
        if (before?.nickname == heard.nickname) return
        known[heard.fingerprint] = KnownIdentity(heard.noisePublicKey, heard.signingPublicKey, heard.nickname, before?.verified == true)
        if (heard.fingerprint in kept) save()
    }

    /** The keys of an Identity heard since launch or kept in the store. */
    fun lookup(fingerprint: Fingerprint): KnownIdentity? = known[fingerprint]

    /**
     * The fingerprint of a reachable Peer, from its announce. A Peer ID is safe here: the Mesh accepts
     * an announce only if its Peer ID is the hash of its Noise key.
     */
    fun fingerprintOf(peerId: PeerId): Fingerprint? = known.values.firstOrNull { it.fingerprint.peerId == peerId }?.fingerprint

    /** Messaging keeps a known Identity in the store, or lets it go back to memory only. */
    fun keep(fingerprint: Fingerprint, keep: Boolean) {
        if (fingerprint !in known) return
        if (if (keep) kept.add(fingerprint) else kept.remove(fingerprint)) save()
    }

    fun isVerified(fingerprint: Fingerprint) = known[fingerprint]?.verified == true

    /** This phone's verification code, made now; null while locked. */
    fun myQr(): VerificationQr? = me?.let { VerificationQr.signed(it.identity, it.nickname, now) }

    /**
     * Starts verifying the person whose code was scanned: sends a challenge once a session is ready,
     * then reports **verified** or **verification failed**. A code whose signing key isn't the one
     * pinned for its fingerprint is invalid and clears Verified, since the keys changed.
     */
    fun startVerification(scanned: String): QrCheck {
        val me = me ?: return QrCheck.Invalid
        val qr = VerificationQr.parse(scanned) ?: return QrCheck.Invalid
        val check = qr.check(now)
        if (check != QrCheck.Valid) return check
        val noiseKey = hexBytes(qr.noiseKeyHex)?.takeIf { it.size == 32 } ?: return QrCheck.Invalid
        val signKey = hexBytes(qr.signKeyHex) ?: return QrCheck.Invalid
        val fingerprint = Fingerprint.of(noiseKey)
        if (noiseKey.contentEquals(me.identity.noisePublicKey)) return QrCheck.Invalid
        val pinned = known[fingerprint]
        if (pinned != null && !pinned.signingPublicKey.contentEquals(signKey)) {
            if (pinned.verified) setVerified(pinned, false)
            return QrCheck.Invalid
        }
        val pending = PendingVerification(qr, Random.nextBytes(16), now)
        verifications[fingerprint] = pending
        sendPayload(fingerprint, Verify.challenge(qr.noiseKeyHex, pending.nonce))
        return QrCheck.Valid
    }

    /**
     * Sends a Noise payload now if a session is ready; else starts one and sends it on session ready.
     * Queued first, since a handshake can complete before startHandshake returns.
     */
    private fun sendPayload(to: Fingerprint, payload: ByteArray) {
        val queue = waiting.getOrPut(to) { mutableListOf() }
        if (queue.size < MAX_WAITING) queue += payload
        if (sessionReady(to)) flush(to) else startHandshake(to.peerId, to)
    }

    private fun flush(to: Fingerprint) {
        for (payload in waiting.remove(to).orEmpty()) send(to.peerId, Packet.TYPE_NOISE_ENCRYPTED, encrypt(to, payload)!!)
    }

    private fun sessionReady(to: Fingerprint) =
        sessions[to.peerId]?.let { it.remote == to && now - it.establishedAt < SESSION_LIFETIME } == true

    /** The Groups this phone is in. */
    fun groups(): List<Group> = groups.values.toList()

    fun pendingInvites(): List<GroupInvite> = invites.values.toList()

    /**
     * Creates a Group of this phone and [members] (2 to 63 Known Identities), with this phone as
     * creator and sole admin, and invites each member. Returns the group ID, or null.
     */
    fun createGroup(name: String, members: List<Fingerprint>): ByteArray? {
        val me = me ?: return null
        val trimmed = name.trim()
        if (!validName(trimmed) || members.size !in 2 until GroupWire.MAX_MEMBERS || groups.size >= MAX_GROUPS) return null
        val mine = Fingerprint.of(me.identity.noisePublicKey)
        val roster = listOf(GroupMember(mine, me.identity.signingPublicKey, me.nickname)) +
            members.distinct().filter { it != mine }.map { GroupMember(it, (known[it] ?: return null).signingPublicKey, known.getValue(it).nickname) }
        val id = Random.nextBytes(GroupWire.ID_SIZE)
        val state = GroupState.signed(me.identity, id, trimmed, Random.nextBytes(GroupWire.KEY_SIZE), 1, roster, mine, listOf(mine))
        saveGroup(Group.of(state))
        val invite = byteArrayOf(GROUP_INVITE.toByte()) + state.encode()
        for (member in roster.drop(1)) sendPayload(member.fingerprint, invite)
        return id
    }

    /** Joins an invited Group: it shows, and its messages open, from now on. At most 64 Groups. */
    fun joinGroup(groupId: ByteArray) {
        if (groups.size >= MAX_GROUPS) return
        val invite = invites.remove(groupId.toHex()) ?: return
        saveInvites()
        saveGroup(Group.of(invite.state))
    }

    /** Declines an invite: it is forgotten and nothing is sent. */
    fun declineGroup(groupId: ByteArray) {
        if (invites.remove(groupId.toHex()) != null) saveInvites()
    }

    /** Leaves a Group: forgotten at once, and nothing is sent, as bitchat. */
    fun leaveGroup(groupId: ByteArray) {
        dropGroup(groupId)
    }

    /** The creator adds a Known Identity: a new key at the next epoch, an invite to them, a key update to the rest. */
    fun addMember(groupId: ByteArray, member: Fingerprint): Boolean {
        val group = ownGroup(groupId) ?: return false
        val identity = known[member] ?: return false
        if (group.members.any { it.fingerprint == member } || group.members.size >= GroupWire.MAX_MEMBERS) return false
        val state = rotate(group, group.members + GroupMember(member, identity.signingPublicKey, identity.nickname))
        sendPayload(member, byteArrayOf(GROUP_INVITE.toByte()) + state.encode())
        distribute(state, except = member)
        return true
    }

    /**
     * The creator removes a member: a new key at the next epoch for the rest. The removed member
     * hears a state without them, signed over a zero key as bitchat does, so they drop the Group
     * without learning the new key.
     */
    fun removeMember(groupId: ByteArray, member: Fingerprint): Boolean {
        val me = me ?: return false
        val group = ownGroup(groupId) ?: return false
        if (member == group.creator || group.members.none { it.fingerprint == member }) return false
        val state = rotate(group, group.members.filter { it.fingerprint != member })
        distribute(state)
        val notice = GroupState.signed(me.identity, group.id, group.name, ByteArray(GroupWire.KEY_SIZE), state.epoch, state.members, group.creator, group.admins)
        sendPayload(member, byteArrayOf(GROUP_KEY_UPDATE.toByte()) + notice.encode())
        return true
    }

    /**
     * The current state of a Group this phone made, as an invite or a key update, for Messaging's
     * outbox to send again to a member who was away. Signing is deterministic, so it is the state
     * that was sent first. Null if this phone didn't make the Group.
     */
    fun groupStatePayload(groupId: ByteArray, invite: Boolean): ByteArray? {
        val me = me ?: return null
        val group = ownGroup(groupId) ?: return null
        val state = GroupState.signed(me.identity, group.id, group.name, group.key, group.epoch, group.members, group.creator, group.admins)
        return byteArrayOf((if (invite) GROUP_INVITE else GROUP_KEY_UPDATE).toByte()) + state.encode()
    }

    /** Only the creator changes a Neel Group (FR-14). */
    private fun ownGroup(groupId: ByteArray) = groups[groupId.toHex()]?.takeIf { it.creator == mine }

    private fun rotate(group: Group, members: List<GroupMember>): GroupState {
        val state = GroupState.signed(me!!.identity, group.id, group.name, Random.nextBytes(GroupWire.KEY_SIZE), group.epoch + 1, members, group.creator, group.admins)
        saveGroup(Group.of(state))
        events(IdentityEvent.GroupStateChanged(group.id))
        return state
    }

    private fun distribute(state: GroupState, except: Fingerprint? = null) {
        val update = byteArrayOf(GROUP_KEY_UPDATE.toByte()) + state.encode()
        for (member in state.members) if (member.fingerprint != mine && member.fingerprint != except) sendPayload(member.fingerprint, update)
    }

    private fun dropGroup(groupId: ByteArray) {
        if (groups.remove(groupId.toHex()) == null) return
        store?.delete(store!!.recordName(GROUP, groupId))
        events(IdentityEvent.GroupStateChanged(groupId))
    }

    /** A Group message from this phone, sealed for the Mesh to broadcast as `0x25`; null if not a member. */
    @OptIn(ExperimentalUuidApi::class)
    fun sealGroupMessage(groupId: ByteArray, text: String): ByteArray? {
        val me = me ?: return null
        val group = groups[groupId.toHex()] ?: return null
        return GroupEnvelope.seal(me.identity, me.nickname, group.id, group.epoch, group.key, Uuid.random().toString(), now, text).encode()
    }

    /**
     * Opens a Group message packet: the text and the member who signed it, or null. Only the current
     * epoch opens, and only from a member on the roster other than this phone.
     */
    fun openGroupMessage(packet: Packet): GroupOpened? {
        val me = me ?: return null
        val envelope = GroupEnvelope.decode(packet.payload) ?: return null
        val group = groups[envelope.groupId.toHex()] ?: return null
        // A newer epoch means this phone missed a key update: ask an admin. An older one is dropped.
        if (envelope.epoch > group.epoch) requestKeySync(group, envelope.epoch)
        if (envelope.epoch != group.epoch) return null
        val message = envelope.open(group.key) ?: return null
        val member = group.members.firstOrNull { it.signingKey.contentEquals(message.senderSigningKey) } ?: return null
        if (member.signingKey.contentEquals(me.identity.signingPublicKey)) return null
        return GroupOpened(group.id, member.fingerprint, member.nickname, message.content, message.messageId, message.timestamp)
    }

    /** A Group state from [from], in an invite or a key update; or, in a key update, a key-sync request. */
    private fun receiveGroupPayload(from: Fingerprint, bytes: ByteArray, invite: Boolean) {
        if (!invite) KeySyncRequest.decode(bytes)?.let { return answerKeySync(from, it) }
        val state = GroupState.decode(bytes)?.takeIf { it.signer == from && validName(it.name.trim()) } ?: return
        val existing = groups[state.groupId.toHex()]
        // Blocking drops invites (#60), not updates to a Group already joined, which would lose its key.
        if (existing != null) applyState(existing, state) else if (invite && !blocked(from)) receiveInvite(state)
    }

    /**
     * A new invite waits for Join if, as bitchat checks, its signer (the Noise peer) is its creator or
     * a listed admin and holds the key the roster (and any pin) gives it, and this phone is on the
     * roster. At most 16 wait; the oldest goes first.
     */
    private fun receiveInvite(state: GroupState) {
        val from = state.signer
        if (from != state.creator && from !in state.admins) return
        val signer = state.members.firstOrNull { it.fingerprint == from } ?: return
        known[from]?.let { if (!it.signingPublicKey.contentEquals(signer.signingKey)) return }
        if (!state.verify(signer.signingKey) || state.members.none { it.fingerprint == mine }) return
        val id = state.groupId.toHex()
        invites.remove(id)
        invites[id] = GroupInvite(state.groupId, state.name.trim(), from, state)
        while (invites.size > MAX_INVITES) invites.remove(invites.keys.first())
        saveInvites()
        events(IdentityEvent.GroupInvitePending(state.groupId, state.name.trim(), from))
    }

    /**
     * An update to a Group this phone is in (ADR-0008): accepted from any admin it stored, signed with
     * the key it stored for them, naming the same creator, at no older an epoch. At the same epoch the
     * lower key wins, as bitchat, so concurrent rotations agree. A roster without this phone removes it.
     */
    private fun applyState(group: Group, state: GroupState) {
        val from = state.signer
        if (from != group.creator && from !in group.admins) return
        val stored = group.members.firstOrNull { it.fingerprint == from } ?: return
        if (state.members.firstOrNull { it.fingerprint == from }?.signingKey?.contentEquals(stored.signingKey) != true) return
        if (!state.verify(stored.signingKey) || state.creator != group.creator) return
        val creatorKey = group.members.firstOrNull { it.fingerprint == group.creator }?.signingKey
        val newCreatorKey = state.members.firstOrNull { it.fingerprint == group.creator }?.signingKey
        if (creatorKey != null && newCreatorKey != null && !creatorKey.contentEquals(newCreatorKey)) return
        if (state.epoch < group.epoch) return
        if (state.epoch == group.epoch && state.key.contentEquals(group.key)) return
        if (state.epoch == group.epoch && !precedes(state.key, group.key)) return
        if (state.members.none { it.fingerprint == mine }) return dropGroup(group.id)
        saveGroup(Group.of(state))
        events(IdentityEvent.GroupStateChanged(group.id))
    }

    private fun precedes(a: ByteArray, b: ByteArray): Boolean {
        for (i in a.indices) if (a[i] != b[i]) return (a[i].toInt() and 0xFF) < (b[i].toInt() and 0xFF)
        return false
    }

    /** Asks every other admin for the current state, at most once a minute per Group. */
    private fun requestKeySync(group: Group, observedEpoch: Long) {
        val me = me ?: return
        val id = group.id.toHex()
        keySyncAsked[id]?.let { if (now - it < KEY_SYNC_EVERY) return }
        keySyncAsked[id] = now
        val request = byteArrayOf(GROUP_KEY_UPDATE.toByte()) + KeySyncRequest.signed(me.identity, group.id, group.epoch, observedEpoch, now).encode()
        for (admin in (listOf(group.creator) + group.admins).distinct()) if (admin != mine) sendPayload(admin, request)
    }

    /** An admin sends the current state to a member who asked, signed by them, at most once a minute per member per Group. */
    private fun answerKeySync(from: Fingerprint, request: KeySyncRequest) {
        val me = me ?: return
        val group = groups[request.groupId.toHex()] ?: return
        val mine = mine ?: return
        if (mine != group.creator && mine !in group.admins) return
        val member = group.members.firstOrNull { it.fingerprint == from }
        if (request.requester != from || member == null || !request.verify(member.signingKey) || group.epoch < request.currentEpoch) return
        val asked = group.id.toHex() to from
        keySyncAnswered[asked]?.let { if (now - it < KEY_SYNC_EVERY) return }
        keySyncAnswered[asked] = now
        val state = GroupState.signed(me.identity, group.id, group.name, group.key, group.epoch, group.members, group.creator, group.admins)
        sendPayload(from, byteArrayOf(GROUP_KEY_UPDATE.toByte()) + state.encode())
    }

    private fun saveInvites() {
        val records = invites.values.map { InviteRecord(it.from.hex, it.state.encode()) }
        store?.put(INVITES, Json.encodeToString(ListSerializer(InviteRecord.serializer()), records).encodeToByteArray())
    }

    private fun decodeInvites(bytes: ByteArray): List<GroupInvite>? = try {
        Json.decodeFromString(ListSerializer(InviteRecord.serializer()), bytes.decodeToString()).mapNotNull { record ->
            GroupState.decode(record.state)?.let { GroupInvite(it.groupId, it.name.trim(), Fingerprint(record.from), it) }
        }
    } catch (e: Exception) {
        null
    }

    private fun validName(name: String) = name.isNotEmpty() && name.length <= MAX_GROUP_NAME && name.encodeToByteArray().size <= MAX_GROUP_NAME_BYTES

    private fun saveGroup(group: Group) {
        groups[group.id.toHex()] = group
        val record = GroupRecord(
            group.id, group.name, group.creator.hex, group.admins.map { it.hex },
            group.members.map { MemberRecord(it.fingerprint.hex, it.signingKey, it.nickname) }, group.epoch, group.key,
        )
        store?.put(store!!.recordName(GROUP, group.id), Json.encodeToString(GroupRecord.serializer(), record).encodeToByteArray())
    }

    private fun decodeGroup(bytes: ByteArray): Group? = try {
        val r = Json.decodeFromString(GroupRecord.serializer(), bytes.decodeToString())
        Group(r.id, r.name, Fingerprint(r.creator), r.admins.map(::Fingerprint), r.members.map { GroupMember(Fingerprint(it.fingerprint), it.signingKey, it.nickname) }, r.epoch, r.key)
    } catch (e: Exception) {
        null
    }

    /** A challenge for this phone's key gets a signed response; a response to our challenge may verify its sender. */
    private fun receiveVerification(from: Fingerprint, payload: ByteArray) {
        val me = me ?: return
        Verify.parseChallenge(payload)?.let { (noiseKeyHex, nonce) ->
            if (noiseKeyHex.lowercase() != me.identity.noisePublicKey.toHex()) return
            val signature = me.identity.sign(Verify.responseMessage(noiseKeyHex, nonce))
            sendPayload(from, Verify.response(noiseKeyHex, nonce, signature))
            return
        }
        val (noiseKeyHex, nonce, signature) = Verify.parseResponse(payload) ?: return
        val pending = verifications[from] ?: return
        if (noiseKeyHex.lowercase() != pending.qr.noiseKeyHex.lowercase() || !nonce.contentEquals(pending.nonce)) return
        verifications.remove(from)
        val signKey = hexBytes(pending.qr.signKeyHex)!!
        if (!Identity.verify(signature, Verify.responseMessage(noiseKeyHex, nonce), signKey)) {
            events(IdentityEvent.VerificationFailed(from))
            return
        }
        setVerified(known[from] ?: KnownIdentity(hexBytes(pending.qr.noiseKeyHex)!!, signKey, pending.qr.nickname), true)
        events(IdentityEvent.Verified(from))
    }

    /** Verified is stored with the keys; a Verified Identity is always kept. */
    private fun setVerified(identity: KnownIdentity, verified: Boolean) {
        known[identity.fingerprint] = KnownIdentity(identity.noisePublicKey, identity.signingPublicKey, identity.nickname, verified)
        if (verified) kept += identity.fingerprint
        if (identity.fingerprint in kept) save()
    }

    /** For the Mesh: the signing key pinned for a Noise key, if this Identity is known. */
    fun pinnedSigningKey(noisePublicKey: ByteArray): ByteArray? = known[Fingerprint.of(noisePublicKey)]?.signingPublicKey

    /**
     * Noise bytes carrying [plaintext] for [to], for the Mesh's send to Peer; null if not ready. With no
     * session, or one over 24 h old, it starts a handshake, then reports session ready or failed.
     */
    fun encrypt(to: Fingerprint, plaintext: ByteArray): ByteArray? {
        if (me == null) return null
        if (sessionReady(to)) return sessions.getValue(to.peerId).transport.encrypt(plaintext)
        startHandshake(to.peerId, to)
        return null
    }

    /**
     * Opens a Noise transport message received for this phone: the plaintext and its sender's
     * verified fingerprint, or null. With no session it starts a handshake. A message that fails to
     * open is dropped and the session kept, as bitchat: bitchat sends Noise packets unsigned, so
     * anyone could otherwise end a session with one forged packet. Verification and Group state
     * payloads are handled here and never returned.
     */
    fun decrypt(packet: Packet): Decrypted? {
        if (me == null || packet.type != Packet.TYPE_NOISE_ENCRYPTED) return null
        val peer = PeerId(packet.senderId)
        val session = sessions[peer]
        if (session == null) {
            // Relays wait a random time, so a message can arrive just before the handshake message completing its session.
            if (peer in handshakes) early.getOrPut(peer) { mutableListOf() }.let { if (it.size < MAX_EARLY) it += packet }
            else startHandshake(peer, known.values.firstOrNull { it.fingerprint.peerId == peer }?.fingerprint)
            return null
        }
        if (!allowed(messageTimes, peer, MESSAGE_WINDOW, MESSAGES_PER_PEER, MESSAGES_IN_ALL)) return null
        val plaintext = try {
            session.transport.decrypt(packet.payload)
        } catch (e: Exception) {
            return null
        }
        when (plaintext.firstOrNull()?.toInt()) {
            Verify.CHALLENGE, Verify.RESPONSE -> receiveVerification(session.remote, plaintext)
            GROUP_INVITE, GROUP_KEY_UPDATE ->
                receiveGroupPayload(session.remote, plaintext.copyOfRange(1, plaintext.size), invite = plaintext[0].toInt() == GROUP_INVITE)
            else -> return Decrypted(session.remote, plaintext)
        }
        return null
    }

    private fun startHandshake(peer: PeerId, target: Fingerprint?) {
        val me = me ?: return
        if (peer in handshakes) return
        if (!allowed(handshakeTimes, peer, HANDSHAKE_WINDOW, HANDSHAKES_PER_PEER, HANDSHAKES_IN_ALL)) {
            target?.let(::sessionFailed)
            return
        }
        val noise = NoiseHandshake(initiator = true, localStatic = me.identity.noisePrivateKey())
        handshakes[peer] = Handshake(noise, initiator = true, now, target)
        send(peer, Packet.TYPE_NOISE_HANDSHAKE, noise.writeMessage())
    }

    /**
     * A handshake message for this phone. A first message starts a responder handshake, replacing
     * any session only once it completes. When both sides start at once, as bitchat, the lower Peer
     * ID stays initiator and the other answers. Other bytes with no handshake in flight are ignored.
     */
    private fun receiveHandshake(packet: Packet) {
        val me = me ?: return
        val peer = PeerId(packet.senderId)
        var handshake = handshakes[peer]
        if (packet.payload.size == FIRST_MESSAGE_SIZE) {
            if (handshake != null && handshake.initiator && me.identity.peerId.hex < peer.hex) return
            if (!allowed(handshakeTimes, peer, HANDSHAKE_WINDOW, HANDSHAKES_PER_PEER, HANDSHAKES_IN_ALL)) return
            val noise = NoiseHandshake(initiator = false, localStatic = me.identity.noisePrivateKey())
            // A yielded initiator's target still hears session ready or failed.
            handshake = Handshake(noise, initiator = false, now, handshake?.target)
            handshakes[peer] = handshake
        }
        if (handshake == null) return
        try {
            handshake.noise.readMessage(packet.payload)
            if (handshake.noise.isMyTurn) send(peer, Packet.TYPE_NOISE_HANDSHAKE, handshake.noise.writeMessage())
            if (handshake.noise.isComplete) complete(peer, handshake)
        } catch (e: NoiseException) {
            fail(peer, handshake)
        }
    }

    /** A complete handshake becomes the session, if its static key is the Peer's and the one we meant to reach. */
    private fun complete(peer: PeerId, handshake: Handshake) {
        val remote = Fingerprint.of(handshake.noise.remoteStatic ?: return fail(peer, handshake))
        if (remote.peerId != peer || (handshake.target != null && handshake.target != remote)) return fail(peer, handshake)
        handshakes.remove(peer)
        sessions[peer] = Session(handshake.noise.split(), remote, now)
        events(IdentityEvent.SessionReady(remote))
        flush(remote)
        for (packet in early.remove(peer).orEmpty()) decrypt(packet)?.let { events(IdentityEvent.Opened(it)) }
    }

    private fun fail(peer: PeerId, handshake: Handshake) {
        handshakes.remove(peer)
        early.remove(peer)
        handshake.target?.let(::sessionFailed)
    }

    /** Drops what waited for the session: Messaging's outbox resends, so nothing stale goes out on a later one. */
    private fun sessionFailed(target: Fingerprint) {
        waiting.remove(target)
        events(IdentityEvent.SessionFailed(target))
    }

    /** Counts one more event for [peer] in [times] if under both limits for the [window]. */
    private fun allowed(times: MutableList<Pair<PeerId, Long>>, peer: PeerId, window: Long, perPeer: Int, inAll: Int): Boolean {
        times.removeAll { now - it.second >= window }
        if (times.size >= inAll || times.count { it.first == peer } >= perPeer) return false
        times += peer to now
        return true
    }

    /** Signs packet bytes for the Mesh, which signs only while unlocked. */
    fun sign(data: ByteArray): ByteArray = checkNotNull(me) { "Identity is locked" }.identity.sign(data)

    fun verify(signature: ByteArray, data: ByteArray, signingKey: ByteArray) = Identity.verify(signature, data, signingKey)

    private fun save() {
        val records = kept.mapNotNull { known[it] }.map { PeopleRecord(it.noisePublicKey, it.signingPublicKey, it.nickname, it.verified) }
        store?.put(PEOPLE, Json.encodeToString(ListSerializer(PeopleRecord.serializer()), records).encodeToByteArray())
    }

    private fun decodePeople(bytes: ByteArray): List<PeopleRecord>? = try {
        Json.decodeFromString(ListSerializer(PeopleRecord.serializer()), bytes.decodeToString())
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val PEOPLE = "people"

        /** An XX first message is the bare ephemeral key. */
        const val FIRST_MESSAGE_SIZE = 32
        const val INITIATOR_TIMEOUT = 10_000L
        const val RESPONDER_TIMEOUT = 20_000L
        const val SESSION_LIFETIME = 24 * 60 * 60 * 1000L
        const val HANDSHAKE_WINDOW = 60_000L
        const val HANDSHAKES_PER_PEER = 10
        const val HANDSHAKES_IN_ALL = 30
        const val MESSAGE_WINDOW = 1_000L
        const val MESSAGES_PER_PEER = 100
        const val MESSAGES_IN_ALL = 500
        const val VERIFY_TIMEOUT = 20_000L
        const val MAX_WAITING = 64
        const val GROUP = "group"
        const val GROUP_INVITE = 0x06
        const val GROUP_KEY_UPDATE = 0x07
        const val MAX_GROUP_NAME = 40
        const val MAX_GROUP_NAME_BYTES = 160
        const val INVITES = "invites"
        const val MAX_INVITES = 16
        const val MAX_GROUPS = 64
        const val MAX_EARLY = 4
        const val KEY_SYNC_EVERY = 60_000L
    }
}

/** What Identity tells Messaging. */
sealed interface IdentityEvent {
    /** Messages to [fingerprint] can be encrypted now: resend what waits for it. */
    data class SessionReady(val fingerprint: Fingerprint) : IdentityEvent

    /** No session with [fingerprint] for now; the outbox tries again later. */
    data class SessionFailed(val fingerprint: Fingerprint) : IdentityEvent

    /** A message that arrived before its session was ready, opened now that it is (#132). */
    class Opened(val message: Decrypted) : IdentityEvent

    /** The person whose code was scanned proved they hold its keys. */
    data class Verified(val fingerprint: Fingerprint) : IdentityEvent

    /** A scanned code's person answered wrongly, or not within 20 s. */
    data class VerificationFailed(val fingerprint: Fingerprint) : IdentityEvent

    /** [from] invited this phone to a Group: shown for Join or Decline. */
    class GroupInvitePending(val groupId: ByteArray, val name: String, val from: Fingerprint) : IdentityEvent

    /** A Group's roster, key or admins changed, or this phone left or was removed. */
    class GroupStateChanged(val groupId: ByteArray) : IdentityEvent
}

/** A Group this phone is in, at its current epoch and key. */
class Group(
    val id: ByteArray,
    val name: String,
    val creator: Fingerprint,
    val admins: List<Fingerprint>,
    val members: List<GroupMember>,
    val epoch: Long,
    internal val key: ByteArray,
) {
    companion object {
        fun of(state: GroupState) = Group(state.groupId, state.name.trim(), state.creator, state.admins, state.members, state.epoch, state.key)
    }
}

/** An invite waiting for Join or Decline. */
class GroupInvite(val groupId: ByteArray, val name: String, val from: Fingerprint, internal val state: GroupState)

/** A Group message opened, from a member on the roster. */
class GroupOpened(val groupId: ByteArray, val from: Fingerprint, val nickname: String, val text: String, val messageId: String, val timestamp: Long)

/** A Noise message opened: its plaintext and the fingerprint the session proved it came from. */
class Decrypted(val from: Fingerprint, val plaintext: ByteArray)

/** Another Identity this phone knows: its keys, with the signing key pinned, the last Nickname it announced, and whether it is Verified. */
class KnownIdentity(val noisePublicKey: ByteArray, val signingPublicKey: ByteArray, val nickname: String, val verified: Boolean = false) {
    val fingerprint = Fingerprint.of(noisePublicKey)
}

@Serializable
private class GroupRecord(
    val id: ByteArray,
    val name: String,
    val creator: String,
    val admins: List<String>,
    val members: List<MemberRecord>,
    val epoch: Long,
    val key: ByteArray,
)

@Serializable
private class InviteRecord(val from: String, val state: ByteArray)

@Serializable
private class MemberRecord(val fingerprint: String, val signingKey: ByteArray, val nickname: String)

@Serializable
private class PeopleRecord(val noisePublicKey: ByteArray, val signingPublicKey: ByteArray, val nickname: String, val verified: Boolean = false)
