package app.hushh.mesh

import app.hushh.identity.Identity
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Bytes produced by bitchat iOS's own encoder (BinaryProtocol.swift and AnnouncementPacket at
 * permissionlesstech/bitchat 5f88c6c), compiled and run with the fixed inputs below.
 * Regenerate with tools/bitchat-golden/generate.sh. Signatures come from CryptoKit, which
 * randomises Ed25519 signatures, so we verify them rather than reproduce them.
 */
class BitchatGoldenBytesTest {
    private val timestamp = 1_763_700_000_000L
    private val peerId = hex("a0289810032eb417")

    @Test
    fun identityKeysAndPeerIdMatchBitchat() = withSodium {
        val identity = goldenIdentity()
        assertEquals("358072d6365880d1aeea329adf9121383851ed21a28e3b75e965d0d2cd166254", identity.noisePublicKey.toHex())
        assertEquals("03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8", identity.signingPublicKey.toHex())
        assertEquals(PeerId("a0289810032eb417"), identity.peerId)
    }

    @Test
    fun announceMatchesBitchat() = withSodium {
        val identity = goldenIdentity()
        val payload = Announcement("quiet-otter-42", identity.noisePublicKey, identity.signingPublicKey).encode()!!
        assertEquals(
            "010e71756965742d6f747465722d34320220358072d6365880d1aeea329adf9121383851ed21a28e3b75e965d0d2cd166254" +
                "032003a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8050100",
            payload.toHex(),
        )
        val wire = "0101070000019aa4b64500020057a0289810032eb417010e71756965742d6f747465722d34320220358072d6365880d1aeea329adf9121383851ed21a28e3b75e965d0d2cd166254032003a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8050100b78728e3c819d7abb3318ff51084906c5b760c2c26178f23eea500a5aecfc0ae44d368835f76710b5fbf1a8b9d4ec0dc894519c034fa4078fdd70a746f8f6105"
        assertWireMatches(
            Packet(Packet.TYPE_ANNOUNCE, peerId, timestamp, payload),
            signature = "b78728e3c819d7abb3318ff51084906c5b760c2c26178f23eea500a5aecfc0ae44d368835f76710b5fbf1a8b9d4ec0dc894519c034fa4078fdd70a746f8f6105",
            wire = wire,
        )
        val decoded = assertNotNull(Announcement.decode(Packet.decode(hex(wire))!!.payload))
        assertEquals("quiet-otter-42", decoded.nickname)
        assertContentEquals(identity.noisePublicKey, decoded.noisePublicKey)
    }

    @Test
    fun announceWithNeighboursMatchesBitchat() = withSodium {
        val identity = goldenIdentity()
        val neighbours = listOf(PeerId("0102030405060708"), PeerId("0909090909090909"))
        val payload = Announcement("quiet-otter-42", identity.noisePublicKey, identity.signingPublicKey, neighbours).encode()!!
        assertEquals(
            "010e71756965742d6f747465722d34320220358072d6365880d1aeea329adf9121383851ed21a28e3b75e965d0d2cd166254" +
                "032003a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8041001020304050607080909090909090909050100",
            payload.toHex(),
        )
        assertEquals(neighbours, Announcement.decode(payload)!!.neighbours)
    }

    @Test
    fun nearbyMessageMatchesBitchat() = withSodium {
        assertWireMatches(
            Packet(Packet.TYPE_MESSAGE, peerId, timestamp + 1, "hello nearby 👋".encodeToByteArray()),
            signature = "c8b7656ff98e7ace1eb907b5b5701432c4c8d8f214275bd37795ecbee852f8832010b9235c595ce7bbc8d508e610292bad41e77766f1ae68dcbab725f0942001",
            wire = "0102070000019aa4b64501020011a0289810032eb41768656c6c6f206e656172627920f09f918bc8b7656ff98e7ace1eb907b5b5701432c4c8d8f214275bd37795ecbee852f8832010b9235c595ce7bbc8d508e610292bad41e77766f1ae68dcbab725f0942001",
        )
    }

    @Test
    fun compressedMessageMatchesBitchat() = withSodium {
        val text = "Nearby is public. ".repeat(20)
        val wire = "0102070000019aa4b6450206001ba0289810032eb4170168f34b4d2c4aaa54c82c5628284dcac94cd653f01b15a18108006a20267a057dc0acd51f5668b5e2500ecd848e193ea65bdf44055860e57ae223099102e88879cd5c8de06ed5910de90e1efffff79cd978bbdcc35d4e0de21a0b"
        assertEquals(text, Packet.decode(hex(wire))!!.payload.decodeToString())
        assertWireMatches(
            Packet(Packet.TYPE_MESSAGE, peerId, timestamp + 2, text.encodeToByteArray()),
            signature = "6a20267a057dc0acd51f5668b5e2500ecd848e193ea65bdf44055860e57ae223099102e88879cd5c8de06ed5910de90e1efffff79cd978bbdcc35d4e0de21a0b",
            wire = wire,
        )
    }

    @Test
    fun v2PacketWithRecipientAndRouteMatchesBitchat() = withSodium {
        val wire = "0202030000019aa4b645030b00000005a0289810032eb4170102030405060708010909090909090909763220686969a3fbacfe7684d784d7377347b705b9906fc5253a16ca15f688c30b100e2e37472a18078e7ca33f471a516bb1fd78517df3cfd9156a44e041b15de1e13f6a07"
        val decoded = Packet.decode(hex(wire))!!
        assertEquals(2, decoded.version)
        assertEquals(3, decoded.ttl)
        assertEquals("0102030405060708", decoded.recipientId!!.toHex())
        assertEquals(listOf("0909090909090909"), decoded.route.map { it.toHex() })
        assertWireMatches(
            Packet(
                Packet.TYPE_MESSAGE, peerId, timestamp + 3, "v2 hi".encodeToByteArray(), ttl = 3, version = 2,
                recipientId = hex("0102030405060708"), route = listOf(hex("0909090909090909")),
            ),
            signature = "69a3fbacfe7684d784d7377347b705b9906fc5253a16ca15f688c30b100e2e37472a18078e7ca33f471a516bb1fd78517df3cfd9156a44e041b15de1e13f6a07",
            wire = wire,
        )
    }

