package app.hushh.messaging

import app.hushh.identity.Identity
import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nearby through the Messaging module, between real Mesh, Identity and Messaging cores. */
class NearbyTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-nearby-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    private fun texts(phone: TestPhone) = phone.state.nearby.map { it.text }

    @Test
    fun twoPhonesPostToEachOthersNearby() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("bilal")), listOf(0 to 1))
        val (asha, bilal) = mesh.phones
        assertNotNull(asha.post("Water at the east gate"))
        mesh.settle()
        assertNotNull(bilal.post("On my way"))
        mesh.settle()
        assertEquals(listOf("Water at the east gate", "On my way"), texts(asha))
        assertEquals(listOf("Water at the east gate", "On my way"), texts(bilal))
        val received = bilal.state.nearby.first()
        assertEquals("asha", received.nickname)
        assertFalse(received.isMine)
        assertTrue(bilal.state.nearby.last().isMine)
    }

    @Test
    fun nearbyIsEmptyAfterTheAppIsKilledAndReopened() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha", store = store("asha")), TestPhone("bilal")), listOf(0 to 1))
        mesh.phones[1].post("Water at the east gate")
        mesh.settle()
        assertEquals(1, mesh.phones[0].state.nearby.size)
        assertTrue(mesh.restart(0).state.nearby.isEmpty())
    }

    @Test
    fun postsOlderThanSixHoursGo() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("bilal")), listOf(0 to 1))
        mesh.phones[1].post("early")
        mesh.settle()
        mesh.settle(Messaging.NEARBY_FOR - 2_000)
        mesh.phones[1].post("later")
        mesh.settle(3_000)
        assertEquals(listOf("later"), texts(mesh.phones[0]))
    }

    @Test
    fun aMessageStopsAt255Utf8Bytes() = withSodium {
        val phone = TestPhone("asha")
        assertEquals(255, Messaging.bytesLeft(""))
        assertNotNull(phone.post("a".repeat(255)))
        assertNull(phone.post("a".repeat(256)))
        // Devanagari letters are three bytes each: 85 fit, 86 don't.
        assertEquals(0, Messaging.bytesLeft("क".repeat(85)))
        assertNotNull(phone.post("क".repeat(85)))
        assertNull(phone.post("क".repeat(86)))
        assertNull(phone.post("   "))
    }

    @Test
    fun twoReachablePeopleWithTheSameNicknameShowDistinctTags() = withSodium {
        val mesh = TestMesh(
            listOf(TestPhone("asha"), TestPhone("rahul", Identity.generate()), TestPhone("rahul", Identity.generate())),
            listOf(0 to 1, 0 to 2),
        )
        val (asha, first, second) = mesh.phones
        first.post("at the gate")
        second.post("at the stage")
        mesh.settle()
        val state = asha.state
        assertEquals(setOf("rahul"), state.sharedNicknames)
        val (a, b) = state.nearby
        assertNotEquals(a.tag, b.tag)
        assertEquals("#" + first.self.peerId.hex.take(4), state.nearby.single { it.text == "at the gate" }.tag)
    }

    @Test
    fun thePublicNoticeShowsUntilGotItAndNeverAgain() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha", store = store("asha"))), emptyList())
        val asha = mesh.phones[0]
        assertEquals(false, asha.state.nearbyNoticeSeen)
        assertEquals(false, mesh.restart(0).state.nearbyNoticeSeen)
        mesh.phones[0].messaging.nearbyNoticeSeen()
        assertEquals(true, mesh.phones[0].state.nearbyNoticeSeen)
        assertEquals(true, mesh.restart(0).state.nearbyNoticeSeen)
    }
}
