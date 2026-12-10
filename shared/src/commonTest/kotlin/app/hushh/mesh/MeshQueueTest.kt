package app.hushh.mesh

import app.hushh.identity.Identity
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Per-Link send queues, stalled Links, and the limits on what one Peer or Link can push through. */
class MeshQueueTest {
    private val asha by lazy { Identity.generate() }
    private val bilal by lazy { Identity.generate() }

    /** A core at 10 s with asha announced on Link "a" and another Link "x"; the radio says when writes are done. */
    private class Phone {
        val phone = TestPhone("me").apply { writesDone = false }
        val core = phone.core
        var now = 10_000L
            private set

        init {
            core.tick(now)
            core.linkConnected("a")
            core.linkConnected("x")
        }

        /** Moves the clock on. Writes on "a", which no test looks at, finish as they go. */
        fun tick(millis: Long) {
            now += millis
            core.tick(now)
            drain("a")
        }

        /** The packets written on [link], finishing each write so the next one goes. */
        fun drain(link: String): List<Packet> {
            val written = mutableListOf<Packet>()
            while (true) {
                val write = phone.sent.filterIsInstance<RadioCommand.Write>().firstOrNull { it.linkId == link } ?: return written
                phone.sent.remove(write)
                written += Packet.decode(write.bytes)!!
                core.writeDone(link)
            }
        }

        fun announce(identity: Identity, link: String, ttl: Int = Packet.TTL) {
            val announcement = Announcement("peer", identity.noisePublicKey, identity.signingPublicKey)
            val packet = Packet(Packet.TYPE_ANNOUNCE, identity.peerId.toBytes(), now, announcement.encode()!!, ttl = ttl)
            core.bytesReceived(link, packet.signedBy(identity).encode()!!)
        }

        fun post(from: Identity, text: String, link: String = "a", ttl: Int = Packet.TTL) =
            core.bytesReceived(link, Packet(Packet.TYPE_MESSAGE, from.peerId.toBytes(), now, text.encodeToByteArray(), ttl = ttl).signedBy(from).encode()!!)
    }

    @Test
    fun aDirectMessageIsWrittenBeforeNearbyPostsQueuedEarlier() = withSodium {
        val p = Phone()
        p.drain("x")
        // The first post takes the Link; the rest wait behind it.
        repeat(5) { p.core.sendBroadcast(Packet.TYPE_MESSAGE, "post $it".encodeToByteArray()) }
        p.core.sendToPeer(bilal.peerId, 0x11, "sealed".encodeToByteArray())
        val types = p.drain("x").map { it.type }
        assertEquals(Packet.TYPE_MESSAGE, types[0])
        assertEquals(0x11, types[1])
        assertEquals(5, types.count { it == Packet.TYPE_MESSAGE })
    }

    @Test
    fun aFullQueueDropsTheOldestOfItsLeastImportantClass() {
        val queue = SendQueue()
        // 40 relayed posts of 1 KiB: 8 too many.
        repeat(40) { queue.add(SendQueue.PRIORITY_RELAYED_POST, listOf(ByteArray(1024) { _ -> it.toByte() }), now = 0) }
        queue.add(SendQueue.PRIORITY_PRIVATE, listOf(byteArrayOf(-1)), now = 0)
        // The Direct Message goes first; it pushed out one more post, the oldest left.
        assertContentEquals(byteArrayOf(-1), queue.next(now = 0))
        assertEquals(9, queue.next(now = 0)!![0].toInt())
    }

    @Test
    fun packetsQueuedOver5SecondsAreDropped() {
        val queue = SendQueue()
        queue.add(SendQueue.PRIORITY_OWN_POST, listOf(byteArrayOf(1)), now = 0)
        queue.add(SendQueue.PRIORITY_OWN_POST, listOf(byteArrayOf(2)), now = 1)
        assertContentEquals(byteArrayOf(2), queue.next(now = 5_001))
        assertNull(queue.next(now = 5_001))
    }

    @Test
    fun aLinkThatStallsFor5SecondsIsDroppedAndIgnoredFor30() = withSodium {
        val p = Phone()
        p.drain("a")
        p.drain("x")
        p.core.sendBroadcast(Packet.TYPE_MESSAGE, "hello".encodeToByteArray())
        p.phone.sent.clear()
        // "a" finishes its write; "x" never does.
        p.core.writeDone("a")
        p.tick(5_000)
        assertTrue(p.phone.sent.none { it is RadioCommand.Disconnect })
        p.tick(1)
        assertEquals(listOf(RadioCommand.Disconnect("x")), p.phone.sent.filterIsInstance<RadioCommand.Disconnect>())
        p.tick(29_000)
        p.core.deviceFound("x", -50)
        assertTrue(p.phone.sent.none { it is RadioCommand.Connect })
        p.tick(1_000)
        p.core.deviceFound("x", -50)
        assertEquals(RadioCommand.Connect("x"), p.phone.sent.last())
    }

    @Test
    fun aSenderOverItsBucketIsThrottledWhileOthersStillFlow() = withSodium {
        val p = Phone()
        p.announce(asha, "a")
        // bilal is one hop beyond asha.
        p.announce(bilal, "a", ttl = 6)
        p.tick(1_000)
        p.drain("x")
        repeat(15) { p.post(asha, "asha $it") }
        p.post(bilal, "bilal", ttl = 6)
        p.tick(1_000)
        fun relayed() = p.drain("x").filter { it.type == Packet.TYPE_MESSAGE }.map { it.payload.decodeToString() }
        val first = relayed()
        assertEquals(10, first.count { it.startsWith("asha") })
        assertTrue("bilal" in first)
        // One more every 10 s.
        p.tick(10_000)
        p.post(asha, "asha later")
        p.post(asha, "asha too soon")
        p.tick(1_000)
        assertEquals(listOf("asha later"), relayed())
    }

    @Test
    fun inputOver20KBASecondOnALinkIsDroppedBeforeParsing() = withSodium {
        val p = Phone()
        p.announce(asha, "a")
        val random = Random(1)
        // Incompressible 8,000-byte posts: the third in one second goes over 20 KB.
        fun big() = p.core.bytesReceived(
            "a",
            Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), p.now, random.nextBytes(8_000)).signedBy(asha).encode()!!,
        )
        fun delivered() = p.phone.events.count { it is MeshEvent.PacketReceived }
        repeat(3) { big() }
        assertEquals(2, delivered())
        p.tick(1_000)
        big()
        assertEquals(3, delivered())
    }

    @Test
    fun aPacketsFragmentsAreDroppedTogether() {
        val queue = SendQueue()
        queue.add(SendQueue.PRIORITY_RELAYED_POST, List(3) { ByteArray(10_000) { _ -> it.toByte() } }, now = 0)
        // 30,000 bytes plus 3,000 more is over 32 KiB: the oldest packet goes, all three fragments.
        queue.add(SendQueue.PRIORITY_RELAYED_POST, listOf(ByteArray(3_000) { 9 }), now = 0)
        assertEquals(9, queue.next(now = 0)!![0].toInt())
        assertNull(queue.next(now = 0))
    }

    @Test
    fun relaysThatWontHappenSpendNoTokens() = withSodium {
        val p = Phone()
        p.announce(asha, "a")
        p.tick(1_000)
        // Hop-limited copies are never relayed, so they leave asha's bucket full.
        repeat(15) { p.post(asha, "last hop $it", ttl = 1) }
        p.drain("x")
        repeat(10) { p.post(asha, "asha $it") }
        p.tick(1_000)
        assertEquals(10, p.drain("x").count { it.type == Packet.TYPE_MESSAGE })
    }
}
