package app.hushh.mesh

import app.hushh.identity.Identity
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Packets that must be dropped, and inputs that must never crash the core. */
class MeshSecurityTest {
    /** A receiving core, and a real Peer ("asha") already announced to it on link "l". */
    private class Setup {
        val asha = Identity.generate()
        val receiver = TestPhone("me")
        init {
            receiver.core.linkConnected("l")
            receiver.core.bytesReceived("l", signed(asha, announce(asha, "asha")).encode()!!)
        }
    }

    private companion object {
        fun announce(identity: Identity, nickname: String) = Packet(
            Packet.TYPE_ANNOUNCE, identity.peerId.toBytes(), 1,
            Announcement(nickname, identity.noisePublicKey, identity.signingPublicKey).encode()!!,
        )

        fun message(from: Identity, text: String) =
            Packet(Packet.TYPE_MESSAGE, from.peerId.toBytes(), 2, text.encodeToByteArray())

        fun signed(by: Identity, packet: Packet) = packet.copy(signature = by.sign(packet.bytesForSigning()!!))
    }

    @Test
    fun validMessageFromAnnouncedPeerIsShown() = withSodium {
        val s = Setup()
        s.receiver.core.bytesReceived("l", signed(s.asha, message(s.asha, "hi")).encode()!!)
        assertEquals(listOf("hi"), s.receiver.state.nearby.map { it.text })
    }

    @Test
    fun unsignedMessageIsDropped() = withSodium {
        val s = Setup()
        s.receiver.core.bytesReceived("l", message(s.asha, "unsigned").encode()!!)
        assertTrue(s.receiver.state.nearby.isEmpty())
    }

    @Test
    fun unsignedNoisePacketsAreDeliveredAndRelayedAsBitchatSendsThem() = withSodium {
        // bitchat sends Noise handshakes and transport messages unsigned: Noise authenticates them.
        val p = PhoneOnLinks(listOf("link-a", "link-c"))
        val asha = Identity.generate()
        val chen = Identity.generate()
        p.announce(asha, "link-a")
        p.announce(chen, "link-c")
        val toMe = Packet(Packet.TYPE_NOISE_HANDSHAKE, asha.peerId.toBytes(), p.now, ByteArray(32), recipientId = p.peerId.toBytes())
        p.receive(toMe, "link-a")
        assertTrue(p.events.any { it is MeshEvent.PacketReceived && it.packet.type == Packet.TYPE_NOISE_HANDSHAKE })

        val toChen = Packet(Packet.TYPE_NOISE_ENCRYPTED, asha.peerId.toBytes(), p.now, ByteArray(40), recipientId = chen.peerId.toBytes())
        p.receive(toChen, "link-a")
        p.tick(p.now + 200)
        assertTrue(p.writes().any { it.linkId == "link-c" && Packet.decode(it.bytes)!!.type == Packet.TYPE_NOISE_ENCRYPTED })
    }

    @Test
    fun unsignedGroupMessagesAreDeliveredAndRelayedEvenFromUnknownSenders() = withSodium {
        // bitchat broadcasts Group messages unsigned: the sender signs inside the ciphertext, which
        // still holds for caught-up copies long after the sender's announce has gone.
        val p = PhoneOnLinks(listOf("link-a", "link-c"))
        val asha = Identity.generate()
        p.announce(asha, "link-a")
        val stranger = Identity.generate()
        p.receive(Packet(Packet.TYPE_GROUP_MESSAGE, asha.peerId.toBytes(), p.now, "from asha".encodeToByteArray()), "link-a")
        // Relayed by Asha, so one hop down.
        val relayed = Packet(Packet.TYPE_GROUP_MESSAGE, stranger.peerId.toBytes(), p.now, "from a stranger".encodeToByteArray(), ttl = Packet.TTL - 1)
        p.receive(relayed, "link-a")
        val delivered = p.events.filterIsInstance<MeshEvent.PacketReceived>().filter { it.packet.type == Packet.TYPE_GROUP_MESSAGE }
        assertEquals(listOf("from asha", "from a stranger"), delivered.map { it.packet.payload.decodeToString() })
        p.tick(p.now + 1_000)
        assertEquals(2, p.writes().count { it.linkId == "link-c" && Packet.decode(it.bytes)!!.type == Packet.TYPE_GROUP_MESSAGE })
    }

