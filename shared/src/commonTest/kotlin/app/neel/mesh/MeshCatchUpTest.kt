package app.neel.mesh

import app.neel.identity.Identity
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Catch-up: real cores wired in a chain, and one core fed crafted packets. */
class MeshCatchUpTest {
    @Test
    fun aCoreThatJoinsLateGetsThePostsItMissedWithinOne15sRound() = withSodium {
        // 0-1-2 are linked; 3 is not yet.
        val mesh = TestMesh(4, listOf(0 to 1, 1 to 2))
        mesh.phones[0].post("Water at the east gate")
        mesh.settle(5_000)
        mesh.connect(2, 3)
        // One 15 s round almost always does it. About 1 time in 100 the filter's false positives make
        // phone 2 think 3 has the post; the next round's filter (new announces, so a new range) fixes it.
        mesh.settle(30_000)
        assertEquals(listOf("Water at the east gate"), mesh.phones[3].state.nearby.map { it.text })
    }

    @Test
    fun aNewlyConnectedPeerIsAskedForMissedPostsAfter1sNotAtTheNextRound() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.writes()
        phone.announce(asha, link = "a")
        fun asked() = phone.writes().count { it.linkId == "a" && Packet.decode(it.bytes)!!.type == Packet.TYPE_REQUEST_SYNC }
        phone.tick(phone.now + 500)
        assertEquals(0, asked(), "not before 1 s, as bitchat")
        phone.tick(phone.now + 500)
        assertEquals(1, asked())
        // Its next announce on the same Link doesn't ask again.
        phone.announce(asha, link = "a")
        phone.tick(phone.now + 1_000)
        assertEquals(0, asked())
    }

    @Test
    fun aLinkWhosePeerHasNotAnnouncedIsStillAskedAfter1s() = withSodium {
        // After our app restarts, iOS keeps the connection: the other phone sees no new Link and
        // doesn't announce for up to 19 s. We ask anyway, unaddressed, as bitchat's rounds do.
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.writes()
        phone.tick(phone.now + 1_000)
        val asks = phone.writes().map { Packet.decode(it.bytes)!! }.filter { it.type == Packet.TYPE_REQUEST_SYNC }
        assertEquals(1, asks.size)
        assertTrue(asks.single().isBroadcast())
        // Its answer is accepted, however old: we asked that Link.
        phone.receive(Packet(Packet.TYPE_ANNOUNCE, asha.peerId.toBytes(), phone.now - 3_600_000, Announcement("peer", asha.noisePublicKey, asha.signingPublicKey, emptyList(), hasCapabilities = true).encode()!!, ttl = 0, isRsr = true).signedBy(asha), link = "a")
        phone.receive(Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now - 3_600_000, "old".encodeToByteArray(), ttl = 0, isRsr = true).signedBy(asha), link = "a")
        assertEquals(listOf("old"), phone.events.filterIsInstance<MeshEvent.PacketReceived>().map { it.packet.payload.decodeToString() })
    }

    @Test
    fun aReplyCarriesOurOwnAnnounceSoOurPostsCanBeChecked() = withSodium {
        // As bitchat: without it, a phone that asked before hearing our announce drops our posts.
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        phone.core.sendBroadcast(Packet.TYPE_MESSAGE, "mine".encodeToByteArray())
        phone.tick(phone.now + 1_000)
        val replies = phone.syncReplies(have = emptyList(), ownAnnounce = true)
        assertTrue(replies.any { it.type == Packet.TYPE_ANNOUNCE && PeerId(it.senderId) == phone.peerId })
        assertTrue(replies.any { it.type == Packet.TYPE_MESSAGE && PeerId(it.senderId) == phone.peerId })
    }

    @Test
    fun aCaughtUpPostWhoseAuthorIsUnknownShowsOnceTheirAnnounceArrives() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.tick(phone.now + 1_000)
        fun delivered() = phone.events.filterIsInstance<MeshEvent.PacketReceived>().map { it.packet.payload.decodeToString() }
        fun reply(text: String) = Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now - 600_000, text.encodeToByteArray(), ttl = 0, isRsr = true).signedBy(asha)
        phone.receive(reply("before their announce"), link = "a")
        assertEquals(emptyList(), delivered())
        phone.tick(phone.now + 3_000)
        phone.announce(asha, link = "a")
        assertEquals(listOf("before their announce"), delivered())

        // Held 30 s at most.
        val stranger = Identity.generate()
        phone.receive(Packet(Packet.TYPE_MESSAGE, stranger.peerId.toBytes(), phone.now - 600_000, "too late".encodeToByteArray(), ttl = 0, isRsr = true).signedBy(stranger), link = "a")
        phone.tick(phone.now + 31_000)
        phone.announce(stranger, link = "a", ttl = 6)
        assertEquals(listOf("before their announce"), delivered())
    }

    @Test
    fun nearbyShowsCatchingUpFromTheFirstAskUntilRepliesStop() = withSodium {
        val phone = PhoneOnLinks(links = emptyList())
        fun last() = phone.events.filterIsInstance<MeshEvent.Connection>().lastOrNull()
        phone.core.linkConnected("a")
        assertEquals(MeshEvent.Connection(1, catchingUp = true), last())
        phone.tick(phone.now + 1_000)
        // A reply keeps it going a second longer.
        phone.tick(phone.now + 2_500)
        phone.receive(Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now - 600_000, "old".encodeToByteArray(), ttl = 0, isRsr = true).signedBy(asha), link = "a")
        phone.tick(phone.now + 900)
        assertEquals(MeshEvent.Connection(1, catchingUp = true), last())
        phone.tick(phone.now + 200)
        assertEquals(MeshEvent.Connection(1, catchingUp = false), last())
        phone.core.linkDisconnected("a")
        assertEquals(MeshEvent.Connection(0, catchingUp = false), last())
    }

    @Test
    fun aLateJoinerGetsPostsFromAPeerWhoLeftLongAgoWithoutSeeingThemNearby() = withSodium {
        // 0 posts to 1 and leaves; minutes later 2 joins 1.
        val mesh = TestMesh(3, listOf(0 to 1))
        mesh.phones[0].post("Water at the east gate")
        mesh.settle(5_000)
        mesh.disconnect(0, 1)
        mesh.settle(5 * 60_000)
        mesh.connect(1, 2)
        mesh.settle(30_000)
        val late = mesh.phones[2]
        assertEquals(listOf("Water at the east gate"), late.state.nearby.map { it.text })
        assertEquals(mesh.phones[0].nickname, late.state.nearby.single().nickname)
        // Their announce came from the store: they are not counted as reachable.
        assertTrue(late.state.peers.none { it.id == mesh.phones[0].self.peerId })
    }

    @Test
    fun aCaughtUpAnnounceOlderThanWhatWeHeardIsIgnored() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        phone.tick(phone.now + 15_000)
        val old = Announcement("old name", asha.noisePublicKey, asha.signingPublicKey, emptyList(), hasCapabilities = true)
        val reply = Packet(Packet.TYPE_ANNOUNCE, asha.peerId.toBytes(), phone.now - 3_600_000, old.encode()!!, ttl = 0, isRsr = true)
        phone.receive(reply.signedBy(asha), link = "a")
        val announced = phone.events.filterIsInstance<MeshEvent.PeerAnnounced>()
        assertEquals(listOf("peer"), announced.map { it.nickname })
        assertTrue(phone.events.none { it is MeshEvent.PeerGone }, "still reachable")
    }

    @Test
    fun onlyBroadcastPostsGroupMessagesAndAnnouncesAreKeptAndRepliesAreTtl0Replies() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a", "x"))
        phone.announce(asha, link = "a")
        val post = phone.broadcast(Packet.TYPE_MESSAGE, "post")
        val group = phone.broadcast(Packet.TYPE_GROUP_MESSAGE, "group")
        // A Direct Message, even one using the Nearby post type.
        phone.receive(phone.directed(asha, to = Identity.generate().peerId, Packet.TYPE_MESSAGE, ttl = 6), link = "a")
        phone.receive(phone.broadcast(0x22, "file transfer: relayed, never kept"), link = "a")
        phone.receive(phone.broadcast(0x30, "unknown type"), link = "a")
        val replies = phone.syncReplies(have = emptyList())
        assertEquals(setOf(Packet.TYPE_ANNOUNCE, Packet.TYPE_MESSAGE, Packet.TYPE_GROUP_MESSAGE), replies.map { it.type }.toSet())
        assertEquals(3, replies.size)
        assertTrue(replies.all { it.ttl == 0 && it.isRsr })
        assertEquals(listOf(post.id().toHex(), group.id().toHex()), replies.drop(1).map { it.id().toHex() })
    }

    @Test
    fun aReplyLeavesOutWhatTheFilterHas() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        val first = phone.broadcast(Packet.TYPE_MESSAGE, "first")
        val second = phone.broadcast(Packet.TYPE_MESSAGE, "second")
        val replies = phone.syncReplies(have = listOf(first))
        assertEquals(listOf(Packet.TYPE_ANNOUNCE, Packet.TYPE_MESSAGE), replies.map { it.type })
        assertEquals(second.id().toHex(), replies.last().id().toHex())
    }

    @Test
    fun postsAreKept6Hours() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        phone.broadcast(Packet.TYPE_MESSAGE, "old")
        phone.tick(phone.now + 6 * 60 * 60 * 1000L - 1_000)
        phone.broadcast(Packet.TYPE_MESSAGE, "new")
        phone.tick(phone.now + 2_000)
        assertEquals(listOf("new"), phone.syncReplies(have = emptyList()).filter { it.type == Packet.TYPE_MESSAGE }.map { it.payload.decodeToString() })
    }

    @Test
    fun atMost1000PostsAreKeptOldestDroppedFirst() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        // One a second, under the 20 KB/s input cap.
        repeat(1_001) {
            phone.tick(phone.now + 1_000)
            phone.broadcast(Packet.TYPE_MESSAGE, "post $it")
        }
        val posts = phone.syncReplies(have = emptyList()).filter { it.type == Packet.TYPE_MESSAGE }.map { it.payload.decodeToString() }
        assertEquals(1_000, posts.size)
        assertTrue("post 0" !in posts && "post 1000" in posts)
    }

    @Test
    fun atMost8MiBOfPostsAreKeptOldestDroppedFirst() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        val random = Random(1)
        // 1,000 posts of 9,000 random (incompressible) bytes: about 9 MB.
        val sent = List(1_000) {
            phone.tick(phone.now + 1_000) // one a second, under the 20 KB/s input cap
            val packet = Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now, random.nextBytes(9_000), ttl = 6).signedBy(asha)
            phone.receive(packet, link = "a")
            packet.id().toHex()
        }
        // Payload bytes count, as bitchat: 8 MiB / 9,000 bytes is 932 posts.
        val kept = phone.syncReplies(have = emptyList()).filter { it.type == Packet.TYPE_MESSAGE }
        assertEquals(sent.takeLast(932), kept.map { it.id().toHex() })
    }

    @Test
    fun anHoursOldReplyIsAcceptedOnlyFromALinkWeAskedInTheLast30s() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        fun oldReply(text: String, age: Long) =
            Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now - age, text.encodeToByteArray(), ttl = 0, isRsr = true).signedBy(asha)
        fun delivered() = phone.events.filterIsInstance<MeshEvent.PacketReceived>().map { it.packet.payload.decodeToString() }

        phone.receive(oldReply("unasked", age = 3_600_000), link = "a")
        assertEquals(emptyList(), delivered())

        // The next round asks a's Peer.
        phone.tick(phone.now + 15_000)
        assertTrue(phone.writes().any { it.linkId == "a" && Packet.decode(it.bytes)!!.type == Packet.TYPE_REQUEST_SYNC })
        phone.receive(oldReply("asked", age = 3_600_000), link = "a")
        phone.receive(oldReply("future", age = -121_000), link = "a")
        // A Link that just came up hasn't been asked yet.
        phone.core.linkConnected("x")
        phone.receive(oldReply("other Link, not yet asked", age = 3_600_000), link = "x")
        assertEquals(listOf("asked"), delivered())
        phone.tick(phone.now + 1_000)
        assertTrue(phone.writes().none { Packet.decode(it.bytes)!!.type == Packet.TYPE_MESSAGE }, "a reply is never relayed")
    }

    @Test
    fun aLinkGetsAtMost8RepliesIn30s() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        val answered = List(9) {
            phone.tick(phone.now + 1_000)
            phone.syncReplies(have = emptyList()).isNotEmpty()
        }
        assertEquals(List(8) { true } + false, answered)
        phone.tick(phone.now + 30_000)
        phone.announce(asha, link = "a")
        assertTrue(phone.syncReplies(have = emptyList()).isNotEmpty())
    }

    @Test
    fun postsThatFailVerificationAreNotKept() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        val stranger = Identity.generate()
        // From a Peer we have no key for: relayed, never kept.
        phone.receive(Packet(Packet.TYPE_MESSAGE, stranger.peerId.toBytes(), phone.now, "unknown sender".encodeToByteArray(), ttl = 6).signedBy(stranger), link = "a")
        // Claims to be asha, signed by someone else.
        phone.receive(Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now, "forged".encodeToByteArray(), ttl = 6).signedBy(stranger), link = "a")
        assertEquals(listOf(Packet.TYPE_ANNOUNCE), phone.syncReplies(have = emptyList()).map { it.type })
    }

    @Test
    fun onlyTheSignedPeerOnTheLinkGetsAnswered() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a", "b"))
        phone.announce(asha, link = "a")
        val bilal = Identity.generate()
        phone.announce(bilal, link = "b")
        fun request(from: Identity, signer: Identity) =
            Packet(Packet.TYPE_REQUEST_SYNC, from.peerId.toBytes(), phone.now, SyncRequest.of(emptyList()).encode(), ttl = 0, recipientId = phone.peerId.toBytes()).signedBy(signer)
        phone.writes()
        phone.receive(request(from = asha, signer = bilal), link = "a")
        phone.receive(request(from = bilal, signer = bilal), link = "a")
        assertEquals(emptyList(), phone.writes(), "forged, or not the Peer on that Link")
        phone.receive(request(from = asha, signer = asha), link = "a")
        assertTrue(phone.writes().isNotEmpty())
    }

    @Test
    fun malformedRequestsDontUseUpALinksReplies() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, link = "a")
        repeat(9) {
            phone.tick(phone.now + 1)
            phone.receive(Packet(Packet.TYPE_REQUEST_SYNC, asha.peerId.toBytes(), phone.now, byteArrayOf(9), ttl = 0, recipientId = phone.peerId.toBytes()).signedBy(asha), link = "a")
        }
        assertTrue(phone.syncReplies(have = emptyList()).isNotEmpty())
    }

    private val asha by lazy { Identity.generate() }

    /** A broadcast of [type] from asha, signed, received on Link a. */
    private fun PhoneOnLinks.broadcast(type: Int, text: String): Packet {
        val packet = Packet(type, asha.peerId.toBytes(), now, text.encodeToByteArray(), ttl = 6).signedBy(asha)
        receive(packet, link = "a")
        return packet
    }

    /** asha asks with a filter of the packets it [have]s; returns what we send back. */
    /** The replies to asha's request with [have] as its filter; the phone's own announce is left out unless [ownAnnounce]. */
    private fun PhoneOnLinks.syncReplies(have: List<Packet>, ownAnnounce: Boolean = false): List<Packet> {
        writes()
        val filter = SyncRequest.of(have.map { it.id() to it.timestamp }).encode()
        receive(Packet(Packet.TYPE_REQUEST_SYNC, asha.peerId.toBytes(), now, filter, ttl = 0, recipientId = peerId.toBytes()).signedBy(asha), link = "a")
        // Replies too big for one write come as fragments: rebuild them.
        val assembler = FragmentAssembler()
        return writes().filter { it.linkId == "a" }.mapNotNull {
            val packet = Packet.decode(it.bytes)!!
            if (packet.type != Packet.TYPE_FRAGMENT) packet else assembler.add(packet, now)?.let(Packet::decode)
        }.filter { ownAnnounce || it.type != Packet.TYPE_ANNOUNCE || PeerId(it.senderId) != peerId }
    }
}
