package app.hushh.identity

import app.hushh.mesh.LocalPeer
import app.hushh.mesh.MeshEvent
import app.hushh.mesh.Packet
import app.hushh.mesh.PeerId
import app.hushh.mesh.toHex
import app.hushh.store.SealedStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.random.Random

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
 */
class IdentityCore(
    private val send: (to: PeerId, type: Int, payload: ByteArray) -> Unit = { _, _, _ -> },
    private val events: (IdentityEvent) -> Unit = {},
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

    /** Unlocks with this phone's saved Identity, and loads the kept Known Identities from [store]. */
    fun unlock(me: Me, store: SealedStore? = null) {
        this.me = me
        self = LocalPeer(me.nickname, me.identity.noisePublicKey, me.identity.signingPublicKey)
        this.store = store
        for (record in store?.loadAll()?.get(PEOPLE)?.let(::decodePeople).orEmpty()) {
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

    /** When handshakes started (ours or theirs) and transport messages arrived, for the rate limits. */
    private val handshakeTimes = mutableListOf<Pair<PeerId, Long>>()
    private val messageTimes = mutableListOf<Pair<PeerId, Long>>()

    private class Session(val transport: NoiseTransport, val remote: Fingerprint, val establishedAt: Long)

    /** [target] is who we meant to reach, when known: told of failure, and the only static key accepted. */
    private class Handshake(val noise: NoiseHandshake, val initiator: Boolean, val startedAt: Long, val target: Fingerprint?)

    /** Scanned codes waiting for a response: the code, our nonce, and whether the challenge went out. */
    private class PendingVerification(val qr: VerificationQr, val nonce: ByteArray, val startedAt: Long, var sent: Boolean)

    private val verifications = mutableMapOf<Fingerprint, PendingVerification>()

    /** Advances time: handshakes with no answer fail, 10 s as initiator and 20 s as responder. */
    fun tick(now: Long) {
        this.now = now
        for ((peer, handshake) in handshakes.toList()) {
            val timeout = if (handshake.initiator) INITIATOR_TIMEOUT else RESPONDER_TIMEOUT
            if (now - handshake.startedAt < timeout) continue
            handshakes.remove(peer)
            if (handshake.initiator) handshake.target?.let { events(IdentityEvent.SessionFailed(it)) }
        }
        for ((fingerprint, pending) in verifications.toList()) {
            if (now - pending.startedAt < VERIFY_TIMEOUT) continue
            verifications.remove(fingerprint)
            events(IdentityEvent.VerificationFailed(fingerprint))
        }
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

    /** Messaging keeps a known Identity in the store, or lets it go back to memory only. */
    fun keep(fingerprint: Fingerprint, keep: Boolean) {
        if (fingerprint !in known) return
        if (if (keep) kept.add(fingerprint) else kept.remove(fingerprint)) save()
    }

    fun isVerified(fingerprint: Fingerprint) = known[fingerprint]?.verified == true

    /**
     * The Peer IDs of Verified Identities, for the badge next to Peers on screen. A Peer ID is safe
     * here: the Mesh accepts an announce only if its Peer ID is the hash of its Noise key.
     */
    fun verifiedPeerIds(): Set<PeerId> = known.values.filter { it.verified }.map { it.fingerprint.peerId }.toSet()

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
        val pending = PendingVerification(qr, Random.nextBytes(16), now, sent = false)
        verifications[fingerprint] = pending
        sendChallenge(fingerprint, pending)
        return QrCheck.Valid
    }

    private fun sendChallenge(fingerprint: Fingerprint, pending: PendingVerification) {
        pending.sent = sendPayload(fingerprint, Verify.challenge(pending.qr.noiseKeyHex, pending.nonce))
    }

    /** Sends a Noise payload now if a session is ready, else starts one and returns false. */
    private fun sendPayload(to: Fingerprint, payload: ByteArray): Boolean {
        val bytes = encrypt(to, payload) ?: return false
        send(to.peerId, Packet.TYPE_NOISE_ENCRYPTED, bytes)
        return true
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
        val session = sessions[to.peerId]
        if (session != null && session.remote == to && now - session.establishedAt < SESSION_LIFETIME) {
            return session.transport.encrypt(plaintext)
        }
        startHandshake(to.peerId, to)
        return null
    }

    /**
     * Opens a Noise transport message received for this phone: the plaintext and its sender's
     * verified fingerprint, or null. With no session it starts a handshake. A message that fails to
     * open is dropped and the session kept, as bitchat: bitchat sends Noise packets unsigned, so
     * anyone could otherwise end a session with one forged packet. Verification payloads are
     * handled here and never returned.
     */
    fun decrypt(packet: Packet): Decrypted? {
        if (me == null || packet.type != Packet.TYPE_NOISE_ENCRYPTED) return null
        val peer = PeerId(packet.senderId)
        val session = sessions[peer]
        if (session == null) {
            startHandshake(peer, known.values.firstOrNull { it.fingerprint.peerId == peer }?.fingerprint)
            return null
        }
        if (!allowed(messageTimes, peer, MESSAGE_WINDOW, MESSAGES_PER_PEER, MESSAGES_IN_ALL)) return null
        val plaintext = try {
            session.transport.decrypt(packet.payload)
        } catch (e: Exception) {
            return null
        }
        val type = plaintext.firstOrNull()?.toInt()
        if (type == Verify.CHALLENGE || type == Verify.RESPONSE) {
            receiveVerification(session.remote, plaintext)
            return null
        }
        return Decrypted(session.remote, plaintext)
    }

    private fun startHandshake(peer: PeerId, target: Fingerprint?) {
        val me = me ?: return
        if (peer in handshakes) return
        if (!allowed(handshakeTimes, peer, HANDSHAKE_WINDOW, HANDSHAKES_PER_PEER, HANDSHAKES_IN_ALL)) {
            target?.let { events(IdentityEvent.SessionFailed(it)) }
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
        verifications[remote]?.takeIf { !it.sent }?.let { sendChallenge(remote, it) }
    }

    private fun fail(peer: PeerId, handshake: Handshake) {
        handshakes.remove(peer)
        handshake.target?.let { events(IdentityEvent.SessionFailed(it)) }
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
    }
}

/** What Identity tells Messaging. */
sealed interface IdentityEvent {
    /** Messages to [fingerprint] can be encrypted now: resend what waits for it. */
    data class SessionReady(val fingerprint: Fingerprint) : IdentityEvent

    /** No session with [fingerprint] for now; the outbox tries again later. */
    data class SessionFailed(val fingerprint: Fingerprint) : IdentityEvent

    /** The person whose code was scanned proved they hold its keys. */
    data class Verified(val fingerprint: Fingerprint) : IdentityEvent

    /** A scanned code's person answered wrongly, or not within 20 s. */
    data class VerificationFailed(val fingerprint: Fingerprint) : IdentityEvent
}

/** A Noise message opened: its plaintext and the fingerprint the session proved it came from. */
class Decrypted(val from: Fingerprint, val plaintext: ByteArray)

/** Another Identity this phone knows: its keys, with the signing key pinned, the last Nickname it announced, and whether it is Verified. */
class KnownIdentity(val noisePublicKey: ByteArray, val signingPublicKey: ByteArray, val nickname: String, val verified: Boolean = false) {
    val fingerprint = Fingerprint.of(noisePublicKey)
}

@Serializable
private class PeopleRecord(val noisePublicKey: ByteArray, val signingPublicKey: ByteArray, val nickname: String, val verified: Boolean = false)
