package app.hushh.messaging

import app.hushh.identity.Fingerprint
import app.hushh.mesh.Packet
import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.toHex
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What Messaging tells the notification adapter and the unread dots, between real cores. The adapters themselves are checked by hand. */
class NotificationsTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-notifications-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)

    private fun pair() = TestMesh(listOf(TestPhone("asha", store = store("asha")), TestPhone("bilal", store = store("bilal"))), listOf(0 to 1))

    /** A Group needs two others: Bilal and Chen, both linked to Asha. */
    private fun trio() = TestMesh(
        listOf(TestPhone("asha", store = store("asha")), TestPhone("bilal", store = store("bilal")), TestPhone("chen", store = store("chen"))),
        listOf(0 to 1, 0 to 2),
    )

    @Test
    fun eachNewDirectMessageNotifiesOnceAndNearbyNeverDoes() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("bilal")), listOf(0 to 1))
        val (asha, bilal) = mesh.phones
        asha.post("water at the gate")
        mesh.settle()
        assertEquals(0, bilal.newMessages)

        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(15_000)
        assertEquals(listOf<Chat>(Chat.Direct(asha.fingerprint)), bilal.notified)
        // A resent copy and the receipts notify no one.
        val id = asha.state.conversations.getValue(bilal.fingerprint).messages.single().id
        asha.core.sendToPeer(bilal.self.peerId, Packet.TYPE_NOISE_ENCRYPTED, asha.identityCore.encrypt(bilal.fingerprint, DirectPayload.message(id, "hi")!!)!!)
        bilal.messaging.markRead(asha.fingerprint)
        mesh.settle()
        assertEquals(1, bilal.newMessages)
        assertEquals(0, asha.newMessages)
    }

    @Test
    fun aGroupInviteNotifiesOnceEvenWhenItIsSentAgain() = withSodium {
        val mesh = trio()
        val (asha, bilal, chen) = mesh.phones
        mesh.settle()
        val id = assertNotNull(asha.messaging.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        mesh.settle(15_000)
        assertEquals(listOf<Chat>(Chat.Invite(id.toHex())), bilal.notified)

        // Back in range, Asha's outbox sends the invite again: still waiting, so no second notification.
        mesh.disconnect(0, 1)
        mesh.settle(61_000)
        mesh.connect(0, 1)
        mesh.settle(30_000)
        assertEquals(1, bilal.state.invites.size)
        assertEquals(1, bilal.newMessages)
    }

    @Test
    fun aDeclinedInviteSentAgainDoesNotNotifyAgain() = withSodium {
        val mesh = trio()
        val (asha, bilal, chen) = mesh.phones
        mesh.settle()
        val id = assertNotNull(asha.messaging.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        mesh.settle(15_000)
        bilal.messaging.declineGroup(id)

        mesh.disconnect(0, 1)
        mesh.settle(61_000)
        mesh.connect(0, 1)
        mesh.settle(30_000)
        assertEquals(1, bilal.newMessages)
    }

    @Test
    fun anInviteFromABlockedPersonDoesNotNotify() = withSodium {
        val mesh = trio()
        val (asha, bilal, chen) = mesh.phones
        mesh.settle()
        bilal.messaging.setBlocked(asha.fingerprint, true)
        assertNotNull(asha.messaging.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        mesh.settle(15_000)
        assertTrue(bilal.state.invites.isEmpty())
        assertEquals(0, bilal.newMessages)
        assertEquals(1, chen.newMessages)
    }

    @Test
    fun aDirectMessageIsUnreadUntilItsThreadIsShownAndStaysSoAfterARestart() = withSodium {
        val mesh = pair()
        val (asha, bilal) = mesh.phones
        mesh.settle()
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(15_000)
        assertEquals(setOf(asha.fingerprint), bilal.state.unreadDirect)
        assertTrue(bilal.state.anyUnread)
        // Own messages never count.
        assertTrue(asha.state.unreadDirect.isEmpty())
        assertFalse(asha.state.anyUnread)

        mesh.restart(1)
        mesh.settle(30_000)
        assertEquals(setOf(asha.fingerprint), mesh.phones[1].state.unreadDirect, "stored")
        mesh.phones[1].messaging.markRead(asha.fingerprint)
        assertTrue(mesh.phones[1].state.unreadDirect.isEmpty())
        assertFalse(mesh.phones[1].state.anyUnread)
    }

    @Test
    fun anUnreadDirectMessageCountsOnlyWhileItsSenderHasARowInPeople() = withSodium {
        val mesh = pair()
        val (asha, bilal) = mesh.phones
        mesh.settle()
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(15_000)
        // Gone and not a Favourite: no row to open, so no dot that could never clear.
        mesh.disconnect(0, 1)
        mesh.settle(61_000)
        assertFalse(bilal.state.anyUnread)
        // Starred, they show as away, with the dot.
        bilal.messaging.setFavourite(asha.fingerprint, true)
        assertTrue(bilal.state.anyUnread)
    }

    @Test
    fun aWaitingInviteOrAnUnreadGroupMessageCountsAsUnread() = withSodium {
        val mesh = trio()
        val (asha, bilal, chen) = mesh.phones
        mesh.settle()
        val id = assertNotNull(asha.messaging.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        mesh.settle(15_000)
        assertTrue(bilal.state.anyUnread, "invite waiting")
        bilal.messaging.joinGroup(id)
        assertFalse(bilal.state.anyUnread)

        asha.messaging.sendGroup(id, "Meet at gate 3")
        mesh.settle()
        assertTrue(bilal.state.anyUnread)
        assertEquals(Chat.Group(id.toHex()), bilal.notified.last())
        bilal.messaging.groupSeen(id)
        assertFalse(bilal.state.anyUnread)
    }
}
