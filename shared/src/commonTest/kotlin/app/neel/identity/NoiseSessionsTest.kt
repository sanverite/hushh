package app.neel.identity

import app.neel.mesh.MeshEvent
import app.neel.mesh.Packet
import app.neel.mesh.PhoneOnLinks
import app.neel.mesh.RadioCommand
import app.neel.mesh.TestMesh
import app.neel.mesh.opensNoiseByHand
import app.neel.mesh.TestPhone
import app.neel.mesh.bytes
import app.neel.mesh.withSodium
import app.neel.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoiseSessionsTest {
    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)

    /** Noise packets [to] received for it, newest last. */
    private fun TestPhone.noiseReceived() = events.filterIsInstance<MeshEvent.PacketReceived>()
        .map { it.packet }.filter { it.type == Packet.TYPE_NOISE_ENCRYPTED }

    /** [from] encrypts [text] to [to] and sends it; false while not ready. */
    private fun send(mesh: TestMesh, from: TestPhone, to: TestPhone, text: String): Boolean {
        val bytes = from.identityCore.encrypt(to.fingerprint, text.encodeToByteArray()) ?: return false
        from.core.sendToPeer(to.self.peerId, Packet.TYPE_NOISE_ENCRYPTED, bytes)
        mesh.settle()
        return true
    }

    /** What [phone] decrypts of the last Noise message it received. */
    private fun lastDecrypted(phone: TestPhone) = phone.noiseReceived().lastOrNull()?.let { phone.identityCore.decrypt(it) }

    @Test
    fun aDirectMessageTwoHopsAwayOpensOnlyAfterSessionReady() = withSodium {
        val mesh = TestMesh(3, listOf(0 to 1, 1 to 2)).opensNoiseByHand()
        val (a, b, c) = mesh.phones

        assertTrue(!send(mesh, a, c, "first"), "no session yet: not ready")
        mesh.settle(2_000)
        assertEquals(listOf<IdentityEvent>(IdentityEvent.SessionReady(c.fingerprint)), a.identityEvents)
        assertTrue(c.identityEvents.contains(IdentityEvent.SessionReady(a.fingerprint)))

        assertTrue(send(mesh, a, c, "water at the east gate"))
        val opened = assertNotNull(lastDecrypted(c))
        assertEquals(a.fingerprint, opened.from)
        assertEquals("water at the east gate", opened.plaintext.decodeToString())
        // The relay in the middle holds no session with either.
        assertTrue(b.noiseReceived().isEmpty())
    }

    /**
     * Relays wait a random time, so a message can overtake the handshake message that completes its
     * session (#132). It is held, then opened once the session is ready.
     */
    @Test
    fun aMessageThatOvertakesTheLastHandshakeMessageOpensOnceTheSessionIsReady() = withSodium {
        val (asha, chen) = Identity.generate() to Identity.generate()
        val toChen = mutableListOf<Packet>()
        val toAsha = mutableListOf<Packet>()
        val chenEvents = mutableListOf<IdentityEvent>()
        val a = IdentityCore(send = { _, type, payload -> toChen += Packet(type, asha.peerId.toBytes(), 0, payload) })
        val c = IdentityCore(send = { _, type, payload -> toAsha += Packet(type, chen.peerId.toBytes(), 0, payload) }, events = { chenEvents += it })
        a.unlock(Me(asha, "asha"))
        c.unlock(Me(chen, "chen"))
        val chenFingerprint = Fingerprint.of(chen.noisePublicKey)

        assertNull(a.encrypt(chenFingerprint, "hi".encodeToByteArray()), "starts the handshake")
        c.onMeshEvent(MeshEvent.PacketReceived(toChen.removeAt(0)))
        a.onMeshEvent(MeshEvent.PacketReceived(toAsha.removeAt(0)))
        val lastHandshake = toChen.removeAt(0)
        val message = Packet(Packet.TYPE_NOISE_ENCRYPTED, asha.peerId.toBytes(), 0, assertNotNull(a.encrypt(chenFingerprint, "water at the east gate".encodeToByteArray())))

        assertNull(c.decrypt(message), "no session yet: held")
        c.onMeshEvent(MeshEvent.PacketReceived(lastHandshake))
        val opened = chenEvents.filterIsInstance<IdentityEvent.Opened>().single()
        assertEquals(Fingerprint.of(asha.noisePublicKey), opened.message.from)
        assertEquals("water at the east gate", opened.message.plaintext.decodeToString())
    }

    @Test
    fun afterTheRecipientRestartsANewHandshakeGetsMessagesThrough() = withSodium {
        val mesh = TestMesh(3, listOf(0 to 1, 1 to 2)).opensNoiseByHand()
        val (a, _, c) = mesh.phones
        send(mesh, a, c, "hello")
        mesh.settle(2_000)
        assertTrue(send(mesh, a, c, "before"))

        val restarted = mesh.restart(2)
        // Long enough to hear A's next announce.
        mesh.settle(20_000)
        a.identityEvents.clear()
        // A still has its old session; the restarted phone can't open it and starts a handshake.
        assertTrue(send(mesh, a, restarted, "lost"))
        assertNull(lastDecrypted(restarted))
        mesh.settle(2_000)
        assertEquals(listOf<IdentityEvent>(IdentityEvent.SessionReady(restarted.fingerprint)), a.identityEvents)

        assertTrue(send(mesh, a, restarted, "after"))
        assertEquals("after", assertNotNull(lastDecrypted(restarted)).plaintext.decodeToString())
    }

    @Test
    fun aForgedMessageThatDoesNotOpenLeavesTheSessionWorking() = withSodium {
        val mesh = TestMesh(2, listOf(0 to 1)).opensNoiseByHand()
        val (a, c) = mesh.phones
        send(mesh, a, c, "hello")
        mesh.settle(2_000)
        // Anyone can send an unsigned Noise packet claiming A's Peer ID.
        val forged = Packet(Packet.TYPE_NOISE_ENCRYPTED, a.self.peerId.toBytes(), mesh.now, Random.nextBytes(40), recipientId = c.self.peerId.toBytes())
        assertNull(c.identityCore.decrypt(forged))
        assertTrue(c.identityEvents.none { it is IdentityEvent.SessionFailed })

        assertTrue(send(mesh, a, c, "still here"))
        assertEquals("still here", assertNotNull(lastDecrypted(c)).plaintext.decodeToString())
    }

    @Test
    fun aHandshakeWithNoAnswerFailsAfterTenSeconds() = withSodium {
        val mesh = TestMesh(2, listOf(0 to 1)).opensNoiseByHand()
        val nobody = Fingerprint.of(Identity.generate().noisePublicKey)
        assertNull(mesh.phones[0].identityCore.encrypt(nobody, "anyone?".encodeToByteArray()))
        mesh.settle(9_000)
        assertTrue(mesh.phones[0].identityEvents.isEmpty())
        mesh.settle(2_000)
        assertEquals(listOf<IdentityEvent>(IdentityEvent.SessionFailed(nobody)), mesh.phones[0].identityEvents)
    }

    @Test
    fun handshakesFromOnePeerAreLimitedToTenAMinute() = withSodium {
        val p = PhoneOnLinks(listOf("link-x"))
        val stranger = Identity.generate()
        p.announce(stranger, "link-x")
        repeat(11) {
            val first = NoiseHandshake(initiator = true, localStatic = stranger.noisePrivateKey()).writeMessage()
            p.receive(p.directed(stranger, p.peerId, Packet.TYPE_NOISE_HANDSHAKE, payload = first), "link-x")
            p.tick(p.now + 1_000)
        }
        val answers = p.writes().map { Packet.decode(it.bytes)!! }.filter { it.type == Packet.TYPE_NOISE_HANDSHAKE }
        assertEquals(10, answers.size)
    }

    @Test
    fun transportMessagesFromOnePeerAreLimitedToAHundredASecond() = withSodium {
        val mesh = TestMesh(2, listOf(0 to 1)).opensNoiseByHand()
        val (a, c) = mesh.phones
        send(mesh, a, c, "hello")
        mesh.settle(2_000)
        val sealed = List(101) { a.identityCore.encrypt(c.fingerprint, "msg $it".encodeToByteArray())!! }
        val opened = sealed.mapIndexed { i, bytes ->
            val packet = Packet(Packet.TYPE_NOISE_ENCRYPTED, a.self.peerId.toBytes(), mesh.now, bytes, recipientId = c.self.peerId.toBytes())
            c.identityCore.decrypt(packet)?.plaintext?.decodeToString().also { if (i == 0) assertEquals("msg 0", it) }
        }
        assertEquals(100, opened.count { it != null })
    }

    @Test
    fun nothingAboutSessionsIsStored() = withSodium {
        val dir = Path(SystemTemporaryDirectory, "neel-noise-test-${Random.nextLong().toULong()}")
        val store = SealedStore(dir, Random.nextBytes(32))
        val mesh = TestMesh(listOf(TestPhone("asha", store = store), TestPhone("bilal")), listOf(0 to 1)).opensNoiseByHand()
        val before = store.loadAll()
        val (a, c) = mesh.phones
        send(mesh, a, c, "hello")
        mesh.settle(2_000)
        assertTrue(send(mesh, a, c, "stored?"))
        val after = store.loadAll()
        assertEquals(before.keys, after.keys)
        for ((name, bytes) in before) assertContentEquals(bytes, after.getValue(name))
    }
}
