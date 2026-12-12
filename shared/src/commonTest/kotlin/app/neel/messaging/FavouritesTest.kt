package app.neel.messaging

import app.neel.identity.Fingerprint
import app.neel.mesh.Packet
import app.neel.mesh.TestMesh
import app.neel.mesh.TestPhone
import app.neel.mesh.withSodium
import app.neel.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** People and Favourites, between real cores, with a real store. */
class FavouritesTest {
    private val dir = Path(SystemTemporaryDirectory, "neel-favourites-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)

    private fun mesh() = TestMesh(
        listOf(TestPhone("asha", store = SealedStore(Path(dir, "asha"), dataKey)), TestPhone("bilal"), TestPhone("chen")),
        listOf(0 to 1, 0 to 2),
    )

    @Test
    fun peopleShowsEveryoneReachable() = withSodium {
        val mesh = mesh()
        val people = mesh.phones[0].state.people
        assertEquals(listOf("bilal", "chen"), people.map { it.nickname })
        assertTrue(people.all { it.reachable && !it.favourite && !it.verified })
    }

    @Test
    fun someoneWithAConversationStaysInPeopleAwayUntilItIsAutoDeleted() = withSodium {
        val mesh = mesh()
        val (asha, bilal) = mesh.phones
        bilal.messaging.sendDirect(asha.fingerprint, "hi")
        mesh.settle(15_000)
        mesh.disconnect(0, 1)
        mesh.settle(61_000)
        val away = asha.state.people.single { it.fingerprint == bilal.fingerprint }
        assertFalse(away.reachable || away.favourite)
        assertEquals(setOf(bilal.fingerprint), asha.state.unreadDirect, "the dot can be cleared from the row")
        assertEquals(listOf("chen", "bilal"), asha.state.people.map { it.nickname })

        val restarted = mesh.restart(0)
        assertTrue(restarted.state.people.any { it.fingerprint == bilal.fingerprint }, "kept after a restart")
        mesh.disconnect(0, 1)
        restarted.messaging.setAutoDelete(AutoDelete.Hour)
        mesh.settle(60 * 60 * 1_000L, step = 1_000)
        assertTrue(restarted.state.people.none { it.fingerprint == bilal.fingerprint }, "gone with the conversation")
    }

    @Test
    fun someoneBlockedIsNotKeptForTheirConversationUnlessStarred() = withSodium {
        val mesh = mesh()
        val (asha, bilal) = mesh.phones
        bilal.messaging.sendDirect(asha.fingerprint, "hi")
        mesh.settle(15_000)
        asha.messaging.setBlocked(bilal.fingerprint, true)
        mesh.disconnect(0, 1)
        mesh.settle(61_000)
        assertTrue(asha.state.people.none { it.fingerprint == bilal.fingerprint })
        assertFalse(asha.state.anyUnread)
        asha.messaging.setFavourite(bilal.fingerprint, true)
        assertTrue(asha.state.people.any { it.fingerprint == bilal.fingerprint })
    }

    @Test
    fun aStarredPersonStaysInFavouritesAfterTheyLeaveAndAfterARestartShownAway() = withSodium {
        val mesh = mesh()
        val asha = mesh.phones[0]
        val bilal = mesh.phones[1]
        asha.messaging.setFavourite(bilal.fingerprint, true)
        assertTrue(asha.state.people.single { it.nickname == "bilal" }.favourite)

        asha.core.linkDisconnected("0-1")
        bilal.core.linkDisconnected("1-0")
        // Reachable until 60 s after their last announce.
        mesh.settle(61_000)
        val away = asha.state.people.single { it.nickname == "bilal" }
        assertFalse(away.reachable)
        assertTrue(away.favourite)
        assertEquals(listOf("chen", "bilal"), asha.state.people.map { it.nickname }, "reachable first, then away Favourites")

        val restarted = mesh.restart(0)
        val kept = restarted.state.people.single { it.fingerprint == bilal.fingerprint }
        assertEquals("bilal", kept.nickname)
        assertTrue(kept.favourite && !kept.reachable)
    }

    @Test
    fun unstarringSomeoneAwayRemovesThemFromPeople() = withSodium {
        val mesh = mesh()
        val asha = mesh.phones[0]
        val bilal = mesh.phones[1]
        asha.messaging.setFavourite(bilal.fingerprint, true)
        asha.core.linkDisconnected("0-1")
        bilal.core.linkDisconnected("1-0")
        // Reachable until 60 s after their last announce.
        mesh.settle(61_000)
        asha.messaging.setFavourite(bilal.fingerprint, false)
        assertEquals(listOf("chen"), asha.state.people.map { it.nickname })
        assertTrue(mesh.restart(0).state.people.none { it.fingerprint == bilal.fingerprint })
    }

    @Test
    fun noPacketIsSentWhenStarringOrUnstarring() = withSodium {
        val mesh = mesh()
        val asha = mesh.phones[0]
        asha.sent.clear()
        asha.messaging.setFavourite(mesh.phones[1].fingerprint, true)
        asha.messaging.setFavourite(mesh.phones[1].fingerprint, false)
        assertTrue(asha.sent.isEmpty())
    }

    @Test
    fun anIncomingFavoritedMarkerFromBitchatIsNotShownAsAMessage() = withSodium {
        val mesh = mesh()
        val (asha, bilal) = mesh.phones
        bilal.messaging.sendDirect(asha.fingerprint, "hi")
        mesh.settle(15_000)
        // As bitchat sends it when Bilal stars Asha.
        val marker = DirectPayload.message("6F1D2C3B-4A59-4E6F-8D7C-0B1A2F3E4D5C", "[FAVORITED]:npub1qqqq")!!
        bilal.core.sendToPeer(asha.self.peerId, Packet.TYPE_NOISE_ENCRYPTED, bilal.identityCore.encrypt(asha.fingerprint, marker)!!)
        mesh.settle()
        assertEquals(listOf("hi"), asha.state.conversations.getValue(bilal.fingerprint).messages.map { it.text })
        assertEquals(1, asha.newMessages)
    }
}
