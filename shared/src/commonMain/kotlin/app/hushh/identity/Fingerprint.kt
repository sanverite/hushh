package app.hushh.identity

import app.hushh.mesh.PeerId
import app.hushh.mesh.toHex
import com.ionspin.kotlin.crypto.hash.Hash

/**
 * SHA-256 of an Identity's Noise static public key, 32 bytes. Every stored record that points at an
 * Identity uses it, never the 8-byte Peer ID, which can collide or be forged (NFR-1).
 */
data class Fingerprint(val hex: String) {
    val peerId get() = PeerId(hex.take(PeerId.SIZE * 2))

    companion object {
        @OptIn(ExperimentalUnsignedTypes::class)
        fun of(noisePublicKey: ByteArray) = Fingerprint(Hash.sha256(noisePublicKey.asUByteArray()).asByteArray().toHex())
    }
}
