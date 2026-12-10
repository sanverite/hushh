package app.hushh.store

import app.hushh.identity.Me
import app.hushh.identity.loadOrCreateMe
import app.hushh.identity.saveMe
import app.hushh.mesh.withSodium
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SealedStoreTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-store-test-${Random.nextLong().toULong()}")
    private val key = Random.nextBytes(32)

    private fun files() = if (SystemFileSystem.exists(dir)) SystemFileSystem.list(dir).map { it.name }.sorted() else emptyList()
    private fun read(name: String) = SystemFileSystem.source(Path(dir, name)).buffered().use { it.readByteArray() }
    private fun write(name: String, bytes: ByteArray) = SystemFileSystem.sink(Path(dir, name)).buffered().use { it.write(bytes) }

    @Test
    fun recordsSurviveANewStoreOnTheSameFolder() = withSodium {
        SealedStore(dir, key).put("settings", "auto-delete 24 h".encodeToByteArray())
        val loaded = SealedStore(dir, key).loadAll()
        assertEquals("auto-delete 24 h", loaded.getValue("settings").decodeToString())
    }

    @Test
    fun putReplacesTheWholeRecord() = withSodium {
        val store = SealedStore(dir, key)
        store.put("settings", "first".encodeToByteArray())
        store.put("settings", "second".encodeToByteArray())
        assertEquals(listOf("settings"), files())
        assertEquals("second", store.loadAll().getValue("settings").decodeToString())
    }

    @Test
    fun filesHoldNoReadableTextAndNamesRevealNoIds() = withSodium {
        val store = SealedStore(dir, key)
        val fingerprint = "3f9a12c0".encodeToByteArray()
        val name = store.recordName("chat", fingerprint)
        store.put(name, "Water at the east gate, from rahul".encodeToByteArray())
        val bytes = read(name)
        assertFalse(bytes.decodeToString(throwOnInvalidSequence = false).contains("rahul"))
        assertFalse(name.contains("3f9a12c0"))
        assertTrue(name.startsWith("chat-"))
        assertEquals(name, store.recordName("chat", fingerprint))
        assertNotEquals(name, SealedStore(dir, Random.nextBytes(32)).recordName("chat", fingerprint))
    }

    @Test
    fun aSwappedFileIsRefusedAndTheRestLoad() = withSodium {
        val store = SealedStore(dir, key)
        store.put("identity", "me".encodeToByteArray())
        store.put("settings", "24 h".encodeToByteArray())
        // Someone copies the sealed settings over the identity file: it was sealed for another name.
        write("identity", read("settings"))
        val loaded = SealedStore(dir, key).loadAll()
        assertNull(loaded["identity"])
        assertEquals("24 h", loaded.getValue("settings").decodeToString())
        assertEquals(listOf("settings"), files())
    }

    @Test
    fun truncatedOrCorruptedFilesAreRefused() = withSodium {
        val store = SealedStore(dir, key)
        store.put("a", "alpha".encodeToByteArray())
        store.put("b", "bravo".encodeToByteArray())
        store.put("c", "charlie".encodeToByteArray())
        write("a", read("a").copyOf(10))
        write("b", read("b").also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        assertEquals(setOf("c"), SealedStore(dir, key).loadAll().keys)
    }

    @Test
    fun aWriteInterruptedBeforeTheRenameLeavesThePreviousVersion() = withSodium {
        val store = SealedStore(dir, key)
        store.put("settings", "old".encodeToByteArray())
        // A crash mid-write leaves only a half-written temporary file next to the record.
        write("settings.tmp", "half a fi".encodeToByteArray())
        assertEquals("old", SealedStore(dir, key).loadAll().getValue("settings").decodeToString())
        assertEquals(listOf("settings"), files())
    }

    @Test
    fun anotherKeyOpensNothing() = withSodium {
        SealedStore(dir, key).put("identity", "me".encodeToByteArray())
        assertTrue(SealedStore(dir, Random.nextBytes(32)).loadAll().isEmpty())
    }

    @Test
    fun theIdentityAndNicknameSurviveARestart() = withSodium {
        val keystore = KeyInMemory()
        val first = loadOrCreateMe(ready(openStore(keystore, dir)))
        saveMe(ready(openStore(keystore, dir)), Me(first.identity, "quiet-otter-42"))

        val again = loadOrCreateMe(ready(openStore(keystore, dir)))
        assertEquals("quiet-otter-42", again.nickname)
        assertEquals(first.identity.peerId, again.identity.peerId)
        assertContentEquals(first.identity.signingPublicKey, again.identity.signingPublicKey)
    }

    @Test
    fun aLockedKeystoreNeverCreatesAnything() = withSodium {
        val keystore = KeyInMemory()
        loadOrCreateMe(ready(openStore(keystore, dir)))
        val before = files()
        keystore.unavailable = true
        assertIs<Opened.Locked>(openStore(keystore, dir))
        assertEquals(before, files())
        keystore.unavailable = false
        assertIs<Opened.Ready>(openStore(keystore, dir))
    }

    @Test
    fun filesWithoutAKeyAreDeletedBeforeANewIdentityIsMade() = withSodium {
        val keystore = KeyInMemory()
        val old = loadOrCreateMe(ready(openStore(keystore, dir)))
        keystore.deleteAll()

        val fresh = loadOrCreateMe(ready(openStore(keystore, dir)))
        assertNotEquals(old.identity.peerId, fresh.identity.peerId)
        assertEquals(listOf("identity"), files())
    }

    @Test
    fun aKeyLeftWithoutFilesIsReplacedAsOnAFreshInstall() = withSodium {
        val keystore = KeyInMemory()
        val old = loadOrCreateMe(ready(openStore(keystore, dir)))
        val oldKey = (keystore.load() as KeyResult.Present).key
        val deletes = keystore.deletes
        // iOS deletes the app's files on uninstall but keeps its Keychain items.
        SealedStore.deleteAll(dir)

        val fresh = loadOrCreateMe(ready(openStore(keystore, dir)))
        assertNotEquals(old.identity.peerId, fresh.identity.peerId)
        assertEquals(deletes + 1, keystore.deletes)
        assertFalse(oldKey.contentEquals((keystore.load() as KeyResult.Present).key))
    }

    @Test
    fun afterAPanicWipeNothingWrittenBeforeCanBeFound() = withSodium {
        val keystore = KeyInMemory()
        val store = ready(openStore(keystore, dir))
        val me = loadOrCreateMe(store)
        saveMe(store, Me(me.identity, "rahul-at-the-gate"))
        store.put(store.recordName("chat", "3f9a12c0".encodeToByteArray()), "Water at the east gate".encodeToByteArray())
        val secrets = listOf(
            (keystore.load() as KeyResult.Present).key.copyOf(), me.identity.noisePrivateKey(), me.identity.signingSecretKey(),
            "rahul-at-the-gate".encodeToByteArray(), "Water at the east gate".encodeToByteArray(),
        )

        // Panic Wipe as the app runs it: keys in memory and in the keystore first, the files last.
        me.identity.erase()
        store.erase()
        keystore.deleteAll()
        assertEquals(KeyResult.Absent, keystore.load())
        assertTrue(me.identity.noisePrivateKey().all { it == 0.toByte() } && me.identity.signingSecretKey().all { it == 0.toByte() })
        for (name in files()) for (secret in secrets) assertFalse(read(name).contains(secret), "$name holds a secret")
        SealedStore.deleteAll(dir)
        assertEquals(emptyList(), files())
    }

    @Test
    fun aCorruptIdentityRecordCountsAsMissing() = withSodium {
        val keystore = KeyInMemory()
        val store = ready(openStore(keystore, dir))
        store.put("identity", "{not json".encodeToByteArray())
        val me = loadOrCreateMe(store)
        assertEquals(me.identity.peerId, loadOrCreateMe(ready(openStore(keystore, dir))).identity.peerId)
    }

    private fun ready(opened: Opened) = assertIs<Opened.Ready>(opened).store

    private fun ByteArray.contains(part: ByteArray) = (0..size - part.size).any { at -> part.indices.all { this[at + it] == part[it] } }
}

/** The data key held in memory, standing in for the platform keystore in host tests. */
internal class KeyInMemory : Keystore {
    private var key: ByteArray? = null
    var unavailable = false

    override fun load(): KeyResult = when {
        unavailable -> KeyResult.Unavailable
        else -> key?.let { KeyResult.Present(it) } ?: KeyResult.Absent
    }

    override fun create() = Random.nextBytes(32).also { key = it }

    var deletes = 0

    override fun deleteAll() {
        key = null
        deletes++
    }
}
