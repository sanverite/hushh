package app.neel.mesh

import app.neel.identity.Identity
import app.neel.identity.Fingerprint
import app.neel.identity.IdentityCore
import app.neel.identity.IdentityEvent
import app.neel.identity.Me
import app.neel.messaging.Chat
import app.neel.messaging.Messaging
import app.neel.store.SealedStore
import com.ionspin.kotlin.crypto.LibsodiumInitializer
import kotlinx.coroutines.test.runTest

fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

/** Runs [block] with libsodium initialised. */
fun withSodium(block: () -> Unit) = runTest {
    if (!LibsodiumInitializer.isInitialized()) LibsodiumInitializer.initialize()
    block()
}

/** The fixed Identity used by bitchat's golden bytes: noise seed 20..3f, signing seed 00..1f. */
fun goldenIdentity() = Identity.fromSeeds(
    noiseSeed = ByteArray(32) { (0x20 + it).toByte() },
    signingSeed = ByteArray(32) { it.toByte() },
)

/**
 * A real Mesh core, Identity module and Messaging module, wired as in the app, and everything the
 * core emitted. A [locked] phone's keystore can't be read yet, until [unlock]. With a [store], Identity
 * keeps what it stores there, as on a phone.
 */
class TestPhone(
    val nickname: String,
    val identity: Identity = Identity.generate(),
    locked: Boolean = false,
    val store: SealedStore? = null,
    /** Who Identity treats as blocked; by default whom Messaging blocks, as in the app. */
    blocked: ((Fingerprint) -> Boolean)? = null,
) {
    val self = LocalPeer(nickname, identity.noisePublicKey, identity.signingPublicKey)
    val identityEvents = mutableListOf<IdentityEvent>()
    val identityCore = IdentityCore(
        send = { to, type, payload -> core.sendToPeer(to, type, payload) },
        events = {
            identityEvents += it
            messaging.onIdentityEvent(it)
        },
        blocked = blocked ?: { messaging.isBlocked(it) },
    )
    val events = mutableListOf<MeshEvent>()
    val sent = mutableListOf<RadioCommand>()

    /** Where radio commands go besides [sent], e.g. into another phone's core. */
    var radio: (RadioCommand) -> Unit = {}

    /** Whether Messaging opens Noise messages, as in the app; off for Identity tests that open them themselves. */
    var opensNoise = true

    /** Whether each write is done as soon as it is sent, as a radio with room would; off to stall the Links. */
    var writesDone = true

    val core: MeshCore = MeshCore(
        identityCore::self,
        sign = identityCore::sign,
        verify = identityCore::verify,
        radio = {
            sent += it
            radio(it)
            if (it is RadioCommand.Write && writesDone) core.writeDone(it.linkId)
        },
        events = {
            events += it
            identityCore.onMeshEvent(it)
            if (opensNoise || it !is MeshEvent.PacketReceived || it.packet.type != Packet.TYPE_NOISE_ENCRYPTED) messaging.onMeshEvent(it)
        },
        pinnedSigningKey = identityCore::pinnedSigningKey,
    )

    /** The chats Messaging asked the "New message" notification for, in order. */
    val notified = mutableListOf<Chat>()

    /** How many times Messaging asked for the "New message" notification. */
    val newMessages get() = notified.size

    val messaging: Messaging = Messaging(core, identityCore, newMessage = { notified += it })

    init {
        if (!locked) unlock()
    }

    /** The keystore can be read now: the saved Identity reaches the Identity module, and Messaging loads. */
    fun unlock() {
        identityCore.unlock(Me(identity, nickname), store)
        messaging.unlock(store)
    }

    val state get() = messaging.state.value

    /** Time for both cores. */
    fun tick(now: Long) {
        core.tick(now)
        identityCore.tick(now)
        messaging.tick(now)
    }

    private val linksUp = mutableSetOf<String>()

    /** Reports [link] as up, once. */
    fun linkUp(link: String, incoming: Boolean = false) {
        if (linksUp.add(link)) core.linkConnected(link, incoming = incoming)
    }

    fun linkDown(link: String) {
        if (linksUp.remove(link)) core.linkDisconnected(link)
    }

    /** [bytes] arrive on [link]. Like a real adapter, reports the Link first if it hasn't yet: the other side connected in. */
    fun receive(link: String, bytes: ByteArray) {
        linkUp(link, incoming = true)
        core.bytesReceived(link, bytes)
    }

    fun post(text: String) = messaging.post(text)
}

fun Packet.signedBy(identity: Identity) = copy(signature = identity.sign(bytesForSigning()!!))

/** The bytes of a write. */
val RadioCommand.bytes: ByteArray
    get() = (this as RadioCommand.Write).bytes

/** Phones wired along [edges]; phone i reaches phone j on its Link "i-j", so no two phones share a Link ID. */
class TestMesh(phones: List<TestPhone>, private val edges: List<Pair<Int, Int>>) {
    constructor(size: Int, edges: List<Pair<Int, Int>>, locked: Set<Int> = emptySet()) :
        this(List(size) { TestPhone("phone-$it", locked = it in locked) }, edges)

