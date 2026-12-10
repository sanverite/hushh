import Foundation
// Stands in for bitchat's BitLogger, which the copied encoder files reference.
enum SecureLogger { enum Category { case security, session }
  static func debug(_ s: @autoclosure () -> String, category: Category = .session) {} }
// The parts of bitchat's app types that BLEOutboundFragmentPlanner reads.
struct PeerID { let id: String }
struct BLEOutboundFragmentTransferRequest { let packet: BitchatPacket; let pad: Bool; let maxChunk: Int?; let directedPeer: PeerID? }
enum TransportConfig { static let bleFragmentSpacingMs = 30; static let bleFragmentSpacingDirectedMs = 25
  static let verificationQRMaxAgeSeconds: Double = 5 * 60 }
// The parts of bitchat's Transport and NoisePayloadType that VerificationService uses.
protocol Transport: AnyObject {
  func noiseStaticPublicKeyData() -> Data
  func noiseSigningPublicKeyData() -> Data
  func noiseSignData(_ data: Data) -> Data?
  func noiseVerifySignature(_ signature: Data, for data: Data, publicKey: Data) -> Bool
}
enum NoisePayloadType: UInt8 { case verifyChallenge = 0x10, verifyResponse = 0x11
  static func decoded(rawValue: UInt8) -> NoisePayloadType? { Self(rawValue: rawValue) } }
