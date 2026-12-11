package app.hushh.identity

import app.hushh.mesh.toHex
import com.ionspin.kotlin.crypto.aead.AuthenticatedEncryptionWithAssociatedData
import com.ionspin.kotlin.crypto.hash.Hash
import kotlin.random.Random

/*
 * bitchat's Private Groups wire formats (GroupProtocol.swift and GroupCrypto.swift, bitchat 6ef4a26, unchanged at 5f88c6c),
 * written from its source (ADR-0008). Fields hushh doesn't use (Crew Mode, Nostr routing, the v3
 * signature) are skipped on the way in and never sent.
 */

/** A Group member as the roster lists them. */
class GroupMember(val fingerprint: Fingerprint, val signingKey: ByteArray, val nickname: String)

/** bitchat's TLVs with 16-bit lengths, and the roster blob. */
object GroupWire {
    const val MAX_MEMBERS = 64
    const val ID_SIZE = 16
    const val KEY_SIZE = 32
    private const val MAX_NICKNAME_BYTES = 64

    fun tlv(type: Int, value: ByteArray): ByteArray =
        byteArrayOf(type.toByte(), (value.size shr 8).toByte(), value.size.toByte()) + value

    /** The (type, value) pairs, or null if the framing is broken. */
    fun tlvs(bytes: ByteArray): List<Pair<Int, ByteArray>>? {
        val out = mutableListOf<Pair<Int, ByteArray>>()
        var i = 0
        while (i < bytes.size) {
            if (bytes.size - i < 3) return null
            val length = ((bytes[i + 1].toInt() and 0xFF) shl 8) or (bytes[i + 2].toInt() and 0xFF)
            if (bytes.size - i - 3 < length) return null
            out += (bytes[i].toInt() and 0xFF) to bytes.copyOfRange(i + 3, i + 3 + length)
            i += 3 + length
        }
        return out
    }

    /** A count, then each member's fingerprint, signing key and Nickname (cut to 64 bytes on a character). */
    fun encodeRoster(members: List<GroupMember>): ByteArray? {
        if (members.size > MAX_MEMBERS) return null
        var out = byteArrayOf(members.size.toByte())
        for (member in members) {
            val fingerprint = hexBytes(member.fingerprint.hex) ?: return null
            if (fingerprint.size != 32 || member.signingKey.size != 32) return null
            var nickname = member.nickname
            while (nickname.encodeToByteArray().size > MAX_NICKNAME_BYTES) nickname = nickname.dropLast(if (nickname.length > 1 && nickname[nickname.length - 1].isLowSurrogate()) 2 else 1)
            val nick = nickname.encodeToByteArray()
            out += fingerprint + member.signingKey + byteArrayOf(nick.size.toByte()) + nick
        }
        return out
    }

    fun decodeRoster(bytes: ByteArray): List<GroupMember>? {
        val count = bytes.firstOrNull()?.toInt()?.and(0xFF) ?: return null
        if (count > MAX_MEMBERS) return null
        var i = 1
        val members = List(count) {
            if (bytes.size - i < 65) return null
            val fingerprint = Fingerprint(bytes.copyOfRange(i, i + 32).toHex())
            val signingKey = bytes.copyOfRange(i + 32, i + 64)
            val length = bytes[i + 64].toInt() and 0xFF
            if (bytes.size - i - 65 < length) return null
            val nickname = bytes.copyOfRange(i + 65, i + 65 + length).decodeToString()
            i += 65 + length
            GroupMember(fingerprint, signingKey, nickname)
        }
        return if (i == bytes.size) members else null
    }

    fun uint32(value: Long) = ByteArray(4) { (value shr (8 * (3 - it))).toByte() }
    fun uint64(value: Long) = ByteArray(8) { (value shr (8 * (7 - it))).toByte() }
    fun number(bytes: ByteArray): Long = bytes.fold(0L) { n, b -> (n shl 8) or (b.toLong() and 0xFF) }
}

/**
 * Admin-signed Group state, sent in an invite (`0x06`) and a key update (`0x07`) over Noise. A state
 * signed by its creator alone uses bitchat's v1 signature; one with co-admins or another signer, v2.
 */
