package app.hushh.mesh

import app.hushh.identity.Identity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Topology and source routing: real cores wired with a shortcut, and one core fed crafted announces. */
class MeshRoutingTest {
    private val noiseEncrypted = 0x11

    @Test
    fun aDirectedPacketTakesTheShortestPathAndOnlyCoresOnItWriteIt() = withSodium {
        // A ring of 7: from 0 to 4 the short way is 0-6-5-4, the long way 0-1-2-3-4. Two Links
        // each, so damping never cancels an announce and the test doesn't depend on chance.
        val mesh = TestMesh(7, (0 until 7).map { it to (it + 1) % 7 })
        // Two announce rounds, so every announce lists the Peers on its sender's Links.
        mesh.settle(40_000)
        val packet = mesh.phones[0].core.sendToPeer(mesh.phones[4].self.peerId, noiseEncrypted, "sealed".encodeToByteArray())!!
        mesh.settle()
        assertEquals(listOf(1, 0, 0, 0, 0, 1, 1), mesh.phones.map { mesh.sends(it, packet.id()) })
        assertEquals(1, mesh.phones[4].events.count { it is MeshEvent.PacketReceived && it.packet.type == noiseEncrypted })
    }

    @Test
    fun aRouteUsesOnlyEdgesBothEndsAnnouncedInTheLast60s() = withSodium {
        // me —a— asha — rahul, plus another Link x.
        fun phone(rahulListsAsha: Boolean) = PhoneOnLinks(links = listOf("a", "x")).apply { announceAshaAndRahul(rahulListsAsha) }

        val both = phone(rahulListsAsha = true)
        assertEquals(listOf(asha.peerId), both.send(to = rahul).route.map { PeerId(it) })
        assertEquals(listOf("a"), both.sentLinks())

        val oneWay = phone(rahulListsAsha = false)
        assertEquals(emptyList(), oneWay.send(to = rahul).route)
        assertEquals(listOf("a", "x"), oneWay.sentLinks())

        // 61 s later asha has announced again, but rahul hasn't.
        val stale = phone(rahulListsAsha = true)
        stale.tick(stale.now + 61_000)
        stale.announce(asha, link = "a", neighbours = listOf(stale.peerId, rahul.peerId))
        assertEquals(emptyList(), stale.send(to = rahul).route)
    }

    @Test
    fun routesLongerThanFourIntermediateHopsAreNotUsed() = withSodium {
        // me —a— p0 — p1 — p2 — p3 — p4 — p5, every announce relayed to us over Link a.
        val chain = List(6) { Identity.generate() }
        val phone = PhoneOnLinks(links = listOf("a", "x"))
        chain.forEachIndexed { i, peer ->
            val neighbours = listOfNotNull(if (i == 0) phone.peerId else chain[i - 1].peerId, chain.getOrNull(i + 1)?.peerId)
            phone.announce(peer, link = "a", neighbours = neighbours, ttl = if (i == 0) Packet.TTL else Packet.TTL - i)
        }
        assertEquals(chain.take(4).map { it.peerId }, phone.send(to = chain[4]).route.map { PeerId(it) })
        assertEquals(emptyList(), phone.send(to = chain[5]).route)
        assertEquals(listOf("a", "x"), phone.sentLinks())
    }

