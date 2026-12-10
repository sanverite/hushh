package app.hushh.identity

import app.hushh.mesh.Packet
import app.hushh.mesh.PeerId
import app.hushh.mesh.RadioCommand
import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.bytes
import app.hushh.mesh.withSodium
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A phone booted but not yet unlocked: its keystore can't be read, so its Identity is locked. */
class IdentityLockedTest {
    private fun TestPhone.ownWrites() = sent.filterIsInstance<RadioCommand.Write>()
        .map { Packet.decode(it.bytes)!! }
        .filter { PeerId(it.senderId) == self.peerId }

    @Test
    fun aLockedPhoneRelaysOthersButSendsNothingOfItsOwnUntilUnlocked() = withSodium {
        // 0 – 1 – 2, with phone 1 locked in the middle.
        val mesh = TestMesh(3, listOf(0 to 1, 1 to 2), locked = setOf(1))
        val (first, locked, last) = mesh.phones
        first.post("water at the east gate")
        mesh.settle(20_000)

        assertEquals(listOf("water at the east gate"), last.state.nearby.map { it.text })
        assertEquals(emptyList(), locked.ownWrites())
        assertNull(locked.post("anyone?"))
        assertTrue(first.state.peers.none { it.id == locked.self.peerId })

        locked.unlock()
        mesh.settle(5_000)
        assertTrue(locked.ownWrites().any { it.type == Packet.TYPE_ANNOUNCE })
        assertTrue(first.state.peers.any { it.id == locked.self.peerId })
        assertTrue(last.state.peers.any { it.id == locked.self.peerId })
    }
}
