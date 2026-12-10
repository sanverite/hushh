package app.hushh.identity

import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KnownIdentitiesTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-known-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)

    private fun store() = SealedStore(dir, dataKey)

    /** Phones 0 and 1 linked, phone 0 keeping its Identity module in a real store. */
    private fun pair(me: Identity, other: Identity = Identity.generate()) =
        TestMesh(listOf(TestPhone("asha", me, store = store()), TestPhone("bilal", other)), listOf(0 to 1))

    @Test
    fun aReachablePeerIsLookedUpByFingerprint() = withSodium {
        val mesh = pair(Identity.generate())
        val (asha, bilal) = mesh.phones
        val known = assertNotNull(asha.identityCore.lookup(Fingerprint.of(bilal.identity.noisePublicKey)))
        assertContentEquals(bilal.identity.noisePublicKey, known.noisePublicKey)
        assertContentEquals(bilal.identity.signingPublicKey, known.signingPublicKey)
        assertEquals("bilal", known.nickname)
    }

    @Test
    fun aKeptIdentitySurvivesARestartAndAnUnkeptOneNeverReachesStorage() = withSodium {
        val me = Identity.generate()
        val kept = Identity.generate()
        val passing = Identity.generate()
        val mesh = TestMesh(
            listOf(TestPhone("asha", me, store = store()), TestPhone("bilal", kept), TestPhone("chen", passing)),
            listOf(0 to 1, 0 to 2),
        )
        mesh.phones[0].identityCore.keep(Fingerprint.of(kept.noisePublicKey), true)

        // A restart: a new Identity module from the same store, with nobody in range.
        val restarted = TestPhone("asha", me, store = store())
        val known = assertNotNull(restarted.identityCore.lookup(Fingerprint.of(kept.noisePublicKey)))
        assertContentEquals(kept.signingPublicKey, known.signingPublicKey)
        assertEquals("bilal", known.nickname)
        assertNull(restarted.identityCore.lookup(Fingerprint.of(passing.noisePublicKey)))
    }

    @Test
    fun anAnnounceWithAnotherSigningKeyForAKnownFingerprintIsRejectedAfterARestart() = withSodium {
        val me = Identity.generate()
        val bilal = Identity.generate()
        pair(me, bilal).phones[0].identityCore.keep(Fingerprint.of(bilal.noisePublicKey), true)

        // After a restart the Mesh has never heard Bilal; someone announces his Noise key with their own signing key.
        val forger = Identity.forgedWith(bilal.noisePrivateKey())
        val mesh = pair(me, forger)
        val (asha, impostor) = mesh.phones
        mesh.settle(5_000)

        assertTrue(asha.state.peers.none { it.id == impostor.self.peerId })
        val known = assertNotNull(asha.identityCore.lookup(Fingerprint.of(bilal.noisePublicKey)))
        assertContentEquals(bilal.signingPublicKey, known.signingPublicKey)
    }
}

/** The same Noise key with a fresh signing key: what a forger announcing someone else's Peer ID would send. */
private fun Identity.Companion.forgedWith(noisePrivateKey: ByteArray) =
    Identity.fromKeys(noisePrivateKey, Identity.generate().signingSecretKey())
