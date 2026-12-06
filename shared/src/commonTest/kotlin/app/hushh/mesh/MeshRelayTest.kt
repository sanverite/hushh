package app.hushh.mesh

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Dedup and flooding: real cores wired output to input, and crafted packets into one core. */
class MeshRelayTest {
    /** Phones wired along [edges]; phone i reaches phone j on its Link "i-j", so no two phones share a Link ID. */
    private class Mesh(size: Int, edges: List<Pair<Int, Int>>) {
        val phones = List(size) { TestPhone("phone-$it") }
        private val neighbours = List(size) { i -> edges.mapNotNull { (a, b) -> if (a == i) b else if (b == i) a else null } }

        init {
            phones.forEachIndexed { i, phone ->
                phone.radio = { command ->
                    val targets = when (command) {
                        is RadioCommand.Write -> listOf(command.linkId.substringAfter("-").toInt())
                        is RadioCommand.WriteAll -> neighbours[i]
                    }
                    for (j in targets) phones[j].core.bytesReceived("$j-$i", command.bytes)
                }
            }
            for ((a, b) in edges) {
                phones[a].core.linkConnected("$a-$b")
                phones[b].core.linkConnected("$b-$a")
            }
            // Announces sent while wiring reached only the Links up so far. A tick sends a fresh one
            // (new timestamp, so a new packet ID) across the whole Mesh.
            settle()
        }

        var now = 0L
            private set

        /** Ticks every phone in 10 ms steps for a second, long enough for every scheduled Relay. */
        fun settle() {
            repeat(100) {
                now += 10
                for (phone in phones) phone.core.tick(now)
            }
        }

        /** How many times [phone] sent the packet with [id], as origin or Relay. */
        fun sends(phone: TestPhone, id: ByteArray) = phone.sent.count { Packet.decode(it.bytes)!!.id().contentEquals(id) }
    }

    @Test
    fun inADenseMeshDampingCutsRelaysAndPostsStillArrive() = withSodium {
        // 12 phones all linked to each other: 11 Links each. Plain flooding writes a post
        // 11 times from the origin and 10 times from each of the other 11: 121 writes.
        val edges = (0 until 12).flatMap { a -> (a + 1 until 12).map { a to it } }
        var writes = 0
        var delivered = 0
        repeat(50) {
            val mesh = Mesh(12, edges)
            mesh.phones[0].post("Water at the east gate")
            mesh.settle()
            val id = Packet.decode(mesh.phones[0].sent.last().bytes)!!.id()
            writes += mesh.phones.sumOf { mesh.sends(it, id) }
            delivered += mesh.phones.drop(1).count { phone -> phone.state.nearby.any { it.text == "Water at the east gate" } }
        }
        assertTrue(writes / 50 < 121 / 2, "average ${writes / 50} writes per post")
        // bitchat's damping can miss a few cores; catch-up (#43) repairs them. Measured loss is about 4%.
        assertTrue(delivered >= 50 * 11 * 9 / 10, "$delivered of ${50 * 11} deliveries")
    }

    private fun chain(size: Int) = Mesh(size, (0 until size - 1).map { it to it + 1 })
    private fun ring(size: Int) = Mesh(size, (0 until size).map { it to (it + 1) % size })

    @Test
    fun aPostCrossesAChainOfFiveAndEveryCoreShowsItOnce() = withSodium {
        val mesh = chain(5)
        mesh.phones[0].post("Water at the east gate")
        mesh.settle()
        for (phone in mesh.phones.drop(1)) {
            assertEquals(listOf("Water at the east gate" to "phone-0"), phone.state.nearby.map { it.text to it.nickname })
        }
    }

    @Test
    fun theFloodStopsWithEachCoreRelayingOnce() = withSodium {
        val mesh = ring(5)
        val packet = mesh.phones[0].core.sendBroadcast(Packet.TYPE_MESSAGE, "hi".encodeToByteArray())!!
        mesh.settle()
        // The origin sends once on each of its 2 Links; every other core relays it once.
        assertEquals(listOf(2, 1, 1, 1, 1), mesh.phones.map { mesh.sends(it, packet.id()) })
        for (phone in mesh.phones.drop(1)) {
            assertEquals(1, phone.events.count { it is MeshEvent.PacketReceived }, phone.self.nickname)
        }
    }

