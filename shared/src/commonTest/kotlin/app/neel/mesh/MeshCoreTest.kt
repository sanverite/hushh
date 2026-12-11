package app.neel.mesh

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Two Mesh cores joined by direct function calls, standing in for one Bluetooth link. */
class MeshCoreTest {
    private class TwoCores {
        val a = TestPhone("asha")
        val b = TestPhone("rahul")

        init {
            a.radio = { b.receive("link-a", it.bytes) }
            b.radio = { a.receive("link-b", it.bytes) }
        }

        /** a's Link comes up; its announce brings up b's end. */
        fun connect() {
            a.linkUp("link-b")
        }
    }

    @Test
    fun connectedCoresSeeEachOtherAsPeers() = withSodium {
        val p = TwoCores()
        p.connect()
        assertEquals(listOf("rahul"), p.a.state.peers.map { it.nickname })
        assertEquals(listOf("asha"), p.b.state.peers.map { it.nickname })
    }

    @Test
    fun nearbyMessagesReachTheOtherCore() = withSodium {
        val p = TwoCores()
        p.connect()
        p.a.post("Water at the east gate")
        p.b.post("On my way 👍")

        val seenByB = p.b.state.nearby
        assertEquals(listOf("Water at the east gate" to false, "On my way 👍" to true), seenByB.map { it.text to it.isMine })
        assertEquals("asha", seenByB.first().nickname)
        assertEquals(listOf("Water at the east gate", "On my way 👍"), p.a.state.nearby.map { it.text })
    }

    @Test
    fun longMessagesAreCompressedAndStillArrive() = withSodium {
        val p = TwoCores()
        p.connect()
        val text = "Police moving towards north road, avoid it. ".repeat(10)
        // Longer than Neel's composer allows, as bitchat can send.
        p.a.core.sendBroadcast(Packet.TYPE_MESSAGE, text.encodeToByteArray())
        assertEquals(text, p.b.state.nearby.single().text)
    }

    @Test
    fun peerDisappearsWhenItsLinkDisconnects() = withSodium {
        val p = TwoCores()
        p.connect()
        p.a.core.linkDisconnected("link-b")
        assertTrue(p.a.state.peers.isEmpty())
    }

    @Test
    fun messagesBeforeAnAnnounceAreDropped() = withSodium {
        val p = TwoCores()
        p.a.post("too early")
        assertTrue(p.b.state.nearby.isEmpty())
    }

    @Test
    fun peerEventsReportReachableGoneAndCount() = withSodium {
        val p = TwoCores()
        p.connect()
        p.a.core.linkDisconnected("link-b")
        val rahul = p.b.self.peerId
        assertEquals(
            listOf(
                MeshEvent.PeerReachable(Peer(rahul, "rahul")),
                MeshEvent.PeerCount(1),
                MeshEvent.PeerGone(rahul),
                MeshEvent.PeerCount(0),
            ),
            p.a.events.filter { it !is MeshEvent.PeerAnnounced && it !is MeshEvent.Connection },
        )
    }

    @Test
    fun outgoingPacketsTakeTheirTimeFromTick() = withSodium {
        val p = TwoCores()
        p.a.core.tick(1_733_400_000_123)
        p.a.linkUp("link-b")
        p.a.post("hello")
        // The announce when the Link came up, and the post.
        val timestamps = p.a.sent.map { Packet.decode(it.bytes)!!.timestamp }
        assertEquals(2, timestamps.size)
        assertTrue(timestamps.all { it == 1_733_400_000_123L })
    }

    @Test
    fun aReceivedBroadcastIsReportedAsPacketReceived() = withSodium {
        val p = TwoCores()
        p.connect()
        p.a.post("hi")
        val received = p.b.events.filterIsInstance<MeshEvent.PacketReceived>().single().packet
        assertEquals("hi", received.payload.decodeToString())
        assertEquals(p.a.self.peerId, PeerId(received.senderId))
    }
}
