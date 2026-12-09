package app.hushh.mesh

/**
 * One Link's send queue (NFR-8, NFR-5): about 2 s of airtime, so a Direct Message never waits long
 * behind Nearby traffic. Writes leave by class, most important first ([PRIORITY_CONTROL] first),
 * oldest first within a class. When full, the oldest packet of the least important class goes;
 * anything queued over [MAX_AGE] is dropped. A packet's fragments are dropped together, since the
 * rest can't be rebuilt without them. The adapter takes one write at a time per Link.
 */
internal class SendQueue {
    /** One write; [packet] is the same for every fragment of one packet. */
    private class Entry(val priority: Int, val bytes: ByteArray, val queuedAt: Long, val packet: Int)

    /** In the order queued. */
    private val entries = mutableListOf<Entry>()
    private var bytes = 0

    /** A write handed to the adapter and not yet done. */
    var inFlight = false

    /** When the Link last made progress: a write finished, or it had something to send after being idle. */
    var progressAt = 0L
    private var packets = 0

    /** Queues one packet as its [parts]: its fragments, or itself. */
    fun add(priority: Int, parts: List<ByteArray>, now: Long) {
        if (parts.isEmpty()) return
        if (!inFlight && entries.isEmpty()) progressAt = now
        val packet = packets++
        for (part in parts) {
            entries += Entry(priority, part, now, packet)
            bytes += part.size
        }
        while (bytes > MAX_BYTES) {
            val lowest = entries.maxOf { it.priority }
            remove(entries.first { it.priority == lowest })
        }
    }

    /** The next write, or null. */
    fun next(now: Long): ByteArray? {
        expire(now)
        val highest = entries.minOfOrNull { it.priority } ?: return null
        return entries.first { it.priority == highest }.also { remove(it, sending = true) }.bytes
    }

    fun expire(now: Long) {
        for (entry in entries.filter { now - it.queuedAt > MAX_AGE }) remove(entry)
    }

    /** Had something to send and made no progress for [STALL_AFTER]. */
    fun stalled(now: Long) = (inFlight || entries.isNotEmpty()) && now - progressAt > STALL_AFTER

    /** Removes [entry]; when it is sent, only itself, else every fragment of its packet with it. */
    private fun remove(entry: Entry, sending: Boolean = false) {
        val gone = if (sending) listOf(entry) else entries.filter { it.packet == entry.packet }
        entries.removeAll(gone)
        bytes -= gone.sumOf { it.bytes.size }
    }

    companion object {
        /** Announces and this phone's Noise handshakes. */
        const val PRIORITY_CONTROL = 1

        /** Direct Messages, Group messages, relayed Noise handshakes, and this phone's other packets (sync requests). */
        const val PRIORITY_PRIVATE = 2
        const val PRIORITY_OWN_POST = 3
        const val PRIORITY_RELAYED_POST = 4

        /** Relayed bitchat types hushh does not show. */
        const val PRIORITY_OTHER = 5

        /** Replies to a neighbour's sync request: it asks again in 15 s for what didn't fit. */
        const val PRIORITY_CATCH_UP = 6

        const val MAX_BYTES = 32 * 1024
        const val MAX_AGE = 5_000L
        const val STALL_AFTER = 5_000L
    }
}
