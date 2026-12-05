package app.hushh.identity

import com.ionspin.kotlin.crypto.aead.AuthenticatedEncryptionWithAssociatedData
import com.ionspin.kotlin.crypto.auth.Auth
import com.ionspin.kotlin.crypto.hash.Hash
import com.ionspin.kotlin.crypto.scalarmult.ScalarMultiplication
import com.ionspin.kotlin.crypto.util.LibsodiumRandom

/*
 * Noise_XX_25519_ChaChaPoly_SHA256 (https://noiseprotocol.org/noise.html, revision 34), written once
 * on libsodium primitives (ADR-0004), following bitchat iOS's NoiseProtocol.swift (public domain).
 *
 *   -> e
 *   <- e, ee, s, es
 *   -> s, se
 *
 * Transport messages come in two forms. Standard Noise, with an implicit counter, is what the
 * published test vectors use. bitchat sends each transport message as a 4-byte big-endian nonce,
 * then ciphertext and tag, so packets can arrive out of order; the receiver keeps a 1,024-message
 * replay window. libsodium must be initialised.
 */

class NoiseException(message: String) : Exception(message)

private const val PROTOCOL_NAME = "Noise_XX_25519_ChaChaPoly_SHA256"
private const val DH_LEN = 32
private const val HASH_LEN = 32
private const val TAG_LEN = 16

/** The largest message Noise allows. */
const val NOISE_MAX_MESSAGE = 65_535

/**
 * One side of an XX handshake. [localStatic] is this phone's 32-byte X25519 private key.
 * [ephemeral] fixes the ephemeral private key, for test vectors only.
 */
@OptIn(ExperimentalUnsignedTypes::class)
class NoiseHandshake(
    private val initiator: Boolean,
    private val localStatic: ByteArray,
    prologue: ByteArray = ByteArray(0),
    private var ephemeral: ByteArray? = null,
) {
    private val symmetric = SymmetricState()
    private val localStaticPublic = publicKeyOf(localStatic)
    private var remoteEphemeral: ByteArray? = null
    private var step = 0

    /** The other side's static public key, once its `s` has been read. */
    var remoteStatic: ByteArray? = null
        private set

    val isComplete get() = step == 3

    /** Whether it is this side's turn to write the next handshake message. */
    val isMyTurn get() = !isComplete && (step % 2 == 0) == initiator

    init {
        symmetric.mixHash(prologue)
    }

    fun writeMessage(payload: ByteArray = ByteArray(0)): ByteArray {
        if (!isMyTurn) throw NoiseException("Not our turn")
        var out = ByteArray(0)
        when (step) {
            0 -> out += writeE()
            1 -> {
                out += writeE()
                dh(ephemeral(), remoteEphemeral)
                out += symmetric.encryptAndHash(localStaticPublic)
                dh(localStatic, remoteEphemeral)
            }
            2 -> {
                out += symmetric.encryptAndHash(localStaticPublic)
                dh(localStatic, remoteEphemeral)
            }
        }
        out += symmetric.encryptAndHash(payload)
        if (out.size > NOISE_MAX_MESSAGE) throw NoiseException("Message too long")
        step++
        return out
    }

    fun readMessage(message: ByteArray): ByteArray {
        if (isComplete || isMyTurn) throw NoiseException("Not their turn")
        if (message.size > NOISE_MAX_MESSAGE) throw NoiseException("Message too long")
        var rest = message
        fun take(n: Int): ByteArray {
            if (rest.size < n) throw NoiseException("Message too short")
            return rest.copyOfRange(0, n).also { rest = rest.copyOfRange(n, rest.size) }
        }
        when (step) {
            0 -> readE(take(DH_LEN))
            1 -> {
                readE(take(DH_LEN))
                dh(ephemeral(), remoteEphemeral)
                remoteStatic = symmetric.decryptAndHash(take(DH_LEN + TAG_LEN))
                dh(ephemeral(), remoteStatic)
            }
            2 -> {
                remoteStatic = symmetric.decryptAndHash(take(DH_LEN + TAG_LEN))
                dh(ephemeral(), remoteStatic)
            }
        }
        val payload = symmetric.decryptAndHash(rest)
        step++
        return payload
    }

    /** The handshake hash, identical on both sides once complete. */
    fun handshakeHash(): ByteArray = symmetric.h.copyOf()

    /** The transport keys, once complete. [bitchatNonces] selects bitchat's explicit 4-byte nonces. */
    fun split(bitchatNonces: Boolean = true): NoiseTransport {
        if (!isComplete) throw NoiseException("Handshake not complete")
        val (k1, k2) = hkdf(symmetric.ck, ByteArray(0), 2)
        val first = CipherState(k1, bitchatNonces)
        val second = CipherState(k2, bitchatNonces)
        return if (initiator) NoiseTransport(first, second) else NoiseTransport(second, first)
    }

    private fun ephemeral(): ByteArray = ephemeral ?: throw NoiseException("No ephemeral key")

    private fun writeE(): ByteArray {
        val e = ephemeral ?: LibsodiumRandom.buf(DH_LEN).asByteArray()
        ephemeral = e
        val public = publicKeyOf(e)
        symmetric.mixHash(public)
        return public
    }

    private fun readE(public: ByteArray) {
        remoteEphemeral = public
        symmetric.mixHash(public)
    }

    /** Mixes DH([local], [remote]) into the key. A low-order remote key makes libsodium fail: rejected. */
    private fun dh(local: ByteArray, remote: ByteArray?) {
        remote ?: throw NoiseException("Missing remote key")
        val shared = try {
            ScalarMultiplication.scalarMultiplication(local.asUByteArray(), remote.asUByteArray()).asByteArray()
        } catch (e: Exception) {
            throw NoiseException("Invalid public key")
        }
        symmetric.mixKey(shared)
        shared.fill(0)
    }
}

