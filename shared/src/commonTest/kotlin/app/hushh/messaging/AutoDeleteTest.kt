package app.hushh.messaging

import app.hushh.identity.Fingerprint
import app.hushh.mesh.TestMesh
import app.hushh.mesh.TestPhone
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Auto-delete, between real cores driven by tick, with real stores. */
class AutoDeleteTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-auto-delete-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)
    private fun TestPhone.texts(with: TestPhone) = state.conversations[with.fingerprint]?.messages.orEmpty().map { it.text }

    private val minute = 60_000L
    private val hour = 60 * minute

    private fun mesh() = TestMesh(
        listOf(TestPhone("asha", store = store("asha")), TestPhone("relay"), TestPhone("bilal", store = store("bilal"))),
        listOf(0 to 1, 1 to 2),
    )

    @Test
    fun withOneHourChosenAMessageIsGoneFromTheScreenAndTheStoreAboutAnHourLater() = withSodium {
        val mesh = mesh()
        val (asha, _, bilal) = mesh.phones
        for (phone in listOf(asha, bilal)) phone.messaging.setAutoDelete(AutoDelete.Hour)
        asha.messaging.sendDirect(bilal.fingerprint, "gone in an hour")
        mesh.settle(15_000)
        assertEquals(listOf("gone in an hour"), bilal.texts(asha))

        mesh.settle(hour - 2 * minute)
        assertEquals(listOf("gone in an hour"), bilal.texts(asha))
        assertEquals(listOf("gone in an hour"), asha.texts(bilal))
        // Swept every 60 s, so gone within a minute after the hour.
        mesh.settle(3 * minute)
        assertTrue(bilal.texts(asha).isEmpty())
        assertTrue(asha.texts(bilal).isEmpty())
        assertTrue(mesh.restart(2).texts(asha).isEmpty(), "and from the store")
    }

    @Test
    fun anExpiredUnsentMessageIsNeverSentLater() = withSodium {
        val mesh = mesh()
        val (asha, _, bilal) = mesh.phones
        asha.messaging.setAutoDelete(AutoDelete.Hour)
        asha.messaging.sendDirect(bilal.fingerprint, "hi")
        mesh.settle(15_000)
        mesh.disconnect(1, 2)
        mesh.settle(61_000)
        asha.messaging.sendDirect(bilal.fingerprint, "too late")
        mesh.settle(hour)
        mesh.connect(1, 2)
        mesh.settle(60_000)
        assertEquals(listOf("hi"), bilal.texts(asha))
    }

    @Test
    fun shorteningThePeriodRemovesAlreadyOldMessagesAtTheNextSweep() = withSodium {
        val mesh = mesh()
        val (asha, _, bilal) = mesh.phones
        asha.messaging.sendDirect(bilal.fingerprint, "two hours old")
        mesh.settle(2 * hour)
        asha.messaging.sendDirect(bilal.fingerprint, "new")
        mesh.settle(15_000)
        assertEquals(listOf("two hours old", "new"), asha.texts(bilal), "kept for 24 h by default")

        asha.messaging.setAutoDelete(AutoDelete.Hour)
        mesh.settle(minute)
        assertEquals(listOf("new"), asha.texts(bilal))
    }

    @Test
    fun theSettingSurvivesARestart() = withSodium {
        val mesh = mesh()
        assertEquals(AutoDelete.Day, mesh.phones[0].state.autoDelete)
        mesh.phones[0].messaging.setAutoDelete(AutoDelete.Week)
        assertEquals(AutoDelete.Week, mesh.restart(0).state.autoDelete)
    }
}