    val phones = phones.toMutableList()

    private fun wire(i: Int) {
        phones[i].radio = { command ->
            if (command is RadioCommand.Write) {
                val j = command.linkId.substringAfter("-").toInt()
                phones[j].receive("$j-$i", command.bytes)
            }
        }
    }

    init {
        phones.indices.forEach(::wire)
        for ((a, b) in edges) connect(a, b)
        // Announces sent while wiring reached only the Links up so far. A tick sends a fresh one
        // (new timestamp, so a new packet ID) across the whole Mesh.
        settle()
    }

    var now = 0L
        private set

    /**
     * Brings up a Link between phones [a] and [b]. Which one connects out goes round the Mesh, so even
     * when all 12 phones link to each other each has at most 6 Links out and 6 in, as the caps require.
     */
    fun connect(a: Int, b: Int) {
        val n = phones.size
        val d = (b - a + n) % n
        val (from, to) = if (d < n - d || (d == n - d && a < b)) a to b else b to a
        phones[from].linkUp("$from-$to")
        phones[to].linkUp("$to-$from", incoming = true)
    }

    /** Takes down the Link between phones [a] and [b], as when they walk out of range. */
    fun disconnect(a: Int, b: Int) {
        phones[a].linkDown("$a-$b")
        phones[b].linkDown("$b-$a")
    }

    /** Rebuilds phone [i] as after an app restart: the same Identity and store, nothing in memory, the same Links. */
    fun restart(i: Int, locked: Boolean = false): TestPhone {
        val old = phones[i]
        phones[i] = TestPhone(old.nickname, old.identity, locked, store = old.store).also { it.opensNoise = old.opensNoise }
        wire(i)
        phones[i].tick(now)
        for ((a, b) in edges) if (a == i || b == i) connect(a, b)
        return phones[i]
    }

    /**
     * Ticks every phone in [step] ms steps for [millis], by default long enough for every scheduled
     * Relay. Hours-long waits take 1 s steps: in 10 ms ones they run past runTest's 60 s limit on CI.
     */
    fun settle(millis: Long = 1_000, step: Long = 10) {
        repeat((millis / step).toInt()) {
            now += step
            for (phone in phones) phone.tick(now)
        }
    }

    /** How many times [phone] sent the packet with [id], as origin or Relay. */
    fun sends(phone: TestPhone, id: ByteArray) =
        phone.sent.filterIsInstance<RadioCommand.Write>().count { Packet.decode(it.bytes)!!.id().contentEquals(id) }
}

/** One core with the named Links, its clock at 10 s. */
class PhoneOnLinks(links: List<String>) {
    private val phone = TestPhone("me")
    val core = phone.core
    val events get() = phone.events
    val peerId get() = phone.self.peerId
    var now = 10_000L
        private set

    init {
        tick(now)
        // At most 6 Links go out; the rest come in.
        links.forEachIndexed { i, link -> core.linkConnected(link, incoming = i >= 6) }
        phone.sent.clear()
    }

    fun tick(time: Long) {
        now = time
        phone.tick(time)
    }

    /**
     * [identity]'s announce, listing [neighbours], arrives on [link]. At full [ttl] it is unrelayed
     * and binds the Link to [identity].
     */
    fun announce(
        identity: Identity,
        link: String,
        neighbours: List<PeerId> = emptyList(),
        ttl: Int = Packet.TTL,
        hasCapabilities: Boolean = true,
    ) {
        val announcement = Announcement("peer", identity.noisePublicKey, identity.signingPublicKey, neighbours, hasCapabilities)
        val packet = Packet(Packet.TYPE_ANNOUNCE, identity.peerId.toBytes(), now, announcement.encode()!!, ttl = ttl)
        core.bytesReceived(link, packet.signedBy(identity).encode()!!)
        phone.sent.clear()
    }

    /** A packet of [type] from [from] to [to], signed, one hop from its sender. */
    fun directed(from: Identity, to: PeerId, type: Int, ttl: Int = Packet.TTL, payload: ByteArray = "sealed".encodeToByteArray()): Packet {
        val packet = Packet(type, from.peerId.toBytes(), now, payload, ttl = ttl, recipientId = to.toBytes())
        return packet.signedBy(from)
    }

    fun receive(packet: Packet, link: String) = core.bytesReceived(link, packet.encode()!!)

    /** Writes so far, then forgets them. */
    fun writes(): List<RadioCommand.Write> = phone.sent.filterIsInstance<RadioCommand.Write>().also { phone.sent.clear() }
}

/** For Identity tests that open Noise messages themselves, as Messaging does in the app. */
fun TestMesh.opensNoiseByHand() = also { mesh -> mesh.phones.forEach { it.opensNoise = false } }
