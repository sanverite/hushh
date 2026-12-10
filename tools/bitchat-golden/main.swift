// Driver for generate.sh: encodes fixed packets with bitchat's own Swift code and prints hex.
import Foundation
import CryptoKit

func hex(_ d: Data) -> String { d.map { String(format: "%02x", $0) }.joined() }
let signSeed = Data((0..<32).map { UInt8($0) })            // 00 01 .. 1f
let noiseSeed = Data((0..<32).map { UInt8(0x20 + $0) })    // 20 21 .. 3f
let signKey = try! Curve25519.Signing.PrivateKey(rawRepresentation: signSeed)
let noiseKey = try! Curve25519.KeyAgreement.PrivateKey(rawRepresentation: noiseSeed)
let noisePub = noiseKey.publicKey.rawRepresentation
let signPub = signKey.publicKey.rawRepresentation
let peerID = Data(SHA256.hash(data: noisePub)).prefix(8)
print("noisePub", hex(noisePub)); print("signPub", hex(signPub)); print("peerID", hex(peerID))

func emit(_ name: String, _ p: BitchatPacket, padding: Bool = false) {
  let signing = p.toBinaryDataForSigning()!
  var s = p; s.signature = try! signKey.signature(for: signing)
  print(name + ".signing", hex(signing)); print(name + ".signature", hex(s.signature!))
  print(name + ".wire", hex(s.toBinaryData(padding: padding)!))
  print(name + ".id", hex(PacketIdUtil.computeId(p)))
}
let ts: UInt64 = 1_763_700_000_000
let ann = AnnouncementPacket(nickname: "quiet-otter-42", noisePublicKey: noisePub, signingPublicKey: signPub,
                             directNeighbors: nil, capabilities: PeerCapabilities(rawValue: 0)).encode()!
print("announce.payload", hex(ann))
let neighbours = AnnouncementPacket(nickname: "quiet-otter-42", noisePublicKey: noisePub, signingPublicKey: signPub,
                                    directNeighbors: [Data([1,2,3,4,5,6,7,8]), Data([9,9,9,9,9,9,9,9])],
                                    capabilities: PeerCapabilities(rawValue: 0)).encode()!
print("neighbours.payload", hex(neighbours))
emit("announce", BitchatPacket(type: 0x01, senderID: peerID, recipientID: nil, timestamp: ts, payload: ann, signature: nil, ttl: 7))
emit("message", BitchatPacket(type: 0x02, senderID: peerID, recipientID: nil, timestamp: ts + 1, payload: Data("hello nearby 👋".utf8), signature: nil, ttl: 7))
let long = Data(String(repeating: "Nearby is public. ", count: 20).utf8)
emit("compressed", BitchatPacket(type: 0x02, senderID: peerID, recipientID: nil, timestamp: ts + 2, payload: long, signature: nil, ttl: 7))
emit("v2", BitchatPacket(type: 0x02, senderID: peerID, recipientID: Data([1,2,3,4,5,6,7,8]), timestamp: ts + 3, payload: Data("v2 hi".utf8), signature: nil, ttl: 3, version: 2, route: [Data([9,9,9,9,9,9,9,9])]))
emit("padded", BitchatPacket(type: 0x02, senderID: peerID, recipientID: nil, timestamp: ts + 4, payload: Data("pad me".utf8), signature: nil, ttl: 7), padding: true)

