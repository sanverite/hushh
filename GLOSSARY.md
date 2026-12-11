# Neel

An open-source chat app for phones that works with no internet, passing end-to-end encrypted messages between nearby phones over a Bluetooth mesh. Built first for internet shutdowns, protests and crowds.

The words below are the ones to use in code, issues and UI text. Each entry gives the meaning, then the words to avoid, so everyone says the same thing.

## Network

**Peer**:
Another phone running a compatible app that is currently reachable through the Mesh, directly or via other Peers.
_Avoid_: Node, device, user, contact

**Mesh**:
The ad-hoc network formed by Peers relaying each other's messages over Bluetooth, with no internet or central server.
_Avoid_: Network, swarm

## People

**Identity**:
The cryptographic self a phone generates on first launch; the only thing that makes one Peer recognisable to another. No phone number, email or account is ever attached.
_Avoid_: Account, profile, user ID

**Nickname**:
The human-readable name shown alongside an Identity. Not unique and not verified.
_Avoid_: Username, handle, display name

**Favourite**:
An Identity you have starred so People keeps showing it, under Away, while it is out of range.
_Avoid_: Contact, friend, buddy

## Conversations

**Nearby**:
The one open room that every Peer in the Mesh can read and post to. Its messages are not private.
_Avoid_: Public chat, broadcast, mesh chat, global chat

**Direct Message**:
An end-to-end encrypted conversation between exactly two Identities.
_Avoid_: DM, private chat, PM

**Group**:
A private, end-to-end encrypted conversation among a fixed set of three or more Identities, whose membership only its creator changes.
_Avoid_: Channel, room, group chat

**Verified**:
The state of an Identity whose owner you confirmed in person by scanning their QR code. Any other Identity is unverified.
_Avoid_: Trusted, confirmed, authenticated

## Safety

**Panic Wipe**:
The single action that erases everything the app holds (messages, Identity, favourites and settings), leaving it indistinguishable from a fresh install.
_Avoid_: Erase switch, kill switch, emergency wipe, reset

## Mesh internals

Words the code and tickets use; users never see them.

**Link**:
One live Bluetooth connection between this phone and a directly connected Peer. Two Peers may share two Links, one each way.
_Avoid_: Connection, channel, socket

**Relay**:
Forwarding a packet that this phone neither sent nor is the recipient of.
_Avoid_: Rebroadcast, repeat, forward (as a noun)

**Fingerprint**:
The SHA-256 of an Identity's Noise static public key, 32 bytes. Every stored record that points at an Identity uses it; the 8-byte Peer ID on the wire is its first 8 bytes.
_Avoid_: Peer ID (for stored records), user ID, key hash

**Epoch**:
The version number of a Group's shared key. It goes up by one each time the creator or an admin rotates the key, for example when removing a member.
_Avoid_: Generation, key version

**Outbox**:
The stored queue of Direct Messages and Group key updates waiting for a delivered receipt or for their recipient to come back in range. The only place in the app that retries.
_Avoid_: Queue, pending store, courier
