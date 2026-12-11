package app.hushh

import app.hushh.identity.Identity
import app.hushh.identity.IdentityCore
import app.hushh.identity.IdentityEvent
import app.hushh.identity.Me
import app.hushh.identity.QrCheck
import app.hushh.identity.loadOrCreateMe
import app.hushh.identity.randomNickname
import app.hushh.identity.saveMe
import app.hushh.mesh.MeshCore
import app.hushh.mesh.RadioCommand
import app.hushh.messaging.Chat
import app.hushh.messaging.Messaging
import app.hushh.store.Opened
import app.hushh.store.SealedStore
import app.hushh.store.openStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlin.concurrent.Volatile

/** A platform's Bluetooth adapter, started for one core. */
interface Radio {
    /** Called by the core, on the core thread. */
    fun handle(command: RadioCommand)

    /** Drops every Link and stops advertising and scanning for good; later commands are ignored. For Panic Wipe. */
    fun close()
}

/**
 * Starts the platform's Bluetooth adapter for a core, on the core thread. The adapter calls the core
 * only on the core thread, and may report what the Nearby screen shows about the radio through Messaging.
 */
typealias StartRadio = (MeshCore, Messaging) -> Radio

/**
 * The core thread (ADR-0003, #70): the Mesh core, Identity and Messaging run together on one serial
 * [dispatcher], with no locks on their state. Everything that touches it runs there: the tick loop,
 * about every 100 ms; the radio adapter's callbacks; and the UI's actions, sent with [post]. The UI
 * observes Messaging's state flow and [me], and asks anything else with [ask]. Time comes only from
 * [clock], read once per tick.
 *
 * Storage is loaded in the background and the result comes back to the core thread as an event.
 * Writes stay on the core thread: each is one small file, replaced atomically.
 */
