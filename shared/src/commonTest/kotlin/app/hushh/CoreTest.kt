package app.hushh

import app.hushh.identity.Fingerprint
import app.hushh.store.KeyInMemory
import app.hushh.store.KeyResult
import app.hushh.store.SealedStore
import com.ionspin.kotlin.crypto.LibsodiumInitializer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The core thread (#70): a real Core on a test dispatcher, whose clock is the test's virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class CoreTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-core-test-${Random.nextLong().toULong()}")
    private val keystore = KeyInMemory()
    private val storage = Storage(keystore, dir.toString())

    private fun TestScope.core() = Core(StandardTestDispatcher(testScheduler), clock = { START + testScheduler.currentTime })

    private fun test(block: suspend TestScope.() -> Unit) = runTest {
        if (!LibsodiumInitializer.isInitialized()) LibsodiumInitializer.initialize()
        try {
            block()
        } finally {
            if (SystemFileSystem.exists(dir)) SealedStore.deleteAll(dir)
        }
    }

    @Test
    fun theIdentityIsLoadedFromTheStoreAndReachesTheCore() = test {
        val first = core()
        first.unlock(storage)
        val me = first.me.filterNotNull().first()
        assertEquals(me, first.ask { identity.me })

        // As after a restart: the same Identity, from the same store.
        val again = core()
        again.unlock(storage)
        assertEquals(
            Fingerprint.of(me.identity.noisePublicKey),
            Fingerprint.of(again.me.filterNotNull().first().identity.noisePublicKey),
        )
    }

    @Test
    fun aNewNicknameIsAnnouncedAndSurvivesARestart() = test {
        val core = core()
        core.unlock(storage)
        core.me.filterNotNull().first()
        core.post { saveNickname("river-otter") }
        runCurrent()
        assertEquals("river-otter", core.me.value?.nickname)
        assertEquals("river-otter", core.ask { identity.self?.nickname })

        val again = core()
        again.unlock(storage)
        assertEquals("river-otter", again.me.filterNotNull().first().nickname)
    }

    @Test
    fun tickDrivesTiming() = test {
        val core = core()
        core.start()
        try {
            core.unlock(null)
            core.me.filterNotNull().first()
            core.post { messaging.post("hi") }
            runCurrent()
            assertEquals(listOf("hi"), core.messaging.state.value.nearby.map { it.text })

            // Nearby keeps posts for 6 hours: only the ticks tell Messaging the time has passed.
            advanceTimeBy(6 * HOUR + 60_000)
            runCurrent()
            assertEquals(emptyList(), core.messaging.state.value.nearby)
        } finally {
            // Panic Wipe is what stops a Core's tick loop; else the test would run it forever.
            core.panicWipe(null) {}
        }
    }

    @Test
    fun panicWipeErasesTheKeysThenTheFiles() = test {
        val core = core()
        core.start()
        core.unlock(storage)
        core.me.filterNotNull().first()
        assertTrue(SystemFileSystem.list(dir).isNotEmpty())

        var keysErased = false
        core.panicWipe(storage) {
            // The key is gone before the UI is told; the files go after.
            keysErased = keystore.load() !is KeyResult.Present
        }
        assertTrue(keysErased)
        assertEquals(emptyList(), SystemFileSystem.list(dir).toList())
    }

    @Test
    fun aNewCoreStartsAfterAPanicWipe() = test {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = Core(dispatcher, clock = { START + testScheduler.currentTime })
        first.start()
        first.unlock(storage)
        val before = first.me.filterNotNull().first()
        first.panicWipe(storage) {}

        val second = Core(dispatcher, clock = { START + testScheduler.currentTime })
        second.start()
        try {
            second.unlock(storage)
            val after = second.me.filterNotNull().first()
            assertTrue(Fingerprint.of(after.identity.noisePublicKey) != Fingerprint.of(before.identity.noisePublicKey))
        } finally {
            second.panicWipe(null) {}
        }
    }

    private companion object {
        const val START = 1_765_000_000_000L
        const val HOUR = 3_600_000L
    }
}
