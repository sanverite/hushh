package app.hushh.mesh

/**
 * The broadcasts a phone keeps so neighbours that missed them can catch up (bitchat iOS
 * `GossipSyncManager`): Nearby posts and Group messages for 6 h, at most 1,000 and 8 MiB, oldest
 * dropped first; and the latest announce of each Peer, for 60 s or as long as their posts are kept,
 * so a late joiner learns the key that verifies them (#84). Memory only: nothing here reaches storage.
 */
internal class CatchUpStore {
    /** Posts and Group messages by packet ID. */
    private val messages = LinkedHashMap<String, Stored>()
    private var messageBytes = 0
    private val announces = mutableMapOf<PeerId, Stored>()

    class Stored(val id: ByteArray, val packet: Packet, val size: Int)

    /** Keeps [packet] if it is a broadcast post, Group message or announce. */
    fun add(packet: Packet, now: Long) {
        if (!packet.isBroadcast()) return
        val id = packet.id()
        // As bitchat, the byte cap counts payloads.
        val size = packet.payload.size
        when (packet.type) {
            Packet.TYPE_ANNOUNCE -> {
                val sender = PeerId(packet.senderId)
                if ((announces[sender]?.packet?.timestamp ?: Long.MIN_VALUE) < packet.timestamp) announces[sender] = Stored(id, packet, size)
            }
            Packet.TYPE_MESSAGE, Packet.TYPE_GROUP_MESSAGE -> {
                if (messages.put(id.toHex(), Stored(id, packet, size)) == null) messageBytes += size
                prune(now)
            }
        }
    }

    /** Announces, then posts and Group messages, all within their age. */
    fun fresh(now: Long): List<Stored> {
        prune(now)
        return announces.values + messages.values
    }

    private fun prune(now: Long) {
        for (expired in messages.values.filter { now - it.packet.timestamp > MESSAGE_MAX_AGE }) remove(expired)
        while (messages.size > MAX_MESSAGES || messageBytes > MAX_BYTES) remove(messages.values.minBy { it.packet.timestamp })
        val posting = messages.values.mapTo(mutableSetOf()) { PeerId(it.packet.senderId) }
        announces.entries.removeAll { (sender, stored) -> now - stored.packet.timestamp > ANNOUNCE_MAX_AGE && sender !in posting }
    }

    private fun remove(stored: Stored) {
        messages.remove(stored.id.toHex())
        messageBytes -= stored.size
    }

    private companion object {
        const val MESSAGE_MAX_AGE = 6 * 60 * 60 * 1000L
        const val ANNOUNCE_MAX_AGE = 60_000L
        const val MAX_MESSAGES = 1_000
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}
