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