class GroupState(
    val groupId: ByteArray,
    val name: String,
    val key: ByteArray,
    val epoch: Long,
    val members: List<GroupMember>,
    val creator: Fingerprint,
    val admins: List<Fingerprint>,
    val signer: Fingerprint,
    private val crewMode: Boolean,
    val signature: ByteArray,
) {
    private val v2 get() = signer != creator || admins != listOf(creator) || crewMode

    /** What the signature covers. */
    private fun signedBytes(): ByteArray {
        val roster = GroupWire.encodeRoster(members) ?: return ByteArray(0)
        val common = groupId + GroupWire.uint32(epoch) + sha256(key) + sha256(roster) + sha256(name.encodeToByteArray())
        if (!v2) return V1.encodeToByteArray() + common
        val adminList = admins.map { it.hex }.sorted().joinToString(",")
        return V2.encodeToByteArray() + common + sha256(adminList.encodeToByteArray()) +
            sha256(signer.hex.encodeToByteArray()) + byteArrayOf(if (crewMode) 1 else 0)
    }

    /** Whether [signingKey], the signer's, signed this state. */
    fun verify(signingKey: ByteArray) = Identity.verify(signature, signedBytes(), signingKey)

    fun withSignature(signature: ByteArray) = GroupState(groupId, name, key, epoch, members, creator, admins, signer, crewMode, signature)

    fun encode(): ByteArray {
        var out = GroupWire.tlv(1, groupId) + GroupWire.tlv(2, name.encodeToByteArray()) + GroupWire.tlv(3, key) +
            GroupWire.tlv(4, GroupWire.uint32(epoch)) + GroupWire.tlv(5, GroupWire.encodeRoster(members)!!) +
            GroupWire.tlv(6, hexBytes(creator.hex)!!) + GroupWire.tlv(7, signature)
        if (v2) {
            out += GroupWire.tlv(9, byteArrayOf(admins.size.toByte()) + admins.fold(ByteArray(0)) { a, f -> a + hexBytes(f.hex)!! })
            out += GroupWire.tlv(0x0A, hexBytes(signer.hex)!!) + GroupWire.tlv(0x0B, byteArrayOf(if (crewMode) 1 else 0))
        }
        return out
    }

    companion object {
        private const val V1 = "bitchat-group-v1"
        private const val V2 = "bitchat-group-v2"

        fun signed(
            signer: Identity, groupId: ByteArray, name: String, key: ByteArray, epoch: Long,
            members: List<GroupMember>, creator: Fingerprint, admins: List<Fingerprint>,
        ): GroupState {
            val unsigned = GroupState(groupId, name, key, epoch, members, creator, admins, Fingerprint.of(signer.noisePublicKey), false, ByteArray(0))
            return unsigned.withSignature(signer.sign(unsigned.signedBytes()))
        }

        fun decode(bytes: ByteArray): GroupState? {
            var groupId: ByteArray? = null
            var name: String? = null
            var key: ByteArray? = null
            var epoch: Long? = null
            var members: List<GroupMember>? = null
            var creator: Fingerprint? = null
            var signature: ByteArray? = null
            var admins: List<Fingerprint>? = null
            var signer: Fingerprint? = null
            var crewMode = false
            for ((type, value) in GroupWire.tlvs(bytes) ?: return null) when {
                type == 1 && value.size == GroupWire.ID_SIZE -> groupId = value
                type == 2 -> name = value.decodeToString()
                type == 3 && value.size == GroupWire.KEY_SIZE -> key = value
                type == 4 && value.size == 4 -> epoch = GroupWire.number(value)
                type == 5 -> members = GroupWire.decodeRoster(value)
                type == 6 && value.size == 32 -> creator = Fingerprint(value.toHex())
                type == 7 && value.size == 64 -> signature = value
                type == 9 -> admins = decodeAdmins(value)
                type == 0x0A && value.size == 32 -> signer = Fingerprint(value.toHex())
                type == 0x0B && value.size == 1 -> crewMode = value[0].toInt() == 1
            }
            if (members.isNullOrEmpty() || creator == null) return null
            return GroupState(
                groupId ?: return null, name ?: return null, key ?: return null, epoch ?: return null, members,
                creator, admins ?: listOf(creator), signer ?: creator, crewMode, signature ?: return null,
            )
        }

        private fun decodeAdmins(bytes: ByteArray): List<Fingerprint>? {
            val count = bytes.firstOrNull()?.toInt()?.and(0xFF) ?: return null
            if (count == 0 || count > GroupWire.MAX_MEMBERS || bytes.size != 1 + count * 32) return null
            return List(count) { Fingerprint(bytes.copyOfRange(1 + it * 32, 33 + it * 32).toHex()) }
        }
    }
}