    @Test
    fun withNoPacketFromThePeerWithin10sOfARoutedSendItIsFloodedTo60s() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a", "x"))
        phone.announceAshaAndRahul()
        val start = phone.now
        assertTrue(phone.send(to = rahul).route.isNotEmpty())
        phone.tick(start + 11_000)
        assertEquals(emptyList(), phone.send(to = rahul).route, "route failed: flood")
        phone.tick(start + 70_000)
        phone.announceAshaAndRahul()
        assertEquals(emptyList(), phone.send(to = rahul).route, "still within 60 s")
        phone.tick(start + 72_000)
        assertTrue(phone.send(to = rahul).route.isNotEmpty(), "60 s over: route again")
    }

    @Test
    fun aPacketFromThePeerConfirmsTheRoute() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a", "x"))
        phone.announceAshaAndRahul()
        val start = phone.now
        phone.send(to = rahul)
        phone.tick(start + 5_000)
        phone.receive(phone.directed(rahul, to = phone.peerId, noiseEncrypted, ttl = 6), link = "a")
        phone.tick(start + 11_000)
        assertTrue(phone.send(to = rahul).route.isNotEmpty())
    }

    @Test
    fun onlyPeersSeenSpeakingV2AreRoutedThrough() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a", "x"))
        // rahul is an old bitchat client: its announce has no capabilities TLV.
        phone.announceAshaAndRahul(rahulHasCapabilities = false)
        assertEquals(emptyList(), phone.send(to = rahul).route)
        // Then a v2 packet from it shows it decodes source routes.
        phone.receiveV2From(rahul)
        assertEquals(listOf(asha.peerId), phone.send(to = rahul).route.map { PeerId(it) })
    }

    @Test
    fun seeingAPeerSpeakV2CountsFor60s() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a", "x"))
        phone.announceAshaAndRahul(rahulHasCapabilities = false)
        phone.receiveV2From(rahul)
        // A minute later both have announced again, but rahul has sent nothing v2 since.
        phone.tick(phone.now + 61_000)
        phone.announceAshaAndRahul(rahulHasCapabilities = false)
        assertEquals(emptyList(), phone.send(to = rahul).route)
    }

    @Test
    fun aRelayOnTheRouteForwardsOnlyToTheNextHopAndFloodsIfItIsGone() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a", "r", "x", "y"))
        phone.announce(asha, link = "a")
        phone.announce(rahul, link = "r")
        fun routed(route: List<PeerId>, to: PeerId): Packet {
            val packet = Packet(
                noiseEncrypted, asha.peerId.toBytes(), phone.now, "sealed".encodeToByteArray(), ttl = 6, version = 2,
                recipientId = to.toBytes(), route = route.map { it.toBytes() },
            )
            return packet.signedBy(asha)
        }
        fun relayedOn(packet: Packet): List<String> {
            phone.writes()
            phone.receive(packet, link = "a")
            phone.tick(phone.now + 1_000)
            return phone.sentLinks()
        }
        val me = phone.peerId
        val bilal = Identity.generate().peerId
        val far = Identity.generate().peerId
        // We are the middle hop: rahul is next.
        assertEquals(listOf("r"), relayedOn(routed(listOf(me, rahul.peerId), to = bilal)))
        // We are the last hop: the recipient rahul is next.
        assertEquals(listOf("r"), relayedOn(routed(listOf(me), to = rahul.peerId)))
        // The next hop bilal has no Link here: flood.
        assertEquals(listOf("r", "x", "y"), relayedOn(routed(listOf(me, bilal), to = far)).sorted())
    }

    private val asha by lazy { Identity.generate() }
    private val rahul by lazy { Identity.generate() }

    /** me —a— asha — rahul: asha on Link a lists us and rahul; rahul's announce is relayed by asha. */
    private fun PhoneOnLinks.announceAshaAndRahul(rahulListsAsha: Boolean = true, rahulHasCapabilities: Boolean = true) {
        announce(asha, link = "a", neighbours = listOf(peerId, rahul.peerId))
        val rahulsNeighbours = if (rahulListsAsha) listOf(asha.peerId) else emptyList()
        announce(rahul, link = "a", neighbours = rahulsNeighbours, ttl = 6, hasCapabilities = rahulHasCapabilities)
    }

    private fun PhoneOnLinks.receiveV2From(peer: Identity) {
        val packet = directed(peer, to = peerId, noiseEncrypted, ttl = 6).copy(version = 2, signature = null)
        receive(packet.signedBy(peer), link = "a")
    }

    private fun PhoneOnLinks.send(to: Identity): Packet {
        writes()
        return core.sendToPeer(to.peerId, noiseEncrypted, "sealed".encodeToByteArray())!!
    }

    /** The Links the last [send] went on. */
    private fun PhoneOnLinks.sentLinks() = writes().filter { Packet.decode(it.bytes)!!.type == noiseEncrypted }.map { it.linkId }
}
