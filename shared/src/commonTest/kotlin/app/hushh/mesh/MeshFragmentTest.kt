package app.hushh.mesh

import app.hushh.identity.Identity
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Fragments through real cores, and the directed-packet rules carried over from #41. */
class MeshFragmentTest {
    private val noiseEncrypted = 0x11
    private val fileTransfer = 0x22
    private val ping = 0x26

    @Test
    fun aPacketLargerThanTheWriteSizeCrossesAThreeCoreChainAndIsDeliveredWhole() = withSodium {
        val mesh = TestMesh(3, listOf(0 to 1, 1 to 2))
        val (asha, relay, bilal) = mesh.phones
        val sealed = Random.nextBytes(3_000)
        asha.core.sendToPeer(bilal.self.peerId, noiseEncrypted, sealed)
        mesh.settle()
        val received = bilal.events.filterIsInstance<MeshEvent.PacketReceived>().map { it.packet }.filter { it.type == noiseEncrypted }
        assertEquals(1, received.size)
        assertContentEquals(sealed, received.single().payload)
        assertEquals(0, relay.events.count { it is MeshEvent.PacketReceived })
        for (phone in mesh.phones) assertTrue(phone.sent.all { it.bytes.size <= 512 }, "${phone.self.nickname} wrote past the write size")
    }

    @Test
    fun aLongNearbyPostCrossesTheChainAndIsShownOnce() = withSodium {
        val mesh = TestMesh(3, listOf(0 to 1, 1 to 2))
        val text = CharArray(3_000) { ('a'..'z').random() }.concatToString()
        // Longer than hushh's composer allows, as bitchat can send.
        mesh.phones[0].core.sendBroadcast(Packet.TYPE_MESSAGE, text.encodeToByteArray())
        mesh.settle()
        for (phone in mesh.phones.drop(1)) assertEquals(listOf(text), phone.state.nearby.map { it.text })
    }

    @Test
    fun fragmentsOfATypeHushhDoesNotShowAreRelayedOneByOneAndNeverReassembled() = withSodium {
        val phone = PhoneOnLinks(links = listOf("asha", "out-1"))
        phone.announce(asha, link = "asha")
        // Small enough that the whole packet fits in one write.
        val file = Packet(fileTransfer, asha.peerId.toBytes(), phone.now, Random.nextBytes(400), ttl = 6).signedBy(asha)
        val fragments = file.fragments(chunkSize = 100)
        for (fragment in fragments) phone.receive(fragment, link = "asha")
        phone.tick(phone.now + 1_000)
        val relayed = phone.writes().map { Packet.decode(it.bytes)!! }
        assertEquals(fragments.size, relayed.count { it.type == Packet.TYPE_FRAGMENT && it.ttl == 5 })
        // Not reassembled, so the whole packet is still new.
        phone.receive(file, link = "asha")
        phone.tick(phone.now + 1_000)
        assertEquals(1, phone.writes().count { Packet.decode(it.bytes)!!.type == fileTransfer })
        assertEquals(0, phone.events.count { it is MeshEvent.PacketReceived })
    }

