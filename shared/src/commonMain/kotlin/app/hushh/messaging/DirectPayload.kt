package app.hushh.messaging

import app.hushh.mesh.decodeUtf8OrNull

/**
 * bitchat's Direct Message payloads, sent inside Noise (bitchat iOS `BLENoisePayloadFactory`): a
 * type byte, then a `PrivateMessagePacket` (TLVs with one-byte lengths: message ID `0x00`, text
 * `0x01`) or, for a receipt, the message ID.
 */
object DirectPayload {
    const val PRIVATE_MESSAGE = 0x01
    const val READ = 0x02
    const val DELIVERED = 0x03

    /** null if the ID or text is over 255 bytes. */
    fun message(id: String, text: String): ByteArray? {
        val idBytes = id.encodeToByteArray()
        val textBytes = text.encodeToByteArray()
        if (idBytes.size > 255 || textBytes.size > 255) return null
        return byteArrayOf(PRIVATE_MESSAGE.toByte(), 0x00, idBytes.size.toByte()) + idBytes +
            byteArrayOf(0x01, textBytes.size.toByte()) + textBytes
    }

    fun receipt(type: Int, id: String): ByteArray = byteArrayOf(type.toByte()) + id.encodeToByteArray()

    /** The ID and text of a private message's TLVs (after the type byte), or null. As bitchat, an unknown TLV type fails. */
    fun parseMessage(tlvs: ByteArray): Pair<String, String>? {
        var id: String? = null
        var text: String? = null
        var i = 0
        while (i + 2 <= tlvs.size) {
            val type = tlvs[i].toInt()
            val length = tlvs[i + 1].toInt() and 0xFF
            i += 2
            if (i + length > tlvs.size) return null
            val value = tlvs.copyOfRange(i, i + length).decodeUtf8OrNull()
            i += length
            when (type) {
                0x00 -> id = value
                0x01 -> text = value
                else -> return null
            }
        }
        return (id ?: return null) to (text ?: return null)
    }
}
