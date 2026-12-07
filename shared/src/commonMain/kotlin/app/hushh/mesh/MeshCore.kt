package app.hushh.mesh

import com.ionspin.kotlin.crypto.hash.Hash
import kotlin.random.Random

/**
 * The Mesh core: a single-threaded state machine that moves packets between Links.
 *
 * In: Link events, bytes received on a Link, [tick] with the current time, [sendBroadcast] and [sendToPeer].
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

    /** Broadcasts kept for neighbours that missed them. */
    private val catchUp = CatchUpStore()

    /** When we last asked the Peer on each Link for missed broadcasts, so its replies may be old. */
    private val syncAskedAt = mutableMapOf<String, Long>()

    /** When we answered each Link's recent sync requests, to limit how often it can ask. */
    private val syncAnsweredAt = mutableMapOf<String, MutableList<Long>>()
    private var nextSyncAt = 0L

    /** Relays waiting for their delay to pass, by packet ID. */
    private val scheduledRelays = mutableMapOf<String, ScheduledRelay>()

    /** Packets sent to a Peer while this phone had no Link, with when they were sent. */
    private val held = mutableListOf<Pair<Long, ByteArray>>()

    /** Every Peer heard since launch. Memory only: nothing about Peers is ever written to storage. */
    private val peers = mutableMapOf<PeerId, PeerEntry>()

    /** When a source-routed send to a Peer went out with no packet from that Peer since. */
    private val routedSendsAwaitingReply = mutableMapOf<PeerId, Long>()

    /** Peers whose route failed: sends to them flood until the time given. */
    private val floodUntil = mutableMapOf<PeerId, Long>()

    private var reachable = emptyMap<PeerId, String>()
    private var nextAnnounceAt = 0L

    /** Advances time: sends Relays and the announce when due, and drops Peers that went silent. */
    fun tick(now: Long) {
        this.now = now
        held.removeAll { (sentAt, _) -> now - sentAt > HOLD_FOR }
        sendDueRelays()
        if (now >= nextSyncAt) {
            askForMissedBroadcasts()
            nextSyncAt = now + SYNC_EVERY
        }
        if (now >= nextAnnounceAt) {
            announcePacket()?.let { radio(RadioCommand.WriteAll(it)) }
            nextAnnounceAt = now + announceInterval()
        }
        updateReachable()
    }

    fun linkConnected(linkId: String) {
        links += linkId
        announcePacket()?.let { radio(RadioCommand.Write(linkId, it)) }
        for ((_, bytes) in held) radio(RadioCommand.Write(linkId, bytes))
        held.clear()
        updateReachable()
    }

    fun linkDisconnected(linkId: String) {
        if (!links.remove(linkId)) return
        linkPeers.remove(linkId)
        syncAskedAt.remove(linkId)
        syncAnsweredAt.remove(linkId)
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
        // A reply to our sync request may be hours old, but never from the future.
        val solicited = packet.isRsr && packet.ttl == 0 && syncAskedAt[linkId]?.let { now - it <= SYNC_REPLY_WITHIN } == true
        if (packet.timestamp > now + MAX_CLOCK_SKEW || (packet.timestamp < now - MAX_CLOCK_SKEW && !solicited)) return
        // Every Relay lowers the TTL, so a packet still at full TTL came straight from the Peer on this Link.
        if (packet.ttl >= Packet.TTL && linkPeers[linkId].let { it != null && it != sender }) return
        val id = packet.id().toHex()
        if (id in seen) {
            // Another neighbour already passed this broadcast on, so ours would mostly reach Peers that have it.
            // As bitchat, never for types that catch-up can't repair.
            val relay = scheduledRelays[id]
            if (relay != null && relay.fromLink != linkId && links.size > FEW_LINKS &&
                packet.isBroadcast() && packet.type !in NEVER_CANCELLED_TYPES
            ) scheduledRelays.remove(id)
            return
        }

        // A packet from a Peer we haven't heard announce yet is relayed, but not delivered or kept.
        val verified: Boolean
        if (packet.type == Packet.TYPE_ANNOUNCE) {
            if (!receiveAnnounce(linkId, packet)) return
            verified = true
        } else {
            val signingKey = peers[sender]?.signingKey
            if (signingKey != null && !hasValidSignature(packet, signingKey)) return
            verified = signingKey != null
            val forMe = packet.recipientId?.let { PeerId(it) } == self.peerId
            // A sync request is for the Mesh itself, not for Messaging.
            val deliver = (forMe && packet.type != Packet.TYPE_REQUEST_SYNC) || (packet.type == Packet.TYPE_MESSAGE && packet.isBroadcast())
            if (verified && deliver) {
                events(MeshEvent.PacketReceived(packet))
            }
            // As bitchat, only the Peer on this Link may ask, since a reply can replay the whole store.
            if (packet.type == Packet.TYPE_REQUEST_SYNC && packet.ttl == 0 && (forMe || packet.isBroadcast()) &&
                verified && linkPeers[linkId] == sender
            ) answerSync(linkId, packet.payload)
        }
        seen.add(id, now)
        if (verified) catchUp.add(packet, now)
        // Any packet from a Peer shows a route to it works (bitchat's route confirmation).
        routedSendsAwaitingReply.remove(sender)
        if (packet.version >= 2) peers[sender]?.spokeV2At = now
        scheduleRelay(id, linkId, packet)
    }

    /** Signs a broadcast of [type] carrying [payload], sends it on the Links [linksFor] picks and returns it. */
    fun sendBroadcast(type: Int, payload: ByteArray): Packet? {
        val packet = signed(Packet(type, self.peerId.toBytes(), now, payload)) ?: return null
        val bytes = packet.encode() ?: return null
        val id = packet.id().toHex()
        seen.add(id, now)
        catchUp.add(packet, now)
        for (link in linksFor(packet, id, except = null)) radio(RadioCommand.Write(link, bytes))
        return packet
    }

    /**
     * Every 15 s, sends each bound Link's Peer a filter of the broadcasts we hold (bitchat's
     * `requestSync`, never relayed); it sends back the ones we lack.
     */
    private fun askForMissedBroadcasts() {
        if (linkPeers.isEmpty()) return
        val request = SyncRequest.of(catchUp.fresh(now).map { it.id to it.packet.timestamp }).encode()
        for ((link, peer) in linkPeers) {
            val packet = signed(Packet(Packet.TYPE_REQUEST_SYNC, self.peerId.toBytes(), now, request, ttl = 0, recipientId = peer.toBytes()))
            radio(RadioCommand.Write(link, packet?.encode() ?: continue))
            syncAskedAt[link] = now
        }
    }

    /**
     * Sends back on [linkId] every broadcast we hold that the request's filter lacks, flagged as a
     * reply with TTL 0 so it isn't relayed. As bitchat: at most 8 answers per Link in 30 s, and
     * posts older than the filter's cursor are left out.
     */
    private fun answerSync(linkId: String, payload: ByteArray) {
        val request = SyncRequest.decode(payload) ?: return
        val answered = syncAnsweredAt.getOrPut(linkId) { mutableListOf() }
        answered.removeAll { now - it > SYNC_ANSWER_WINDOW }
        if (answered.size >= SYNC_ANSWERS_PER_WINDOW) return
        answered += now
        for (stored in catchUp.fresh(now)) {
            if (!request.wants(stored.id, stored.packet)) continue
            val bytes = stored.packet.copy(ttl = 0, isRsr = true).encode() ?: continue
            radio(RadioCommand.Write(linkId, bytes))
        }
    }

    /**
     * Signs [payload] of [type] for the Peer [to], sends it and returns it. It goes on the Peer's Link
     * if there is one, else along the [shortestPath] (as a v2 packet), else on every Link. With no
     * Link it is held for [HOLD_FOR] and sent on the first Link that comes up.
     */
    fun sendToPeer(to: PeerId, type: Int, payload: ByteArray): Packet? {
        val route = if (links.isEmpty() || to in linkPeers.values || !routeAllowed(to)) null else shortestPath(to)
        if (route != null) routedSendsAwaitingReply.getOrPut(to) { now }
        val unsigned = Packet(type, self.peerId.toBytes(), now, payload, recipientId = to.toBytes())
        val packet = signed(
            if (route == null) unsigned else unsigned.copy(version = 2, route = route.map { it.toBytes() }),
        ) ?: return null
        val bytes = packet.encode() ?: return null
        val id = packet.id().toHex()
        seen.add(id, now)
        if (links.isEmpty()) held += now to bytes
        for (link in linksFor(packet, id, except = null)) radio(RadioCommand.Write(link, bytes))
        return packet
    }

    private fun announcePacket(): ByteArray? {
        val neighbours = linkPeers.values.distinct()
        val payload = Announcement(self.nickname, self.noisePublicKey, self.signingPublicKey, neighbours).encode() ?: return null
        return signed(Packet(Packet.TYPE_ANNOUNCE, self.peerId.toBytes(), now, payload))?.encode()
    }

    private fun signed(packet: Packet): Packet? {
        val data = packet.bytesForSigning() ?: return null
        return packet.copy(signature = sign(data))
    }

    /** As bitchat: every 4 s with no Links, 15 ± 4 s connected, 30 ± 8 s with 6 or more Links. */
    private fun announceInterval(): Long = when {
        links.isEmpty() -> 4_000
        links.size >= DENSE_LINKS -> 30_000 + Random.nextLong(-8_000, 8_001)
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
        peers[peerId] = PeerEntry(
            announcement.signingPublicKey, announcement.nickname, lastHeard = now,
            neighbours = announcement.neighbours.toSet() - peerId,
            spokeV2At = if (announcement.hasCapabilities) now else peers[peerId]?.spokeV2At,
        )
        // The other side's announce can arrive before our adapter reports the link.
        links += linkId
        if (packet.ttl >= Packet.TTL) linkPeers[linkId] = peerId
        updateReachable()
        return true
    }

    /**
     * Schedules [packet] to go on with TTL − 1 (see [linksFor]), unless it was for this phone or has
     * run out of hops. In a dense spot a broadcast's TTL is capped first. As bitchat, a broadcast
     * Relay waits longer with more Links; a directed one waits 20–60 ms, a Noise handshake 10–35 ms.
     */
    private fun scheduleRelay(id: String, fromLink: String, packet: Packet) {
        if (packet.type == Packet.TYPE_REQUEST_SYNC) return // link-local in bitchat
        if (packet.recipientId?.let { PeerId(it) } == self.peerId) return
        var ttl = minOf(packet.ttl, Packet.TTL)
        if (ttl <= 1) return
        if (links.size >= DENSE_LINKS && packet.isBroadcast()) ttl = minOf(ttl, DENSE_TTL)
        val delay = when {
            packet.type == TYPE_NOISE_HANDSHAKE -> Random.nextLong(10, 36)
            !packet.isBroadcast() -> Random.nextLong(20, 61)
            else -> broadcastDelay()
        }
        scheduledRelays[id] = ScheduledRelay(now + delay, fromLink, packet.copy(ttl = ttl - 1))
    }

    /** Waits longer with more Links, so neighbours' copies arrive first and cancel ours. */
    private fun broadcastDelay(): Long = when (links.size) {
        in 0..FEW_LINKS -> Random.nextLong(10, 41)
        in 3..5 -> Random.nextLong(60, 151)
        in 6..9 -> Random.nextLong(80, 181)
        else -> Random.nextLong(100, 221)
    }

    private fun sendDueRelays() {
        val due = scheduledRelays.filterValues { it.dueAt <= now }
        for ((id, relay) in due) {
            scheduledRelays.remove(id)
            val bytes = relay.packet.encode() ?: continue
            for (link in linksFor(relay.packet, id, except = relay.fromLink)) radio(RadioCommand.Write(link, bytes))
        }
    }

    /**
     * The Links a packet goes on, as bitchat's `BLEFanoutSelector`: a broadcast goes to a subset of
     * about log2 of the Links, the same for every copy of a packet. Neighbours' Relays reach the rest.
     * A directed packet goes only on its recipient's Link when it has one, else on every Link.
     */
    @OptIn(ExperimentalUnsignedTypes::class)
    private fun linksFor(packet: Packet, id: String, except: String?): List<String> {
        val allowed = links.filter { it != except }
        if (!packet.isBroadcast()) {
            val next = nextHop(packet)
            return allowed.firstOrNull { linkPeers[it] == next }?.let(::listOf) ?: allowed
        }
        if (packet.type in EVERY_LINK_TYPES) return allowed
        val count = allowed.size
        // Bit length of count − 1, plus one: ceil(log2(count)) + 1, as bitchat.
        val size = if (count <= FEW_LINKS) count else minOf(count, 33 - (count - 1).countLeadingZeroBits())
        return allowed.sortedBy { Hash.sha256("$id::$it".encodeToByteArray().asUByteArray()).asByteArray().toHex() }.take(size)
    }

    /**
     * Where a directed packet goes next: along its source route if this phone is on it (or sent it),
     * else straight to the recipient. With no Link to that Peer the packet floods, as bitchat.
     */
    private fun nextHop(packet: Packet): PeerId {
        val recipient = PeerId(packet.recipientId!!)
        val route = packet.route.map { PeerId(it) }
        if (route.isEmpty()) return recipient
        val at = route.indexOf(self.peerId)
        return when {
            at == -1 -> if (PeerId(packet.senderId) == self.peerId) route.first() else recipient
            at == route.lastIndex -> recipient
            else -> route[at + 1]
        }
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

    private class ScheduledRelay(val dueAt: Long, val fromLink: String, val packet: Packet)

    private class PeerEntry(
        val signingKey: ByteArray,
        val nickname: String,
        val lastHeard: Long,
        /** The Peers it announced on its Links. */
        val neighbours: Set<PeerId>,
        /** When it last showed it decodes v2 packets; as bitchat, that counts for 60 s. */
        var spokeV2At: Long?,
    ) {
        fun speaksV2(now: Long) = spokeV2At.let { it != null && now - it <= REACHABLE_FOR }
    }

    /**
     * The shortest path to [to] over at most [MAX_ROUTE_HOPS] other Peers, as bitchat's
     * `MeshTopologyTracker`: only edges both ends announced in the last 60 s, and only through
     * Peers that decode v2 packets. Returns the hops between us and [to], or null.
     */
    private fun shortestPath(to: PeerId): List<PeerId>? {
        fun neighboursOf(peer: PeerId): Set<PeerId> = when (peer) {
            self.peerId -> linkPeers.values.toSet()
            else -> peers[peer]?.takeIf { now - it.lastHeard <= REACHABLE_FOR }?.neighbours.orEmpty()
        }
        val cameFrom = mutableMapOf<PeerId, PeerId>()
        var frontier = listOf(self.peerId)
        repeat(MAX_ROUTE_HOPS + 1) {
            frontier = frontier.flatMap { from ->
                neighboursOf(from).filter { next ->
                    next != self.peerId && next !in cameFrom && peers[next]?.speaksV2(now) == true &&
                        from in neighboursOf(next) && cameFrom.put(next, from) == null
                }
            }
            if (to in cameFrom) {
                return generateSequence(cameFrom[to]) { cameFrom[it] }.takeWhile { it != self.peerId }.toList().reversed()
            }
        }
        return null
    }

    /** As bitchat: a routed send with no packet back from the Peer in 10 s floods to it for 60 s. */
    private fun routeAllowed(to: PeerId): Boolean {
        val sentAt = routedSendsAwaitingReply[to]
        if (sentAt != null && now - sentAt > ROUTE_CONFIRM_WITHIN) {
            routedSendsAwaitingReply.remove(to)
            floodUntil[to] = now + FLOOD_AFTER_ROUTE_FAILS
        }
        val until = floodUntil[to] ?: return true
        if (now < until) return false
        floodUntil.remove(to)
        return true
    }

    private companion object {
        const val REACHABLE_FOR = 60_000L

        const val SYNC_EVERY = 15_000L
        const val SYNC_REPLY_WITHIN = 30_000L
        const val SYNC_ANSWER_WINDOW = 30_000L
        const val SYNC_ANSWERS_PER_WINDOW = 8

        /** Source routes use at most this many Peers between us and the recipient, as bitchat. */
        const val MAX_ROUTE_HOPS = 4
        const val ROUTE_CONFIRM_WITHIN = 10_000L
        const val FLOOD_AFTER_ROUTE_FAILS = 60_000L

        /** How long a packet sent to a Peer with no Link waits for one. */
        const val HOLD_FOR = 60_000L

        /** With this many Links a relayed broadcast's TTL is capped at [DENSE_TTL], as bitchat does. */
        const val DENSE_LINKS = 6
        const val DENSE_TTL = 5

        /** With this many Links or fewer every Relay goes out: no subset and no cancelling. */
        const val FEW_LINKS = 2

        /** bitchat's noiseHandshake: relayed faster than other directed packets, so sessions set up quickly. */
        const val TYPE_NOISE_HANDSHAKE = 0x10

        /** Packets more than 2 minutes from our clock are dropped. */
        const val MAX_CLOCK_SKEW = 120_000L

        /**
         * Broadcast types that always go on every Link, as in bitchat: announce (it binds a Link),
         * fragment, requestSync, nostrCarrier and voiceFrame (never repaired by catch-up).
         */
        val EVERY_LINK_TYPES = setOf(Packet.TYPE_ANNOUNCE, 0x20, Packet.TYPE_REQUEST_SYNC, 0x28, 0x29)

        /** fragment, nostrCarrier and voiceFrame: bitchat never cancels their Relays. */
        val NEVER_CANCELLED_TYPES = setOf(0x20, 0x28, 0x29)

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
    /** A verified packet for this phone: a Nearby post, or a packet addressed to it. */
    class PacketReceived(val packet: Packet) : MeshEvent
    data class PeerReachable(val peer: Peer) : MeshEvent
    data class PeerGone(val peerId: PeerId) : MeshEvent
    data class PeerCount(val count: Int) : MeshEvent
}

data class Peer(val id: PeerId, val nickname: String)