    @Test
    fun aNoisePacketWithAWrongSignatureIsDropped() = withSodium {
        val p = PhoneOnLinks(listOf("link-a"))
        val asha = Identity.generate()
        p.announce(asha, "link-a")
        val forged = Packet(Packet.TYPE_NOISE_HANDSHAKE, asha.peerId.toBytes(), p.now, ByteArray(32), recipientId = p.peerId.toBytes())
        p.receive(forged.copy(signature = Identity.generate().sign(forged.bytesForSigning()!!)), "link-a")
        assertTrue(p.events.none { it is MeshEvent.PacketReceived })
    }

    @Test
    fun messageSignedByAnotherKeyIsDropped() = withSodium {
        val s = Setup()
        val impostor = Identity.generate()
        s.receiver.core.bytesReceived("l", signed(impostor, message(s.asha, "I am asha")).encode()!!)
        assertTrue(s.receiver.state.nearby.isEmpty())
    }

    @Test
    fun tamperedMessageIsDropped() = withSodium {
        val s = Setup()
        val good = signed(s.asha, message(s.asha, "meet at gate 1"))
        s.receiver.core.bytesReceived("l", good.copy(payload = "meet at gate 9".encodeToByteArray()).encode()!!)
        assertTrue(s.receiver.state.nearby.isEmpty())
    }

    @Test
    fun relayedTtlChangeKeepsSignatureValid() = withSodium {
        val s = Setup()
        s.receiver.core.bytesReceived("l", signed(s.asha, message(s.asha, "relayed")).copy(ttl = 3).encode()!!)
        assertEquals(1, s.receiver.state.nearby.size)
    }

    @Test
    fun unsignedOrForgedAnnouncesAreDropped() = withSodium {
        val receiver = TestPhone("me")
        receiver.core.linkConnected("l")
        val mallory = Identity.generate()
        val victim = Identity.generate()

        receiver.core.bytesReceived("l", announce(mallory, "unsigned").encode()!!)
        // Signed by a different key than the one it carries.
        receiver.core.bytesReceived("l", signed(victim, announce(mallory, "wrong key")).encode()!!)
        // Claims the victim's Peer ID with mallory's keys.
        val spoofed = announce(mallory, "spoofed").copy(senderId = victim.peerId.toBytes())
        receiver.core.bytesReceived("l", signed(mallory, spoofed).encode()!!)

        assertTrue(receiver.state.peers.isEmpty())
    }

    @Test
    fun reannouncingAPeersNoiseKeyWithAnotherSigningKeyIsDropped() = withSodium {
        val s = Setup()
        val mallory = Identity.generate()
        // Copies asha's public Noise key (so the Peer ID matches) but signs with mallory's key.
        val hijack = Packet(
            Packet.TYPE_ANNOUNCE, s.asha.peerId.toBytes(), 3,
            Announcement("asha", s.asha.noisePublicKey, mallory.signingPublicKey).encode()!!,
        )
        s.receiver.core.bytesReceived("l", signed(mallory, hijack).encode()!!)
        s.receiver.core.bytesReceived("l", signed(mallory, message(s.asha, "follow me")).encode()!!)
        s.receiver.core.bytesReceived("l", signed(s.asha, message(s.asha, "still me")).encode()!!)

        assertEquals(listOf("still me"), s.receiver.state.nearby.map { it.text })
    }

    @Test
    fun malformedBytesNeverCrash() = withSodium {
        val s = Setup()
        val valid = signed(s.asha, message(s.asha, "Water + first aid at the east gate tent. ".repeat(5))).encode()!!
        val random = Random(42)
        // Every truncation of a valid packet.
        for (n in 0 until valid.size) s.receiver.core.bytesReceived("l", valid.copyOf(n))
        // Random single-byte corruptions, including the header, flags and lengths.
        repeat(2_000) {
            val bytes = valid.copyOf()
            bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte()
            s.receiver.core.bytesReceived("l", bytes)
        }
        // Pure noise, including huge declared lengths and bogus compression headers.
        repeat(2_000) { s.receiver.core.bytesReceived("l", random.nextBytes(random.nextInt(0, 300))) }
        s.receiver.core.bytesReceived("l", hex("01020700000000000000000400ff") + ByteArray(8) + hex("ffff") + ByteArray(10))

        assertTrue(s.receiver.state.nearby.all { it.sender == s.asha.peerId })
    }
}
