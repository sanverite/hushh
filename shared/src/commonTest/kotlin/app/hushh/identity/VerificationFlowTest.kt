package app.hushh.identity

import app.hushh.mesh.MeshEvent
import app.hushh.mesh.Packet
import app.hushh.mesh.TestMesh
import app.hushh.mesh.opensNoiseByHand
import app.hushh.mesh.TestPhone
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** QR verification between real Identity and Mesh cores: scan, challenge over Noise, signed response. */
class VerificationFlowTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-verify-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)

    /** Asha keeps a real store; she and Bilal are two hops apart. */
    private fun mesh(asha: Identity = Identity.generate(), bilal: Identity = Identity.generate()) = TestMesh(
        listOf(TestPhone("asha", asha, store = SealedStore(dir, dataKey)), TestPhone("relay"), TestPhone("bilal", bilal)),
        listOf(0 to 1, 1 to 2),
    ).opensNoiseByHand()

    /** Runs the Mesh for [millis], opening every Noise message each phone receives, as Messaging will. */
    private fun TestMesh.run(millis: Long = 3_000) {
        val opened = phones.associateWith { 0 }.toMutableMap()
        repeat((millis / 100).toInt()) {
            settle(100)
            for (phone in phones) {
                val received = phone.events.filterIsInstance<MeshEvent.PacketReceived>()
                    .map { it.packet }.filter { it.type == Packet.TYPE_NOISE_ENCRYPTED }
                for (packet in received.drop(opened.getValue(phone))) phone.identityCore.decrypt(packet)
                opened[phone] = received.size
            }
        }
    }

    private fun TestPhone.code() = identityCore.myQr()!!.url()

    @Test
    fun twoPhonesVerifyEachOtherAndItSurvivesARestart() = withSodium {
        val me = Identity.generate()
        val mesh = mesh(asha = me)
        val asha = mesh.phones[0]
        val bilal = mesh.phones[2]

        assertEquals(QrCheck.Valid, asha.identityCore.startVerification(bilal.code()))
        assertFalse(asha.identityCore.isVerified(bilal.fingerprint), "not before the response")
        mesh.run()
        assertTrue(IdentityEvent.Verified(bilal.fingerprint) in asha.identityEvents)
        assertTrue(asha.identityCore.isVerified(bilal.fingerprint))

        assertEquals(QrCheck.Valid, bilal.identityCore.startVerification(asha.code()))
        mesh.run()
        assertTrue(bilal.identityCore.isVerified(asha.fingerprint))

        val restarted = TestPhone("asha", me, store = SealedStore(dir, dataKey))
        assertTrue(restarted.identityCore.isVerified(bilal.fingerprint))
    }

    @Test
    fun aCodeMadeMoreThanFiveMinutesAgoAsksToCheckTheClocks() = withSodium {
        val mesh = mesh()
        val asha = mesh.phones[0]
        val bilal = mesh.phones[2]
        val old = VerificationQr.signed(bilal.identity, "bilal", mesh.now - 301_000).url()
        assertEquals(QrCheck.ClockWrong, asha.identityCore.startVerification(old))
        mesh.run()
        assertFalse(asha.identityCore.isVerified(bilal.fingerprint))
    }

    @Test
    fun aCodeWithABadSignatureFails() = withSodium {
        val mesh = mesh()
        val asha = mesh.phones[0]
        val bilal = mesh.phones[2]
        val forged = bilal.code().replace("nick=bilal", "nick=bilai")
        assertEquals(QrCheck.Invalid, asha.identityCore.startVerification(forged))
        assertEquals(QrCheck.Invalid, asha.identityCore.startVerification("hello"))
        mesh.run()
        assertFalse(asha.identityCore.isVerified(bilal.fingerprint))
    }

    @Test
    fun aCodeWithAnotherSigningKeyForAVerifiedPersonFailsAndClearsVerified() = withSodium {
        val bilalKeys = Identity.generate()
        val mesh = mesh(bilal = bilalKeys)
        val asha = mesh.phones[0]
        val bilal = mesh.phones[2]
        asha.identityCore.startVerification(bilal.code())
        mesh.run()
        assertTrue(asha.identityCore.isVerified(bilal.fingerprint))

        // Someone shows a valid code for Bilal's Noise key, signed with a key of their own.
        val forger = Identity.forgedWith(bilalKeys.noisePrivateKey())
        val code = VerificationQr.signed(forger, "bilal", mesh.now).url()
        assertEquals(QrCheck.Invalid, asha.identityCore.startVerification(code))
        mesh.run()
        assertFalse(asha.identityCore.isVerified(bilal.fingerprint))
    }

    @Test
    fun aResponseNotSignedByTheCodesKeyFails() = withSodium {
        val bilalKeys = Identity.generate()
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("bilal", bilalKeys)), emptyList()).opensNoiseByHand()
        val (asha, bilal) = mesh.phones
        // Scanned before Asha ever heard Bilal: a code for his Noise key with someone else's signing key.
        val code = VerificationQr.signed(Identity.forgedWith(bilalKeys.noisePrivateKey()), "bilal", mesh.now).url()
        assertEquals(QrCheck.Valid, asha.identityCore.startVerification(code))
        mesh.connect(0, 1)
        mesh.run()
        assertTrue(IdentityEvent.VerificationFailed(bilal.fingerprint) in asha.identityEvents)
        assertFalse(asha.identityCore.isVerified(bilal.fingerprint))
    }

    @Test
    fun noAnswerWithinTwentySecondsFails() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("bilal")), emptyList()).opensNoiseByHand()
        val (asha, bilal) = mesh.phones
        assertEquals(QrCheck.Valid, asha.identityCore.startVerification(bilal.code()))
        mesh.run(19_000)
        assertTrue(asha.identityEvents.none { it is IdentityEvent.VerificationFailed })
        mesh.run(2_000)
        assertTrue(IdentityEvent.VerificationFailed(bilal.fingerprint) in asha.identityEvents)
    }
}
