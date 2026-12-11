package app.neel.mesh

import com.ionspin.kotlin.crypto.hash.Hash
import kotlin.random.Random

/**
 * The Mesh core: a single-threaded state machine that moves packets between Links.
 *
 * In: radio on or off, devices found by scanning, Link events, bytes received on a Link, a write
 * done on a Link, [tick] with the current time, [sendBroadcast] and [sendToPeer].
 * Out: [RadioCommand]s to [radio] and [MeshEvent]s to [events].
 *
 * It never reads the clock (time arrives only through [tick]) and holds no private key: it signs
 * and verifies through the functions it is given (ADR-0005). [self] is null while the Identity is
 * locked: the core then relays other Peers' packets but sends nothing of its own, and announces on
 * the first [tick] after it unlocks. Not thread-safe: call it from one thread.
 */
class MeshCore(
    private val self: () -> LocalPeer?,
    private val sign: (data: ByteArray) -> ByteArray,
    private val verify: (signature: ByteArray, data: ByteArray, signingKey: ByteArray) -> Boolean,
    private val radio: (RadioCommand) -> Unit,
    private val events: (MeshEvent) -> Unit,
    /** The signing key Identity pinned for a Noise key, if it knows one, e.g. from before a restart. */
    private val pinnedSigningKey: (noisePublicKey: ByteArray) -> ByteArray? = { null },
) {
    /** The time of the last [tick], in milliseconds since the epoch. */
    private var now = 0L

    /** Connected Links, by the adapter's ID, in the order they came up. */
    private val links = mutableSetOf<String>()

    /** Links the other device opened to us; every other Link is one we connected out. */
    private val incoming = mutableSetOf<String>()

    /** The last signal strength (RSSI, dBm) heard from each Link's device, where the adapter knows it. */
    private val signal = mutableMapOf<String, Int>()

    /** Devices we asked to connect to, with when we asked. A Link we connect out to has the device's ID. */
    private val connecting = mutableMapOf<String, Long>()
    private var lastConnectAt = Long.MIN_VALUE / 2

    /** Devices not to connect to until the time given. */
    private val ignoredUntil = mutableMapOf<String, Long>()

    private var radioOn = true

    /** Each Link's send queue: the adapter gets one write at a time per Link and says when it is done. */
    private val queues = mutableMapOf<String, SendQueue>()

    /** Bytes received on each Link in the current second, with when that second began. */
    private val input = mutableMapOf<String, Pair<Long, Int>>()

    /** How many broadcasts each verified sender may still have relayed, and when that was counted. */
    private val relayTokens = mutableMapOf<PeerId, Pair<Double, Long>>()

    /** The most bytes one write can carry on each Link; bigger packets go as fragments. */
    private val writeSizes = mutableMapOf<String, Int>()

    /** Packets of the types Neel shows, being rebuilt from their fragments. */
    private val fragments = FragmentAssembler()

    /** The Peer at the other end of each Link: the sender of a verified announce that arrived on it unrelayed. */
    private val linkPeers = mutableMapOf<String, PeerId>()

    /** IDs of packets already handled, so each is shown and relayed at most once. */
    private val seen = PacketIdCache()

    /** Broadcasts kept for neighbours that missed them. */
    private val catchUp = CatchUpStore()

    /** When we last asked the Peer on each Link for missed broadcasts, so its replies may be old. */
    private val syncAskedAt = mutableMapOf<String, Long>()

    /** Until when Nearby shows "catching up"; see [MeshEvent.Connection]. */
    private var catchingUpUntil = 0L
    private var connection = MeshEvent.Connection(0, false)

    /** Caught-up posts from authors we have no announce for yet, and when they came; see [MAX_AWAITING_ANNOUNCE]. */
    private val awaitingAnnounce = mutableListOf<Pair<Long, Packet>>()

    /** Links that just came up or whose Peer was just bound, and when to ask them for missed broadcasts, ahead of the next round. */
    private val firstSyncAt = mutableMapOf<String, Long>()

    /** When we answered each Link's recent sync requests, to limit how often it can ask. */
    private val syncAnsweredAt = mutableMapOf<String, MutableList<Long>>()
    private var nextSyncAt = 0L

    /** Relays waiting for their delay to pass, by packet ID. */
    private val scheduledRelays = mutableMapOf<String, ScheduledRelay>()

    /** Packets sent to a Peer while this phone had no Link, with when they were sent. */
    private val held = mutableListOf<Pair<Long, Packet>>()

    /** Every Peer heard since launch. Memory only: nothing about Peers is ever written to storage. */
    private val peers = mutableMapOf<PeerId, PeerEntry>()

    /** When a source-routed send to a Peer went out with no packet from that Peer since. */
    private val routedSendsAwaitingReply = mutableMapOf<PeerId, Long>()

    /** Peers whose route failed: sends to them flood until the time given. */
    private val floodUntil = mutableMapOf<PeerId, Long>()

    private var reachable = emptyMap<PeerId, String>()
    private var nextAnnounceAt = 0L
    private var wasLocked = true

    /** This phone's Peer ID, or null while the Identity is locked. */
    private val ownId: PeerId? get() = self()?.peerId

    /** Advances time: sends Relays and the announce when due, and drops Peers that went silent. */
    fun tick(now: Long) {
        this.now = now
        if (wasLocked && self() != null) {
            wasLocked = false
            nextAnnounceAt = now
        }
        timeOutConnects()
        dropStalledLinks()
        relayTokens.entries.removeAll { (_, bucket) -> tokens(bucket) >= RELAY_BURST }
        held.removeAll { (sentAt, _) -> now - sentAt > HOLD_FOR }
        awaitingAnnounce.removeAll { (at, _) -> now - at > AWAIT_ANNOUNCE_FOR }
        fragments.expire(now)
        sendDueRelays()
        if (now >= nextSyncAt) {
            askForMissedBroadcasts(sendingLinks(except = null))
            nextSyncAt = now + SYNC_EVERY
            firstSyncAt.clear()
        }
        val firstDue = firstSyncAt.filterValues { now >= it }.keys
        if (firstDue.isNotEmpty()) {
            // A second Link to the same Peer isn't asked twice.
            askForMissedBroadcasts(sendingLinks(except = null).filter { it in firstDue })
            catchingUpUntil = maxOf(catchingUpUntil, now + CATCHING_UP_FOR)
            firstSyncAt.keys.removeAll(firstDue)
        }
        if (now >= nextAnnounceAt) {
            announcePacket()?.let { for (link in sendingLinks(except = null)) enqueue(link, SendQueue.PRIORITY_CONTROL, listOf(it)) }
            nextAnnounceAt = now + announceInterval()
        }
        updateReachable()
    }

    /**
     * Bluetooth turned on or off, or permission was granted or revoked. Off drops every Link, so the
     * Peer count reads 0; on asks the adapter to advertise and scan, and announces on the next [tick].
     */
    fun radioChanged(on: Boolean) {
        radioOn = on
        events(MeshEvent.Radio(on))
        if (on) {
            radio(RadioCommand.Start)
            nextAnnounceAt = now
            return
        }
        for (device in connecting.keys) radio(RadioCommand.Disconnect(device))
        connecting.clear()
        for (link in links.toList()) linkDisconnected(link)
    }

    /**
     * A scan found [deviceId], advertising the Mesh's service at [rssi] dBm. Connects to it while
     * fewer than [MAX_OUTGOING] Links are out or connecting; when full, only if it is at least
     * [STRONGER_BY] dB stronger than the weakest Link out, which is then dropped. Connects go at
     * most one per [CONNECT_EVERY], as bitchat. A device already linked just updates its signal.
     */
    fun deviceFound(deviceId: String, rssi: Int) {
        if (deviceId in links) signal[deviceId] = rssi
        if (!radioOn || deviceId in links || deviceId in connecting) return
        if (now < (ignoredUntil[deviceId] ?: 0) || now - lastConnectAt < CONNECT_EVERY) return
        if (outgoingCount() >= MAX_OUTGOING) {
            val weakest = links.filter { it !in incoming }.minByOrNull { signal[it] ?: Int.MIN_VALUE } ?: return
            if (rssi < (signal[weakest] ?: Int.MIN_VALUE) + STRONGER_BY) return
            drop(weakest, ignoreFor = IGNORE_AFTER_WEAK_DROP)
        }
        connecting[deviceId] = now
        lastConnectAt = now
        signal[deviceId] = rssi
        radio(RadioCommand.Connect(deviceId))
    }

    /**
     * A Link came up; one write on it carries at most [writeSize] bytes. It must be reported before
     * any bytes arrive on it. A Link we connected out has the device's ID; an incoming Link needs an
     * ID no outgoing Link can have, since one device may hold a Link each way.
     *
     * A Link that comes up while the radio is off, or that we didn't ask for from a device we are
     * ignoring (a connect that came up after it timed out, a device we just dropped connecting back
     * in), is disconnected, as is one out we didn't ask for (a restored or background connect) when
     * [MAX_OUTGOING] are already out. When [MAX_INCOMING] Links are already in, the weakest of them and this
     * one is dropped; a signal the adapter doesn't know counts as weakest, and on a tie this one goes.
     */
    fun linkConnected(linkId: String, writeSize: Int = DEFAULT_WRITE_SIZE, incoming: Boolean = false, rssi: Int? = null) {
        val asked = connecting.remove(linkId) != null
        val unaskedOverCap = !asked && !incoming && linkId !in links && outgoingCount() >= MAX_OUTGOING
        if (!radioOn || (!asked && now < (ignoredUntil[linkId] ?: 0)) || unaskedOverCap) {
            signal.remove(linkId)
            radio(RadioCommand.Disconnect(linkId))
            return
        }
        if (rssi != null) signal[linkId] = rssi
        if (incoming) {
            val others = links.filter { it in this.incoming && it != linkId }
            if (others.size >= MAX_INCOMING) {
                val weakest = others.minBy { signal[it] ?: Int.MIN_VALUE }
                if ((signal[linkId] ?: Int.MIN_VALUE) <= (signal[weakest] ?: Int.MIN_VALUE)) {
                    signal.remove(linkId)
                    radio(RadioCommand.Disconnect(linkId))
                    return
                }
                drop(weakest, ignoreFor = IGNORE_AFTER_WEAK_DROP)
            }
            this.incoming += linkId
        }
        links += linkId
        writeSizes[linkId] = writeSize
        queues.getOrPut(linkId) { SendQueue() }
        firstSyncAt[linkId] = now + FIRST_SYNC_AFTER
        announcePacket()?.let { enqueue(linkId, SendQueue.PRIORITY_CONTROL, listOf(it)) }
        for ((_, packet) in held) write(listOf(linkId), packet, packet.encode() ?: continue)
        held.clear()
        updateReachable()
    }

    /** The adapter learned a Link's write size after reporting it, e.g. once the other side changed its MTU. */
    fun writeSizeChanged(linkId: String, writeSize: Int) {
        if (linkId in links) writeSizes[linkId] = writeSize
    }

    /** A Link went down, or a connect we asked for failed. The device is ignored for a few seconds. */
    fun linkDisconnected(linkId: String) {
        if (connecting.remove(linkId) != null) signal.remove(linkId)
        ignore(linkId, IGNORE_AFTER_DISCONNECT)
        if (!links.remove(linkId)) return
        incoming.remove(linkId)
        signal.remove(linkId)
        queues.remove(linkId)
        input.remove(linkId)
        writeSizes.remove(linkId)
        linkPeers.remove(linkId)
        syncAskedAt.remove(linkId)
        firstSyncAt.remove(linkId)
        syncAnsweredAt.remove(linkId)
        updateReachable()
    }

    /** Connects that got no Link in [CONNECT_TIMEOUT] are cancelled, and the device is ignored for a while. */
    private fun timeOutConnects() {
        for ((device, askedAt) in connecting.toList()) {
            if (now - askedAt < CONNECT_TIMEOUT) continue
            connecting.remove(device)
            signal.remove(device)
            ignore(device, IGNORE_AFTER_TIMEOUT)
            radio(RadioCommand.Disconnect(device))
        }
    }

    /** A Link whose queue made no progress for [SendQueue.STALL_AFTER] is dropped, freeing its slot. */
    private fun dropStalledLinks() {
        for ((link, queue) in queues.toList()) {
            queue.expire(now)
            if (queue.stalled(now)) drop(link, ignoreFor = IGNORE_AFTER_STALL)
        }
    }

    /** The adapter finished the last write on [linkId] and can take the next. */
    fun writeDone(linkId: String) {
        val queue = queues[linkId] ?: return
        queue.inFlight = false
        queue.progressAt = now
        drain(linkId)
    }

    /** Queues one packet's [parts] (its fragments, or itself) on [linkId]. */
    private fun enqueue(linkId: String, priority: Int, parts: List<ByteArray>) {
        val queue = queues[linkId] ?: return
        queue.add(priority, parts, now)
        drain(linkId)
    }

    private fun drain(linkId: String) {
        val queue = queues[linkId] ?: return
        if (queue.inFlight) return
        val bytes = queue.next(now) ?: return
        queue.inFlight = true
        radio(RadioCommand.Write(linkId, bytes))
    }

    /**
     * The queue class of [packet] (fragments by the type they carry): announces and our handshakes,
     * then Direct Messages, Group messages, relayed handshakes and our other packets, own Nearby
     * posts, relayed Nearby posts, and last other relayed bitchat types (NFR-8). Catch-up replies
     * are queued below all of these by their caller.
     */
    private fun priorityOf(packet: Packet): Int {
        val type = if (packet.type == Packet.TYPE_FRAGMENT) packet.fragmentOriginalType() ?: packet.type else packet.type
        val own = PeerId(packet.senderId) == ownId
        return when {
            type == Packet.TYPE_ANNOUNCE || (type == TYPE_NOISE_HANDSHAKE && own) -> SendQueue.PRIORITY_CONTROL
            type == TYPE_NOISE_HANDSHAKE || type == TYPE_NOISE_ENCRYPTED || type == Packet.TYPE_GROUP_MESSAGE -> SendQueue.PRIORITY_PRIVATE
            type == Packet.TYPE_MESSAGE -> if (own) SendQueue.PRIORITY_OWN_POST else SendQueue.PRIORITY_RELAYED_POST
            own -> SendQueue.PRIORITY_PRIVATE
            else -> SendQueue.PRIORITY_OTHER
        }
    }

    private fun outgoingCount() = connecting.size + links.count { it !in incoming }

    /** Asks the adapter to drop [linkId]; its device is ignored for [ignoreFor] once it is down. */
    private fun drop(linkId: String, ignoreFor: Long) {
        ignore(linkId, ignoreFor)
        radio(RadioCommand.Disconnect(linkId))
        linkDisconnected(linkId)
    }

    private fun ignore(deviceId: String, millis: Long) {
        ignoredUntil[deviceId] = maxOf(ignoredUntil[deviceId] ?: 0, now + millis)
        ignoredUntil.entries.removeAll { it.value <= now }
    }

    /**
     * Checks a packet, delivers it if it is for this phone, and relays it once (FR-5).
     * Types Neel does not show are only relayed; unknown types are dropped, as bitchat does.
     */
    fun bytesReceived(linkId: String, bytes: ByteArray) {
        // Bytes still arriving on a Link we dropped, or before the adapter reported it, are ignored.
        if (linkId !in links) return
        // At most 20 KB a second per Link, dropped before parsing (NFR-8).
        val (since, count) = input[linkId]?.takeIf { now - it.first < 1_000 } ?: (now to 0)
        if (count + bytes.size > MAX_INPUT_PER_SECOND) return
        input[linkId] = since to count + bytes.size
        receive(linkId, Packet.decode(bytes) ?: return)
    }

    private fun receive(linkId: String, packet: Packet) {
        val sender = PeerId(packet.senderId)
        if (sender == ownId) return receiveOwnPost(packet)
        if (packet.type !in BITCHAT_TYPES) return
        // A reply to our sync request may be hours old, but never from the future.
        val solicited = packet.isRsr && packet.ttl == 0 && syncAskedAt[linkId]?.let { now - it <= SYNC_REPLY_WITHIN } == true
        if (packet.timestamp > now + MAX_CLOCK_SKEW || (packet.timestamp < now - MAX_CLOCK_SKEW && !solicited)) return
        if (solicited) catchingUpUntil = maxOf(catchingUpUntil, now + CATCHING_UP_AFTER_REPLY)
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
        } else if (packet.type == Packet.TYPE_FRAGMENT) {
            // Fragments are unsigned: the packet they rebuild is checked like any other.
            verified = false
            reassemble(linkId, packet)
        } else {
            val signingKey = peers[sender]?.signingKey
            // bitchat sends Noise and Group message packets unsigned, since what they carry is
            // authenticated inside; a signature that is there must hold.
            val mustBeSigned = packet.type !in UNSIGNED_TYPES || packet.signature != null
            if (signingKey != null && mustBeSigned && !hasValidSignature(packet, signingKey)) return
            verified = signingKey != null
            val forMe = ownId != null && packet.recipientId?.let { PeerId(it) } == ownId
            // Only what Messaging handles goes up: Noise packets for this phone, Nearby posts, and
            // Group messages, from anyone, since their sender is checked inside.
            val deliver = (forMe && packet.type in NOISE_TYPES) || (packet.type == Packet.TYPE_MESSAGE && packet.isBroadcast())
            val groupMessage = packet.type == Packet.TYPE_GROUP_MESSAGE && packet.isBroadcast()
            if ((verified && deliver) || groupMessage) {
                events(MeshEvent.PacketReceived(packet))
            } else if (deliver && packet.isRsr) {
                // A caught-up post can come before its author's announce, live or caught up: held briefly.
                awaitingAnnounce += now to packet
                if (awaitingAnnounce.size > MAX_AWAITING_ANNOUNCE) awaitingAnnounce.removeAt(0)
            }
            // As bitchat, only the Peer on this Link may ask, since a reply can replay the whole store.
            if (packet.type == Packet.TYPE_REQUEST_SYNC && packet.ttl == 0 && (forMe || packet.isBroadcast()) &&
                verified && linkPeers[linkId] == sender
            ) answerSync(linkId, packet.payload)
        }
        seen.add(id, now)
        if (verified) catchUp.add(packet, now)
        // Any live packet from a Peer shows a route to it works (bitchat's route confirmation); a
        // catch-up reply may be hours old.
        if (!packet.isRsr) {
            routedSendsAwaitingReply.remove(sender)
            if (packet.version >= 2) peers[sender]?.spokeV2At = now
        }
        scheduleRelay(id, linkId, packet)
    }

    /**
     * Our own Nearby post coming back in a catch-up reply, as after a restart, when Nearby, kept only
     * in memory, has lost it: shown again, and kept to be served on. Only if this phone signed it.
     */
    private fun receiveOwnPost(packet: Packet) {
        if (packet.type != Packet.TYPE_MESSAGE || !packet.isBroadcast() || !packet.isRsr) return
        val id = packet.id().toHex()
        val me = self() ?: return
        if (id in seen || !hasValidSignature(packet, me.signingPublicKey)) return
        seen.add(id, now)
        catchUp.add(packet, now)
        events(MeshEvent.PacketReceived(packet))
    }

    /**
     * Feeds a packet to [receive] once all its fragments are in, if Neel shows its type; other
     * types are only relayed fragment by fragment (NFR-6). As bitchat, the rebuilt packet must be
     * the type its fragments claimed, and it gets TTL 0: its fragments are what is relayed.
     */
    private fun reassemble(linkId: String, fragment: Packet) {
        val claimedType = fragment.fragmentOriginalType() ?: return
        // Another Peer's directed packet could never be delivered here, so it isn't worth the memory.
        val forMe = ownId != null && fragment.recipientId?.let { PeerId(it) } == ownId
        if (claimedType !in REASSEMBLED_TYPES || !(forMe || fragment.isBroadcast())) return
        val packet = Packet.decode(fragments.add(fragment, now) ?: return) ?: return
        if (packet.type == claimedType) receive(linkId, packet.copy(ttl = 0))
    }

    /** Signs a broadcast of [type] carrying [payload], sends it on the Links [linksFor] picks and returns it; null while locked. */
    fun sendBroadcast(type: Int, payload: ByteArray): Packet? {
        val from = ownId ?: return null
        val packet = signed(Packet(type, from.toBytes(), now, payload)) ?: return null
        val bytes = packet.encode() ?: return null
        val id = packet.id().toHex()
        seen.add(id, now)
        catchUp.add(packet, now)
        write(linksFor(packet, id, except = null), packet, bytes)
        return packet
    }

    /**
     * Every 15 s, and 1 s after a Link comes up or its Peer is first bound (as bitchat iOS), sends each
     * of [links]' Peer a filter of the broadcasts we hold (bitchat's `requestSync`, never relayed); it
     * sends back the ones we lack. A Link whose Peer hasn't announced yet is asked unaddressed, as
     * bitchat's rounds are: after our app restarts, iOS keeps the connection, so the other phone sees
     * no new Link and may not announce for 19 s.
     */
    private fun askForMissedBroadcasts(links: Collection<String>) {
        val from = ownId ?: return
        if (links.isEmpty()) return
        // Announces count as newest, so a full filter still lists them: they skip its cursor, and an
        // hours-old one left out would be sent back every round.
        val held = catchUp.fresh(now).map { it.id to if (it.packet.type == Packet.TYPE_ANNOUNCE) now else it.packet.timestamp }
        val request = SyncRequest.of(held).encode()
        for (link in links) {
            val packet = signed(Packet(Packet.TYPE_REQUEST_SYNC, from.toBytes(), now, request, ttl = 0, recipientId = linkPeers[link]?.toBytes()))
            enqueue(link, SendQueue.PRIORITY_PRIVATE, listOf(packet?.encode() ?: continue))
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
            val reply = stored.packet.copy(ttl = 0, isRsr = true)
            write(listOf(linkId), reply, reply.encode() ?: continue, SendQueue.PRIORITY_CATCH_UP)
        }
    }

    /**
     * Signs [payload] of [type] for the Peer [to], sends it and returns it. It goes on the Peer's Link
     * if there is one, else along the [shortestPath] (as a v2 packet), else on every Link. With no
     * Link it is held for [HOLD_FOR] and sent on the first Link that comes up. Like everything sent,
     * it goes as fragments on a Link it doesn't fit in one write. Null while locked.
     */
    fun sendToPeer(to: PeerId, type: Int, payload: ByteArray): Packet? {
        val from = ownId ?: return null
        val route = if (links.isEmpty() || to in linkPeers.values || !routeAllowed(to)) null else shortestPath(to)
        if (route != null) routedSendsAwaitingReply.getOrPut(to) { now }
        val unsigned = Packet(type, from.toBytes(), now, payload, recipientId = to.toBytes())
        val packet = signed(
            if (route == null) unsigned else unsigned.copy(version = 2, route = route.map { it.toBytes() }),
        ) ?: return null
        val bytes = packet.encode() ?: return null
        val id = packet.id().toHex()
        seen.add(id, now)
        if (links.isEmpty()) held += now to packet
        write(linksFor(packet, id, except = null), packet, bytes)
        return packet
    }

    private fun announcePacket(): ByteArray? {
        val me = self() ?: return null
        val neighbours = linkPeers.values.distinct()
        val payload = Announcement(me.nickname, me.noisePublicKey, me.signingPublicKey, neighbours).encode() ?: return null
        val packet = signed(Packet(Packet.TYPE_ANNOUNCE, me.peerId.toBytes(), now, payload)) ?: return null
        // As bitchat: kept for catch-up too, so a phone that asks before hearing it live can still
        // check our posts.
        catchUp.add(packet, now)
        return packet.encode()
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
        if (PeerId.of(announcement.noisePublicKey) != peerId) return false
        val pinned = peers[peerId]?.signingKey ?: pinnedSigningKey(announcement.noisePublicKey)
        if (pinned != null && !pinned.contentEquals(announcement.signingPublicKey)) return false
        if (!hasValidSignature(packet, announcement.signingPublicKey)) return false
        // A catch-up reply may carry the announce of a Peer who left hours ago: heard when it was sent,
        // and ignored if we have heard from them since, so it can't bring back an old Nickname.
        val previous = peers[peerId]
        if (packet.isRsr && previous != null && previous.lastHeard >= packet.timestamp) return true
        val heard = if (packet.isRsr) minOf(packet.timestamp, now) else now
        peers[peerId] = PeerEntry(
            announcement.signingPublicKey, announcement.nickname, lastHeard = heard,
            neighbours = announcement.neighbours.toSet() - peerId,
            spokeV2At = if (announcement.hasCapabilities) heard else previous?.spokeV2At,
        )
        if (packet.ttl >= Packet.TTL && linkPeers.put(linkId, peerId) != peerId && linkId !in syncAskedAt) firstSyncAt[linkId] = now + FIRST_SYNC_AFTER
        events(MeshEvent.PeerAnnounced(peerId, announcement.nickname, announcement.noisePublicKey, announcement.signingPublicKey))
        val theirs = awaitingAnnounce.filter { (_, post) -> PeerId(post.senderId) == peerId }
        awaitingAnnounce.removeAll(theirs)
        for ((_, post) in theirs) {
            if (!hasValidSignature(post, announcement.signingPublicKey)) continue
            events(MeshEvent.PacketReceived(post))
            catchUp.add(post, now)
        }
        updateReachable()
        return true
    }

    /**
     * Schedules [packet] to go on with TTL − 1 (see [linksFor]), unless it was for this phone or has
     * run out of hops. As bitchat's `RelayController`: a Noise handshake waits 10–35 ms and a directed
     * packet of [FAST_DIRECTED_TYPES] 20–60 ms, with no TTL cap. Anything else has its TTL capped in
     * a dense spot; a fragment then waits 8–25 ms, and the rest longer with more Links.
     * Broadcasts other than announces and fragments pass their sender's token bucket first. A known
     * Peer's packets carry its signature, so a forged sender ID can't use up its tokens.
     */
    private fun scheduleRelay(id: String, fromLink: String, packet: Packet) {
        if (packet.type == Packet.TYPE_REQUEST_SYNC) return // link-local in bitchat
        if (ownId != null && packet.recipientId?.let { PeerId(it) } == ownId) return
        var ttl = minOf(packet.ttl, Packet.TTL)
        if (ttl <= 1) return
        val bucketed = packet.isBroadcast() && packet.type != Packet.TYPE_ANNOUNCE && packet.type != Packet.TYPE_FRAGMENT
        if (bucketed && !takeRelayToken(PeerId(packet.senderId))) return
        val fastDirected = !packet.isBroadcast() && packet.type in FAST_DIRECTED_TYPES
        if (links.size >= DENSE_LINKS && !fastDirected && packet.type != TYPE_NOISE_HANDSHAKE) ttl = minOf(ttl, DENSE_TTL)
        val delay = when {
            packet.type == TYPE_NOISE_HANDSHAKE -> Random.nextLong(10, 36)
            fastDirected -> Random.nextLong(20, 61)
            packet.type == Packet.TYPE_FRAGMENT -> Random.nextLong(8, 26)
            else -> broadcastDelay()
        }
        scheduledRelays[id] = ScheduledRelay(now + delay, fromLink, packet.copy(ttl = ttl - 1))
    }

    /** A sender's bucket (NFR-8): [RELAY_BURST] broadcasts at once, then one per [RELAY_REFILL_EVERY] (NFR-8). */
    private fun takeRelayToken(sender: PeerId): Boolean {
        val tokens = relayTokens[sender]?.let(::tokens) ?: RELAY_BURST
        if (tokens < 1) return false
        relayTokens[sender] = (tokens - 1) to now
        return true
    }

    private fun tokens(bucket: Pair<Double, Long>): Double =
        minOf(RELAY_BURST, bucket.first + (now - bucket.second).toDouble() / RELAY_REFILL_EVERY)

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
            write(linksFor(relay.packet, id, except = relay.fromLink), relay.packet, bytes)
        }
    }

    /**
     * Writes [packet] ([bytes] encoded) on [to]. If it is bigger than the smallest of their write
     * sizes it goes as fragments, the same set on each Link, as bitchat. Fragments are never split again.
     */
    private fun write(to: List<String>, packet: Packet, bytes: ByteArray, priority: Int = priorityOf(packet)) {
        if (to.isEmpty()) return
        val writeSize = to.minOf { writeSizes[it] ?: DEFAULT_WRITE_SIZE }
        val parts = if (bytes.size <= writeSize || packet.type == Packet.TYPE_FRAGMENT) listOf(bytes) else {
            packet.fragments(packet.fragmentChunkSize(writeSize)).mapNotNull { it.encode() }
        }
        for (link in to) enqueue(link, priority, parts)
    }

    /**
     * The Links a packet goes on, as bitchat's `BLEFanoutSelector`: a broadcast goes to a subset of
     * about log2 of the Links, the same for every copy of a packet. Neighbours' Relays reach the rest.
     * A directed packet goes only on the next hop's Link when there is one (nowhere if that is the
     * Link it came in on), else on every Link.
     */
    @OptIn(ExperimentalUnsignedTypes::class)
    private fun linksFor(packet: Packet, id: String, except: String?): List<String> {
        val allowed = sendingLinks(except)
        if (!packet.isBroadcast()) {
            val next = nextHop(packet)
            val toNext = links.filter { linkPeers[it] == next }
            if (toNext.isEmpty()) return allowed
            return if (except in toNext) emptyList() else listOf(toNext.first())
        }
        if (packet.type in EVERY_LINK_TYPES) return allowed
        val count = allowed.size
        // Bit length of count − 1, plus one: ceil(log2(count)) + 1, as bitchat.
        val size = if (count <= FEW_LINKS) count else minOf(count, 33 - (count - 1).countLeadingZeroBits())
        return allowed.sortedBy { Hash.sha256("$id::$it".encodeToByteArray().asUByteArray()).asByteArray().toHex() }.take(size)
    }

    /**
     * Every Link but [except], with two Links to the same Peer collapsed to the first that came up.
     * The Peer on [except] already has the packet, so none of its Links count.
     */
    private fun sendingLinks(except: String?): List<String> {
        val from = except?.let { linkPeers[it] }
        return links.filter { it != except && (from == null || linkPeers[it] != from) }.distinctBy { linkPeers[it] ?: it }
    }

    /**
     * Where a directed packet goes next: along its source route if this phone is on it (or sent it),
     * else straight to the recipient. With no Link to that Peer the packet floods, as bitchat.
     */
    private fun nextHop(packet: Packet): PeerId {
        val recipient = PeerId(packet.recipientId!!)
        val route = packet.route.map { PeerId(it) }
        if (route.isEmpty()) return recipient
        val me = ownId
        val at = if (me == null) -1 else route.indexOf(me)
        return when {
            at == -1 -> if (me != null && PeerId(packet.senderId) == me) route.first() else recipient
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
        val phones = sendingLinks(except = null).size
        val connected = MeshEvent.Connection(phones, phones > 0 && (firstSyncAt.isNotEmpty() || now < catchingUpUntil))
        if (connected != connection) {
            connection = connected
            events(connected)
        }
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
        val me = ownId ?: return null
        fun neighboursOf(peer: PeerId): Set<PeerId> = when (peer) {
            me -> linkPeers.values.toSet()
            else -> peers[peer]?.takeIf { now - it.lastHeard <= REACHABLE_FOR }?.neighbours.orEmpty()
        }
        val cameFrom = mutableMapOf<PeerId, PeerId>()
        var frontier = listOf(me)
        repeat(MAX_ROUTE_HOPS + 1) {
            frontier = frontier.flatMap { from ->
                neighboursOf(from).filter { next ->
                    next != me && next !in cameFrom && peers[next]?.speaksV2(now) == true &&
                        from in neighboursOf(next) && cameFrom.put(next, from) == null
                }
            }
            if (to in cameFrom) {
                return generateSequence(cameFrom[to]) { cameFrom[it] }.takeWhile { it != me }.toList().reversed()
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

        /** Links we connect out, and Links other devices open to us, as bitchat's central cap. */
        const val MAX_OUTGOING = 6
        const val MAX_INCOMING = 6

        /** A new device must beat the weakest Link by this much to replace it, so two similar ones don't swap back and forth. */
        const val STRONGER_BY = 10

        /** As bitchat: connects at most every 0.5 s, time out after 8 s; then the device is ignored 15 s. */
        const val CONNECT_EVERY = 500L
        const val CONNECT_TIMEOUT = 8_000L
        const val IGNORE_AFTER_TIMEOUT = 15_000L
        const val IGNORE_AFTER_DISCONNECT = 3_000L
        const val IGNORE_AFTER_WEAK_DROP = 30_000L
        const val IGNORE_AFTER_STALL = 30_000L

        const val MAX_INPUT_PER_SECOND = 20 * 1024

        /** Relayed broadcasts per verified sender: 10 at once, then one per 10 s (360/h, against 30/h in a burst). */
        const val RELAY_BURST = 10.0
        const val RELAY_REFILL_EVERY = 10_000L

        const val SYNC_EVERY = 15_000L
        const val FIRST_SYNC_AFTER = 1_000L
        const val AWAIT_ANNOUNCE_FOR = 30_000L
        const val CATCHING_UP_FOR = 3_000L
        const val CATCHING_UP_AFTER_REPLY = 1_000L
        const val MAX_AWAITING_ANNOUNCE = 200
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
        const val TYPE_NOISE_HANDSHAKE = Packet.TYPE_NOISE_HANDSHAKE
        const val TYPE_NOISE_ENCRYPTED = Packet.TYPE_NOISE_ENCRYPTED

        /** A Link's write size until the adapter reports one: bitchat's default fragment size plus framing. */
        const val DEFAULT_WRITE_SIZE = 512

        /** noiseHandshake and noiseEncrypted: the only packets for this phone that go up to Messaging. */
        val NOISE_TYPES = setOf(TYPE_NOISE_HANDSHAKE, TYPE_NOISE_ENCRYPTED)

        /** Types bitchat sends unsigned. */
        val UNSIGNED_TYPES = NOISE_TYPES + Packet.TYPE_GROUP_MESSAGE

        /** Types Neel shows, so rebuilds from fragments: Nearby posts, Noise packets and Group messages. */
        val REASSEMBLED_TYPES = setOf(Packet.TYPE_MESSAGE, TYPE_NOISE_HANDSHAKE, TYPE_NOISE_ENCRYPTED, Packet.TYPE_GROUP_MESSAGE)

        /**
         * Directed types bitchat relays in 20–60 ms with no TTL cap: noiseEncrypted, courierEnvelope,
         * ping, pong, nostrCarrier and fragment.
         */
        val FAST_DIRECTED_TYPES = setOf(TYPE_NOISE_ENCRYPTED, 0x04, 0x26, 0x27, 0x28, Packet.TYPE_FRAGMENT)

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
    val peerId: PeerId = PeerId.of(noisePublicKey)
}

/** What the Mesh core asks the radio adapter to do. */
sealed interface RadioCommand {
    /** Advertise the Mesh's service and scan for it. */
    data object Start : RadioCommand

    /** Connect out to a device found by scanning; the Link that comes up has [deviceId] as its ID. */
    data class Connect(val deviceId: String) : RadioCommand

    /** Drop a Link, or cancel a connect that hasn't come up. */
    data class Disconnect(val linkId: String) : RadioCommand

    class Write(val linkId: String, val bytes: ByteArray) : RadioCommand
}

/** What the Mesh core reports to the rest of the app. */
sealed interface MeshEvent {
    /** A verified packet for this phone: a Nearby post, or a packet addressed to it. */
    class PacketReceived(val packet: Packet) : MeshEvent
    data class PeerReachable(val peer: Peer) : MeshEvent

    /** A verified announce, with the keys it carried, for Identity to look up and pin. */
    class PeerAnnounced(val peerId: PeerId, val nickname: String, val noisePublicKey: ByteArray, val signingPublicKey: ByteArray) : MeshEvent
    data class PeerGone(val peerId: PeerId) : MeshEvent
    data class PeerCount(val count: Int) : MeshEvent

    /** Bluetooth is on and allowed, or not. While off the Mesh has no Links and no Peers. */
    data class Radio(val on: Boolean) : MeshEvent

    /**
     * How many phones are connected directly, and whether we are still catching up from one that
     * just connected: from the first ask until replies stop coming.
     */
    data class Connection(val phones: Int, val catchingUp: Boolean) : MeshEvent
}

data class Peer(val id: PeerId, val nickname: String)
