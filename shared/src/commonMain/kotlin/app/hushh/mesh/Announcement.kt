package app.hushh.mesh

/**
 * The payload of an announce packet: who a Peer is. TLV-encoded (type, length, value)
 * like bitchat iOS `AnnouncementPacket`; unknown TLVs are skipped.
 */
class Announcement(
    val nickname: String,
    val noisePublicKey: ByteArray,
    val signingPublicKey: ByteArray,
    /** Peers on this Peer's Links, at most 10: what the Mesh's topology is built from. */
    val neighbours: List<PeerId> = emptyList(),
    /**
     * Whether it carries the capabilities TLV (no bits set yet). bitchat added the TLV after v2
     * framing, so a Peer sending it decodes v2 packets (source routes). hushh always sends it.
     */
    val hasCapabilities: Boolean = true,
) {
    fun encode(): ByteArray? {
        val name = nickname.encodeToByteArray()
        if (name.size > 255) return null
        val neighbourIds = neighbours.take(MAX_NEIGHBOURS).fold(ByteArray(0)) { bytes, peer -> bytes + peer.toBytes() }
        return tlv(TLV_NICKNAME, name) + tlv(TLV_NOISE_KEY, noisePublicKey) + tlv(TLV_SIGNING_KEY, signingPublicKey) +
            (if (neighbourIds.isEmpty()) ByteArray(0) else tlv(TLV_NEIGHBOURS, neighbourIds)) +
            (if (hasCapabilities) tlv(TLV_CAPABILITIES, byteArrayOf(0)) else ByteArray(0))
    }

    companion object {
        private const val TLV_NICKNAME = 0x01
        private const val TLV_NOISE_KEY = 0x02
        private const val TLV_SIGNING_KEY = 0x03
        private const val TLV_NEIGHBOURS = 0x04
        private const val TLV_CAPABILITIES = 0x05
        private const val MAX_NEIGHBOURS = 10

        private fun tlv(type: Int, value: ByteArray) = byteArrayOf(type.toByte(), value.size.toByte()) + value

        fun decode(data: ByteArray): Announcement? {
            var nickname: String? = null
            var noiseKey: ByteArray? = null
            var signingKey: ByteArray? = null
            var neighbours = emptyList<PeerId>()
            var hasCapabilities = false
            var offset = 0
            while (offset + 2 <= data.size) {
                val type = data[offset].toInt() and 0xFF
                val length = data[offset + 1].toInt() and 0xFF
                offset += 2
                if (offset + length > data.size) return null
                val value = data.copyOfRange(offset, offset + length)
                offset += length
                when (type) {
                    TLV_NICKNAME -> nickname = value.decodeUtf8OrNull()
                    TLV_NOISE_KEY -> noiseKey = value
                    TLV_SIGNING_KEY -> signingKey = value
                    TLV_CAPABILITIES -> hasCapabilities = true
                    TLV_NEIGHBOURS -> if (length % 8 == 0) {
                        neighbours = List(length / 8) { PeerId(value.copyOfRange(it * 8, it * 8 + 8)) }
                    }
                }
            }
            return Announcement(nickname ?: return null, noiseKey ?: return null, signingKey ?: return null, neighbours, hasCapabilities)
        }
    }
}
