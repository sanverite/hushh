package app.hushh.messaging

import app.hushh.identity.Fingerprint
import app.hushh.mesh.MeshEvent
import app.hushh.mesh.Packet
import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The outbox, between real cores driven by tick: Asha and Bilal, with a relay between them. */
class OutboxTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-outbox-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)
    private fun TestPhone.messages(with: TestPhone) = state.conversations[with.fingerprint]?.messages.orEmpty()

    /** Asha and Bilal have talked, so each knows the other; then Bilal walks out of range. */
    private fun bilalAway(): TestMesh {
        val mesh = TestMesh(
            listOf(TestPhone("asha", store = store("asha")), TestPhone("relay"), TestPhone("bilal", store = store("bilal"))),
            listOf(0 to 1, 1 to 2),
        )
        val (asha, _, bilal) = mesh.phones
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        // With the outbox's second send, in case the first overtook the handshake.
        mesh.settle(15_000)
        assertEquals(Status.Delivered, asha.messages(bilal).single().status)
        mesh.disconnect(1, 2)
        // Reachable until 60 s after the last announce.
        mesh.settle(61_000)
        assertTrue(asha.state.peers.none { it.id == bilal.self.peerId })
        return mesh
    }

    @Test
    fun aMessageToSomeoneAwayIsDeliveredWithoutUserActionWhenTheyAreBack() = withSodium {
        val mesh = bilalAway()
        val (asha, _, bilal) = mesh.phones
        assertNotNull(asha.messaging.sendDirect(bilal.fingerprint, "Found Meera. Where are you?"))
        mesh.settle(60_000)
        assertEquals(Status.Pending, asha.messages(bilal).last().status)
        assertEquals(1, bilal.messages(asha).size)

        mesh.connect(1, 2)
        mesh.settle(20_000)
        assertEquals("Found Meera. Where are you?", bilal.messages(asha).last().text)
        assertEquals(Status.Delivered, asha.messages(bilal).last().status)
    }

    @Test
    fun withTheReceiptLostTheNextResendRepairsIt() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("relay"), TestPhone("bilal")), listOf(0 to 1, 1 to 2))
        val (asha, _, bilal) = mesh.phones
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(15_000)
        // Bilal has it; now every Noise message to Asha is lost, as if the relay dropped them.
        assertEquals(1, bilal.messages(asha).size)
        asha.messaging.sendDirect(bilal.fingerprint, "second")
        asha.opensNoise = false
        mesh.settle(2_000)
        assertEquals(2, bilal.messages(asha).size)
        assertEquals(Status.Pending, asha.messages(bilal).last().status)

        asha.opensNoise = true
        // Resent after 5 s; Bilal shows it once and answers again.
        mesh.settle(10_000)
        assertEquals(2, bilal.messages(asha).size)
        assertEquals(Status.Delivered, asha.messages(bilal).last().status)
    }

    @Test
    fun theOutboxSurvivesARestartAndStillDelivers() = withSodium {
        val mesh = bilalAway()
        val (_, _, bilal) = mesh.phones
        mesh.phones[0].messaging.sendDirect(bilal.fingerprint, "after the restart")
        val asha = mesh.restart(0)
        assertEquals(Status.Pending, asha.messages(bilal).last().status)

        mesh.settle(20_000)
        mesh.connect(1, 2)
        mesh.settle(20_000)
        assertEquals("after the restart", bilal.messages(asha).last().text)
        assertEquals(Status.Delivered, asha.messages(bilal).last().status)
    }

    @Test
    fun capsRefuseNewMessages() = withSodium {
        val mesh = bilalAway()
        val (asha, _, bilal) = mesh.phones
        repeat(Messaging.MAX_UNSENT_PER_RECIPIENT) { assertNotNull(asha.messaging.sendDirect(bilal.fingerprint, "m$it")) }
        assertTrue(asha.messaging.outboxFull(bilal.fingerprint))
        assertNull(asha.messaging.sendDirect(bilal.fingerprint, "one too many"))
        assertEquals(Messaging.MAX_UNSENT_PER_RECIPIENT + 1, asha.messages(bilal).size)
    }

    @Test
    fun aFloodingSenderIsLimitedAndAnHonestSendersMessagesAllArrive() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("bilal")), listOf(0 to 1))
        val (asha, bilal) = mesh.phones
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(15_000)
        repeat(39) { asha.messaging.sendDirect(bilal.fingerprint, "m$it") }
        mesh.settle(100)
        // A burst of 20 in all, the rest dropped without a delivered receipt.
        assertTrue(bilal.messages(asha).size in 20..22, "${bilal.messages(asha).size}")
        assertTrue(asha.messages(bilal).count { it.status == Status.Pending } >= 18)

        // The outbox resends the rest; at 1 a second they all get through.
        mesh.settle(120_000)
        assertEquals(40, bilal.messages(asha).size)
        assertTrue(asha.messages(bilal).all { it.status == Status.Delivered })
    }

    @Test
    fun aMessageThatCouldNotBeStoredIsShownNotSentAndNeverHandedToTheMesh() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha", store = store("asha")), TestPhone("bilal")), listOf(0 to 1))
        val (asha, bilal) = mesh.phones
        // The store's folder is gone, so writes fail.
        SealedStore.deleteAll(Path(dir, "asha"))
        SystemFileSystem.delete(Path(dir, "asha"))
        val before = asha.events.size
        asha.sent.clear()
        val message = assertNotNull(asha.messaging.sendDirect(bilal.fingerprint, "hi"))
        assertEquals(Status.NotSent, message.status)
        assertEquals(Status.NotSent, asha.messages(bilal).single().status)
        mesh.settle(10_000)
        assertTrue(bilal.messages(asha).isEmpty())
        assertTrue(asha.events.drop(before).none { it is MeshEvent.PacketReceived && it.packet.type == Packet.TYPE_NOISE_ENCRYPTED })
    }
}
