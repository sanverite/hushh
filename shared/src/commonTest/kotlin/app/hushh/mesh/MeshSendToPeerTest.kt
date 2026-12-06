package app.hushh.mesh

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Send to Peer: real cores wired in a chain, and one core with named Links. */
class MeshSendToPeerTest {
    private val noiseEncrypted = 0x11

    @Test
    fun aPacketReachesAPeerThreeHopsAwayAndIsDeliveredOnlyThere() = withSodium {
        val mesh = TestMesh(4, listOf(0 to 1, 1 to 2, 2 to 3))
        val (asha, relay1, relay2, bilal) = mesh.phones
        asha.core.sendToPeer(bilal.self.peerId, noiseEncrypted, "sealed".encodeToByteArray())
        mesh.settle()
        val received = bilal.events.filterIsInstance<MeshEvent.PacketReceived>().map { it.packet }
        assertEquals(1, received.size)
        assertContentEquals("sealed".encodeToByteArray(), received.single().payload)
        assertEquals(asha.self.peerId, PeerId(received.single().senderId))
        for (relay in listOf(relay1, relay2)) assertEquals(0, relay.events.count { it is MeshEvent.PacketReceived })
    }

    @Test
    fun withTheRecipientDirectlyConnectedOnlyItsLinkIsWritten() = withSodium {
        val phone = Phone(links = listOf("asha", "out-1", "out-2"))
        phone.announce(asha, link = "asha")
        phone.core.sendToPeer(asha.peerId, noiseEncrypted, "sealed".encodeToByteArray())
        assertEquals(listOf("asha"), phone.writes().map { it.linkId })
    }

    @Test
    fun withNoLinkThePacketIsSentWhenALinkComesUpWithin60s() = withSodium {
        val phone = Phone(links = emptyList())
        phone.core.sendToPeer(asha.peerId, noiseEncrypted, "sealed".encodeToByteArray())
        phone.tick(phone.now + 59_000)
        assertEquals(emptyList(), phone.writes())
        phone.core.linkConnected("x")
        val sent = phone.writes().filter { Packet.decode(it.bytes)!!.type == noiseEncrypted }
        assertEquals(listOf("x"), sent.map { it.linkId })
        // Sent once: a second Link doesn't get it again.
        phone.core.linkConnected("y")
        assertEquals(0, phone.writes().count { Packet.decode(it.bytes)!!.type == noiseEncrypted })
    }

    @Test
    fun withNoLinkThePacketIsDroppedAfter60s() = withSodium {
        val phone = Phone(links = emptyList())
        phone.core.sendToPeer(asha.peerId, noiseEncrypted, "sealed".encodeToByteArray())
        phone.tick(phone.now + 61_000)
        phone.core.linkConnected("x")
        assertEquals(0, phone.writes().count { Packet.decode(it.bytes)!!.type == noiseEncrypted })
    }

    @Test
    fun aRelayNeverDeliversADirectedPacketUp() = withSodium {
        val phone = Phone(links = listOf("asha", "out-1"))
        phone.announce(asha, link = "asha")
        // Even a Nearby-type message, if it is addressed to someone else.
        for (type in listOf(noiseEncrypted, Packet.TYPE_MESSAGE)) {
            phone.receive(phone.directed(asha, to = bilal.peerId, type), link = "asha")
            phone.tick(phone.now + 1_000)
            assertEquals(1, phone.writes().count { Packet.decode(it.bytes)!!.type == type }, "type $type relayed")
        }
        assertEquals(0, phone.events.count { it is MeshEvent.PacketReceived })
    }

    @Test
    fun aPacketForThisPhoneFromAnUnknownSenderIsNotDelivered() = withSodium {
        val phone = Phone(links = listOf("x"))
        phone.receive(phone.directed(asha, to = phone.peerId, noiseEncrypted, ttl = 6), link = "x")
        assertEquals(0, phone.events.count { it is MeshEvent.PacketReceived })
    }

    @Test
    fun aRelayWithALinkToTheRecipientSendsOnlyOnIt() = withSodium {
        val phone = Phone(links = listOf("asha", "bilal", "out-1", "out-2"))
        phone.announce(asha, link = "asha")
        phone.announce(bilal, link = "bilal")
        phone.receive(phone.directed(asha, to = bilal.peerId, noiseEncrypted), link = "asha")
        phone.tick(phone.now + 1_000)
        assertEquals(listOf("bilal"), phone.writes().filter { Packet.decode(it.bytes)!!.type == noiseEncrypted }.map { it.linkId })
    }

    @Test
    fun aDirectedRelayWaits20To60msAndAHandshake10To35msWhateverTheLinkCount() = withSodium {
        // With 10 Links a broadcast Relay would wait 100–220 ms.
        for ((type, range) in listOf(noiseEncrypted to 20L..60L, 0x10 to 10L..35L)) {
            val phone = Phone(links = listOf("asha") + List(9) { "out-$it" })
            phone.announce(asha, link = "asha")
            phone.tick(phone.now + 1_000)
            phone.writes()
            val start = phone.now
            phone.receive(phone.directed(asha, to = bilal.peerId, type), link = "asha")
            phone.tick(start + range.first - 1)
            assertEquals(0, phone.writes().size, "type $type too early")
            phone.tick(start + range.last)
            assertEquals(9, phone.writes().size, "type $type due")
        }
    }

    private val asha by lazy { Identity.generate() }
    private val bilal by lazy { Identity.generate() }

    /** One core with the named Links, its clock at 10 s. */
    private class Phone(links: List<String>) {
        private val phone = TestPhone("me")
        val core = phone.core
        val events get() = phone.events
        val peerId get() = phone.self.peerId
        var now = 10_000L
            private set

        init {
            tick(now)
            for (link in links) core.linkConnected(link)
            phone.sent.clear()
        }

        fun tick(time: Long) {
            now = time
            core.tick(time)
        }

        /** [identity]'s announce arrives unrelayed on [link], binding the Link to it. */
        fun announce(identity: Identity, link: String) {
            val packet = Packet(
                Packet.TYPE_ANNOUNCE, identity.peerId.toBytes(), now,
                Announcement("peer", identity.noisePublicKey, identity.signingPublicKey).encode()!!,
            )
            core.bytesReceived(link, packet.copy(signature = identity.sign(packet.bytesForSigning()!!)).encode()!!)
            phone.sent.clear()
        }

        /** A packet of [type] from [from] to [to], signed, one hop from its sender. */
        fun directed(from: Identity, to: PeerId, type: Int, ttl: Int = Packet.TTL): Packet {
            val packet = Packet(type, from.peerId.toBytes(), now, "sealed".encodeToByteArray(), ttl = ttl, recipientId = to.toBytes())
            return packet.copy(signature = from.sign(packet.bytesForSigning()!!))
        }

        fun receive(packet: Packet, link: String) = core.bytesReceived(link, packet.encode()!!)

        /** Writes so far, then forgets them. */
        fun writes(): List<RadioCommand.Write> = phone.sent.filterIsInstance<RadioCommand.Write>().also { phone.sent.clear() }
    }
}