// Catch-up sync: bitchat's GCS filter over packet IDs (newest first) in a REQUEST_SYNC payload, built
// as GossipSyncManager.buildGcsPayload does (400 bytes, 1% false positives, at most 1,000 IDs).
func syncPayload(_ candidates: [(id: Data, timestamp: UInt64)]) -> Data {
  let types = SyncTypeFlags.publicMessages.union(.groupMessage)
  let sorted = candidates.sorted { $0.timestamp > $1.timestamp }
  let p = GCSFilter.deriveP(targetFpr: 0.01)
  let takeN = min(sorted.count, min(GCSFilter.estimateMaxElements(sizeBytes: 400, p: p), 1000))
  let params = GCSFilter.buildFilter(ids: sorted.prefix(takeN).map { $0.id }, maxBytes: 400, targetFpr: 0.01)
  let covered = params.includedCount
  let since: UInt64? = (covered < sorted.count && covered > 0) ? sorted[covered - 1].timestamp : nil
  return RequestSyncPacket(p: params.p, m: params.m, data: params.data, types: types, sinceTimestamp: since).encode()
}
let goldenIds = ["b57819ab9d65da1e297e711ed9d84749", "8ad438b35414effe43b3cee4140d110f", "a9b8462c707889e5b29161372b20570d",
                 "10fba58367d067b8baf1655e75ed7ab2", "1f4b8327e66b48c563c8f699786238be"]
print("sync.small", hex(syncPayload(goldenIds.enumerated().map { (Data(hexString: $0.element)!, ts + UInt64($0.offset)) })))
print("sync.big", hex(syncPayload((0..<400).map { i in (Data([UInt8(i >> 8), UInt8(i & 0xFF)] + [UInt8](repeating: 0xAB, count: 14)), ts - UInt64(i)) })))

// Fragments, split by bitchat's own BLEOutboundFragmentPlanner with a fixed fragment ID. The inner
// packets carry a fixed signature so every byte is reproducible.
func emitFragments(_ name: String, _ p: BitchatPacket, maxChunk: Int) {
  print(name + ".packet", hex(p.toBinaryData(padding: false)!))
  let request = BLEOutboundFragmentTransferRequest(packet: p, pad: false, maxChunk: maxChunk, directedPeer: nil)
  let plan = BLEOutboundFragmentPlanner.makePlan(for: request, defaultChunkSize: 469, bleMaxMTU: 512,
                                                 fragmentID: Data([1, 2, 3, 4, 5, 6, 7, 8]))!
  for (i, f) in plan.fragmentPackets.enumerated() { print(name + ".fragment\(i)", hex(f.toBinaryData(padding: false)!)) }
}
let fixedSignature = Data(repeating: 0x55, count: 64)
let varied = Data((0..<300).map { UInt8(($0 * 37) % 256) })
emitFragments("fragments", BitchatPacket(type: 0x02, senderID: peerID, recipientID: nil, timestamp: ts + 5, payload: varied,
                                         signature: fixedSignature, ttl: 7), maxChunk: 150)
emitFragments("fragmentsV2", BitchatPacket(type: 0x11, senderID: peerID, recipientID: Data([1,2,3,4,5,6,7,8]), timestamp: ts + 6,
                                           payload: varied, signature: fixedSignature, ttl: 6, version: 2,
                                           route: [Data([9,9,9,9,9,9,9,9])]), maxChunk: 200)

// QR verification, with bitchat's VerificationService. CryptoKit's Ed25519 signatures are randomised,
// so the test checks that bitchat's signatures verify, and compares every other byte.
final class KeysTransport: Transport {
  func noiseStaticPublicKeyData() -> Data { noisePub }
  func noiseSigningPublicKeyData() -> Data { signPub }
  func noiseSignData(_ data: Data) -> Data? { try? signKey.signature(for: data) }
  func noiseVerifySignature(_ signature: Data, for data: Data, publicKey: Data) -> Bool {
    (try? Curve25519.Signing.PublicKey(rawRepresentation: publicKey))?.isValidSignature(signature, for: data) ?? false
  }
}
let verification = VerificationService.shared
verification.configure(with: KeysTransport())
for (name, nick) in [("qr", "quiet-otter-42"), ("qrHindi", "राहुल & co?")] {
  let unsigned = VerificationService.VerificationQR(v: 1, noiseKeyHex: hex(noisePub), signKeyHex: hex(signPub), npub: nil,
                                                    nickname: nick, ts: 1_763_700_000, nonceB64: "AAECAwQFBgcICQoLDA0ODw", sigHex: "")
  let qr = VerificationService.VerificationQR(v: 1, noiseKeyHex: unsigned.noiseKeyHex, signKeyHex: unsigned.signKeyHex, npub: nil,
                                              nickname: nick, ts: unsigned.ts, nonceB64: unsigned.nonceB64,
                                              sigHex: hex(try! signKey.signature(for: unsigned.canonicalBytes())))
  print(name + ".canonical", hex(qr.canonicalBytes())); print(name + ".url", qr.toURLString())
}
let nonceA = Data((0..<16).map { UInt8(0xA0 + $0) })
print("verify.challenge", hex(verification.buildVerifyChallenge(noiseKeyHex: hex(noisePub), nonceA: nonceA)))
print("verify.response", hex(verification.buildVerifyResponse(noiseKeyHex: hex(noisePub), nonceA: nonceA)!))

