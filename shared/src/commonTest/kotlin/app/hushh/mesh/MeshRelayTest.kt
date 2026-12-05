package app.hushh.mesh

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Dedup and flooding: real cores wired output to input, and crafted packets into one core. */
class MeshRelayTest {
    /** Phones wired along [edges]; phone i reaches phone j on its Link "to-j". */
    private class Mesh(size: Int, edges: List<Pair<Int, Int>>) {
        val phones = List(size) { TestPhone("phone-$it") }
        private val neighbours = List(size) { i -> edges.mapNotNull { (a, b) -> if (a == i) b else if (b == i) a else null } }

        init {
            phones.forEachIndexed { i, phone ->
                phone.radio = { command ->
                    val targets = when (command) {
                        is RadioCommand.Write -> listOf(command.linkId.removePrefix("to-").toInt())
                        is RadioCommand.WriteAll -> neighbours[i]
                    }
                    for (j in targets) phones[j].core.bytesReceived("to-$i", command.bytes)
                }
            }
            for ((a, b) in edges) {
                phones[a].core.linkConnected("to-$b")
                phones[b].core.linkConnected("to-$a")
            }
            // Announces sent while wiring reached only the Links up so far. A tick sends a fresh one
            // (new timestamp, so a new packet ID) across the whole Mesh.
            for (phone in phones) phone.core.tick(1_000)
        }

        /** How many times [phone] sent the packet with [id], as origin or Relay. */
        fun sends(phone: TestPhone, id: ByteArray) = phone.sent.count { Packet.decode(it.bytes)!!.id().contentEquals(id) }
    }

    private fun chain(size: Int) = Mesh(size, (0 until size - 1).map { it to it + 1 })
    private fun ring(size: Int) = Mesh(size, (0 until size).map { it to (it + 1) % size })

    @Test
    fun aPostCrossesAChainOfFiveAndEveryCoreShowsItOnce() = withSodium {
        val mesh = chain(5)
        mesh.phones[0].post("Water at the east gate")
        for (phone in mesh.phones.drop(1)) {
            assertEquals(listOf("Water at the east gate" to "phone-0"), phone.state.nearby.map { it.text to it.nickname })
        }
    }

    @Test
    fun theFloodStopsWithEachCoreRelayingOnce() = withSodium {
        val mesh = ring(5)
        val packet = mesh.phones[0].core.sendBroadcast(Packet.TYPE_MESSAGE, "hi".encodeToByteArray())!!
        for (phone in mesh.phones) {
            assertEquals(1, mesh.sends(phone, packet.id()), phone.self.nickname)
        }
        for (phone in mesh.phones.drop(1)) {
            assertEquals(1, phone.events.count { it is MeshEvent.PacketReceived }, phone.self.nickname)
        }
    }

    @Test
    fun aRelayedCopyKeepsThePacketIdAndLosesOneHop() = withSodium {
        val mesh = chain(3)
        val packet = mesh.phones[0].core.sendBroadcast(Packet.TYPE_MESSAGE, "hi".encodeToByteArray())!!
        val relayed = mesh.phones[1].sent.map { Packet.decode(it.bytes)!! }.single { it.type == Packet.TYPE_MESSAGE }
        assertContentEquals(packet.id(), relayed.id())
        assertEquals(Packet.TTL - 1, relayed.ttl)
    }

    @Test
    fun aPacketIsNotRelayedOnceItsTtlRunsOut() = withSodium {
        val r = Receiver()
        r.receive(r.signed(r.message("last hop").copy(ttl = 1)))
        assertTrue(r.relayed().isEmpty())
    }

    @Test
    fun aBitchatOnlyTypeIsRelayedButNotDelivered() = withSodium {
        val r = Receiver()
        val boardPost = Packet(0x23, r.stranger.peerId.toBytes(), 5, "board".encodeToByteArray(), ttl = 6)
        r.receive(boardPost)
        assertEquals(listOf(0x23), r.relayed().map { it.type })
        assertTrue(r.phone.events.none { it is MeshEvent.PacketReceived })
    }

    @Test
    fun anUnknownTypeIsDropped() = withSodium {
        val r = Receiver()
        r.receive(Packet(0x7F, r.stranger.peerId.toBytes(), 5, "?".encodeToByteArray(), ttl = 6))
        assertTrue(r.relayed().isEmpty())
    }

    @Test
    fun aStalePacketIsNotRelayed() = withSodium {
        val r = Receiver()
        r.phone.core.tick(1_000_000)
        r.receive(r.signed(r.message("old").copy(timestamp = 1_000_000 - 121_000)))
        r.receive(r.signed(r.message("future").copy(timestamp = 1_000_000 + 121_000)))
        assertTrue(r.relayed().isEmpty())
    }

    @Test
    fun aFullTtlPacketFromAnotherSenderThanTheLinksPeerIsNotRelayed() = withSodium {
        val r = Receiver()
        // asha's announce bound Link "l" to asha. A full-TTL packet on it can't have been relayed.
        r.receive(Packet(0x23, r.stranger.peerId.toBytes(), 5, "spoof".encodeToByteArray()))
        assertTrue(r.relayed().isEmpty())
        // One hop down it may be someone else's packet relayed by asha.
        r.receive(Packet(0x23, r.stranger.peerId.toBytes(), 6, "relayed".encodeToByteArray(), ttl = 6))
        assertEquals(1, r.relayed().size)
    }

    @Test
    fun aKnownSendersPacketWithABadOrMissingSignatureIsNotRelayed() = withSodium {
        val r = Receiver()
        r.receive(r.message("unsigned"))
        r.receive(r.message("forged").copy(signature = Identity.generate().sign(r.message("forged").bytesForSigning()!!)))
        r.receive(Packet(0x23, r.asha.peerId.toBytes(), 7, "unsigned board".encodeToByteArray()))
        assertTrue(r.relayed().isEmpty())
        assertTrue(r.phone.state.nearby.isEmpty())
    }

    @Test
    fun aRejectedCopyDoesNotBlockTheRealPacket() = withSodium {
        val r = Receiver()
        val good = r.signed(r.message("meet at gate 1"))
        r.receive(good.copy(signature = ByteArray(64)))
        r.receive(good)
        assertEquals(listOf("meet at gate 1"), r.phone.state.nearby.map { it.text })
        assertEquals(1, r.relayed().size)
    }

    /** A core with asha announced on Link "l" and a second Link "out" to watch Relays on. */
    private class Receiver {
        val asha = Identity.generate()
        val stranger = Identity.generate()
        val phone = TestPhone("me")

        init {
            phone.core.linkConnected("l")
            phone.core.linkConnected("out")
            val announce = Packet(
                Packet.TYPE_ANNOUNCE, asha.peerId.toBytes(), 1,
                Announcement("asha", asha.noisePublicKey, asha.signingPublicKey).encode()!!,
            )
            receive(signed(announce))
            phone.sent.clear()
        }

        fun message(text: String) = Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), 2, text.encodeToByteArray())
        fun signed(packet: Packet) = packet.copy(signature = asha.sign(packet.bytesForSigning()!!))
        fun receive(packet: Packet) = phone.core.bytesReceived("l", packet.encode()!!)

        fun relayed() = phone.sent.filterIsInstance<RadioCommand.Write>().filter { it.linkId == "out" }.map { Packet.decode(it.bytes)!! }
    }
}
