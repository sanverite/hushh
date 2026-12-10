package app.hushh.mesh

import com.ionspin.kotlin.crypto.hash.Hash

/** A Peer's 8-byte ID, shown and compared as hex. */
data class PeerId(val hex: String) {
    constructor(bytes: ByteArray) : this(bytes.toHex())

    fun toBytes(): ByteArray = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    companion object {
        /** First 8 bytes of SHA-256 of a Noise static public key. */
        @OptIn(ExperimentalUnsignedTypes::class)
        fun of(noisePublicKey: ByteArray) = PeerId(Hash.sha256(noisePublicKey.asUByteArray()).asByteArray().copyOf(SIZE))

        const val SIZE = Packet.ID_SIZE
    }
}

fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
