package app.hushh.mesh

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

/** A real Mesh core with its own Identity, the Nearby feed built from its events, and everything it emitted. */
class TestPhone(nickname: String, val identity: Identity = Identity.generate()) {
    val self = LocalPeer(nickname, identity.noisePublicKey, identity.signingPublicKey)
    val feed = NearbyFeed(self.peerId, nickname)
    val events = mutableListOf<MeshEvent>()
    val sent = mutableListOf<RadioCommand>()

    /** Where radio commands go besides [sent], e.g. into another phone's core. */
    var radio: (RadioCommand) -> Unit = {}

    val core = MeshCore(
        self,
        sign = identity::sign,
        verify = { signature, data, key -> Identity.verify(signature, data, key) },
        radio = { sent += it; radio(it) },
        events = { events += it; feed.onEvent(it) },
    )

    val state get() = feed.state.value

    fun post(text: String) = feed.post(core, text)
}

val RadioCommand.bytes: ByteArray
    get() = when (this) {
        is RadioCommand.Write -> bytes
        is RadioCommand.WriteAll -> bytes
    }

/** Phones wired along [edges]; phone i reaches phone j on its Link "i-j", so no two phones share a Link ID. */
class TestMesh(size: Int, edges: List<Pair<Int, Int>>) {
    val phones = List(size) { TestPhone("phone-$it") }
    private val neighbours = List(size) { i -> edges.mapNotNull { (a, b) -> if (a == i) b else if (b == i) a else null } }

    init {
        phones.forEachIndexed { i, phone ->
            phone.radio = { command ->
                val targets = when (command) {
                    is RadioCommand.Write -> listOf(command.linkId.substringAfter("-").toInt())
                    is RadioCommand.WriteAll -> neighbours[i]
                }
                for (j in targets) phones[j].core.bytesReceived("$j-$i", command.bytes)
            }
        }
        for ((a, b) in edges) {
            phones[a].core.linkConnected("$a-$b")
            phones[b].core.linkConnected("$b-$a")
        }
        // Announces sent while wiring reached only the Links up so far. A tick sends a fresh one
        // (new timestamp, so a new packet ID) across the whole Mesh.
        settle()
    }

    var now = 0L
        private set

    /** Ticks every phone in 10 ms steps for a second, long enough for every scheduled Relay. */
    fun settle() {
        repeat(100) {
            now += 10
            for (phone in phones) phone.core.tick(now)
        }
    }

    /** How many times [phone] sent the packet with [id], as origin or Relay. */
    fun sends(phone: TestPhone, id: ByteArray) = phone.sent.count { Packet.decode(it.bytes)!!.id().contentEquals(id) }
}
