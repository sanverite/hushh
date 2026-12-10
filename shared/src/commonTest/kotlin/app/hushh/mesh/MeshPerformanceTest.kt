package app.hushh.mesh

import app.hushh.identity.Identity
import com.ionspin.kotlin.crypto.LibsodiumInitializer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest

/** The heap in use after a collection, in bytes, or null where the platform has no such figure. */
expect fun heapUsedBytes(): Long?

/** Whether the code runs as fast as in the app, so the core's busy time counts. */
expect val timesLikeRelease: Boolean

/**
 * NFR-8: the real core takes at least 500 packets a second, 10× the 1,000-Peer burst, within 20 %
 * of one CPU core and under every memory cap. It runs on the host, the iOS simulator, and with
 * `./gradlew :shared:connectedAndroidDeviceTest` on a phone, where the result counts (#49).
 */
class MeshPerformanceTest {
    @Test
    fun theCoreTakes500PacketsASecondWithin20PercentOfOneCore() = runTest(timeout = 10.minutes) {
        if (!LibsodiumInitializer.isInitialized()) LibsodiumInitializer.initialize()
        val result = Run().go()
        println("MeshPerformanceTest: $result")
        assertTrue(result.arrivals / result.seconds >= 500, "under 500 packets/s: $result")
        if (timesLikeRelease) assertTrue(result.cpuShare <= 0.20, "over 20 % of one core: $result")
        result.heapGrowth?.let { assertTrue(it <= MAX_HEAP_GROWTH, "over the memory caps: $result") }
    }

    class Result(val arrivals: Int, val seconds: Int, val busy: Duration, val heapGrowth: Long?, val writes: Int, val delivered: Int) {
        val cpuShare get() = busy.inWholeMicroseconds / (seconds * 1_000_000.0)

        override fun toString() =
            "${arrivals / seconds} packets/s for $seconds s, core busy $busy (${(cpuShare * 1000).toInt() / 10.0} % of one core), " +
                "heap +${heapGrowth?.let { "${it / 1024} KiB" } ?: "n/a"}, $writes writes, $delivered delivered"
    }

    /**
     * 1,000 Peers around 12 neighbours, one on each Link. Each second, 500 packets arrive: every
     * new packet about three times, on different Links, as a dense Mesh passes it on. A third are
     * announces (each Peer every 20 s), the rest Nearby posts, Direct Messages for other Peers and
     * fragments of long posts. Every neighbour asks for a catch-up every 15 s with an empty filter,
     * the costliest answer. Time moves only through tick, every 100 ms, as the app does, and each
     * Link's radio sends at most 20 KB/s, so the send queues fill and drop as on a phone.
     */
    private class Run {
        val random = Random(49)
        val me = Identity.generate()
        val neighbours = List(12) { Identity.generate() }
        val far = List(1_000) { Identity.generate() }
        val links = List(6) { "out$it" } + List(6) { "in:$it" }
        var writes = 0
        var delivered = 0
        var now = 1_800_000_000_000L

        /** The time within this second, in milliseconds. */
        var clock = now

        /** When each Link's write in flight is done: the radio sends 20 KB/s on a Link, its best. */
        val doneAt = mutableMapOf<String, Long>()
        val core: MeshCore = MeshCore(
            LocalPeer("me", me.noisePublicKey, me.signingPublicKey).let { self -> { self } },
            sign = me::sign,
            verify = { signature, data, key -> Identity.verify(signature, data, key) },
            radio = {
                if (it is RadioCommand.Write) {
                    writes++
                    doneAt[it.linkId] = clock + it.bytes.size * 1_000L / (20 * 1024)
                }
            },
            events = { if (it is MeshEvent.PacketReceived) delivered++ },
        )

