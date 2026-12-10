package app.hushh.mesh

import app.hushh.identity.Identity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which devices the core connects to, and how it keeps its Links healthy, driven only by `tick`. */
class MeshLinkTest {
    private class Phone {
        val phone = TestPhone("me")
        val core = phone.core
        var now = 10_000L
            private set

        init {
            core.tick(now)
        }

        /** Moves the clock on by [millis]. */
        fun advance(millis: Long) {
            now += millis
            core.tick(now)
        }

        /** Commands other than writes sent so far, then forgets everything sent. */
        fun commands(): List<RadioCommand> = phone.sent.filter { it !is RadioCommand.Write }.also { phone.sent.clear() }

        /** Finds [device], waiting out the gap between connects first, and brings up its Link if asked to connect. */
        fun connectOut(device: String, rssi: Int) {
            advance(500)
            core.deviceFound(device, rssi)
            if (RadioCommand.Connect(device) in commands()) core.linkConnected(device)
        }
    }

    @Test
    fun atMostSixLinksGoOutAndAStrongerDeviceReplacesTheWeakest() = withSodium {
        val p = Phone()
        for (i in 1..6) p.connectOut("d$i", rssi = -60 - i)
        p.advance(500)
        // Not 10 dB stronger than the weakest (-66): ignored.
        p.core.deviceFound("near", -57)
        assertEquals(emptyList(), p.commands())
        p.core.deviceFound("nearer", -56)
        assertEquals(listOf(RadioCommand.Disconnect("d6"), RadioCommand.Connect("nearer")), p.commands())
    }

    @Test
    fun connectsInFlightCountTowardsTheCap() = withSodium {
        val p = Phone()
        for (i in 1..6) {
            p.advance(500)
            p.core.deviceFound("d$i", -70)
        }
        p.advance(500)
        p.core.deviceFound("d7", -70)
        assertEquals(6, p.commands().count { it is RadioCommand.Connect })
    }

    @Test
    fun connectsAreAtLeastHalfASecondApart() = withSodium {
        val p = Phone()
        p.core.deviceFound("a", -70)
        p.advance(499)
        p.core.deviceFound("b", -70)
        p.advance(1)
        p.core.deviceFound("b", -70)
        assertEquals(listOf(RadioCommand.Connect("a"), RadioCommand.Connect("b")), p.commands())
    }

    @Test
    fun aDeviceAlreadyLinkedIsNotConnectedAgainButItsSignalIsUpdated() = withSodium {
        val p = Phone()
        for (i in 1..6) p.connectOut("d$i", rssi = -80)
        // d1 moved closer, so d2 is now the weakest.
        p.core.deviceFound("d1", -50)
        p.advance(500)
        p.core.deviceFound("new", -60)
        assertEquals(RadioCommand.Disconnect("d2"), p.commands().first())
    }

    @Test
    fun atMostSixLinksComeInAndTheWeakestIsDropped() = withSodium {
        val p = Phone()
        for (i in 1..6) p.core.linkConnected("in$i", incoming = true, rssi = -60 - i)
        // A seventh with no known signal counts as weakest, so it is the one dropped.
        p.core.linkConnected("unknown", incoming = true)
        assertEquals(listOf(RadioCommand.Disconnect("unknown")), p.commands())
        p.core.linkConnected("strong", incoming = true, rssi = -50)
        assertEquals(listOf(RadioCommand.Disconnect("in6")), p.commands())
        // Outgoing Links don't use incoming slots.
        p.connectOut("out", rssi = -90)
        assertEquals(emptyList(), p.commands())
    }

    @Test
    fun twoLinksToOnePeerCarryOneWritePerPacket() = withSodium {
        val asha = Identity.generate()
        val phone = PhoneOnLinks(links = listOf("asha-out", "asha-in", "x"))
        phone.announce(asha, "asha-out")
        phone.tick(phone.now + 1) // a new announce, not a copy of the first
        phone.announce(asha, "asha-in")
        phone.core.sendBroadcast(Packet.TYPE_MESSAGE, "hi".encodeToByteArray())
        assertEquals(setOf("asha-out", "x"), phone.writes().map { it.linkId }.toSet())

        // A post from asha is not sent back to her on her other Link.
        val post = Packet(Packet.TYPE_MESSAGE, asha.peerId.toBytes(), phone.now, "yo".encodeToByteArray()).signedBy(asha)
        phone.receive(post, "asha-in")
        phone.tick(phone.now + 1_000)
        assertEquals(listOf("x"), phone.writes().filter { Packet.decode(it.bytes)!!.type == Packet.TYPE_MESSAGE }.map { it.linkId })

        // A packet to asha goes on one of her Links only.
        phone.core.sendToPeer(asha.peerId, 0x11, "sealed".encodeToByteArray())
        assertEquals(1, phone.writes().count { Packet.decode(it.bytes)!!.type == 0x11 })
    }

