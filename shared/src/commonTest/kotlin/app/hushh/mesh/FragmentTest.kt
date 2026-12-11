package app.hushh.mesh

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Splitting against bitchat iOS's own planner, and the reassembly limits. */
class FragmentTest {
    private val peerId = hex("a0289810032eb417")
    private val timestamp = 1_763_700_000_000L
    private val fragmentId = hex("0102030405060708")
    private val fixedSignature = ByteArray(64) { 0x55 }
    private val varied = ByteArray(300) { (it * 37 % 256).toByte() }

    /** Bytes from tools/bitchat-golden/generate.sh (BLEOutboundFragmentPlanner at bitchat 5f88c6c, unless noted). */
    @Test
    fun fragmentsMatchBitchat() = withSodium {
        val packet = Packet(Packet.TYPE_MESSAGE, peerId, timestamp + 5, varied, signature = fixedSignature)
        val fragments = packet.fragments(chunkSize = 150, fragmentId = fragmentId)
        assertEquals(
            listOf(
                "0120070000019aa4b645050000a3a0289810032eb417010203040506070800000003020102070000019aa4b6450502012ca0289810032eb41700254a6f94b9de03284d7297bce1062b50759abfe4092e53789dc2e70c31567ba0c5ea0f34597ea3c8ed12375c81a6cbf0153a5f84a9cef3183d6287acd1f61b40658aafd4f91e43688db2d7fc21466b90b5daff24496e93b8dd02274c7196bbe0052a4f7499bee3082d52779cc1e60b30557a9fc4e90e33587da2c7ec11365b",
                "0120070000019aa4b645050000a3a0289810032eb4170102030405060708000100030280a5caef14395e83a8cdf2173c6186abd0f51a3f6489aed3f81d42678cb1d6fb20456a8fb4d9fe23486d92b7dc01264b7095badf04294e7398bde2072c51769bc0e50a2f54799ec3e80d32577ca1c6eb10355a7fa4c9ee13385d82a7ccf1163b6085aacff4193e6388add2f71c41668bb0d5fa1f44698eb3d8fd22476c91b6db00254a6f94b9de03284d7297bce1062b50759abfe409",
                "0120070000019aa4b64505000063a0289810032eb417010203040506070800020003022e53789dc2e70c31567ba0c5ea0f34597ea3c8ed123755555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555",
            ),
            fragments.map { it.encode()!!.toHex() },
        )
        assertReassemblesTo(packet, fragments)
    }

    /**
     * These match bitchat 04995f6 and Android, which compress any payload of 100+ bytes with under 90 %
     * distinct bytes. bitchat iOS since 5f88c6c compresses fewer small payloads, so it sends these
     * fragments uncompressed; we keep the old rule, which peers that re-encode to verify signatures need.
     */
    @Test
    fun routedFragmentsMatchBitchat() = withSodium {
        val packet = Packet(
            0x11, peerId, timestamp + 6, varied, ttl = 6, version = 2, recipientId = hex("0102030405060708"),
            signature = fixedSignature, route = listOf(hex("0909090909090909")),
        )
        val fragments = packet.fragments(chunkSize = 200, fragmentId = fragmentId)
        assertEquals(
            listOf(
                "0220060000019aa4b645060d000000d8a0289810032eb4170102030405060708010909090909090909000000d563646266616563e760606060166412646360609cb5649b2b1b3790a1b340638600b3de167146a822464e286050f5ca9fb2f31eb3866fd1f43d0fd9b4034a67ed7fc2a9175c31f7d0731ec3b0ea05475ff19b44d62d3ef156c83ca671d9e90fa256f12d2bcf7d96b04d6a5f73f19bb4436ad7fa2b3fe59c337a375dffa3e8963d61ebadff2a9e799377dc6552f7299cb6fb01ab967fc9cc7d8f397483cae71c7cc66d105a35ffc84b3ee388da45c7df089a45372c3df55ec432ae79c5d94fe236896dab2f7c95b24fe95c77f987ac537acfc66b00",
                "0220060000019aa4b645060d000000aaa0289810032eb4170102030405060708010909090909090909000000d563646266616563e76060646016fcade09ad5bfe5e63f658fdc49dbef30aa79174cdd759f45d3af78c6de47ec3a8165b30f3ce5d20fa99c77f805af5178cdc263af054ca3ea979c7c276c11dbb4fccc4731eb84d655e7bf48da2577acbdf45dc631ad7bc3d55ff22e997d9b6ffc5572cf99b8ed3683aa57fe949df798357c8ba6ef79c8a61d503a6bff134ebde08ab9879ef31886552f38fa8adf24b26ef189b742e6a1e40300",
                "0220060000019aa4b645060900000012a0289810032eb4170102030405060708010909090909090909010203040506070800020003115555555555",
            ),
            fragments.map { it.encode()!!.toHex() },
        )
        assertReassemblesTo(packet, fragments)
    }

