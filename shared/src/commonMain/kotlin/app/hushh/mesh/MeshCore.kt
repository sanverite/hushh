package app.hushh.mesh

import kotlin.random.Random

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

    /** Connected Links, by the adapter's ID. */
    private val links = mutableSetOf<String>()

    /** Every Peer heard since launch. Memory only: nothing about Peers is ever written to storage. */
    private val peers = mutableMapOf<PeerId, PeerEntry>()

    private var reachable = emptyMap<PeerId, String>()
    private var nextAnnounceAt = 0L

    /** Advances time: sends the announce when it is due and drops Peers that went silent. */
    fun tick(now: Long) {
        this.now = now
        if (now >= nextAnnounceAt) {
            announcePacket()?.let { radio(RadioCommand.WriteAll(it)) }
            nextAnnounceAt = now + announceInterval()
        }
        updateReachable()
    }

    fun linkConnected(linkId: String) {
        links += linkId
        announcePacket()?.let { radio(RadioCommand.Write(linkId, it)) }
        updateReachable()
    }

    fun linkDisconnected(linkId: String) {
        if (!links.remove(linkId)) return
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

    /** As bitchat: every 4 s with no Links, 15 ± 4 s connected, 30 ± 8 s with 6 or more Links. */
    private fun announceInterval(): Long = when {
        links.isEmpty() -> 4_000
        links.size >= 6 -> 30_000 + Random.nextLong(-8_000, 8_001)
        else -> 15_000 + Random.nextLong(-4_000, 4_001)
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
        val pinned = peers[peerId]?.signingKey
        if (pinned != null && !pinned.contentEquals(announcement.signingPublicKey)) return
        if (!hasValidSignature(packet, announcement.signingPublicKey)) return
        peers[peerId] = PeerEntry(announcement.signingPublicKey, announcement.nickname, lastHeard = now)
        // The other side's announce can arrive before our adapter reports the link.
        links += linkId
        updateReachable()
    }

    /** A broadcast is delivered only if signed by a Peer we know. */
    private fun receiveBroadcast(packet: Packet) {
        val signingKey = peers[PeerId(packet.senderId)]?.signingKey ?: return
        if (!hasValidSignature(packet, signingKey)) return
        events(MeshEvent.PacketReceived(packet))
    }

    private fun hasValidSignature(packet: Packet, signingKey: ByteArray): Boolean {
        val signature = packet.signature ?: return false
        val data = packet.bytesForSigning() ?: return false
        return verify(signature, data, signingKey)
    }

    /**
     * A Peer is reachable while its verified announce was heard in the last 60 s and this phone has
     * a Link (FR-2). Reports Peers that became reachable (or changed Nickname), Peers that are gone,
     * and the count.
     */
    private fun updateReachable() {
        val current = if (links.isEmpty()) emptyMap() else {
            peers.filterValues { now - it.lastHeard <= REACHABLE_FOR }.mapValues { it.value.nickname }
        }
        val previous = reachable
        reachable = current
        for (peerId in previous.keys - current.keys) events(MeshEvent.PeerGone(peerId))
        for ((peerId, nickname) in current) {
            if (previous[peerId] != nickname) events(MeshEvent.PeerReachable(Peer(peerId, nickname)))
        }
        if (previous.size != current.size) events(MeshEvent.PeerCount(current.size))
    }

    private class PeerEntry(val signingKey: ByteArray, val nickname: String, val lastHeard: Long)

    private companion object {
        const val REACHABLE_FOR = 60_000L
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
