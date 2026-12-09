package app.hushh.mesh

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Who is reachable, and when announces go out, driven only by `tick`. */
class PeerTableTest {
    /** Two cores linked at time 0: each hears the announce the other sends when its Link comes up. */
    private fun twoCoresAtTimeZero(): Pair<TestPhone, TestPhone> {
        val a = TestPhone("asha")
        val b = TestPhone("rahul")
        a.radio = { b.receive("link-a", it.bytes) }
        b.radio = { a.receive("link-b", it.bytes) }
        a.core.tick(0)
        b.core.tick(0)
        // a's Link comes up; its announce brings up b's end, whose own announce reaches a.
        a.linkUp("link-b")
        return a to b
    }

    @Test
    fun twoCoresSeeEachOtherAfterOneAnnounceEach() = withSodium {
        val (a, b) = twoCoresAtTimeZero()
        assertEquals(listOf("rahul"), a.state.peers.map { it.nickname })
        assertEquals(listOf("asha"), b.state.peers.map { it.nickname })
    }

    @Test
    fun aPeerSilentFor60SecondsIsGone() = withSodium {
        val (a, b) = twoCoresAtTimeZero()
        // Only a's clock moves, so b never announces again.
        a.core.tick(60_000)
        assertEquals(1, a.state.peerCount)
        a.core.tick(60_001)
        assertEquals(0, a.state.peerCount)
        assertEquals(MeshEvent.PeerGone(b.self.peerId), a.events.filterIsInstance<MeshEvent.PeerGone>().single())
    }

    @Test
    fun withNoLinkNoOneIsReachableUntilALinkReturns() = withSodium {
        val (a, _) = twoCoresAtTimeZero()
        a.core.linkDisconnected("link-b")
        assertEquals(0, a.state.peerCount)
        // Heard 10 s ago: reachable again as soon as this phone has a Link.
        a.core.tick(10_000)
        a.core.linkConnected("link-c")
        assertEquals(1, a.state.peerCount)
    }

    @Test
    fun announceIntervalsFollowTheLinkCount() = withSodium {
        val phone = TestPhone("asha")
        // With no Link the 4 s announce goes nowhere, so it can't be seen here.
        phone.core.linkConnected("l1")
        assertGaps(phone, from = 40_000, until = 200_000, min = 11_000, max = 19_000)

        for (i in 2..6) phone.core.linkConnected("l$i")
        assertGaps(phone, from = 200_000, until = 500_000, min = 22_000, max = 38_000)
    }

    /** Ticks every 100 ms over [from, until) and checks the gaps between periodic announces. */
    private fun assertGaps(phone: TestPhone, from: Long, until: Long, min: Long, max: Long) {
        phone.sent.clear()
        for (t in from until until step 100) phone.core.tick(t)
        // One announce goes on every Link, so each shows up once per Link.
        val times = phone.sent.filterIsInstance<RadioCommand.Write>()
            .map { Packet.decode(it.bytes)!! }
            .filter { it.type == Packet.TYPE_ANNOUNCE }
            .map { it.timestamp }
            .distinct()
        val gaps = times.zipWithNext { x, y -> y - x }
        assertTrue(gaps.size >= 3, "too few announces: $times")
        // Ticks are 100 ms apart, so a gap can overshoot its interval by up to one tick.
        assertTrue(gaps.drop(1).all { it in min..max + 100 }, "gaps $gaps not in $min..$max")
    }
}