// Private Groups, with bitchat's GroupProtocol.swift and GroupCrypto.swift. Rahul is a second member
// and co-admin; the key, group ID and message ID are fixed.
let rahulSign = try! Curve25519.Signing.PrivateKey(rawRepresentation: Data((0..<32).map { UInt8(0x40 + $0) }))
let rahulNoise = try! Curve25519.KeyAgreement.PrivateKey(rawRepresentation: Data((0..<32).map { UInt8(0x60 + $0) }))
let myFingerprint = hex(Data(SHA256.hash(data: noisePub)))
let rahulFingerprint = hex(Data(SHA256.hash(data: rahulNoise.publicKey.rawRepresentation)))
print("rahul.noisePub", hex(rahulNoise.publicKey.rawRepresentation)); print("rahul.signPub", hex(rahulSign.publicKey.rawRepresentation))
let members = [GroupMember(fingerprint: myFingerprint, signingKey: signPub, nickname: "quiet-otter-42"),
               GroupMember(fingerprint: rahulFingerprint, signingKey: rahulSign.publicKey.rawRepresentation, nickname: "राहुल")]
let groupID = Data((0..<16).map { UInt8(0x10 + $0) })
let groupKey = Data((0..<32).map { UInt8(0x80 + $0) })
print("group.roster", hex(GroupRosterCoding.encode(members)!))
let v1 = BitchatGroup(groupID: groupID, name: "Gate 3 crew", epoch: 1, members: members, creatorFingerprint: myFingerprint)
print("group.stateV1", hex(GroupStatePayload.makeSigned(group: v1, key: groupKey, sign: { try? signKey.signature(for: $0) })!.encode()!))
let v2 = BitchatGroup(groupID: groupID, name: "Gate 3 crew", epoch: 2, members: members, creatorFingerprint: myFingerprint,
                      adminFingerprints: [myFingerprint, rahulFingerprint])
print("group.stateV2", hex(GroupStatePayload.makeSigned(group: v2, key: groupKey, signerFingerprint: rahulFingerprint,
                                                        sign: { try? rahulSign.signature(for: $0) })!.encode()!))
print("group.message", hex(try! GroupCrypto.sealMessage(content: "meet at gate 3 🚪", messageID: "msg-1", senderNickname: "quiet-otter-42",
                                                         senderSigningKey: signPub, timestampMs: ts, groupID: groupID, epoch: 1, key: groupKey,
                                                         sign: { try? signKey.signature(for: $0) })))
print("group.keySync", hex(GroupKeySyncRequestPayload.makeSigned(groupID: groupID, currentEpoch: 1, observedEpoch: 2,
                                                                 requesterFingerprint: rahulFingerprint, timestampMs: ts,
                                                                 sign: { try? rahulSign.signature(for: $0) })!.encode()!))

// Direct Messages: bitchat's PrivateMessagePacket, inside a privateMessage (0x01) Noise payload.
// Receipts are the type byte (read 0x02, delivered 0x03) and the message ID.
print("dm.privateMessage", hex(PrivateMessagePacket(messageID: "6F1D2C3B-4A59-4E6F-8D7C-0B1A2F3E4D5C", content: "नमस्ते, by the tent 🙏").encode()!))