        fun go(): Result {
            val heapBefore = heapUsedBytes()
            core.tick(now)
            links.forEachIndexed { i, link -> core.linkConnected(link, incoming = link.startsWith("in:")) }
            var busy = Duration.ZERO
            var arrivals = 0
            for (second in 0 until SECONDS) {
                val packets = packetsFor(second)
                arrivals += packets.size
                val step = 1_000L / packets.size
                val start = TimeSource.Monotonic.markNow()
                for ((i, arrival) in packets.withIndex()) {
                    clock = now + i * step
                    if (i % (packets.size / 10) == 0) core.tick(clock)
                    for (link in doneAt.filterValues { it <= clock }.keys) {
                        doneAt.remove(link)
                        core.writeDone(link)
                    }
                    core.bytesReceived(arrival.first, arrival.second)
                }
                busy += start.elapsedNow()
                now += 1_000
            }
            val heapGrowth = heapUsedBytes()?.let { after -> heapBefore?.let { after - it } }
            return Result(arrivals, SECONDS, busy, heapGrowth, writes, delivered)
        }

        /** This second's arrivals, (Link, bytes), built before the clock starts. */
        fun packetsFor(second: Int): List<Pair<String, ByteArray>> {
            val new = mutableListOf<Pair<String, ByteArray>>()
            // Neighbours announce and ask on their own Link, straight from themselves.
            neighbours.forEachIndexed { i, n ->
                if (second % 20 == i) new += links[i] to announce(n, ttl = Packet.TTL).encode()!!
                if (second % 15 == i) {
                    val filter = SyncRequest.of(emptyList()).encode()
                    new += links[i] to Packet(Packet.TYPE_REQUEST_SYNC, n.peerId.toBytes(), now, filter, ttl = 0).signedBy(n).encode()!!
                }
            }
            val unique = mutableListOf<ByteArray>()
            // Each far Peer announces every 20 s: 50 a second.
            for (k in 0 until 50) unique += announce(far[second * 50 % far.size + k], ttl = relayedTtl()).encode()!!
            repeat(75) { unique += post(randomText(20, 200)).encode()!! }
            repeat(33) {
                val (from, to) = far.random(random) to far.random(random)
                unique += Packet(NOISE_ENCRYPTED, from.peerId.toBytes(), now, random.nextBytes(random.nextInt(100, 400)),
                    ttl = relayedTtl(), recipientId = to.peerId.toBytes()).signedBy(from).encode()!!
            }
            // Three long posts, about 2 KB each, in fragments.
            repeat(3) { unique += post(randomText(1_800, 2_200)).fragments(469).map { it.encode()!! } }
            for (bytes in unique) for (link in links.shuffled(random).take(3)) new += link to bytes
            return new.shuffled(random)
        }

        fun announce(identity: Identity, ttl: Int) =
            Packet(Packet.TYPE_ANNOUNCE, identity.peerId.toBytes(), now,
                Announcement(identity.peerId.hex.take(8), identity.noisePublicKey, identity.signingPublicKey).encode()!!, ttl = ttl)
                .signedBy(identity)

        fun post(text: String): Packet {
            val from = far.random(random)
            return Packet(Packet.TYPE_MESSAGE, from.peerId.toBytes(), now, text.encodeToByteArray(), ttl = relayedTtl()).signedBy(from)
        }

        fun relayedTtl() = random.nextInt(2, Packet.TTL)

        fun randomText(min: Int, max: Int) = CharArray(random.nextInt(min, max)) { 'a' + random.nextInt(26) }.concatToString()
    }

    companion object {
        /** Long enough to fill the packet ID cache and expire its oldest entries (5 min). */
        const val SECONDS = 330

        /**
         * The caps together, with room for the objects around them: catch-up 8 MiB, fragments
         * 1 MiB, 12 queues of 32 KiB, 32,000 packet IDs, and 1,000 Peers.
         */
        const val MAX_HEAP_GROWTH = 24L * 1024 * 1024

        /** bitchat's Noise-encrypted type, what Direct Messages travel as. */
        const val NOISE_ENCRYPTED = 0x11
    }
}
