package app.hushh.messaging

import app.hushh.identity.Fingerprint
import app.hushh.mesh.Packet
import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.withSodium
import kotlin.test.Test
import kotlin.test.assertEquals

/** What Messaging tells the notification adapter, between real cores. The adapters themselves are checked by hand. */
class NotificationsTest {
    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)

    @Test
    fun eachNewDirectMessageNotifiesOnceAndNearbyNeverDoes() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("bilal")), listOf(0 to 1))
        val (asha, bilal) = mesh.phones
        asha.post("water at the gate")
        mesh.settle()
        assertEquals(0, bilal.newMessages)

        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(15_000)
        assertEquals(1, bilal.newMessages)
        // A resent copy and the receipts notify no one.
        val id = asha.state.conversations.getValue(bilal.fingerprint).messages.single().id
        asha.core.sendToPeer(bilal.self.peerId, Packet.TYPE_NOISE_ENCRYPTED, asha.identityCore.encrypt(bilal.fingerprint, DirectPayload.message(id, "hi")!!)!!)
        bilal.messaging.markRead(asha.fingerprint)
        mesh.settle()
        assertEquals(1, bilal.newMessages)
        assertEquals(0, asha.newMessages)
    }
}
