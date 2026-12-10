package app.hushh.identity

import app.hushh.mesh.PeerId
import com.ionspin.kotlin.crypto.scalarmult.ScalarMultiplication
import com.ionspin.kotlin.crypto.signature.Signature
import com.ionspin.kotlin.crypto.util.LibsodiumRandom

/**
 * This phone's cryptographic self: a Curve25519 static key (for Noise) and an
 * Ed25519 signing key. libsodium must be initialised before use.
 */
@OptIn(ExperimentalUnsignedTypes::class)
class Identity private constructor(
    private val noisePrivateKey: UByteArray,
    private val signingSecretKey: UByteArray,
) {
    val noisePublicKey: ByteArray = ScalarMultiplication.scalarMultiplicationBase(noisePrivateKey).asByteArray()
    val signingPublicKey: ByteArray = Signature.ed25519SkToPk(signingSecretKey).asByteArray()

    /** First 8 bytes of SHA-256 of the Noise static public key. */
    val peerId: PeerId = PeerId.of(noisePublicKey)

    fun sign(data: ByteArray): ByteArray = Signature.detached(data.asUByteArray(), signingSecretKey).asByteArray()

    /** The private keys, only for saving in the sealed store. */
    fun noisePrivateKey(): ByteArray = noisePrivateKey.asByteArray().copyOf()
    fun signingSecretKey(): ByteArray = signingSecretKey.asByteArray().copyOf()

    /** Zeroes the private keys in memory, for Panic Wipe. Signing afterwards gives garbage. */
    fun erase() {
        noisePrivateKey.fill(0u)
        signingSecretKey.fill(0u)
    }

    companion object {
        fun generate() = Identity(LibsodiumRandom.buf(32), Signature.keypair().secretKey)

        /** The Identity saved in the sealed store: a 32-byte Noise private key and a 64-byte Ed25519 secret key. */
        fun fromKeys(noisePrivateKey: ByteArray, signingSecretKey: ByteArray): Identity {
            require(noisePrivateKey.size == 32 && signingSecretKey.size == 64)
            return Identity(noisePrivateKey.copyOf().asUByteArray(), signingSecretKey.copyOf().asUByteArray())
        }

        /** A fixed Identity from 32-byte seeds, for tests. */
        fun fromSeeds(noiseSeed: ByteArray, signingSeed: ByteArray) =
            Identity(noiseSeed.asUByteArray(), Signature.seedKeypair(signingSeed.asUByteArray()).secretKey)

        /** True only if [signature] is a valid Ed25519 signature of [data] by [publicKey]. */
        fun verify(signature: ByteArray, data: ByteArray, publicKey: ByteArray): Boolean = try {
            Signature.verifyDetached(signature.asUByteArray(), data.asUByteArray(), publicKey.asUByteArray())
            true
        } catch (e: Exception) {
            false
        }
    }
}
