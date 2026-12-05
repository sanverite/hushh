package app.hushh.mesh

/**
 * The Mesh core: a single-threaded state machine that moves packets between Links.
 *
 * In: Link events, bytes received on a Link, [tick] with the current time, and [sendBroadcast].
 * Out: [RadioCommand]s to [radio] and [MeshEvent]s to [events].
 *
 * It never reads the clock (time arrives only through [tick]) and holds no private key: it signs
 * and verifies through the functions it is given (ADR-0005). Not thread-safe: call it from one thread.
 */
class MeshCore(
    private val self: LocalPeer,
    private val sign: (data: ByteArray) -> ByteArray,
    private val verify: (signature: ByteArray, data: ByteArray, signingKey: ByteArray) -> Boolean,
    private val radio: (RadioCommand) -> Unit,
    private val events: (MeshEvent) -> Unit,
) {
    /** The time of the last [tick], in milliseconds since the epoch. */
    private var now = 0L

    /** Peers that announced on each link. */
    private val links = mutableMapOf<String, MutableSet<PeerId>>()
    private val nicknames = mutableMapOf<PeerId, String>()

    /** Each Peer's Ed25519 signing key, pinned at its first valid announce. */
    private val signingKeys = mutableMapOf<PeerId, ByteArray>()

    private var reachable = emptyMap<PeerId, String>()

    fun tick(now: Long) {
        this.now = now
    }

    fun linkConnected(linkId: String) {
        links.getOrPut(linkId) { mutableSetOf() }
        announcePacket()?.let { radio(RadioCommand.Write(linkId, it)) }
    }

    fun linkDisconnected(linkId: String) {
        links.remove(linkId) ?: return
        updateReachable()
    }

    fun bytesReceived(linkId: String, bytes: ByteArray) {
        val packet = Packet.decode(bytes) ?: return
        if (PeerId(packet.senderId) == self.peerId) return
        when (packet.type) {
            Packet.TYPE_ANNOUNCE -> receiveAnnounce(linkId, packet)
            Packet.TYPE_MESSAGE -> receiveBroadcast(packet)
        }
    }

    /** Signs a broadcast of [type] carrying [payload], sends it on every Link and returns it. */
    fun sendBroadcast(type: Int, payload: ByteArray): Packet? {
        val packet = signed(Packet(type, self.peerId.toBytes(), now, payload)) ?: return null
        radio(RadioCommand.WriteAll(packet.encode() ?: return null))
        return packet
    }

    private fun announcePacket(): ByteArray? {
        val payload = Announcement(self.nickname, self.noisePublicKey, self.signingPublicKey).encode() ?: return null
        return signed(Packet(Packet.TYPE_ANNOUNCE, self.peerId.toBytes(), now, payload))?.encode()
    }

    private fun signed(packet: Packet): Packet? {
        val data = packet.bytesForSigning() ?: return null
        return packet.copy(signature = sign(data))
    }

    /**
     * An announce must come from the Peer ID its Noise key derives, be signed by the signing key it
     * carries, and keep the signing key we pinned for that Peer. Noise keys are public, so without
     * the pin anyone could re-announce a Peer's Noise key with their own signing key and post as them.
     */
    private fun receiveAnnounce(linkId: String, packet: Packet) {
        val announcement = Announcement.decode(packet.payload) ?: return
        val peerId = PeerId(packet.senderId)
        if (Identity.peerIdOf(announcement.noisePublicKey) != peerId) return
        val pinned = signingKeys[peerId]
        if (pinned != null && !pinned.contentEquals(announcement.signingPublicKey)) return
        if (!hasValidSignature(packet, announcement.signingPublicKey)) return
        signingKeys[peerId] = announcement.signingPublicKey
        // The other side's announce can arrive before our adapter reports the link.
        links.getOrPut(linkId) { mutableSetOf() } += peerId
        nicknames[peerId] = announcement.nickname
        updateReachable()
    }

    /** A broadcast is delivered only if signed by a Peer we know. */
    private fun receiveBroadcast(packet: Packet) {
        val signingKey = signingKeys[PeerId(packet.senderId)] ?: return
        if (!hasValidSignature(packet, signingKey)) return
        events(MeshEvent.PacketReceived(packet))
    }

    private fun hasValidSignature(packet: Packet, signingKey: ByteArray): Boolean {
        val signature = packet.signature ?: return false
        val data = packet.bytesForSigning() ?: return false
        return verify(signature, data, signingKey)
    }

    /** Reports Peers that became reachable (or changed Nickname), Peers that are gone, and the count. */
    private fun updateReachable() {
        val current = links.values.flatten().associateWith { nicknames[it] ?: "" }
        val previous = reachable
        reachable = current
        for (peerId in previous.keys - current.keys) events(MeshEvent.PeerGone(peerId))
        for ((peerId, nickname) in current) {
            if (previous[peerId] != nickname) events(MeshEvent.PeerReachable(Peer(peerId, nickname)))
        }
        if (previous.size != current.size) events(MeshEvent.PeerCount(current.size))
    }
}

/** This phone as the Mesh sees it: public keys only. */
class LocalPeer(
    val nickname: String,
    val noisePublicKey: ByteArray,
    val signingPublicKey: ByteArray,
) {
    val peerId: PeerId = Identity.peerIdOf(noisePublicKey)
}

/** What the Mesh core asks the radio adapter to do. */
sealed interface RadioCommand {
    class Write(val linkId: String, val bytes: ByteArray) : RadioCommand
    class WriteAll(val bytes: ByteArray) : RadioCommand
}

/** What the Mesh core reports to the rest of the app. */
sealed interface MeshEvent {
    /** A verified packet for this phone: a broadcast, or (later) one addressed to it. */
    class PacketReceived(val packet: Packet) : MeshEvent
    data class PeerReachable(val peer: Peer) : MeshEvent
    data class PeerGone(val peerId: PeerId) : MeshEvent
    data class PeerCount(val count: Int) : MeshEvent
}

data class Peer(val id: PeerId, val nickname: String)
