package app.hushh.identity

import app.hushh.mesh.goldenIdentity
import app.hushh.mesh.hex
import app.hushh.mesh.toHex
import app.hushh.mesh.withSodium
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * bitchat publishes no Group vectors, so these bytes come from its own GroupProtocol.swift and
 * GroupCrypto.swift (permissionlesstech/bitchat 6ef4a26) run by tools/bitchat-golden/generate.sh with
 * fixed keys: the golden Identity creates "Gate 3 crew" and Rahul is a member and, in v2, a co-admin.
 * bitchat's signatures and nonces are random, so we verify and open its bytes and compare the rest.
 */
class GroupGoldenTest {
    private val me by lazy { goldenIdentity() }
    private val rahul by lazy { Identity.fromSeeds(noiseSeed = ByteArray(32) { (0x60 + it).toByte() }, signingSeed = ByteArray(32) { (0x40 + it).toByte() }) }
    private val groupId = ByteArray(16) { (0x10 + it).toByte() }
    private val key = ByteArray(32) { (0x80 + it).toByte() }
    private val members get() = listOf(
        GroupMember(Fingerprint.of(me.noisePublicKey), me.signingPublicKey, "quiet-otter-42"),
        GroupMember(Fingerprint.of(rahul.noisePublicKey), rahul.signingPublicKey, "राहुल"),
    )

    private val roster = "02a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b80e71756965742d6f747465722d343216786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e2543b92ff1095511476adc8369db6ddc933665a11978dda1404ee1066ca9559d0fe0a4b0e0a4bee0a4b9e0a581e0a4b2"
    private val stateV1 = "010010101112131415161718191a1b1c1d1e1f02000b4761746520332063726577030020808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f040004000000010500a002a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b80e71756965742d6f747465722d343216786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e2543b92ff1095511476adc8369db6ddc933665a11978dda1404ee1066ca9559d0fe0a4b0e0a4bee0a4b9e0a581e0a4b2060020a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e07004005e1cddc896b1207debe7f6d60c1ccc69d0c445b1d1da38ce177f02aa41d2e57eb80378721bfd873b0629a446f4b12b16732446b646b0f06c951f6b4b96daa0b0c0040c0d8faf90db6615d498ea966b337006af8de2265d1ae9d3890e91c5bb4e64405e21fb7c9a3bace4c58f7026e1c38fa7515a623e077e0e9cb93a3f327f3712c07"
    private val stateV2 = "010010101112131415161718191a1b1c1d1e1f02000b4761746520332063726577030020808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f040004000000020500a002a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b80e71756965742d6f747465722d343216786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e2543b92ff1095511476adc8369db6ddc933665a11978dda1404ee1066ca9559d0fe0a4b0e0a4bee0a4b9e0a581e0a4b2060020a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e070040f57e247c591b00209d0a3234d89972a1ab4f04ea39b822170ba365647a679fedb53cfcde4c17893386c0eef471b364d28727db0ed5512e7e1e91e55ab663c20809004102a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e16786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e0a002016786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e0b0001000c00406bf613927595755f33fd7349b7b13f20ef8eb457f5377cd2ce254c4332655a73663a11e6d4c9b0abe16cbaa05d65c06f3881590b56c94460d3c7d2fd338aaa06"
    private val message = "010010101112131415161718191a1b1c1d1e1f0200040000000103000c3dc98ee96cf39d23f7f647230400f36229ec8a036383e00eedd5fd521073cef17826bbd2ca02e554431d98efe3fe31d083327803e4ad74c17761d8dfc027640f73fb4d5816ce9ad8d3aecc693247e3638c0381c3b258c02333c4a5954382bac131fdaa813c8aceadba7069de91ebab8598bb36aea0646248d1241d63756fcd0fcf82f603cdc26a01cba56e5d7d3462c50e2126171c2a05bc1c1118bc390ab102cf9b7a8168e9dd752240cca1079f76aeb8ab9ad29a3e0e7ecdb560ac9b0d890bc204d4c48e38f9bc72715bd0e08d465cf01fdaa453816dfcff1eb913b12f609f6d21c9d068cb2839cf9e247b87c066311ca469b12d4f60a3f60049a5377d82c7b1ad"
    private val keySync = "42434b533100010010101112131415161718191a1b1c1d1e1f020004000000010300040000000204002016786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e0500080000019aa4b6450006004079650182f0d66e839ef638a3bfeb9c46e093582fbd94bc83cd9dfb38a2c3f18730162cfc5393c6ef1da7f1de43daf748694daecc3e6a90bd655d80209377cf0d"

    /** bitchat adds a v3 signature (TLV 0x0C) that hushh neither checks nor sends. */
    private fun withoutV3(state: String) = GroupWire.tlvs(hex(state))!!.filter { it.first != 0x0C }
        .fold(ByteArray(0)) { out, (type, value) -> out + GroupWire.tlv(type, value) }.toHex()

