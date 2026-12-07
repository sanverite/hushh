// Stands in for bitchat's BitLogger, which the copied encoder files reference.
enum SecureLogger { enum Category { case security, session }
  static func debug(_ s: @autoclosure () -> String, category: Category = .session) {} }
// The parts of bitchat's app types that BLEOutboundFragmentPlanner reads.
struct PeerID { let id: String }
struct BLEOutboundFragmentTransferRequest { let packet: BitchatPacket; let pad: Bool; let maxChunk: Int?; let directedPeer: PeerID? }
enum TransportConfig { static let bleFragmentSpacingMs = 30; static let bleFragmentSpacingDirectedMs = 25 }