    @Test
    fun routedFragmentsFromCurrentBitchatIosReassemble() = withSodium {
        val packet = Packet(
            0x11, peerId, timestamp + 6, varied, ttl = 6, version = 2, recipientId = hex("0102030405060708"),
            signature = fixedSignature, route = listOf(hex("0909090909090909")),
        )
        val fragments = listOf(
                "0220060000019aa4b6450609000000d5a0289810032eb4170102030405060708010909090909090909010203040506070800000003110211060000019aa4b645060b0000012ca0289810032eb417010203040506070801090909090909090900254a6f94b9de03284d7297bce1062b50759abfe4092e53789dc2e70c31567ba0c5ea0f34597ea3c8ed12375c81a6cbf0153a5f84a9cef3183d6287acd1f61b40658aafd4f91e43688db2d7fc21466b90b5daff24496e93b8dd02274c7196bbe0052a4f7499bee3082d52779cc1e60b30557a9fc4e90e33587da2c7ec11365b80a5caef14395e83a8cdf2173c6186abd0f51a3f6489aed3f81d42678cb1d6",
                "0220060000019aa4b6450609000000d5a0289810032eb417010203040506070801090909090909090901020304050607080001000311fb20456a8fb4d9fe23486d92b7dc01264b7095badf04294e7398bde2072c51769bc0e50a2f54799ec3e80d32577ca1c6eb10355a7fa4c9ee13385d82a7ccf1163b6085aacff4193e6388add2f71c41668bb0d5fa1f44698eb3d8fd22476c91b6db00254a6f94b9de03284d7297bce1062b50759abfe4092e53789dc2e70c31567ba0c5ea0f34597ea3c8ed12375555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555",
                "0220060000019aa4b645060900000012a0289810032eb4170102030405060708010909090909090909010203040506070800020003115555555555",
        ).map { Packet.decode(hex(it))!! }
        assertReassemblesTo(packet, fragments)
    }

    @Test
    fun aFragmentOfAPacketFitsTheWriteSize() = withSodium {
        val packet = Packet(
            0x11, peerId, timestamp, ByteArray(2_000) { it.toByte() }, version = 2, recipientId = hex("0102030405060708"),
            signature = fixedSignature, route = List(4) { hex("0909090909090909") },
        )
        for (writeSize in listOf(185, 244, 512)) {
            val fragments = packet.fragments(packet.fragmentChunkSize(writeSize), fragmentId)
            assertTrue(fragments.all { it.encode()!!.size <= writeSize }, "write size $writeSize")
            assertReassemblesTo(packet, fragments)
        }
    }

    @Test
    fun atMost16AssembliesAtOnceOldestEvicted() {
        val assembler = FragmentAssembler()
        for (i in 0..16) assertNull(assembler.add(part(i, index = 0, total = 2), now = i.toLong()))
        assertNotNull(assembler.add(part(1, index = 1, total = 2), now = 20))
        assertNotNull(assembler.add(part(16, index = 1, total = 2), now = 20))
        assertNull(assembler.add(part(0, index = 1, total = 2), now = 20), "the oldest was evicted")
    }

    @Test
    fun atMost1MiBInAllOldestEvicted() {
        val assembler = FragmentAssembler()
        val chunk = 100_000
        repeat(6) { assertNull(assembler.add(part(0, index = it, total = 7, size = chunk), now = 0)) }
        // 600 KB + 500 KB is over 1 MiB, so the first assembly goes.
        repeat(5) { assertNull(assembler.add(part(1, index = it, total = 6, size = chunk), now = 1)) }
        assertNull(assembler.add(part(0, index = 6, total = 7, size = chunk), now = 2))
        assertEquals(6 * chunk, assembler.add(part(1, index = 5, total = 6, size = chunk), now = 2)?.size)
    }

    @Test
    fun anAssemblyLasts30s() {
        val assembler = FragmentAssembler()
        assembler.add(part(0, index = 0, total = 2), now = 0)
        assembler.add(part(1, index = 0, total = 2), now = 1)
        assembler.expire(now = 30_000)
        assertNotNull(assembler.add(part(0, index = 1, total = 2), now = 30_000))
        assembler.expire(now = 30_002)
        assertNull(assembler.add(part(1, index = 1, total = 2), now = 30_002))
    }

    @Test
    fun malformedOrInconsistentFragmentsAreIgnored() {
        val assembler = FragmentAssembler()
        assertNull(assembler.add(part(0, index = 2, total = 2), now = 0), "index past total")
        assertNull(assembler.add(part(0, index = 0, total = 0), now = 0), "no parts")
        assertNull(assembler.add(part(0, index = 0, total = 2), now = 0))
        assertNull(assembler.add(part(0, index = 1, total = 3), now = 0), "a different total")
        assertNotNull(assembler.add(part(0, index = 1, total = 2), now = 0))
    }

    /** Part [index] of [total] of assembly [n], all from one sender. */
    private fun part(n: Int, index: Int, total: Int, size: Int = 10): Packet {
        val header = ByteArray(8) { if (it == 7) n.toByte() else 0 } +
            byteArrayOf((index shr 8).toByte(), index.toByte(), (total shr 8).toByte(), total.toByte(), Packet.TYPE_MESSAGE.toByte())
        return Packet(Packet.TYPE_FRAGMENT, peerId, timestamp, header + ByteArray(size) { index.toByte() })
    }

    private fun assertReassemblesTo(packet: Packet, fragments: List<Packet>) {
        val assembler = FragmentAssembler()
        val wire = fragments.map { assembler.add(Packet.decode(it.encode()!!)!!, now = 0) }.last()
        assertContentEquals(packet.encode(), wire)
    }
}
