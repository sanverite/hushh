#!/bin/sh
# Prints golden bytes from bitchat iOS's own encoder (public domain), for
# shared/src/commonTest/.../BitchatGoldenBytesTest.kt. Needs macOS with Xcode.
# Usage: tools/bitchat-golden/generate.sh [bitchat commit] [bitchat commit for Groups]
set -eu
COMMIT=${1:-04995f6}
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

git clone -q --filter=blob:none --no-checkout https://github.com/permissionlesstech/bitchat.git "$WORK/bitchat"
git -C "$WORK/bitchat" checkout -q "$COMMIT" -- localPackages/BitFoundation/Sources bitchat/Protocols/Packets.swift bitchat/Sync/PacketIdUtil.swift \
  bitchat/Sync/GCSFilter.swift bitchat/Sync/SyncTypeFlags.swift bitchat/Models/RequestSyncPacket.swift \
  bitchat/Services/BLE/BLEOutboundFragmentPlanner.swift bitchat/Services/VerificationService.swift bitchat/Models/NoisePayload.swift

# Private Groups with v2 (co-admin) signatures arrived after $COMMIT.
GROUPS_COMMIT=${2:-6ef4a26}
git -C "$WORK/bitchat" checkout -q "$GROUPS_COMMIT" -- bitchat/Services/Groups/GroupProtocol.swift \
  bitchat/Services/Groups/GroupCrypto.swift bitchat/Services/Groups/GroupModels.swift

SRC="$WORK/bitchat/localPackages/BitFoundation/Sources/BitFoundation"
mkdir "$WORK/build"
for f in BinaryProtocol BitchatPacket CompressionUtil MessagePadding MessageType Constants \
         PacketPayloadLimits FileTransferLimits PeerCapabilities BinaryEncodingUtils Data+Hex Data+SHA256 String+Ext; do
  grep -v "import BitLogger" "$SRC/$f.swift" | sed "s/^private import/import/" > "$WORK/build/$f.swift"
done
# Only AnnouncementPacket and PrivateMessagePacket from Packets.swift; the rest needs the whole app.
{ echo "import Foundation"
  awk '/^struct AnnouncementPacket/{p=1} /^\/\/\/ State that is authoritative/{p=0} p' \
    "$WORK/bitchat/bitchat/Protocols/Packets.swift"
  awk '/^struct PrivateMessagePacket/{p=1} p{print} p&&/^}/{exit}' \
    "$WORK/bitchat/bitchat/Protocols/Packets.swift"; } > "$WORK/build/AnnouncementPacket.swift"
grep -v "import struct BitFoundation" "$WORK/bitchat/bitchat/Sync/PacketIdUtil.swift" > "$WORK/build/PacketIdUtil.swift"
for f in bitchat/Sync/GCSFilter bitchat/Sync/SyncTypeFlags bitchat/Models/RequestSyncPacket bitchat/Services/BLE/BLEOutboundFragmentPlanner \
         bitchat/Services/VerificationService bitchat/Models/NoisePayload \
         bitchat/Services/Groups/GroupProtocol bitchat/Services/Groups/GroupCrypto bitchat/Services/Groups/GroupModels; do
  grep -v -e "import BitFoundation" -e "import BitLogger" -e "import BitSecp256k1" "$WORK/bitchat/$f.swift" > "$WORK/build/$(basename $f).swift"
done

xcrun swiftc -O -o "$WORK/gen" "$WORK"/build/*.swift "$HERE/Stub.swift" "$HERE/main.swift"
"$WORK/gen"
