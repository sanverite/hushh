package app.hushh.messaging

import app.hushh.identity.Fingerprint
import app.hushh.identity.IdentityEvent
import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Block, between real cores: Asha, Bilal in the middle, and Chen. */
class BlockTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-block-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)

    private fun mesh() = TestMesh(
        listOf(TestPhone("asha"), TestPhone("bilal", store = store("bilal")), TestPhone("chen")),
        listOf(0 to 1, 1 to 2),
    )

    @Test
    fun aBlockedPersonsDirectMessagesNeverAppearAndTheyGetNoDeliveredReceipt() = withSodium {
        val mesh = mesh()
        val (asha, bilal) = mesh.phones
        bilal.messaging.setBlocked(asha.fingerprint, true)
        asha.messaging.sendDirect(bilal.fingerprint, "hello?")
        mesh.settle(60_000)
        assertTrue(bilal.state.conversations[asha.fingerprint]?.messages.orEmpty().isEmpty())
        assertEquals(Status.Pending, asha.state.conversations.getValue(bilal.fingerprint).messages.single().status)
    }

    @Test
    fun theirNearbyPostsAreHiddenButStillRelayed() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        bilal.messaging.setBlocked(asha.fingerprint, true)
        asha.post("buy my stuff")
        chen.post("water at the gate")
        mesh.settle()
        assertEquals(listOf("water at the gate"), bilal.state.visibleNearby.map { it.text })
        assertEquals(setOf("buy my stuff", "water at the gate"), chen.state.nearby.map { it.text }.toSet())
    }

    @Test
    fun blocksSurviveARestartAndUnblockingRestoresShowing() = withSodium {
        val mesh = mesh()
        val (asha) = mesh.phones
        mesh.phones[1].messaging.setBlocked(asha.fingerprint, true)
        val bilal = mesh.restart(1)
        assertTrue(bilal.messaging.isBlocked(asha.fingerprint))
        mesh.settle(20_000)
        asha.post("hello again")
        mesh.settle()
        assertTrue(bilal.state.visibleNearby.isEmpty())

        bilal.messaging.setBlocked(asha.fingerprint, false)
        assertEquals(listOf("hello again"), bilal.state.visibleNearby.map { it.text })
        assertTrue(!mesh.restart(1).messaging.isBlocked(asha.fingerprint))
    }

    @Test
    fun aGroupInviteFromABlockedPersonIsDropped() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        bilal.messaging.setBlocked(asha.fingerprint, true)
        assertNotNull(asha.identityCore.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        mesh.settle(15_000)
        assertTrue(chen.identityEvents.any { it is IdentityEvent.GroupInvitePending })
        assertTrue(bilal.identityEvents.none { it is IdentityEvent.GroupInvitePending })
    }
}