class Core(private val dispatcher: CoroutineDispatcher, private val clock: () -> Long) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Where storage is loaded and deleted, off the core thread. */
    private val io = Dispatchers.Default

    val identity: IdentityCore
    val mesh: MeshCore
    val messaging: Messaging
    private var radio: Radio? = null

    /** Where this phone's Identity was loaded from, once unlocked. */
    private var store: SealedStore? = null
    /** Loading the store, until it is done. */
    private var unlocking: Job? = null

    private val _me = MutableStateFlow<Me?>(null)

    /** This phone's Identity and Nickname; null while the keystore can't be read. */
    val me: StateFlow<Me?> = _me.asStateFlow()

    private val _verifyResult = MutableStateFlow<VerifyResult?>(null)

    /** The last scan on the Verify screen, until it is left. */
    val verifyResult: StateFlow<VerifyResult?> = _verifyResult.asStateFlow()

    /** Called on the core thread for each new Direct or Group message or Group invite, with its chat, for the notification and banner. */
    @Volatile
    var newMessage: (Chat) -> Unit = {}

    /** Called on the core thread when received messages were auto-deleted: the notification goes too. */
    @Volatile
    var messagesExpired: () -> Unit = {}

    init {
        var built: Messaging? = null
        identity = IdentityCore(
            send = { to, type, payload -> mesh.sendToPeer(to, type, payload) },
            events = ::onIdentityEvent,
            blocked = { built?.isBlocked(it) == true },
        )
        mesh = MeshCore(
            identity::self, identity::sign, identity::verify,
            radio = { radio?.handle(it) },
            events = {
                identity.onMeshEvent(it)
                // Messaging opens Noise messages; Identity handles verification and Group state inside.
                built?.onMeshEvent(it)
            },
            pinnedSigningKey = identity::pinnedSigningKey,
        )
        messaging = Messaging(mesh, identity, newMessage = { newMessage(it) }, messagesExpired = { messagesExpired() })
        built = messaging
    }

    /** Starts the tick loop. */
    fun start() = post {
        scope.launch {
            while (isActive) {
                val now = clock()
                mesh.tick(now)
                identity.tick(now)
                messaging.tick(now)
                delay(TICK_EVERY)
            }
        }
    }

    /**
     * Starts the radio adapter, once: after first launch, which asks for Bluetooth (on iOS, starting
     * the radio is what asks). Until [unlock], the Mesh relays other Peers' packets but sends nothing
     * of its own.
     */
    fun startRadio(startRadio: StartRadio) = post {
        if (radio == null) radio = startRadio(mesh, messaging)
    }

    /**
     * Unlocks the Identity once the keystore can be read: this phone's Identity, Nickname and stored
     * records are loaded on [io], creating them on first launch, and reach the core as one event.
     * Without storage, a fresh Identity per process.
     */
    fun unlock(storage: Storage?) = post {
        if (unlocking != null) return@post
        unlocking = scope.launch {
            val (opened, loaded) = withContext(io) { openAndLoad(storage) }
            store = opened
            identity.unlock(loaded, opened)
            messaging.unlock(opened)
            _me.value = loaded
        }
    }

    /** Runs a UI action on the core thread. */
    fun post(action: Core.() -> Unit) {
        scope.launch { action() }
    }

    /** Asks the core something on the core thread, for a screen. */
    suspend fun <T> ask(question: Core.() -> T): T = withContext(dispatcher) { question() }

    fun scanned(text: String) {
        _verifyResult.value = when (identity.startVerification(text)) {
            QrCheck.Valid -> VerifyResult.Checking
            QrCheck.ClockWrong -> VerifyResult.ClockWrong
            QrCheck.Invalid -> VerifyResult.NoMatch
        }
        // A code with changed keys clears Verified.
        messaging.refreshPeople()
    }

    fun clearVerifyResult() {
        _verifyResult.value = null
    }

    /** Saves a new Nickname; the next announce carries it. */
    fun saveNickname(nickname: String) {
        val me = _me.value ?: return
        val saved = Me(me.identity, nickname)
        store?.let { saveMe(it, saved) }
        identity.rename(nickname)
        _me.value = saved
    }

    private fun onIdentityEvent(event: IdentityEvent) {
        val checking = _verifyResult.value == VerifyResult.Checking
        when (event) {
            is IdentityEvent.Verified -> {
                if (checking) _verifyResult.value = VerifyResult.Verified(identity.lookup(event.fingerprint)?.nickname.orEmpty())
            }
            is IdentityEvent.VerificationFailed -> if (checking) _verifyResult.value = VerifyResult.NoMatch
            else -> {}
        }
        messaging.onIdentityEvent(event)
    }

    /**
     * Panic Wipe (FR-10, ADR-0006). On the core thread: stops the radio and the tick loop, zeroes the
     * keys in memory and deletes every keystore item, which leaves every file unreadable. Then
     * [onKeysErased], on the caller's thread, for the UI; then the files are deleted on [io], even if
     * the caller is cancelled. The caller starts no new Core until this returns, so no new Identity
     * is made until the files are gone.
     */
    suspend fun panicWipe(storage: Storage?, onKeysErased: () -> Unit) {
        withContext(dispatcher) {
            // A first launch creating its key now finishes before the wipe, so nothing is written after it.
            unlocking?.cancelAndJoin()
            radio?.close()
            _me.value?.identity?.erase()
            store?.erase()
            storage?.keystore?.deleteAll()
            scope.cancel()
        }
        onKeysErased()
        if (storage != null) withContext(NonCancellable + io) { SealedStore.deleteAll(Path(storage.dirPath)) }
    }

    private companion object {
        const val TICK_EVERY = 100L
    }
}

/** Waits while the keystore is locked: an Identity is never created until the key can be read. */
private suspend fun openAndLoad(storage: Storage?): Pair<SealedStore?, Me> {
    if (storage == null) return null to Me(Identity.generate(), randomNickname())
    while (true) {
        when (val opened = openStore(storage.keystore, Path(storage.dirPath))) {
            is Opened.Ready -> return opened.store to loadOrCreateMe(opened.store)
            Opened.Locked -> delay(1_000)
        }
    }
}
