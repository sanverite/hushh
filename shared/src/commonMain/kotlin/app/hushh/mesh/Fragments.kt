package app.hushh.mesh

import kotlin.random.Random

/**
 * Splits this packet's wire bytes into bitchat fragments, as bitchat iOS's `BLEOutboundFragmentPlanner`
 * (public domain): fragment packets copy the sender, recipient, timestamp, TTL, route and RSR flag,
 * are unsigned (the rebuilt packet keeps its own signature), and carry fragment ID(8) index(2)
 * total(2) original type(1) then [chunkSize] bytes. Empty if the packet can't be encoded or needs
 * more parts than a receiver accepts.
 */
internal fun Packet.fragments(chunkSize: Int, fragmentId: ByteArray = Random.nextBytes(8)): List<Packet> {
    val wire = encode() ?: return emptyList()
    val chunks = (wire.indices step chunkSize).map { wire.copyOfRange(it, minOf(it + chunkSize, wire.size)) }
    if (chunks.size > FragmentAssembler.MAX_PARTS) return emptyList()
    return chunks.mapIndexed { index, chunk -> fragment(fragmentId, index, chunks.size, chunk) }
}

/**
 * The largest slice whose fragment of this packet fits in [writeSize] bytes; at least 64, as bitchat.
 * Allows for the original-size field a compressed fragment adds.
 */
internal fun Packet.fragmentChunkSize(writeSize: Int): Int {
    val fragment = fragment(ByteArray(8), 0, 1, ByteArray(0))
    val overhead = (fragment.encode()?.size ?: 0) + if (fragment.version == 2) 4 else 2
    return maxOf(64, writeSize - overhead)
}

private fun Packet.fragment(fragmentId: ByteArray, index: Int, total: Int, chunk: ByteArray): Packet {
    val header = fragmentId + byteArrayOf((index shr 8).toByte(), index.toByte(), (total shr 8).toByte(), total.toByte(), type.toByte())
    return Packet(
        Packet.TYPE_FRAGMENT, senderId, timestamp, header + chunk, ttl = ttl,
        version = if (route.isEmpty()) 1 else 2, recipientId = recipientId, route = route, isRsr = isRsr,
    )
}

/** The type of the packet this fragment is part of, or null if its header is cut short. */
internal fun Packet.fragmentOriginalType(): Int? =
    if (payload.size < FRAGMENT_HEADER_SIZE) null else payload[FRAGMENT_HEADER_SIZE - 1].toInt() and 0xFF

/** Fragment ID(8) index(2) total(2) original type(1). */
private const val FRAGMENT_HEADER_SIZE = 13

/**
 * Rebuilds packets from their fragments, as bitchat iOS's `BLEFragmentAssemblyBuffer`. Bounded so
 * strangers can't fill memory (NFR-6): at most 16 assemblies and 1 MiB of parts in all, each kept
 * 30 s; the oldest assembly goes first.
 */
internal class FragmentAssembler {
    private class Assembly(val total: Int, val originalType: Int, val startedAt: Long) {
        val parts = mutableMapOf<Int, ByteArray>()
        var size = 0
    }

    /** By sender and fragment ID, oldest first. */
    private val assemblies = LinkedHashMap<String, Assembly>()
    private var size = 0

    /** Adds [fragment]; returns the original packet's wire bytes once all its parts are in. */
    fun add(fragment: Packet, now: Long): ByteArray? {
        val payload = fragment.payload
        val originalType = fragment.fragmentOriginalType() ?: return null
        val index = (payload[8].toInt() and 0xFF shl 8) or (payload[9].toInt() and 0xFF)
        val total = (payload[10].toInt() and 0xFF shl 8) or (payload[11].toInt() and 0xFF)
        if (total == 0 || total > MAX_PARTS || index >= total) return null
        val key = fragment.senderId.toHex() + payload.copyOf(8).toHex()

        val assembly = assemblies[key] ?: Assembly(total, originalType, now).also {
            if (assemblies.size >= MAX_ASSEMBLIES) remove(assemblies.keys.first())
            assemblies[key] = it
        }
        if (assembly.total != total || assembly.originalType != originalType || index in assembly.parts) return null
        val data = payload.copyOfRange(FRAGMENT_HEADER_SIZE, payload.size)
        assembly.parts[index] = data
        assembly.size += data.size
        size += data.size
        while (size > MAX_BYTES) remove(assemblies.keys.first())
        if (key !in assemblies || assembly.parts.size < total) return null

        remove(key)
        val wire = ByteArray(assembly.size)
        var offset = 0
        for (i in 0 until total) {
            val part = assembly.parts.getValue(i)
            part.copyInto(wire, offset)
            offset += part.size
        }
        return wire
    }

    /** Drops assemblies started more than 30 s ago. */
    fun expire(now: Long) {
        for ((key, assembly) in assemblies.entries.toList()) if (now - assembly.startedAt > KEEP_FOR) remove(key)
    }

    private fun remove(key: String) {
        size -= assemblies.remove(key)?.size ?: 0
    }

    companion object {
        /** bitchat rejects fragment sets with more parts than this. */
        const val MAX_PARTS = 10_000

        private const val MAX_ASSEMBLIES = 16
        private const val MAX_BYTES = 1024 * 1024
        private const val KEEP_FOR = 30_000L
    }
}