    @Test
    fun keysMatchBitchat() = withSodium {
        assertEquals("675dd574ed7789310b3d2e7681f3790b466c773b1521fecf36577958371ea52f", rahul.noisePublicKey.toHex())
        assertEquals("2543b92ff1095511476adc8369db6ddc933665a11978dda1404ee1066ca9559d", rahul.signingPublicKey.toHex())
    }

    @Test
    fun rosterMatchesBitchat() = withSodium {
        assertEquals(roster, GroupWire.encodeRoster(members)!!.toHex())
    }

    @Test
    fun aCreatorSignedStateMatchesBitchat() = withSodium {
        val state = assertNotNull(GroupState.decode(hex(stateV1)))
        assertEquals("Gate 3 crew", state.name)
        assertEquals(1, state.epoch)
        assertContentEquals(key, state.key)
        assertEquals(Fingerprint.of(me.noisePublicKey), state.creator)
        assertEquals(listOf(state.creator), state.admins)
        assertEquals(state.creator, state.signer)
        assertEquals(listOf("quiet-otter-42", "राहुल"), state.members.map { it.nickname })
        assertTrue(state.verify(me.signingPublicKey))
        assertFalse(state.verify(rahul.signingPublicKey))
        assertEquals(withoutV3(stateV1), state.encode().toHex())

        val ours = GroupState.signed(me, groupId, "Gate 3 crew", key, 1, members, state.creator, listOf(state.creator))
        assertEquals(withoutV3(stateV1), ours.withSignature(state.signature).encode().toHex())
        assertTrue(ours.verify(me.signingPublicKey))
    }

    @Test
    fun aCoAdminSignedStateMatchesBitchat() = withSodium {
        val state = assertNotNull(GroupState.decode(hex(stateV2)))
        val rahulFp = Fingerprint.of(rahul.noisePublicKey)
        assertEquals(2, state.epoch)
        assertEquals(rahulFp, state.signer)
        assertEquals(listOf(Fingerprint.of(me.noisePublicKey), rahulFp), state.admins)
        assertTrue(state.verify(rahul.signingPublicKey))
        assertEquals(withoutV3(stateV2), state.encode().toHex())

        val ours = GroupState.signed(rahul, groupId, "Gate 3 crew", key, 2, members, state.creator, state.admins)
        assertEquals(withoutV3(stateV2), ours.withSignature(state.signature).encode().toHex())
        assertTrue(ours.verify(rahul.signingPublicKey))
    }

    @Test
    fun aChangedStateNoLongerVerifies() = withSodium {
        val state = assertNotNull(GroupState.decode(hex(stateV1)))
        val renamed = hex(stateV1.replace("4761746520332063726577", "4761746520392063726577"))
        assertFalse(GroupState.decode(renamed)!!.verify(me.signingPublicKey))
        assertTrue(state.verify(me.signingPublicKey))
    }

    @Test
    fun aBitchatGroupMessageOpensAndOursHasTheSameShape() = withSodium {
        val envelope = assertNotNull(GroupEnvelope.decode(hex(message)))
        assertContentEquals(groupId, envelope.groupId)
        assertEquals(1, envelope.epoch)
        val opened = assertNotNull(envelope.open(key))
        assertEquals("meet at gate 3 🚪", opened.content)
        assertEquals("msg-1", opened.messageId)
        assertEquals("quiet-otter-42", opened.nickname)
        assertEquals(1_763_700_000_000L, opened.timestamp)
        assertContentEquals(me.signingPublicKey, opened.senderSigningKey)

        val ours = GroupEnvelope.seal(me, "quiet-otter-42", groupId, 1, key, "msg-1", 1_763_700_000_000L, "meet at gate 3 🚪", envelope.nonce)
        // Same nonce, so the same bytes but for the signatures inside, which are as long.
        assertEquals(message.length, ours.encode().toHex().length)
        assertEquals(message.take(2 * (19 + 7 + 15)), ours.encode().toHex().take(2 * (19 + 7 + 15)))
        assertEquals("meet at gate 3 🚪", ours.open(key)!!.content)

        assertNull(envelope.open(ByteArray(32)))
        assertNull(GroupEnvelope(envelope.groupId, 2, envelope.nonce, envelope.ciphertext).open(key), "the epoch is bound")
    }

    @Test
    fun aKeySyncRequestMatchesBitchat() = withSodium {
        val request = assertNotNull(KeySyncRequest.decode(hex(keySync)))
        assertEquals(Fingerprint.of(rahul.noisePublicKey), request.requester)
        assertEquals(1, request.currentEpoch)
        assertEquals(2, request.observedEpoch)
        assertTrue(request.verify(rahul.signingPublicKey))
        assertFalse(request.verify(me.signingPublicKey))
        assertEquals(keySync, request.encode().toHex())
        val ours = KeySyncRequest.signed(rahul, groupId, 1, 2, 1_763_700_000_000L)
        assertEquals(keySync.dropLast(128), ours.encode().toHex().dropLast(128))
    }
}
