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

/** First launch (#72), the language (#74) and background relaying (#75), as stored in the settings. */
class FirstLaunchTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-first-launch-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    @Test
    fun startIsRememberedAcrossARestart() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha", store = store("asha"))), emptyList())
        assertEquals(false, mesh.phones[0].state.started)
        assertEquals(false, mesh.restart(0).state.started)
        mesh.phones[0].messaging.start()
        assertEquals(true, mesh.phones[0].state.started)
        assertEquals(true, mesh.restart(0).state.started)
    }

    @Test
    fun theLanguageChoiceSurvivesARestart() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha", store = store("asha"))), emptyList())
        assertEquals(Language.System, mesh.phones[0].state.language)
        mesh.phones[0].messaging.setLanguage(Language.Hindi)
        assertEquals(Language.Hindi, mesh.phones[0].state.language)
        assertEquals(Language.Hindi, mesh.restart(0).state.language)
    }

    @Test
    fun backgroundRelayingIsOnUntilTurnedOffAndStaysOff() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha", store = store("asha"))), emptyList())
        assertEquals(true, mesh.phones[0].state.backgroundRelay)
        mesh.phones[0].messaging.setBackgroundRelay(false)
        assertEquals(false, mesh.phones[0].state.backgroundRelay)
        assertEquals(false, mesh.restart(0).state.backgroundRelay)
    }

    @Test
    fun theAppIsDarkUntilChangedAndTheChoiceSurvivesARestart() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha", store = store("asha"))), emptyList())
        assertEquals(Appearance.Dark, mesh.phones[0].state.appearance)
        mesh.phones[0].messaging.setAppearance(Appearance.System)
        assertEquals(Appearance.System, mesh.restart(0).state.appearance)
    }

    @Test
    fun aNewNicknameReachesOthersInTheNextAnnounce() = withSodium {
        val mesh = TestMesh(listOf(TestPhone("asha"), TestPhone("bilal")), listOf(0 to 1))
        val (asha, bilal) = mesh.phones
        mesh.settle()
        val fingerprint = Fingerprint.of(asha.identity.noisePublicKey)
        assertEquals("asha", bilal.identityCore.lookup(fingerprint)?.nickname)

        asha.identityCore.rename("river-otter")
        mesh.settle(31_000)
        assertEquals("river-otter", bilal.identityCore.lookup(fingerprint)?.nickname)
    }
}