/** The two transport cipher states after a handshake. */
class NoiseTransport(private val send: CipherState, private val receive: CipherState) {
    fun encrypt(plaintext: ByteArray): ByteArray = send.encrypt(ByteArray(0), plaintext)

    fun decrypt(ciphertext: ByteArray): ByteArray = receive.decrypt(ByteArray(0), ciphertext)
}

/** A ChaCha20-Poly1305 key and its nonces. With [bitchatNonces], each message carries its nonce. */
@OptIn(ExperimentalUnsignedTypes::class)
class CipherState(private var key: ByteArray? = null, private val bitchatNonces: Boolean = false) {
    private var nonce = 0L
    private val replay = ReplayWindow()

    val hasKey get() = key != null

    fun initializeKey(newKey: ByteArray) {
        key = newKey
        nonce = 0
    }

    fun encrypt(ad: ByteArray, plaintext: ByteArray): ByteArray {
        val k = key ?: return plaintext
        // bitchat's nonce is 4 bytes on the wire; standard Noise stops at 2^64 - 1.
        if (bitchatNonces && nonce >= 0xFFFF_FFFFL) throw NoiseException("Nonce exhausted, renegotiate")
        val sealed = aeadEncrypt(k, nonce, ad, plaintext)
        val prefix = if (bitchatNonces) uint32BigEndian(nonce) else ByteArray(0)
        nonce++
        return prefix + sealed
    }

    fun decrypt(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        val k = key ?: return ciphertext
        if (!bitchatNonces) {
            if (ciphertext.size < TAG_LEN) throw NoiseException("Message too short")
            return aeadDecrypt(k, nonce, ad, ciphertext).also { nonce++ }
        }
        if (ciphertext.size < 4 + TAG_LEN) throw NoiseException("Message too short")
        val received = readUint32BigEndian(ciphertext)
        if (!replay.isFresh(received)) throw NoiseException("Replayed or too old")
        val plaintext = aeadDecrypt(k, received, ad, ciphertext.copyOfRange(4, ciphertext.size))
        replay.markSeen(received)
        return plaintext
    }

