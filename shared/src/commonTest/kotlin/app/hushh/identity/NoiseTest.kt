package app.hushh.identity

import app.hushh.mesh.hex
import app.hushh.mesh.toHex
import app.hushh.mesh.withSodium
import com.ionspin.kotlin.crypto.scalarmult.ScalarMultiplication
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalUnsignedTypes::class)
class NoiseTest {
    /**
     * The Noise_XX_25519_ChaChaPoly_SHA256 vector from cacophony's published test vectors
     * (vectors/cacophony.txt, github.com/haskell-cryptography/cacophony, public domain).
     * Messages alternate initiator, responder, initiator; the last three are transport messages.
     */
    @Test
    fun matchesThePublishedTestVector() = withSodium {
        val prologue = hex("4a6f686e2047616c74")
        val initiator = NoiseHandshake(
            initiator = true,
            localStatic = hex("e61ef9919cde45dd5f82166404bd08e38bceb5dfdfded0a34c8df7ed542214d1"),
            prologue = prologue,
            ephemeral = hex("893e28b9dc6ca8d611ab664754b8ceb7bac5117349a4439a6b0569da977c464a"),
        )
        val responder = NoiseHandshake(
            initiator = false,
            localStatic = hex("4a3acbfdb163dec651dfa3194dece676d437029c62a408b4c5ea9114246e4893"),
            prologue = prologue,
            ephemeral = hex("bbdb4cdbd309f1a1f2e1456967fe288cadd6f712d65dc7b7793d5e63da6b375b"),
        )
        val messages = listOf(
            "4c756477696720766f6e204d69736573" to
                "ca35def5ae56cec33dc2036731ab14896bc4c75dbb07a61f879f8e3afa4c79444c756477696720766f6e204d69736573",
            "4d757272617920526f746862617264" to
                "95ebc60d2b1fa672c1f46a8aa265ef51bfe38e7ccb39ec5be34069f14480884381cbad1f276e038c48378ffce2b65285e08d6b68aaa3629a5a8639392490e5b9bd5269c2f1e4f488ed8831161f19b7815528f8982ffe09be9b5c412f8a0db50f8814c7194e83f23dbd8d162c9326ad",
            "462e20412e20486179656b" to
                "c7195ffacac1307ff99046f219750fc47693e23c3cb08b89c2af808b444850a80ae475b9df0f169ae80a89be0865b57f58c9fea0d4ec82a286427402f113e4b6ae769a1d95941d49b25030",
            "4361726c204d656e676572" to "96763ed773f8e47bb3712f0e29b3060ffc956ffc146cee53d5e1df",
            "4a65616e2d426170746973746520536179" to
                "3e40f15f6f3a46ae446b253bf8b1d9ffb6ed9b174d272328ff91a7e2e5c79c07f5",
            "457567656e2042f6686d20766f6e2042617765726b" to
                "eb3f3515110702e047a6c9da4478b6ead94873c11c0f2d710ddb3f09fce024b3a58502ae3f",
        )

        for ((i, message) in messages.take(3).withIndex()) {
            val (payload, ciphertext) = message
            val (writer, reader) = if (i % 2 == 0) initiator to responder else responder to initiator
            assertEquals(ciphertext, writer.writeMessage(hex(payload)).toHex(), "handshake message $i")
            assertEquals(payload, reader.readMessage(hex(ciphertext)).toHex())
        }
        assertTrue(initiator.isComplete && responder.isComplete)
        val hash = "c8e5f64e846193be2a834104c2a009868d6c9f3bd3c186299888b488b2f1f58e"
        assertEquals(hash, initiator.handshakeHash().toHex())
        assertEquals(hash, responder.handshakeHash().toHex())

        val i = initiator.split(bitchatNonces = false)
        val r = responder.split(bitchatNonces = false)
        for ((n, message) in messages.drop(3).withIndex()) {
            val (payload, ciphertext) = message
            val (writer, reader) = if (n % 2 == 0) r to i else i to r
            assertEquals(ciphertext, writer.encrypt(hex(payload)).toHex(), "transport message $n")
            assertEquals(payload, reader.decrypt(hex(ciphertext)).toHex())
        }
    }

    @Test
    fun eachSideLearnsTheOthersStaticKey() = withSodium {
        val (a, b) = handshake()
        assertContentEquals(publicKey(b.staticKey), a.handshake.remoteStatic)
        assertContentEquals(publicKey(a.staticKey), b.handshake.remoteStatic)
    }

    @Test
    fun bitchatTransportCarriesA4ByteNonceAndWorksBothWays() = withSodium {
        val (a, b) = handshake()
        val first = a.transport.encrypt("hi".encodeToByteArray())
        val second = a.transport.encrypt("again".encodeToByteArray())
        // 4-byte big-endian nonce, then ciphertext and the 16-byte tag.
        assertEquals("00000000", first.copyOf(4).toHex())
        assertEquals("00000001", second.copyOf(4).toHex())
        assertEquals(4 + 2 + 16, first.size)
        assertEquals("hi", b.transport.decrypt(first).decodeToString())
        assertEquals("again", b.transport.decrypt(second).decodeToString())
        assertEquals("back", a.transport.decrypt(b.transport.encrypt("back".encodeToByteArray())).decodeToString())
    }

