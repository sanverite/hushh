package app.hushh.identity

import app.hushh.mesh.toHex
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.random.Random

/** What a scanned code proves: a live signature, a signature from outside ± 5 min, or nothing. */
enum class QrCheck { Valid, ClockWrong, Invalid }

/**
 * bitchat's verification QR code, `bitchat://verify?v=1&noise=…&sign=…&nick=…&ts=…&nonce=…&sig=…`
 * (FR-7). hushh never adds an `npub`. [timestamp] is in seconds; [signatureHex] signs [canonicalBytes]
 * with the [signKeyHex] key, as VerificationService.swift.
 */
class VerificationQr(
    val noiseKeyHex: String,
    val signKeyHex: String,
    val nickname: String,
    val timestamp: Long,
    val nonce: String,
    val signatureHex: String,
) {
    /** Length-prefixed UTF-8 fields, each cut at 255 bytes, as bitchat signs them. */
    fun canonicalBytes(): ByteArray {
        val fields = listOf(CONTEXT, "1", noiseKeyHex.lowercase(), signKeyHex.lowercase(), "", nickname, timestamp.toString(), nonce)
        return fields.fold(ByteArray(0)) { out, field -> out + lengthPrefixed(field.encodeToByteArray()) }
    }

    /** The text drawn in the QR code, percent-encoded as Apple's URLComponents does. */
    fun url(): String = "bitchat://verify?" + listOf(
        "v" to "1", "noise" to noiseKeyHex, "sign" to signKeyHex, "nick" to nickname,
        "ts" to timestamp.toString(), "nonce" to nonce, "sig" to signatureHex,
    ).joinToString("&") { (name, value) -> "$name=${percentEncode(value)}" }

    /** Whether the code's own key signed it, and whether it was made within 5 min of [now] (ms). */
    fun check(now: Long): QrCheck {
        val signature = hexBytes(signatureHex) ?: return QrCheck.Invalid
        val key = hexBytes(signKeyHex) ?: return QrCheck.Invalid
        if (!Identity.verify(signature, canonicalBytes(), key)) return QrCheck.Invalid
        return if (abs(now / 1000.0 - timestamp) > MAX_AGE_SECONDS) QrCheck.ClockWrong else QrCheck.Valid
    }

    companion object {
        private const val CONTEXT = "bitchat-verify-v1"
        private const val MAX_AGE_SECONDS = 5 * 60

        /** This phone's code, made at [now] (ms). */
        @OptIn(ExperimentalEncodingApi::class)
        fun signed(identity: Identity, nickname: String, now: Long, nonce: String = Base64.UrlSafe.encode(Random.nextBytes(16)).trimEnd('=')): VerificationQr {
            val unsigned = VerificationQr(identity.noisePublicKey.toHex(), identity.signingPublicKey.toHex(), nickname, now / 1000, nonce, "")
            return VerificationQr(
                unsigned.noiseKeyHex, unsigned.signKeyHex, nickname, unsigned.timestamp, nonce,
                identity.sign(unsigned.canonicalBytes()).toHex(),
            )
        }

        /** A scanned text, or null if it isn't a version 1 bitchat verification code. */
        fun parse(text: String): VerificationQr? {
            if (!text.startsWith("bitchat://verify?")) return null
            val items = text.substringAfter('?').split('&').map {
                it.substringBefore('=') to percentDecode(it.substringAfter('=', ""))
            }
            fun value(name: String) = items.firstOrNull { it.first == name }?.second
            if (value("v") != "1") return null
            return VerificationQr(
                value("noise") ?: return null, value("sign") ?: return null, value("nick") ?: return null,
                value("ts")?.toLongOrNull() ?: return null, value("nonce") ?: return null, value("sig") ?: return null,
            )
        }
    }
}

/**
 * bitchat's challenge and response, sent as Noise payloads: after a scan, a challenge carries the
 * scanned Noise key and a fresh nonce; the response adds a signature over both by the signing key.
 */
object Verify {
    const val CHALLENGE = 0x10
    const val RESPONSE = 0x11
    private val RESPONSE_CONTEXT = "bitchat-verify-resp-v1".encodeToByteArray()

    fun challenge(noiseKeyHex: String, nonce: ByteArray): ByteArray =
        byteArrayOf(CHALLENGE.toByte()) + tlv(1, noiseKeyHex.encodeToByteArray()) + tlv(2, nonce)

    /** What the response's signature covers. */
    fun responseMessage(noiseKeyHex: String, nonce: ByteArray): ByteArray =
        RESPONSE_CONTEXT + lengthPrefixed(noiseKeyHex.encodeToByteArray()) + nonce

    fun response(noiseKeyHex: String, nonce: ByteArray, signature: ByteArray): ByteArray =
        byteArrayOf(RESPONSE.toByte()) + tlv(1, noiseKeyHex.encodeToByteArray()) + tlv(2, nonce) + tlv(3, signature)

    /** The Noise key and nonce of a challenge payload, or null. */
    fun parseChallenge(payload: ByteArray): Pair<String, ByteArray>? {
        if (payload.firstOrNull()?.toInt() != CHALLENGE) return null
        val fields = readTlv(payload, 2) ?: return null
        return fields[0].decodeToString() to fields[1]
    }

    /** The Noise key, nonce and signature of a response payload, or null. */
    fun parseResponse(payload: ByteArray): Triple<String, ByteArray, ByteArray>? {
        if (payload.firstOrNull()?.toInt() != RESPONSE) return null
        val fields = readTlv(payload, 3) ?: return null
        return Triple(fields[0].decodeToString(), fields[1], fields[2])
    }

    private fun tlv(tag: Int, value: ByteArray) = byteArrayOf(tag.toByte()) + lengthPrefixed(value)

    /** Fields tagged 1 to [count] in order, after the type byte. */
    private fun readTlv(payload: ByteArray, count: Int): List<ByteArray>? {
        var i = 1
        return (1..count).map { tag ->
            if (i + 2 > payload.size || payload[i].toInt() != tag) return null
            val length = payload[i + 1].toInt() and 0xFF
            if (i + 2 + length > payload.size) return null
            payload.copyOfRange(i + 2, i + 2 + length).also { i += 2 + length }
        }
    }
}

private fun lengthPrefixed(bytes: ByteArray): ByteArray {
    val cut = bytes.copyOf(minOf(bytes.size, 255))
    return byteArrayOf(cut.size.toByte()) + cut
}

/** Characters URLComponents leaves alone in a query value. */
private const val QUERY_SAFE = "-._~!$'()*+,;:@/?"

private fun percentEncode(value: String): String = buildString {
    for (byte in value.encodeToByteArray()) {
        val c = (byte.toInt() and 0xFF).toChar()
        if (c.isLetterOrDigit() && c.code < 128 || c in QUERY_SAFE) append(c)
        else append('%').append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
    }
}

private fun percentDecode(value: String): String {
    val bytes = value.encodeToByteArray()
    val out = mutableListOf<Byte>()
    var i = 0
    while (i < bytes.size) {
        val hex = if (bytes[i] == '%'.code.toByte() && i + 2 < bytes.size) bytes.decodeToString(i + 1, i + 3).toIntOrNull(16) else null
        if (hex != null) out += hex.toByte() else out += bytes[i]
        i += if (hex != null) 3 else 1
    }
    return out.toByteArray().decodeToString()
}

internal fun hexBytes(hex: String): ByteArray? {
    if (hex.length % 2 != 0) return null
    return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toIntOrNull(16)?.toByte() ?: return null }
}