    private fun aeadEncrypt(k: ByteArray, n: Long, ad: ByteArray, plaintext: ByteArray): ByteArray =
        AuthenticatedEncryptionWithAssociatedData.chaCha20Poly1305IetfEncrypt(
            plaintext.asUByteArray(), ad.asUByteArray(), chachaNonce(n), k.asUByteArray(),
        ).asByteArray()

    private fun aeadDecrypt(k: ByteArray, n: Long, ad: ByteArray, ciphertext: ByteArray): ByteArray = try {
        AuthenticatedEncryptionWithAssociatedData.chaCha20Poly1305IetfDecrypt(
            ciphertext.asUByteArray(), ad.asUByteArray(), chachaNonce(n), k.asUByteArray(),
        ).asByteArray()
    } catch (e: Exception) {
        throw NoiseException("Decryption failed")
    }

    /** Noise's ChaChaPoly nonce: 4 zero bytes, then the counter as 8 bytes little-endian. */
    private fun chachaNonce(n: Long): UByteArray =
        UByteArray(12) { i -> if (i < 4) 0u else ((n ushr (8 * (i - 4))) and 0xFF).toUByte() }
}

/** Accepts each nonce once, within the last 1,024, as bitchat does; older ones are refused. */
internal class ReplayWindow {
    private var highest = -1L
    private val seen = BooleanArray(WINDOW)

    fun isFresh(n: Long): Boolean = when {
        n > highest -> true
        n <= highest - WINDOW -> false
        else -> !seen[(n % WINDOW).toInt()]
    }

    fun markSeen(n: Long) {
        if (n > highest) {
            // Forget the slots the window slides past.
            val from = maxOf(highest + 1, n - WINDOW + 1)
            for (i in from..n) seen[(i % WINDOW).toInt()] = false
            highest = n
        }
        seen[(n % WINDOW).toInt()] = true
    }

    private companion object {
        const val WINDOW = 1024
    }
}

/** Noise's SymmetricState: the chaining key, the handshake hash and the handshake cipher. */
private class SymmetricState {
    var h: ByteArray = PROTOCOL_NAME.encodeToByteArray().let { if (it.size <= HASH_LEN) it.copyOf(HASH_LEN) else sha256(it) }
    var ck: ByteArray = h.copyOf()
    private val cipher = CipherState()

    fun mixHash(data: ByteArray) {
        h = sha256(h + data)
    }

    fun mixKey(input: ByteArray) {
        val (newCk, k) = hkdf(ck, input, 2)
        ck = newCk
        cipher.initializeKey(k)
    }

    fun encryptAndHash(plaintext: ByteArray): ByteArray = cipher.encrypt(h, plaintext).also { mixHash(it) }

    fun decryptAndHash(ciphertext: ByteArray): ByteArray = cipher.decrypt(h, ciphertext).also { mixHash(ciphertext) }
}

@OptIn(ExperimentalUnsignedTypes::class)
private fun sha256(data: ByteArray): ByteArray = Hash.sha256(data.asUByteArray()).asByteArray()

@OptIn(ExperimentalUnsignedTypes::class)
private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Auth.authHmacSha256(data.asUByteArray(), key.asUByteArray()).asByteArray()

/** Noise's HKDF with HMAC-SHA256: [count] outputs of 32 bytes. */
private fun hkdf(chainingKey: ByteArray, input: ByteArray, count: Int): List<ByteArray> {
    val temp = hmac(chainingKey, input)
    val outputs = mutableListOf<ByteArray>()
    for (i in 1..count) outputs += hmac(temp, (outputs.lastOrNull() ?: ByteArray(0)) + byteArrayOf(i.toByte()))
    temp.fill(0)
    return outputs
}

@OptIn(ExperimentalUnsignedTypes::class)
private fun publicKeyOf(privateKey: ByteArray): ByteArray =
    ScalarMultiplication.scalarMultiplicationBase(privateKey.asUByteArray()).asByteArray()

private fun uint32BigEndian(n: Long) = ByteArray(4) { i -> (n ushr (8 * (3 - i))).toByte() }

private fun readUint32BigEndian(b: ByteArray): Long =
    ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or
        ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)