    @Test
    fun bitchatTransportAcceptsOutOfOrderButNeverTwice() = withSodium {
        val (a, b) = handshake()
        val sent = (0 until 5).map { a.transport.encrypt("m$it".encodeToByteArray()) }
        assertEquals("m3", b.transport.decrypt(sent[3]).decodeToString())
        assertEquals("m1", b.transport.decrypt(sent[1]).decodeToString())
        assertFailsWith<NoiseException> { b.transport.decrypt(sent[3]) }
        assertFailsWith<NoiseException> { b.transport.decrypt(sent[1]) }
        assertEquals("m0", b.transport.decrypt(sent[0]).decodeToString())
    }

    @Test
    fun messagesOlderThanTheWindowAreRefused() = withSodium {
        val (a, b) = handshake()
        val old = a.transport.encrypt("old".encodeToByteArray())
        repeat(1024) { a.transport.encrypt(ByteArray(0)) }
        b.transport.decrypt(a.transport.encrypt("new".encodeToByteArray()))
        assertFailsWith<NoiseException> { b.transport.decrypt(old) }
    }

    @Test
    fun tamperedHandshakeOrTransportBytesAreRejected() = withSodium {
        val a = NoiseHandshake(true, staticKey())
        val b = NoiseHandshake(false, staticKey())
        b.readMessage(a.writeMessage())
        val second = b.writeMessage()
        second[40] = (second[40] + 1).toByte()
        assertFailsWith<NoiseException> { a.readMessage(second) }

        val (x, y) = handshake()
        val packet = x.transport.encrypt("meet at gate 1".encodeToByteArray())
        packet[packet.size - 1] = (packet[packet.size - 1] + 1).toByte()
        assertFailsWith<NoiseException> { y.transport.decrypt(packet) }
    }

    @Test
    fun aFailedDecryptDoesNotBurnTheNonce() = withSodium {
        val (a, b) = handshake()
        val good = a.transport.encrypt("hello".encodeToByteArray())
        val forged = good.copyOf().also { it[10] = (it[10] + 1).toByte() }
        assertFailsWith<NoiseException> { b.transport.decrypt(forged) }
        assertEquals("hello", b.transport.decrypt(good).decodeToString())
    }

    @Test
    fun lowOrderEphemeralKeysAreRejected() = withSodium {
        val b = NoiseHandshake(false, staticKey())
        b.readMessage(ByteArray(32))
        assertFailsWith<NoiseException> { b.writeMessage() }
    }

    @Test
    fun messagesOutOfTurnOrMalformedAreRejectedWithoutCrashing() = withSodium {
        val a = NoiseHandshake(true, staticKey())
        assertFailsWith<NoiseException> { a.readMessage(ByteArray(32)) }
        val b = NoiseHandshake(false, staticKey())
        assertFailsWith<NoiseException> { b.writeMessage() }
        assertFailsWith<NoiseException> { b.readMessage(ByteArray(10)) }
        assertFalse(b.isComplete)

        val random = Random(7)
        repeat(500) {
            val c = NoiseHandshake(true, staticKey())
            NoiseHandshake(false, staticKey()).readMessage(c.writeMessage())
            try {
                c.readMessage(random.nextBytes(random.nextInt(0, 200)))
            } catch (e: NoiseException) {
                // Expected for random bytes.
            }
        }
        val (x, _) = handshake()
        repeat(500) {
            try {
                x.transport.decrypt(random.nextBytes(random.nextInt(0, 100)))
            } catch (e: NoiseException) {
                // Expected for random bytes.
            }
        }
    }

    private class Side(initiator: Boolean) {
        val staticKey = Random.nextBytes(32)
        val handshake = NoiseHandshake(initiator, staticKey)
        lateinit var transport: NoiseTransport
    }

    /** A complete handshake between two fresh sides, with bitchat's transport nonces. */
    private fun handshake(): Pair<Side, Side> {
        val a = Side(initiator = true)
        val b = Side(initiator = false)
        b.handshake.readMessage(a.handshake.writeMessage())
        a.handshake.readMessage(b.handshake.writeMessage())
        b.handshake.readMessage(a.handshake.writeMessage())
        a.transport = a.handshake.split()
        b.transport = b.handshake.split()
        return a to b
    }

    private fun staticKey() = Random.nextBytes(32)

    private fun publicKey(privateKey: ByteArray) =
        ScalarMultiplication.scalarMultiplicationBase(privateKey.asUByteArray()).asByteArray()
}