    @Test
    fun paddedPacketMatchesBitchat() = withSodium {
        val signature = "7b2a760c6fbc5ee669fb8abaa5afef2d30dd0acf861a2e01e6f2993b00f2b528d69797ea265b1721c3b5979ddd3b8d3bd9f6bbdc7c40105d169c39d576ec9008"
        val wire = "0102070000019aa4b64504020006a0289810032eb417706164206d65" + signature + "a4".repeat(0xa4)
        assertWireMatches(
            Packet(Packet.TYPE_MESSAGE, peerId, timestamp + 4, "pad me".encodeToByteArray()),
            signature = signature,
            wire = wire,
            padding = true,
        )
    }

    @Test
    fun packetIdsMatchBitchat() = withSodium {
        val identity = goldenIdentity()
        val announce = Announcement("quiet-otter-42", identity.noisePublicKey, identity.signingPublicKey).encode()!!
        fun id(packet: Packet) = packet.id().toHex()
        assertEquals("b57819ab9d65da1e297e711ed9d84749", id(Packet(Packet.TYPE_ANNOUNCE, peerId, timestamp, announce)))
        assertEquals("8ad438b35414effe43b3cee4140d110f", id(Packet(Packet.TYPE_MESSAGE, peerId, timestamp + 1, "hello nearby 👋".encodeToByteArray())))
        assertEquals("a9b8462c707889e5b29161372b20570d", id(Packet(Packet.TYPE_MESSAGE, peerId, timestamp + 2, "Nearby is public. ".repeat(20).encodeToByteArray())))
        // TTL, recipient and route are not part of the ID.
        assertEquals(
            "10fba58367d067b8baf1655e75ed7ab2",
            id(Packet(Packet.TYPE_MESSAGE, peerId, timestamp + 3, "v2 hi".encodeToByteArray(), ttl = 3, version = 2, recipientId = hex("0102030405060708"), route = listOf(hex("0909090909090909")))),
        )
        assertEquals("1f4b8327e66b48c563c8f699786238be", id(Packet(Packet.TYPE_MESSAGE, peerId, timestamp + 4, "pad me".encodeToByteArray())))
    }

    @Test
    fun syncRequestMatchesBitchat() {
        // The five packet IDs above, newest last.
        val ids = listOf(
            "b57819ab9d65da1e297e711ed9d84749", "8ad438b35414effe43b3cee4140d110f", "a9b8462c707889e5b29161372b20570d",
            "10fba58367d067b8baf1655e75ed7ab2", "1f4b8327e66b48c563c8f699786238be",
        )
        val small = SyncRequest.of(ids.mapIndexed { i, id -> hex(id) to timestamp + i })
        assertEquals("010001070200040000028003000611e1842fa1800400020304", small.encode().toHex())
        for (id in ids) assertTrue(SyncRequest.decode(small.encode())!!.mightContain(hex(id)))

        // 400 IDs don't fit in 400 bytes: the filter keeps the newest and says from when.
        val many = (0 until 400).map { i -> (byteArrayOf((i shr 8).toByte(), i.toByte()) + ByteArray(14) { 0xAB.toByte() }) to timestamp - i }
        assertEquals(
            "010001070200040000b18003017c9f4cfb00fba6090292f2ab3781b63ea58794dfe247b19396a53cd27b1098448bc2c6e009" +
                "118bfcdc81c7180284d27291069e0e52952d009c758b56ae4650ccac483707c960700077d800096078d0c018606bbc164f29" +
                "0e040a0d2b0943001212351292d11ead8da03354a38581ff368259b96162e0a47c82465c3e2563c4c1db1e8a0146d0847864" +
                "b3240e148816f442935e569353aabbc196de1f43a3b533aa63551d6f26f106680331a9b52898481c7dd63a1cd076cace9dd9" +
                "b9e084de114c1ea05110726524ec68d1d51c7b2c2d891d0b3fb826eb4311338152b1a4106202a39081f7358081928088ed74" +
                "d16d4ede0fc9e0e5e6a0c781afd526e4483985c41a6852252b3d02e4af0206790c2201c7e82114943d88b120881e3f1e21e8" +
                "49d944d8814ef4020294b69640652872cc4392060fe27334f57cec588f7c0c3f3e7258ab72063a30905c2c5142ac004190ec" +
                "c107bbd6d4fe3f55a255cb8652594ac409cede7d3c2c1ca91cd0f09de10f80a57f606db810505423fcf04404040002030405" +
                "00080000019aa4b6439e",
            SyncRequest.of(many).encode().toHex(),
        )
    }

    /** Our encoding with bitchat's signature equals bitchat's bytes, the signature verifies, and decoding round-trips. */
    private fun assertWireMatches(packet: Packet, signature: String, wire: String, padding: Boolean = false) {
        val signed = packet.copy(signature = hex(signature))
        assertEquals(wire, signed.encode(padding)!!.toHex())
        assertTrue(Identity.verify(hex(signature), packet.bytesForSigning()!!, goldenIdentity().signingPublicKey))
        val decoded = assertNotNull(Packet.decode(hex(wire)))
        assertContentEquals(packet.payload, decoded.payload)
        assertEquals(wire, decoded.encode(padding)!!.toHex())
    }
}
