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

/** Groups through Messaging, between real cores: Asha makes the Group; Bilal and Chen are linked through her. */
class GroupMessagingTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-group-messaging-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)
    private fun TestPhone.texts(group: ByteArray) = state.groupChats[group.toHex()]?.messages.orEmpty().map { it.text }

    private fun mesh() = TestMesh(
        listOf(TestPhone("asha", store = store("asha")), TestPhone("bilal", store = store("bilal")), TestPhone("chen", store = store("chen"))),
        listOf(0 to 1, 0 to 2),
    )

    /** Asha makes "Gate 3 crew" with Bilal and Chen, and both join through the prompt. */
    private fun TestMesh.crew(): ByteArray {
        val (asha, bilal, chen) = phones
        val id = assertNotNull(asha.messaging.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        settle(15_000)
        for (member in listOf(bilal, chen)) {
            val invite = member.state.invites.single()
            assertEquals("Gate 3 crew", invite.name)
            member.messaging.joinGroup(invite.groupId)
        }
        return id
    }

    @Test
    fun threePhonesCreateAGroupJoinThroughThePromptAndTalk() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val id = mesh.crew()
        assertEquals(listOf("Gate 3 crew"), chen.state.groups.map { it.name })

        assertNotNull(asha.messaging.sendGroup(id, "Meet at gate 3"))
        mesh.settle()
        bilal.messaging.sendGroup(id, "On my way")
        mesh.settle()
        for (phone in mesh.phones) assertEquals(listOf("Meet at gate 3", "On my way"), phone.texts(id))
        val fromBilal = chen.state.groupChats.getValue(id.toHex()).messages.last()
        assertEquals("bilal", fromBilal.nickname)
        assertEquals("#" + bilal.fingerprint.hex.take(4), fromBilal.tag)
        assertTrue(chen.state.groupChats.getValue(id.toHex()).unread)
        chen.messaging.groupSeen(id)
        assertFalse(chen.state.groupChats.getValue(id.toHex()).unread)
        assertEquals(listOf("Meet at gate 3", "On my way"), mesh.restart(2).texts(id), "stored")
    }

    @Test
    fun aMemberWhoWasAwayWhenInvitedGetsTheInviteWhenBackInRange() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        mesh.disconnect(0, 2)
        mesh.settle(61_000)
        asha.messaging.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint))
        mesh.settle(60_000)
        assertTrue(chen.state.invites.isEmpty())
        assertEquals(1, bilal.state.invites.size)

        mesh.connect(0, 2)
        mesh.settle(30_000)
        assertEquals(listOf("Gate 3 crew"), chen.state.invites.map { it.name })
    }

    @Test
    fun theCreatorRemovesAMemberTheRestKeepTalkingAndTheRemovedMemberSeesNothingNew() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val id = mesh.crew()
        assertTrue(asha.messaging.removeMember(id, chen.fingerprint))
        mesh.settle(15_000)
        assertTrue(chen.state.groups.isEmpty(), "Chen drops the Group")

        asha.messaging.sendGroup(id, "just us now")
        mesh.settle()
        assertEquals(listOf("just us now"), bilal.texts(id))
        assertTrue(chen.texts(id).isEmpty())
    }

    @Test
    fun anyMemberCanLeaveAndOnlyTheCreatorAddsOrRemoves() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val id = mesh.crew()
        assertFalse(bilal.messaging.removeMember(id, chen.fingerprint))
        assertFalse(bilal.messaging.addMember(id, asha.fingerprint))

        chen.messaging.leaveGroup(id)
        assertTrue(chen.state.groups.isEmpty())
        asha.messaging.sendGroup(id, "still here?")
        mesh.settle()
        assertEquals(listOf("still here?"), bilal.texts(id))
        assertTrue(chen.texts(id).isEmpty())
    }

    @Test
    fun aGroupMessageOlderThanSixHoursIsDropped() = withSodium {
        val mesh = mesh()
        val (asha, bilal) = mesh.phones
        val id = mesh.crew()
        // Sealed with a clock 7 h behind.
        asha.identityCore.tick(mesh.now - 7 * 60 * 60 * 1_000L)
        val old = asha.identityCore.sealGroupMessage(id, "yesterday")!!
        asha.identityCore.tick(mesh.now)
        asha.core.sendBroadcast(Packet.TYPE_GROUP_MESSAGE, old)
        mesh.settle()
        assertTrue(bilal.texts(id).isEmpty())
    }
}
