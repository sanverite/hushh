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
 * GroupCrypto.swift (permissionlesstech/bitchat 5f88c6c) run by tools/bitchat-golden/generate.sh with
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
    private val stateV1 = "010010101112131415161718191a1b1c1d1e1f02000b4761746520332063726577030020808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f040004000000010500a002a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b80e71756965742d6f747465722d343216786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e2543b92ff1095511476adc8369db6ddc933665a11978dda1404ee1066ca9559d0fe0a4b0e0a4bee0a4b9e0a581e0a4b2060020a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e07004073a9c04a77570044c01bc92b9fabc11295873bc887ce4fdfec4855491b7804049e01d864b7fadf08ea3c4462f24bab2f8fb875969e37287fb86ba3c012930e060c00402df1803d7fc3a3e7815351e7121356ebd48582e303199aa6df600fcafd98a618fdb124d89ef67c436b911a62bc3a372524a570bb165689ed4a69587eb73a1b07"
    private val stateV2 = "010010101112131415161718191a1b1c1d1e1f02000b4761746520332063726577030020808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f040004000000020500a002a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b80e71756965742d6f747465722d343216786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e2543b92ff1095511476adc8369db6ddc933665a11978dda1404ee1066ca9559d0fe0a4b0e0a4bee0a4b9e0a581e0a4b2060020a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e070040bf62a45bd90c6d9e2c0df71e7f603e1a5e9c5100a639a543ecf8ce077dd4d02124610701aaa8a6f9611c3aa8b0a2b0145d134a5c6db7a98389be6a9cdaac3d0909004102a0289810032eb417274eebc4a38e6899b935321d53554e32ec6322f0fa1e724e16786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e0a002016786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e0b0001000c004085375f99a02da4b2221c613ca07c7881e3a86d07d3f9bc5321416e0af5e591b0c5e7a49ed7436112fe3a2c00434018b8b087a098b4f0ebbd0e01a9804a618907"
    private val message = "010010101112131415161718191a1b1c1d1e1f0200040000000103000c8997adcc7f95f1f88258249b0400f3fef6e6c1daafef7d8175c1cb661c83d9da16b5f55c50bf8c5099f2b41874772089ff44e1a26de5b3fab8a582fc86dc969544d350fde6e6f06b5f2e9bd9b105038c250b4f62e3802edbc9020845bbf549f708dc216c65c24d81bf0239b667b463c42615bfb180e037a2359c9e5bc185f63b34abc6fd40ac6b3d8eb25da38d996ea932317cacc870cbbc9bc9a7006288e765644b0dcb18ee6f811555c5e6ef61b2e01056b11059e44d3263e5f2df3318158bdf59d4e8565755c81b525b097fa0b71d535be824f78129ce60864311b5609bba95c8b9da1b1f3c42e17e2a35a72ce3d305206bfee988916c218994677688347b6339"
    private val keySync = "42434b533100010010101112131415161718191a1b1c1d1e1f020004000000010300040000000204002016786d4e5ef744112f1ac45c977dffe54d67cc9de645ef8cfed3dea798f0c04e0500080000019aa4b64500060040afbf40d27b4500b2220e8c21c5d27cd1ca98235264e23cc010851654d7efd93188f296fd13a0f6e017614c4f408db0dd89a92067bf151c9fc6bfb37584c6bf0b"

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