/** A Group message opened: its sender's signature checked, though not yet that they are a member. */
class GroupMessage(
    val messageId: String,
    val senderSigningKey: ByteArray,
    val nickname: String,
    val timestamp: Long,
    val content: String,
)

/**
 * The payload of a Group message packet (`0x25`). The group ID and epoch are cleartext and bound as
 * associated data; the sender, text and time are sealed with the Group key, signed by the sender.
 */
class GroupEnvelope(val groupId: ByteArray, val epoch: Long, val nonce: ByteArray, val ciphertext: ByteArray) {
    fun encode() = GroupWire.tlv(1, groupId) + GroupWire.tlv(2, GroupWire.uint32(epoch)) + GroupWire.tlv(3, nonce) + GroupWire.tlv(4, ciphertext)

    /** The message, if [key] opens it and its sender's signatures (v1, and v2 when present) hold; else null. */
    fun open(key: ByteArray): GroupMessage? {
        val inner = try {
            AuthenticatedEncryptionWithAssociatedData.chaCha20Poly1305IetfDecrypt(
                ciphertext.asUByteArray(), (groupId + GroupWire.uint32(epoch)).asUByteArray(), nonce.asUByteArray(), key.asUByteArray(),
            ).asByteArray()
        } catch (e: Exception) {
            return null
        }
        val fields = GroupWire.tlvs(inner)?.toMap() ?: return null
        val messageId = fields[1]?.decodeToString()?.takeIf { it.isNotEmpty() } ?: return null
        val sender = fields[2]?.takeIf { it.size == 32 } ?: return null
        val nickname = fields[3]?.decodeToString() ?: return null
        val timestamp = fields[4]?.takeIf { it.size == 8 }?.let(GroupWire::number) ?: return null
        val content = fields[5]?.decodeToString() ?: return null
        val signature = fields[6]?.takeIf { it.size == 64 } ?: return null
        if (!Identity.verify(signature, v1Signed(groupId, epoch, messageId, timestamp, content), sender)) return null
        val signatureV2 = fields[0x0D]?.takeIf { it.size == 64 }
        if (signatureV2 != null && !Identity.verify(signatureV2, v2Signed(groupId, epoch, messageId, nickname, timestamp, content), sender)) return null
        return GroupMessage(messageId, sender, nickname, timestamp, content)
    }

    companion object {
        fun decode(bytes: ByteArray): GroupEnvelope? {
            val fields = GroupWire.tlvs(bytes) ?: return null
            fun field(type: Int) = fields.firstOrNull { it.first == type }?.second
            val groupId = field(1)?.takeIf { it.size == GroupWire.ID_SIZE } ?: return null
            val epoch = field(2)?.takeIf { it.size == 4 }?.let(GroupWire::number) ?: return null
            val nonce = field(3)?.takeIf { it.size == 12 } ?: return null
            val ciphertext = field(4)?.takeIf { it.isNotEmpty() } ?: return null
            return GroupEnvelope(groupId, epoch, nonce, ciphertext)
        }

        /** Seals [content] from [sender], signed with both of bitchat's message signatures. */
        fun seal(
            sender: Identity, nickname: String, groupId: ByteArray, epoch: Long, key: ByteArray,
            messageId: String, timestamp: Long, content: String, nonce: ByteArray = Random.nextBytes(12),
        ): GroupEnvelope {
            val inner = GroupWire.tlv(1, messageId.encodeToByteArray()) + GroupWire.tlv(2, sender.signingPublicKey) +
                GroupWire.tlv(3, nickname.encodeToByteArray()) + GroupWire.tlv(4, GroupWire.uint64(timestamp)) +
                GroupWire.tlv(5, content.encodeToByteArray()) +
                GroupWire.tlv(6, sender.sign(v1Signed(groupId, epoch, messageId, timestamp, content))) +
                GroupWire.tlv(0x0D, sender.sign(v2Signed(groupId, epoch, messageId, nickname, timestamp, content)))
            val ciphertext = AuthenticatedEncryptionWithAssociatedData.chaCha20Poly1305IetfEncrypt(
                inner.asUByteArray(), (groupId + GroupWire.uint32(epoch)).asUByteArray(), nonce.asUByteArray(), key.asUByteArray(),
            ).asByteArray()
            return GroupEnvelope(groupId, epoch, nonce, ciphertext)
        }

        private fun v1Signed(groupId: ByteArray, epoch: Long, messageId: String, timestamp: Long, content: String) =
            "bitchat-group-msg-v1".encodeToByteArray() + groupId + GroupWire.uint32(epoch) + messageId.encodeToByteArray() +
                GroupWire.uint64(timestamp) + content.encodeToByteArray()

        private fun v2Signed(groupId: ByteArray, epoch: Long, messageId: String, nickname: String, timestamp: Long, content: String): ByteArray {
            fun prefixed(bytes: ByteArray) = GroupWire.uint32(bytes.size.toLong()) + bytes
            return "bitchat-group-msg-v2".encodeToByteArray() + groupId + GroupWire.uint32(epoch) +
                prefixed(messageId.encodeToByteArray()) + prefixed(nickname.encodeToByteArray()) +
                GroupWire.uint64(timestamp) + prefixed(content.encodeToByteArray())
        }
    }
}

