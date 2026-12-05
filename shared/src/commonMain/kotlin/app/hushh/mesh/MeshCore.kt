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

    /** The Peer at the other end of each Link: the sender of a verified announce that arrived on it unrelayed. */
    private val linkPeers = mutableMapOf<String, PeerId>()

    /** IDs of packets already handled, so each is shown and relayed at most once. */
    private val seen = PacketIdCache()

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
        linkPeers.remove(linkId)
        updateReachable()
    }

    /**
     * Checks a packet, delivers it if it is for this phone, and relays it once (FR-5).
     * Types hushh does not show are only relayed; unknown types are dropped, as bitchat does.
     */
    fun bytesReceived(linkId: String, bytes: ByteArray) {
        val packet = Packet.decode(bytes) ?: return
        val sender = PeerId(packet.senderId)
        if (sender == self.peerId) return
        if (packet.type !in BITCHAT_TYPES) return
        if (packet.timestamp !in now - MAX_CLOCK_SKEW..now + MAX_CLOCK_SKEW) return
        // Every Relay lowers the TTL, so a packet still at full TTL came straight from the Peer on this Link.
        if (packet.ttl >= Packet.TTL && linkPeers[linkId].let { it != null && it != sender }) return
        val id = packet.id().toHex()
        if (id in seen) return

        if (packet.type == Packet.TYPE_ANNOUNCE) {
            if (!receiveAnnounce(linkId, packet)) return
        } else {
            val signingKey = peers[sender]?.signingKey
            if (signingKey != null && !hasValidSignature(packet, signingKey)) return
            // A post from a Peer we haven't heard announce yet is relayed but not shown.
            if (packet.type == Packet.TYPE_MESSAGE && signingKey != null) events(MeshEvent.PacketReceived(packet))
        }
        seen.add(id, now)
        relay(linkId, packet)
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
    private fun receiveAnnounce(linkId: String, packet: Packet): Boolean {
        val announcement = Announcement.decode(packet.payload) ?: return false
        val peerId = PeerId(packet.senderId)
        if (Identity.peerIdOf(announcement.noisePublicKey) != peerId) return false
        val pinned = peers[peerId]?.signingKey
        if (pinned != null && !pinned.contentEquals(announcement.signingPublicKey)) return false
        if (!hasValidSignature(packet, announcement.signingPublicKey)) return false
        peers[peerId] = PeerEntry(announcement.signingPublicKey, announcement.nickname, lastHeard = now)
        // The other side's announce can arrive before our adapter reports the link.
        links += linkId
        if (packet.ttl >= Packet.TTL) linkPeers[linkId] = peerId
        updateReachable()
        return true
    }

    /** Sends [packet] on every other Link with TTL − 1, unless it was for this phone or has run out of hops. */
    private fun relay(fromLink: String, packet: Packet) {
        if (packet.type == Packet.TYPE_REQUEST_SYNC) return // link-local in bitchat
        if (packet.recipientId?.let { PeerId(it) } == self.peerId) return
        val ttl = minOf(packet.ttl, Packet.TTL)
        if (ttl <= 1) return
        val bytes = packet.copy(ttl = ttl - 1).encode() ?: return
        for (link in links) if (link != fromLink) radio(RadioCommand.Write(link, bytes))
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

        /** Packets more than 2 minutes from our clock are dropped. */
        const val MAX_CLOCK_SKEW = 120_000L

        /** Every type in bitchat iOS's `MessageType`. Anything else is dropped. */
        val BITCHAT_TYPES = setOf(
            0x01, 0x02, 0x03, 0x04, 0x10, 0x11, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2C,
        )
    }
}

/** Packet IDs seen in the last 5 minutes, at most 32,000, oldest forgotten first. */
private class PacketIdCache {
    private val firstSeen = LinkedHashMap<String, Long>()

    operator fun contains(id: String) = id in firstSeen

    fun add(id: String, now: Long) {
        firstSeen[id] = now
        val iterator = firstSeen.entries.iterator()
        while (iterator.hasNext()) {
            val oldest = iterator.next()
            if (firstSeen.size <= MAX_ENTRIES && now - oldest.value <= KEEP_FOR) break
            iterator.remove()
        }
    }

    private companion object {
        const val KEEP_FOR = 5 * 60_000L
        const val MAX_ENTRIES = 32_000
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