    @Test
    fun aRelayedCopyKeepsThePacketIdAndLosesOneHop() = withSodium {
        val mesh = chain(3)
        val packet = mesh.phones[0].core.sendBroadcast(Packet.TYPE_MESSAGE, "hi".encodeToByteArray())!!
        mesh.settle()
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
        val boardPost = Packet(0x23, r.stranger.peerId.toBytes(), r.now, "board".encodeToByteArray(), ttl = 6)
        r.receive(boardPost)
        assertEquals(listOf(0x23), r.relayed().map { it.type })
        assertTrue(r.phone.events.none { it is MeshEvent.PacketReceived })
    }

    @Test
    fun anUnknownTypeIsDropped() = withSodium {
        val r = Receiver()
        r.receive(Packet(0x7F, r.stranger.peerId.toBytes(), r.now, "?".encodeToByteArray(), ttl = 6))
        assertTrue(r.relayed().isEmpty())
    }

    @Test
    fun aStalePacketIsNotRelayed() = withSodium {
        val r = Receiver()
        r.tick(1_000_000)
        r.receive(r.signed(r.message("old").copy(timestamp = 1_000_000 - 121_000)))
        r.receive(r.signed(r.message("future").copy(timestamp = 1_000_000 + 121_000)))
        assertTrue(r.relayed().isEmpty())
    }

    @Test
    fun aFullTtlPacketFromAnotherSenderThanTheLinksPeerIsNotRelayed() = withSodium {
        val r = Receiver()
        // asha's announce bound Link "l" to asha. A full-TTL packet on it can't have been relayed.
        r.receive(Packet(0x23, r.stranger.peerId.toBytes(), r.now, "spoof".encodeToByteArray()))
        assertTrue(r.relayed().isEmpty())
        // One hop down it may be someone else's packet relayed by asha.
        r.receive(Packet(0x23, r.stranger.peerId.toBytes(), r.now, "relayed".encodeToByteArray(), ttl = 6))
        assertEquals(1, r.relayed().size)
    }