/**
 * bitchat's key-sync request, sent in a key update (`0x07`) over Noise: a member who saw a newer
 * epoch asks an admin to send the current state again. Signed by the member.
 */
class KeySyncRequest(
    val groupId: ByteArray,
    val currentEpoch: Long,
    val observedEpoch: Long,
    val requester: Fingerprint,
    val timestamp: Long,
    val signature: ByteArray,
) {
    private fun signedBytes() = DOMAIN.encodeToByteArray() + groupId + GroupWire.uint32(currentEpoch) +
        GroupWire.uint32(observedEpoch) + hexBytes(requester.hex)!! + GroupWire.uint64(timestamp)

    fun verify(signingKey: ByteArray) = Identity.verify(signature, signedBytes(), signingKey)

    fun encode() = MAGIC + GroupWire.tlv(1, groupId) + GroupWire.tlv(2, GroupWire.uint32(currentEpoch)) +
        GroupWire.tlv(3, GroupWire.uint32(observedEpoch)) + GroupWire.tlv(4, hexBytes(requester.hex)!!) +
        GroupWire.tlv(5, GroupWire.uint64(timestamp)) + GroupWire.tlv(6, signature)

    companion object {
        /** "BCKS1" and a zero byte, so a state decoder never mistakes it for a state. */
        val MAGIC = "BCKS1".encodeToByteArray() + 0
        private const val DOMAIN = "bitchat-group-keysync-v1"

        fun signed(requester: Identity, groupId: ByteArray, currentEpoch: Long, observedEpoch: Long, timestamp: Long): KeySyncRequest {
            val unsigned = KeySyncRequest(groupId, currentEpoch, observedEpoch, Fingerprint.of(requester.noisePublicKey), timestamp, ByteArray(0))
            return KeySyncRequest(groupId, currentEpoch, observedEpoch, unsigned.requester, timestamp, requester.sign(unsigned.signedBytes()))
        }

        fun decode(bytes: ByteArray): KeySyncRequest? {
            if (bytes.size < MAGIC.size || !bytes.copyOf(MAGIC.size).contentEquals(MAGIC)) return null
            val fields = GroupWire.tlvs(bytes.copyOfRange(MAGIC.size, bytes.size))?.toMap() ?: return null
            return KeySyncRequest(
                fields[1]?.takeIf { it.size == GroupWire.ID_SIZE } ?: return null,
                fields[2]?.takeIf { it.size == 4 }?.let(GroupWire::number) ?: return null,
                fields[3]?.takeIf { it.size == 4 }?.let(GroupWire::number) ?: return null,
                fields[4]?.takeIf { it.size == 32 }?.let { Fingerprint(it.toHex()) } ?: return null,
                fields[5]?.takeIf { it.size == 8 }?.let(GroupWire::number) ?: return null,
                fields[6]?.takeIf { it.size == 64 } ?: return null,
            )
        }
    }
}

private fun sha256(bytes: ByteArray) = Hash.sha256(bytes.asUByteArray()).asByteArray()
