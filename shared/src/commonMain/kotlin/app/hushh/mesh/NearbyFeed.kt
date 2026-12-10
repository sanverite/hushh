package app.hushh.mesh

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Builds what the Nearby and People screens show from the Mesh core's events.
 * A stand-in until Messaging takes Nearby over (#62). Memory only.
 */
class NearbyFeed {
    private val _state = MutableStateFlow(MeshState())
    val state: StateFlow<MeshState> = _state.asStateFlow()

    /** Every Nickname heard, so a post still shows its sender after the Peer is gone. */
    private val nicknames = mutableMapOf<PeerId, String>()

    fun onEvent(event: MeshEvent) {
        when (event) {
            is MeshEvent.PeerReachable -> {
                nicknames[event.peer.id] = event.peer.nickname
                _state.update { state ->
                    state.copy(peers = (state.peers.filter { it.id != event.peer.id } + event.peer).sortedBy { it.nickname })
                }
            }
            is MeshEvent.PeerGone -> _state.update { state -> state.copy(peers = state.peers.filter { it.id != event.peerId }) }
            is MeshEvent.PeerCount -> _state.update { it.copy(peerCount = event.count) }
            is MeshEvent.Radio -> _state.update { it.copy(radioOn = event.on) }
            is MeshEvent.PacketReceived -> receive(event.packet)
            is MeshEvent.PeerAnnounced -> {}
        }
    }

    /** Whether other phones can find this one; the radio adapter knows, from whether it can advertise. */
    fun discoverable(can: Boolean) {
        _state.update { it.copy(discoverable = can) }
    }

    /** iPhones relay less in the background, so Nearby asks to keep the app open. Set by the iOS adapter. */
    fun keepOpenHint(show: Boolean) {
        _state.update { it.copy(keepOpenHint = show) }
    }

    /** Posts [text] to Nearby through [core] as [nickname], shows it in our own feed and returns it; null if not sent. */
    fun post(core: MeshCore, nickname: String, text: String): Packet? {
        if (text.isBlank() || text.length > MAX_MESSAGE_LENGTH) return null
        val packet = core.sendBroadcast(Packet.TYPE_MESSAGE, text.encodeToByteArray()) ?: return null
        add(NearbyMessage(PeerId(packet.senderId), nickname, text, packet.timestamp, isMine = true))
        return packet
    }

    private fun receive(packet: Packet) {
        if (packet.type != Packet.TYPE_MESSAGE) return
        val sender = PeerId(packet.senderId)
        val nickname = nicknames[sender] ?: return
        val text = packet.payload.decodeUtf8OrNull() ?: return
        add(NearbyMessage(sender, nickname, text, packet.timestamp, isMine = false))
    }

    /** Nearby is held in memory only and capped, so a busy crowd can't grow it without bound. */
    private fun add(message: NearbyMessage) {
        _state.update { it.copy(nearby = (it.nearby + message).takeLast(MAX_NEARBY_MESSAGES)) }
    }

    companion object {
        /** Longest message, in characters, as in bitchat. */
        const val MAX_MESSAGE_LENGTH = 60_000

        private const val MAX_NEARBY_MESSAGES = 500
    }
}

/** What the UI shows. */
data class MeshState(
    val nearby: List<NearbyMessage> = emptyList(),
    val peers: List<Peer> = emptyList(),
    val peerCount: Int = 0,
    /** Bluetooth on and allowed. */
    val radioOn: Boolean = true,
    /** Other phones can find this one. When not, it still connects out to them. */
    val discoverable: Boolean = true,
    /** Show "Keep hushh open in crowds" (iPhone only). */
    val keepOpenHint: Boolean = false,
)

data class NearbyMessage(
    val sender: PeerId,
    val nickname: String,
    val text: String,
    val timestamp: Long,
    val isMine: Boolean,
)