    @Test
    fun aKnownSendersPacketWithABadOrMissingSignatureIsNotRelayed() = withSodium {
        val r = Receiver()
        r.receive(r.message("unsigned"))
        r.receive(r.message("forged").copy(signature = Identity.generate().sign(r.message("forged").bytesForSigning()!!)))
        r.receive(Packet(0x23, r.asha.peerId.toBytes(), r.now, "unsigned board".encodeToByteArray()))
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

    @Test
    fun aRelayWaitsLongerWithMoreLinksAndIsSentByTick() = withSodium {
        for ((links, delay) in listOf(2 to 10L..40L, 4 to 60L..150L, 7 to 80L..180L, 10 to 100L..220L)) {
            val r = Receiver(links)
            val receivedAt = r.now
            r.receive(r.signed(r.message("hi")))
            r.tick(receivedAt + delay.first - 1)
            assertTrue(r.writes().isEmpty(), "$links Links: sent before ${delay.first} ms")
            r.tick(receivedAt + delay.last)
            assertTrue(r.writes().isNotEmpty(), "$links Links: not sent by ${delay.last} ms")
        }
    }

    @Test
    fun withSixLinksARelayedBroadcastsTtlIsCappedAtFive() = withSodium {
        val r = Receiver(linkCount = 6)
        r.receive(r.signed(r.message("hi")))
        r.receive(Packet(0x11, r.stranger.peerId.toBytes(), r.now, "dm".encodeToByteArray(), ttl = 6, recipientId = ByteArray(8) { 9 }))
        assertEquals(mapOf(Packet.TYPE_MESSAGE to 4, 0x11 to 5), r.relayed().associate { it.type to it.ttl })

        val few = Receiver(linkCount = 5)
        few.receive(few.signed(few.message("hi")))
        assertEquals(setOf(6), few.relayed().map { it.ttl }.toSet())
    }

    @Test
    fun aBroadcastGoesToASubsetOfLinksThatDependsOnlyOnItsPacketId() = withSodium {
        // Relayed copies (TTL 6), so neither core needs to know the sender.
        val posts = List(8) { Packet(Packet.TYPE_MESSAGE, Identity.generate().peerId.toBytes(), 10_000, "post $it".encodeToByteArray(), ttl = 6) }
        fun subsets(): List<Set<String>> {
            val r = Receiver(linkCount = 10)
            return posts.map { post ->
                r.phone.sent.clear()
                r.receive(post)
                r.relayed()
                r.phone.sent.filterIsInstance<RadioCommand.Write>().map { it.linkId }.toSet()
            }
        }
        val first = subsets()
        // bitchat sends to 5 of 9 Links.
        assertTrue(first.all { it.size == 5 })
        assertEquals(first, subsets())
        assertTrue(first.toSet().size > 1, "every packet picked the same Links")
    }

    @Test
    fun announcesFragmentsAndDirectedPacketsGoToEveryLink() = withSodium {
        val r = Receiver(linkCount = 10)
        val sender = r.stranger.peerId.toBytes()
        val packets = listOf(
            r.signed(Packet(Packet.TYPE_ANNOUNCE, r.asha.peerId.toBytes(), r.now + 1, Announcement("asha", r.asha.noisePublicKey, r.asha.signingPublicKey).encode()!!)),
            Packet(0x20, sender, r.now, "fragment".encodeToByteArray(), ttl = 6),
            Packet(0x11, sender, r.now, "dm".encodeToByteArray(), ttl = 6, recipientId = ByteArray(8) { 9 }),
        )
        for (packet in packets) {
            r.phone.sent.clear()
            r.receive(packet)
            r.relayed()
            assertEquals(9, r.phone.sent.count { it is RadioCommand.Write && Packet.decode(it.bytes)!!.type == packet.type }, "type ${packet.type}")
        }
    }

    @Test
    fun anOwnPostGoesToASubsetOfLinks() = withSodium {
        val r = Receiver(linkCount = 10)
        r.phone.post("hello")
        // bitchat sends to 5 of 10 Links.
        assertEquals(5, r.phone.sent.count { Packet.decode(it.bytes)!!.type == Packet.TYPE_MESSAGE })
    }

    @Test
    fun aRelayIsCancelledWhenACopyArrivesFirst() = withSodium {
        val r = Receiver(linkCount = 3)
        val post = r.signed(r.message("hi"))
        r.receive(post)
        r.receive(post.copy(ttl = 6), link = "out-1")
        assertTrue(r.relayed().isEmpty())
    }

    @Test
    fun aCopyOfAFragmentVoiceFrameOrNostrCarrierDoesNotCancelTheRelay() = withSodium {
        for (type in listOf(0x20, 0x28, 0x29)) {
            val r = Receiver(linkCount = 3)
            val packet = Packet(type, r.stranger.peerId.toBytes(), r.now, "part".encodeToByteArray(), ttl = 6)
            r.receive(packet)
            r.receive(packet.copy(ttl = 5), link = "out-1")
            assertEquals(2, r.relayed().size, "type $type")
        }
    }

    @Test
    fun aCopyFromTheSameLinkDoesNotCancelTheRelay() = withSodium {
        val r = Receiver(linkCount = 3)
        val post = r.signed(r.message("hi"))
        r.receive(post)
        r.receive(post)
        assertEquals(2, r.relayed().size)
    }

    @Test
    fun withTwoLinksACopyDoesNotCancelTheRelay() = withSodium {
        val r = Receiver(linkCount = 2)
        val post = r.signed(r.message("hi"))
        r.receive(post)
        r.receive(post.copy(ttl = 6), link = "out-1")
        assertEquals(1, r.relayed().size)
    }

    /**
     * A core with asha announced on Link "l" and [linkCount] − 1 more Links to watch Relays on.
     * Time starts at 10 s and moves only through [tick].
     */
    private class Receiver(linkCount: Int = 2) {
        val asha = Identity.generate()
        val stranger = Identity.generate()
        val phone = TestPhone("me")
        var now = 10_000L
            private set

        init {
            tick(now)
            phone.core.linkConnected("l")
            for (i in 1 until linkCount) phone.core.linkConnected("out-$i")
            val announce = Packet(
                Packet.TYPE_ANNOUNCE, asha.peerId.toBytes(), now,
                Announcement("asha", asha.noisePublicKey, asha.signingPublicKey).encode()!!,
            )
            receive(signed(announce))
            tick(now + 1_000)
            phone.sent.clear()
        }

        fun tick(time: Long) {
            now = time
            phone.core.tick(time)
        }

        fun message(text: String) = Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), now, text.encodeToByteArray())
        fun signed(packet: Packet) = packet.copy(signature = asha.sign(packet.bytesForSigning()!!))
        fun receive(packet: Packet, link: String = "l") = phone.core.bytesReceived(link, packet.encode()!!)

        /** Packets written so far to Links other than "l". */
        fun writes() = phone.sent.filterIsInstance<RadioCommand.Write>().filter { it.linkId != "l" }.map { Packet.decode(it.bytes)!! }

        /** Packets relayed once every scheduled Relay is due. */
        fun relayed(): List<Packet> {
            tick(now + 1_000)
            return writes()
        }
    }
}
