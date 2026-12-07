package app.hushh.mesh

import com.ionspin.kotlin.crypto.hash.Hash

/**
 * bitchat's `requestSync` payload: a Golomb-Rice coded set of the packet IDs a phone already has
 * (`GCSFilter` and `RequestSyncPacket` in bitchat iOS). A neighbour sends back the packets it lacks.
 *
 * TLV with 2-byte lengths: 0x01 P, 0x02 M (the hash range), 0x03 the coded set, 0x04 the packet
 * types it covers, 0x05 the oldest timestamp it covers when not every packet fitted.
 */
internal class SyncRequest(
    val p: Int,
    val m: Long,
    val data: ByteArray,
    val types: Long? = TYPES,
    val since: Long? = null,
) {
    fun encode(): ByteArray {
        val typeBytes = types?.let { t -> ByteArray(8) { (t shr (8 * it)).toByte() }.dropLastWhile { it == 0.toByte() } }
        return tlv(0x01, byteArrayOf(p.toByte())) + tlv(0x02, bigEndian(m, 4)) + tlv(0x03, data) +
            (if (typeBytes.isNullOrEmpty()) ByteArray(0) else tlv(0x04, typeBytes.toByteArray())) +
            (since?.let { tlv(0x05, bigEndian(it, 8)) } ?: ByteArray(0))
    }

    /**
     * Whether the requester lacks [packet] (with ID [id]) and asks for its type. Posts and Group
     * messages older than [since] are left out; announces never are.
     */
    fun wants(id: ByteArray, packet: Packet): Boolean {
        if (!covers(packet.type) || mightContain(id)) return false
        return packet.type == Packet.TYPE_ANNOUNCE || since == null || packet.timestamp >= since
    }

    /** Whether the request asks for packets of [type]; without a types TLV bitchat means announces and posts. */
    private fun covers(type: Int): Boolean {
        val bit = when (type) {
            Packet.TYPE_ANNOUNCE -> 0
            Packet.TYPE_MESSAGE -> 1
            Packet.TYPE_GROUP_MESSAGE -> 10
            else -> return false
        }
        return ((types ?: 0x3L) shr bit) and 1L == 1L
    }

    /** Whether the requester may already have the packet with [id]: false positives about 1 in 100. */
    fun mightContain(id: ByteArray): Boolean = m > 1 && bucket(id, m) in values

    private val values: Set<Long> by lazy {
        val reader = BitReader(data)
        val values = mutableSetOf<Long>()
        var sum = 0L
        while (true) {
            val q = reader.unary() ?: break
            val r = reader.bits(p) ?: break
            sum += (q shl p) + r + 1
            if (sum >= m) break
            values += sum
        }
        values
    }

    companion object {
        /** Announce, message and groupMessage, in bitchat's `SyncTypeFlags` bits. */
        const val TYPES = 0x403L

        /** P for 1% false positives, and bitchat's 400-byte filter. */
        private const val P = 7
        private const val MAX_BYTES = 400

        /**
         * The filter over [packets] (packet ID, timestamp). If they don't all fit in 400 bytes it
         * covers the newest, and [since] says how far back.
         */
        fun of(packets: List<Pair<ByteArray, Long>>): SyncRequest {
            if (packets.isEmpty()) return SyncRequest(P, 1, ByteArray(0))
            val newestFirst = packets.sortedByDescending { it.second }
            // About P + 2 bits per ID.
            val ids = newestFirst.take(MAX_BYTES * 8 / (P + 2)).map { it.first }
            // Fixed to the starting count, so trimming below keeps the same range.
            val m = ids.size.toLong() shl P
            fun encodeNewest(count: Int) = golombRice(ids.take(count).map { minOf(bucket(it, m), m - 1) }.sorted().distinct())
            var count = ids.size
            var data = encodeNewest(count)
            while (data.size > MAX_BYTES && count > 1) {
                count = maxOf(1, count * 9 / 10)
                data = encodeNewest(count)
            }
            if (data.size > MAX_BYTES) return SyncRequest(P, m, ByteArray(0))
            val since = if (count < newestFirst.size) newestFirst[count - 1].second else null
            return SyncRequest(P, m, data, since = since)
        }

        fun decode(bytes: ByteArray): SyncRequest? {
            var p: Int? = null
            var m: Long? = null
            var data: ByteArray? = null
            var types: Long? = null
            var since: Long? = null
            var offset = 0
            while (offset + 3 <= bytes.size) {
                val type = bytes[offset].toInt() and 0xFF
                val length = ((bytes[offset + 1].toInt() and 0xFF) shl 8) or (bytes[offset + 2].toInt() and 0xFF)
                offset += 3
                if (offset + length > bytes.size) return null
                val value = bytes.copyOfRange(offset, offset + length)
                offset += length
                when (type) {
                    0x01 -> if (length == 1) p = value[0].toInt() and 0xFF
                    0x02 -> if (length == 4) m = fromBigEndian(value)
                    0x03 -> if (length <= MAX_ACCEPT_BYTES) data = value else return null
                    0x04 -> if (length in 1..8) types = value.foldIndexed(0L) { i, acc, b -> acc or ((b.toLong() and 0xFF) shl (8 * i)) }
                    0x05 -> if (length == 8) since = fromBigEndian(value)
                }
            }
            if (p == null || p !in 1..32 || m == null || m <= 0 || data == null) return null
            return SyncRequest(p, m, data, types, since)
        }

        private const val MAX_ACCEPT_BYTES = 1024

        /** The ID's place in [1, m): the first 8 bytes of SHA-256(id) as a positive number, mod m, 0 moved to 1. */
        @OptIn(ExperimentalUnsignedTypes::class)
        private fun bucket(id: ByteArray, m: Long): Long {
            val hash = Hash.sha256(id.asUByteArray()).asByteArray()
            val h64 = fromBigEndian(hash.copyOf(8)) and Long.MAX_VALUE
            return (h64 % m).let { if (it == 0L) 1 else it }
        }

        /** Each gap minus one as P low bits after that many ones above P bits in unary, most significant bit first. */
        private fun golombRice(sorted: List<Long>): ByteArray {
            val bits = mutableListOf<Boolean>()
            var previous = 0L
            for (v in sorted) {
                val x = v - previous - 1
                previous = v
                repeat((x shr P).toInt()) { bits += true }
                bits += false
                for (i in P - 1 downTo 0) bits += (x shr i) and 1L == 1L
            }
            return ByteArray((bits.size + 7) / 8) { byte ->
                (0 until 8).fold(0) { acc, i -> (acc shl 1) or if (bits.getOrElse(byte * 8 + i) { false }) 1 else 0 }.toByte()
            }
        }

        private fun tlv(type: Int, value: ByteArray) =
            byteArrayOf(type.toByte(), (value.size shr 8).toByte(), value.size.toByte()) + value

        private fun bigEndian(value: Long, size: Int) = ByteArray(size) { (value shr (8 * (size - 1 - it))).toByte() }

        private fun fromBigEndian(bytes: ByteArray) = bytes.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
    }

    /** Reads bits most significant first. */
    private class BitReader(private val data: ByteArray) {
        private var position = 0

        private fun bit(): Boolean? {
            if (position >= data.size * 8) return null
            val set = (data[position / 8].toInt() shr (7 - position % 8)) and 1 == 1
            position++
            return set
        }

        /** The number of ones before the next zero. */
        fun unary(): Long? {
            var count = 0L
            while (true) {
                val set = bit() ?: return null
                if (!set) return count
                count++
            }
        }

        fun bits(count: Int): Long? {
            var value = 0L
            repeat(count) { value = (value shl 1) or if (bit() ?: return null) 1 else 0 }
            return value
        }
    }
}