    @Test
    fun aConnectTimesOutAfter8SecondsAndTheDeviceIsIgnoredFor15() = withSodium {
        val p = Phone()
        p.core.deviceFound("slow", -70)
        p.commands()
        p.advance(7_999)
        assertEquals(emptyList(), p.commands())
        p.advance(1)
        assertEquals(listOf(RadioCommand.Disconnect("slow")), p.commands())
        p.core.linkDisconnected("slow") // the adapter reports the cancelled connect
        p.advance(14_999)
        p.core.deviceFound("slow", -70)
        assertEquals(emptyList(), p.commands())
        p.advance(1)
        p.core.deviceFound("slow", -70)
        assertEquals(listOf(RadioCommand.Connect("slow")), p.commands())
    }

    @Test
    fun aDeviceIsIgnoredFor3SecondsAfterADisconnect() = withSodium {
        val p = Phone()
        p.connectOut("d", rssi = -70)
        p.core.linkDisconnected("d")
        p.advance(2_999)
        p.core.deviceFound("d", -70)
        assertEquals(emptyList(), p.commands())
        p.advance(1)
        p.core.deviceFound("d", -70)
        assertEquals(listOf(RadioCommand.Connect("d")), p.commands())
    }

    @Test
    fun aDeviceDroppedForAWeakSignalIsIgnoredFor30Seconds() = withSodium {
        val p = Phone()
        for (i in 1..6) p.connectOut("d$i", rssi = -60 - i)
        p.advance(500)
        p.core.deviceFound("near", -40)
        p.commands()
        p.core.linkConnected("near")
        p.core.linkDisconnected("d6") // the adapter reports the drop
        p.core.linkDisconnected("d1") // a slot frees up
        p.advance(29_999)
        p.core.deviceFound("d6", -40)
        assertEquals(emptyList(), p.commands())
        p.advance(1)
        p.core.deviceFound("d6", -40)
        assertEquals(listOf(RadioCommand.Connect("d6")), p.commands())
    }

    @Test
    fun radioOffDropsEveryLinkAndOnAdvertisesAndAnnouncesWithoutARestart() = withSodium {
        val mesh = TestMesh(2, listOf(0 to 1))
        val phone = mesh.phones[0]
        assertEquals(1, phone.state.peerCount)

        phone.core.radioChanged(false)
        assertEquals(0, phone.state.peerCount)
        assertEquals(false, phone.state.radioOn)
        phone.core.deviceFound("d", -50)
        phone.sent.clear()
        phone.post("into the void")
        assertTrue(phone.sent.isEmpty())

        // A Link reported while off is closed at once.
        phone.core.linkConnected("0-1")
        assertEquals(RadioCommand.Disconnect("0-1"), phone.sent.single())
        phone.sent.clear()

        phone.core.radioChanged(true)
        assertEquals(RadioCommand.Start, phone.sent.single())
        assertEquals(true, phone.state.radioOn)
        mesh.settle(3_000) // past the back-off after the drop
        phone.core.linkConnected("0-1") // phone 1 kept its end of the Link
        mesh.settle()
        assertEquals(1, phone.state.peerCount)
    }

    @Test
    fun aConnectThatComesUpAfterItTimedOutIsClosed() = withSodium {
        val p = Phone()
        p.core.deviceFound("slow", -70)
        p.advance(8_000)
        p.commands()
        p.core.linkConnected("slow")
        assertEquals(listOf(RadioCommand.Disconnect("slow")), p.commands())
    }

    @Test
    fun aDeviceDroppedFromAFullIncomingSideCantConnectStraightBackIn() = withSodium {
        val p = Phone()
        for (i in 1..6) p.core.linkConnected("in$i", incoming = true, rssi = -70)
        p.core.linkConnected("strong", incoming = true, rssi = -50)
        p.commands()
        p.core.linkDisconnected("in1")
        p.core.linkConnected("in1", incoming = true, rssi = -70)
        assertEquals(listOf(RadioCommand.Disconnect("in1")), p.commands())
    }

    @Test
    fun bytesOnALinkNotReportedOrAlreadyDroppedAreIgnored() = withSodium {
        val asha = Identity.generate()
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.announce(asha, "unknown")
        assertTrue(phone.events.none { it is MeshEvent.PeerReachable })
    }

    @Test
    fun aWriteSizeLearnedLaterIsUsed() = withSodium {
        val phone = PhoneOnLinks(links = listOf("a"))
        phone.core.writeSizeChanged("a", 150)
        phone.core.sendBroadcast(Packet.TYPE_MESSAGE, ByteArray(300) { (it % 251).toByte() })
        val writes = phone.writes()
        assertTrue(writes.size > 1 && writes.all { it.bytes.size <= 150 }, "sizes ${writes.map { it.bytes.size }}")
    }

    @Test
    fun aLinkOutWeDidntAskForIsClosedWhenSixAreOut() = withSodium {
        val p = Phone()
        for (i in 1..6) p.connectOut("d$i", rssi = -70)
        // A connect restored by iOS, or made in the background, comes up.
        p.core.linkConnected("restored")
        assertEquals(listOf(RadioCommand.Disconnect("restored")), p.commands())
    }
}
