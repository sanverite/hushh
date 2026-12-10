package app.hushh.messaging

import app.hushh.identity.Fingerprint
import app.hushh.mesh.MeshEvent
import app.hushh.mesh.Packet
import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.hex
import app.hushh.mesh.toHex
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Direct Messages between real Mesh, Identity and Messaging cores, two hops apart. */
class DirectMessagesTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-dm-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)

    private fun mesh() = TestMesh(
        listOf(TestPhone("asha", store = store("asha")), TestPhone("relay"), TestPhone("bilal", store = store("bilal"))),
        listOf(0 to 1, 1 to 2),
    )

    /**
     * Long enough for the outbox's second send, 10 s after session ready: relays add random delay, so
     * the first copy can overtake the handshake's last message and be lost.
     */
    private val WITH_RESEND = 15_000L

    private fun TestPhone.messages(with: TestPhone) = state.conversations[with.fingerprint]?.messages.orEmpty()

    /** Noise messages [phone] received: receipts, here, since it sent the messages. */
    private fun noiseFrom(phone: TestPhone) = phone.events.filterIsInstance<MeshEvent.PacketReceived>().count { it.packet.type == Packet.TYPE_NOISE_ENCRYPTED }

    @Test
    fun aMessageShowsOnTheOtherPhoneThenDeliveredThenReadWhenOpened() = withSodium {
        val mesh = mesh()
        val (asha, _, bilal) = mesh.phones
        val sent = assertNotNull(asha.messaging.sendDirect(bilal.fingerprint, "Are you near the east gate?"))
        assertEquals(Status.Pending, asha.messages(bilal).single().status)

        mesh.settle(WITH_RESEND)
        val received = bilal.messages(asha).single()
        assertEquals(sent.id, received.id)
        assertEquals("Are you near the east gate?", received.text)
        assertEquals("asha", bilal.state.conversations.getValue(asha.fingerprint).nickname)
        assertEquals(Status.Delivered, asha.messages(bilal).single().status)

        bilal.messaging.markRead(asha.fingerprint)
        mesh.settle()
        assertEquals(Status.Read, asha.messages(bilal).single().status)

        // Replies go the other way on the same session.
        bilal.messaging.sendDirect(asha.fingerprint, "Yes, by the tent")
        mesh.settle()
        assertEquals(listOf("Are you near the east gate?", "Yes, by the tent"), asha.messages(bilal).map { it.text })
        assertEquals(Status.Delivered, bilal.messages(asha).last().status)
    }

    @Test
    fun aReadReceiptIsSentOnceAndOnlyWhenMarkedRead() = withSodium {
        val mesh = mesh()
        val (asha, _, bilal) = mesh.phones
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(WITH_RESEND)
        val before = noiseFrom(asha)
        mesh.settle(5_000)
        assertEquals(Status.Delivered, asha.messages(bilal).single().status, "not read until it is shown")

        bilal.messaging.markRead(asha.fingerprint)
        bilal.messaging.markRead(asha.fingerprint)
        mesh.settle()
        assertEquals(before + 1, noiseFrom(asha), "one read receipt")
    }

    @Test
    fun aDuplicateCopyShowsOnceAndIsAnsweredWithAnotherDeliveredReceipt() = withSodium {
        val mesh = mesh()
        val (asha, _, bilal) = mesh.phones
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(WITH_RESEND)
        // The same payload again, as the outbox resends it.
        val copy = asha.identityCore.encrypt(bilal.fingerprint, DirectPayload.message(asha.messages(bilal).single().id, "hi")!!)!!
        val before = noiseFrom(asha)
        asha.core.sendToPeer(bilal.self.peerId, Packet.TYPE_NOISE_ENCRYPTED, copy)
        mesh.settle()
        assertEquals(1, bilal.messages(asha).size)
        assertEquals(before + 1, noiseFrom(asha), "another delivered receipt")
    }

    @Test
    fun theConversationSurvivesARestart() = withSodium {
        val mesh = mesh()
        val (asha, _, bilal) = mesh.phones
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(WITH_RESEND)
        bilal.messaging.sendDirect(asha.fingerprint, "hello")
        mesh.settle()

        val restarted = mesh.restart(0)
        val messages = restarted.messages(bilal)
        assertEquals(listOf("hi", "hello"), messages.map { it.text })
        assertEquals(listOf(true, false), messages.map { it.outgoing })
        assertEquals(Status.Delivered, messages.first().status)
        assertEquals("bilal", restarted.state.conversations.getValue(bilal.fingerprint).nickname)

        // And it carries on after the restart, with a new handshake, once it heard Bilal's next announce.
        mesh.settle(20_000)
        restarted.messaging.sendDirect(bilal.fingerprint, "back")
        mesh.settle(WITH_RESEND)
        assertEquals(listOf("hi", "hello", "back"), bilal.messages(asha).map { it.text })
    }

    @Test
    fun aMessageOver255BytesIsRefused() = withSodium {
        val mesh = mesh()
        val (asha, _, bilal) = mesh.phones
        assertEquals(null, asha.messaging.sendDirect(bilal.fingerprint, "क".repeat(86)))
        assertEquals(null, asha.messaging.sendDirect(bilal.fingerprint, " "))
        assertTrue(asha.messages(bilal).isEmpty())
    }

    /** Bytes from bitchat iOS's own PrivateMessagePacket (04995f6), regenerated by tools/bitchat-golden/generate.sh. */
    @Test
    fun privateMessagesMatchBitchatByteForByte() {
        val id = "6F1D2C3B-4A59-4E6F-8D7C-0B1A2F3E4D5C"
        val text = "नमस्ते, by the tent 🙏"
        val golden = "002436463144324333422d344135392d344536462d384437432d3042314132463345344435430124e0a4a8e0a4aee0a4b8e0a58de0a4a4e0a5872c206279207468652074656e7420f09f998f"
        assertEquals("01$golden", DirectPayload.message(id, text)!!.toHex())
        assertEquals(id to text, DirectPayload.parseMessage(hex(golden)))
        assertEquals("03" + id.encodeToByteArray().toHex(), DirectPayload.receipt(DirectPayload.DELIVERED, id).toHex())
        assertEquals("02" + id.encodeToByteArray().toHex(), DirectPayload.receipt(DirectPayload.READ, id).toHex())
    }
}