    @Test
    fun aFragmentedPostIsReassembledShownOnceAndItsFragmentsRelayed() = withSodium {
        val phone = PhoneOnLinks(links = listOf("asha", "out-1"))
        phone.announce(asha, link = "asha")
        val post = Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now, Random.nextBytes(1_000), ttl = 6).signedBy(asha)
        val fragments = post.fragments(chunkSize = 200)
        for (fragment in fragments) phone.receive(fragment, link = "asha")
        phone.tick(phone.now + 1_000)
        val received = phone.events.filterIsInstance<MeshEvent.PacketReceived>().single().packet
        assertContentEquals(post.payload, received.payload)
        assertEquals(fragments.size, phone.writes().count { Packet.decode(it.bytes)!!.type == Packet.TYPE_FRAGMENT })
        // The whole post was seen through its fragments.
        phone.receive(post, link = "asha")
        phone.tick(phone.now + 1_000)
        assertEquals(0, phone.writes().size)
        assertEquals(1, phone.events.count { it is MeshEvent.PacketReceived })
    }

    @Test
    fun aForgedReassembledPostIsDropped() = withSodium {
        val phone = PhoneOnLinks(links = listOf("asha", "out-1"))
        phone.announce(asha, link = "asha")
        val post = Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now, Random.nextBytes(1_000), ttl = 6).signedBy(bilal)
        for (fragment in post.fragments(chunkSize = 200)) phone.receive(fragment, link = "asha")
        assertEquals(0, phone.events.count { it is MeshEvent.PacketReceived })
    }

    @Test
    fun onlyNoisePacketsAddressedToThisPhoneAreDelivered() = withSodium {
        val phone = PhoneOnLinks(links = listOf("asha", "out-1"))
        phone.announce(asha, link = "asha")
        val rawFragment = phone.directed(asha, to = phone.peerId, noiseEncrypted).copy(payload = Random.nextBytes(1_000)).signedBy(asha)
            .fragments(chunkSize = 200).first()
        for (packet in listOf(phone.directed(asha, phone.peerId, Packet.TYPE_MESSAGE), phone.directed(asha, phone.peerId, fileTransfer),
            phone.directed(asha, phone.peerId, ping), rawFragment)) {
            phone.receive(packet, link = "asha")
        }
        assertEquals(0, phone.events.count { it is MeshEvent.PacketReceived })
        for (type in listOf(noiseEncrypted, 0x10)) phone.receive(phone.directed(asha, phone.peerId, type), link = "asha")
        assertEquals(listOf(noiseEncrypted, 0x10), phone.events.filterIsInstance<MeshEvent.PacketReceived>().map { it.packet.type })
    }

    @Test
    fun aDirectedPacketArrivingOnItsRecipientsLinkIsNotRelayed() = withSodium {
        val phone = PhoneOnLinks(links = listOf("asha", "bilal", "out-1"))
        phone.announce(asha, link = "asha")
        phone.announce(bilal, link = "bilal")
        phone.receive(phone.directed(asha, to = bilal.peerId, noiseEncrypted, ttl = 6), link = "bilal")
        phone.tick(phone.now + 1_000)
        assertEquals(emptyList(), phone.writes().filter { Packet.decode(it.bytes)!!.type == noiseEncrypted })
    }

    @Test
    fun onlyBitchatsDirectedTypesRelayFastWithNoTtlCap() = withSodium {
        // With 10 Links a broadcast Relay waits 100–220 ms and its TTL is capped at 5, so it goes on with 4.
        val directed = { phone: PhoneOnLinks, type: Int -> phone.directed(asha, to = bilal.peerId, type) }
        val fragment = { phone: PhoneOnLinks, _: Int ->
            phone.directed(asha, bilal.peerId, noiseEncrypted).copy(payload = Random.nextBytes(1_000)).fragments(chunkSize = 200).first()
        }
        val cases = listOf(
            Triple(ping, directed, 20L..60L to 6),
            Triple(noiseEncrypted, fragment, 20L..60L to 6),
            Triple(Packet.TYPE_MESSAGE, directed, 100L..220L to 4),
            Triple(fileTransfer, directed, 100L..220L to 4),
        )
        for ((type, make, expected) in cases) {
            val (range, ttl) = expected
            val phone = PhoneOnLinks(links = listOf("asha") + List(9) { "out-$it" })
            phone.announce(asha, link = "asha")
            phone.tick(phone.now + 1_000)
            phone.writes()
            val start = phone.now
            phone.receive(make(phone, type), link = "asha")
            phone.tick(start + range.first - 1)
            assertEquals(0, phone.writes().size, "type $type too early")
            phone.tick(start + range.last)
            val relayed = phone.writes().map { Packet.decode(it.bytes)!! }
            assertEquals(9, relayed.size, "type $type due")
            assertTrue(relayed.all { it.ttl == ttl }, "type $type TTL")
        }
    }

    @Test
    fun aBroadcastFragmentRelaysIn8To25ms() = withSodium {
        val phone = PhoneOnLinks(links = listOf("asha") + List(9) { "out-$it" })
        phone.announce(asha, link = "asha")
        phone.tick(phone.now + 1_000)
        phone.writes()
        val start = phone.now
        val post = Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), start, Random.nextBytes(1_000)).signedBy(asha)
        phone.receive(post.fragments(chunkSize = 200).first(), link = "asha")
        phone.tick(start + 7)
        assertEquals(0, phone.writes().size)
        phone.tick(start + 25)
        val relayed = phone.writes().map { Packet.decode(it.bytes)!! }
        assertEquals(9, relayed.size)
        assertTrue(relayed.all { it.type == Packet.TYPE_FRAGMENT && it.ttl == 4 })
    }

    private val asha by lazy { Identity.generate() }
    private val bilal by lazy { Identity.generate() }
}
