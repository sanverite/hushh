package app.hushh.identity

import app.hushh.mesh.MeshEvent
import app.hushh.mesh.Packet
import app.hushh.mesh.TestMesh
import app.hushh.mesh.opensNoiseByHand
import app.hushh.mesh.TestPhone
import app.hushh.mesh.withSodium
import app.hushh.store.SealedStore
import com.ionspin.kotlin.crypto.aead.AuthenticatedEncryptionWithAssociatedData
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Groups between real Identity and Mesh cores: invite, consent, then sealed messages over the Mesh. */
class GroupsTest {
    private val dir = Path(SystemTemporaryDirectory, "hushh-groups-test-${Random.nextLong().toULong()}")
    private val dataKey = Random.nextBytes(32)
    private fun store(name: String) = SealedStore(Path(dir, name), dataKey)

    private val TestPhone.fingerprint get() = Fingerprint.of(identity.noisePublicKey)

    /** What each phone opened of the Group messages it received. */
    private val opened = mutableMapOf<TestPhone, MutableList<GroupOpened>>()
    private val handled = mutableMapOf<TestPhone, Int>()

    /** Asha, Bilal and Chen in a line, each with a store. */
    private fun mesh() = TestMesh(
        listOf(TestPhone("asha", store = store("asha")), TestPhone("bilal", store = store("bilal")), TestPhone("chen", store = store("chen"))),
        listOf(0 to 1, 1 to 2),
    ).opensNoiseByHand()

    /** Phones whose Noise messages are lost for now, as if out of range. */
    private val deaf = mutableSetOf<TestPhone>()

    /** Runs the Mesh, opening Noise and Group messages as Messaging will. */
    private fun TestMesh.run(millis: Long = 3_000) {
        repeat((millis / 100).toInt()) {
            settle(100)
            for (phone in phones) {
                val received = phone.events.filterIsInstance<MeshEvent.PacketReceived>().map { it.packet }
                for (packet in received.drop(handled[phone] ?: 0)) when (packet.type) {
                    Packet.TYPE_NOISE_ENCRYPTED -> if (phone !in deaf) phone.identityCore.decrypt(packet)
                    Packet.TYPE_GROUP_MESSAGE -> phone.identityCore.openGroupMessage(packet)?.let { opened.getOrPut(phone) { mutableListOf() } += it }
                }
                handled[phone] = received.size
            }
        }
    }

    private fun TestMesh.post(from: TestPhone, groupId: ByteArray, text: String) {
        from.core.sendBroadcast(Packet.TYPE_GROUP_MESSAGE, assertNotNull(from.identityCore.sealGroupMessage(groupId, text)))
        run()
    }

    private fun texts(phone: TestPhone) = opened[phone].orEmpty().map { it.text }

    private fun invited(phone: TestPhone) = phone.identityEvents.filterIsInstance<IdentityEvent.GroupInvitePending>()

    /** Asha makes a Group with Bilal and Chen, and both join. */
    private fun TestMesh.formGroup(): ByteArray {
        val (asha, bilal, chen) = phones
        val groupId = assertNotNull(asha.identityCore.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        run()
        for (phone in listOf(bilal, chen)) {
            val invite = invited(phone).single()
            assertEquals("Gate 3 crew", invite.name)
            assertEquals(asha.fingerprint, invite.from)
            phone.identityCore.joinGroup(invite.groupId)
        }
        return groupId
    }

    @Test
    fun threePhonesFormAGroupAndAllOpenEachOthersMessages() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val groupId = mesh.formGroup()

        mesh.post(asha, groupId, "water at the east gate")
        mesh.post(chen, groupId, "on my way")
        mesh.post(bilal, groupId, "बिलाल यहाँ है")

        assertEquals(listOf("on my way", "बिलाल यहाँ है"), texts(asha))
        assertEquals(listOf("water at the east gate", "on my way"), texts(bilal))
        assertEquals(listOf("water at the east gate", "बिलाल यहाँ है"), texts(chen))
        assertEquals(asha.fingerprint, opened.getValue(bilal).first().from)
        assertEquals(listOf(listOf("asha", "bilal", "chen")), listOf(chen.identityCore.groups().single().members.map { it.nickname }))
    }

    @Test
    fun beforeJoiningNothingShowsAndNothingOpens() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val groupId = assertNotNull(asha.identityCore.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        mesh.run()
        assertTrue(bilal.identityCore.groups().isEmpty())
        mesh.post(asha, groupId, "hello?")
        assertTrue(texts(bilal).isEmpty())
    }

    @Test
    fun aDeclinedInviteShowsNothingAndSendsNothingBack() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        asha.identityCore.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint))
        mesh.run()
        val bilalSentBefore = ownNoisePackets(bilal)
        bilal.identityCore.declineGroup(invited(bilal).single().groupId)
        mesh.run(5_000)

        assertTrue(bilal.identityCore.groups().isEmpty())
        assertTrue(bilal.identityCore.pendingInvites().isEmpty())
        assertEquals(bilalSentBefore, ownNoisePackets(bilal))
    }

    /** Noise transport packets [phone] originated (not relayed). */
    private fun ownNoisePackets(phone: TestPhone) = phone.sent.filterIsInstance<app.hushh.mesh.RadioCommand.Write>()
        .mapNotNull { Packet.decode(it.bytes) }
        .count { it.type == Packet.TYPE_NOISE_ENCRYPTED && it.senderId.contentEquals(phone.identity.peerId.toBytes()) }

    @Test
    fun aMessageFromANonMemberOrWithAForgedSignatureIsRejected() = withSodium {
        val mesh = mesh()
        val (asha, bilal, _) = mesh.phones
        val groupId = mesh.formGroup()
        val key = asha.identityCore.groups().single().key
        val epoch = asha.identityCore.groups().single().epoch

        // Someone outside the roster who got hold of the key.
        val outsider = Identity.generate()
        val fromOutsider = GroupEnvelope.seal(outsider, "dave", groupId, epoch, key, "m-1", mesh.now, "I'm in your group")
        assertNull(asha.identityCore.openGroupMessage(Packet(Packet.TYPE_GROUP_MESSAGE, outsider.peerId.toBytes(), mesh.now, fromOutsider.encode())))

        // Bilal's signing key, but a signature by someone else.
        val signature = outsider.sign("bitchat-group-msg-v1".encodeToByteArray())
        val inner = GroupWire.tlv(1, "m-2".encodeToByteArray()) + GroupWire.tlv(2, bilal.identity.signingPublicKey) +
            GroupWire.tlv(3, "bilal".encodeToByteArray()) + GroupWire.tlv(4, GroupWire.uint64(mesh.now)) +
            GroupWire.tlv(5, "trust me".encodeToByteArray()) + GroupWire.tlv(6, signature)
        val nonce = Random.nextBytes(12)
        val sealed = AuthenticatedEncryptionWithAssociatedData.chaCha20Poly1305IetfEncrypt(
            inner.asUByteArray(), (groupId + GroupWire.uint32(epoch)).asUByteArray(), nonce.asUByteArray(), key.asUByteArray(),
        ).asByteArray()
        val forged = GroupEnvelope(groupId, epoch, nonce, sealed)
        assertNull(asha.identityCore.openGroupMessage(Packet(Packet.TYPE_GROUP_MESSAGE, outsider.peerId.toBytes(), mesh.now, forged.encode())))
    }

    @Test
    fun theGroupSurvivesARestart() = withSodium {
        val mesh = mesh()
        val (asha, _, _) = mesh.phones
        val groupId = mesh.formGroup()
        val before = asha.identityCore.groups().single()

        val ashaAgain = mesh.restart(0)
        val bilalAgain = mesh.restart(1)
        val after = ashaAgain.identityCore.groups().single()
        assertContentEquals(groupId, after.id)
        assertEquals("Gate 3 crew", after.name)
        assertContentEquals(before.key, after.key)
        assertEquals(before.members.map { it.fingerprint }, after.members.map { it.fingerprint })

        mesh.post(ashaAgain, groupId, "still here")
        assertEquals(listOf("still here"), texts(bilalAgain))
    }

    // #60: membership changes, admins, key sync and limits.

    private fun TestPhone.group(groupId: ByteArray) = identityCore.groups().firstOrNull { it.id.contentEquals(groupId) }

    /** [from] sends [payload] to [to] over Noise, as another app (bitchat) would. */
    private fun TestMesh.sendNoise(from: TestPhone, to: TestPhone, payload: ByteArray) {
        if (from.identityCore.encrypt(to.fingerprint, byteArrayOf(0)) == null) run()
        from.core.sendToPeer(to.self.peerId, Packet.TYPE_NOISE_ENCRYPTED, from.identityCore.encrypt(to.fingerprint, payload)!!)
        run()
    }

    @Test
    fun afterRemovalTheRemovedMemberCannotOpenLaterMessagesAndTheRestCan() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val groupId = mesh.formGroup()
        assertTrue(asha.identityCore.removeMember(groupId, chen.fingerprint))
        mesh.run()
        assertEquals(2, bilal.group(groupId)!!.epoch)
        assertNull(chen.group(groupId), "told it was removed")

        mesh.post(asha, groupId, "after chen left")
        assertEquals(listOf("after chen left"), texts(bilal))
        assertTrue(texts(chen).isEmpty())
    }

    @Test
    fun aMemberWhoMissedTheRotationRecoversTheKeyThroughKeySync() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val groupId = mesh.formGroup()
        deaf += chen
        assertTrue(asha.identityCore.removeMember(groupId, bilal.fingerprint))
        mesh.run()
        deaf.clear()
        assertEquals(1, chen.group(groupId)!!.epoch, "missed it")

        mesh.post(asha, groupId, "chen can't read this yet")
        mesh.run()
        assertEquals(2, chen.group(groupId)!!.epoch, "key sync brought the new key")
        mesh.post(asha, groupId, "now chen can")
        assertEquals(listOf("now chen can"), texts(chen))
    }

    /** A bitchat Group made by Xia with Yuki as co-admin, joined by Asha; Zed is a plain member. */
    @Test
    fun aStateFromAListedCoAdminIsAcceptedAndOneFromANonAdminOrAnotherCreatorIsNot() = withSodium {
        val mesh = TestMesh(
            listOf(TestPhone("asha"), TestPhone("xia"), TestPhone("yuki"), TestPhone("zed")),
            listOf(0 to 1, 0 to 2, 0 to 3),
        ).opensNoiseByHand()
        val (asha, xia, yuki, zed) = mesh.phones
        val groupId = Random.nextBytes(16)
        val roster = listOf(xia, yuki, asha, zed).map { GroupMember(it.fingerprint, it.identity.signingPublicKey, it.nickname) }
        val admins = listOf(xia.fingerprint, yuki.fingerprint)
        fun state(signer: TestPhone, epoch: Long, creator: Fingerprint = xia.fingerprint) =
            GroupState.signed(signer.identity, groupId, "bitchat crew", Random.nextBytes(32), epoch, roster, creator, admins).encode()

        mesh.sendNoise(xia, asha, byteArrayOf(0x06) + state(xia, 1))
        asha.identityCore.joinGroup(groupId)
        assertEquals(1, asha.group(groupId)!!.epoch)

        mesh.sendNoise(yuki, asha, byteArrayOf(0x07) + state(yuki, 2))
        assertEquals(2, asha.group(groupId)!!.epoch, "a co-admin's update")

        mesh.sendNoise(zed, asha, byteArrayOf(0x07) + state(zed, 3))
        assertEquals(2, asha.group(groupId)!!.epoch, "Zed is not an admin")

        mesh.sendNoise(yuki, asha, byteArrayOf(0x07) + state(yuki, 3, creator = yuki.fingerprint))
        assertEquals(2, asha.group(groupId)!!.epoch, "another creator")
        assertEquals(xia.fingerprint, asha.group(groupId)!!.creator)
    }

    @Test
    fun aMessageUnderAnOlderEpochIsDropped() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val groupId = mesh.formGroup()
        val old = bilal.group(groupId)!!
        asha.identityCore.removeMember(groupId, chen.fingerprint)
        mesh.run()
        val stale = GroupEnvelope.seal(bilal.identity, "bilal", groupId, old.epoch, old.key, "m-old", mesh.now, "from before")
        assertNull(asha.identityCore.openGroupMessage(Packet(Packet.TYPE_GROUP_MESSAGE, bilal.identity.peerId.toBytes(), mesh.now, stale.encode())))
    }

    @Test
    fun anAdminAnswersOneKeySyncRequestPerMemberPerMinute() = withSodium {
        val mesh = mesh()
        val (asha, bilal, _) = mesh.phones
        val groupId = mesh.formGroup()
        fun request() = byteArrayOf(0x07) + KeySyncRequest.signed(bilal.identity, groupId, 1, 2, mesh.now).encode()
        val before = ownNoisePackets(asha)
        mesh.sendNoise(bilal, asha, request())
        mesh.sendNoise(bilal, asha, request())
        assertEquals(1, ownNoisePackets(asha) - before)
        mesh.run(60_000)
        mesh.sendNoise(bilal, asha, request())
        assertEquals(2, ownNoisePackets(asha) - before)
    }

    @Test
    fun atMostSixteenInvitesWaitOldestDroppedAndTheySurviveARestart() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        val ids = List(17) { assertNotNull(bilal.identityCore.createGroup("crew $it", listOf(asha.fingerprint, chen.fingerprint))) }
        mesh.run()
        assertEquals((1..16).map { "crew $it" }, asha.identityCore.pendingInvites().map { it.name })
        val again = mesh.restart(0)
        assertEquals((1..16).map { "crew $it" }, again.identityCore.pendingInvites().map { it.name })
        again.identityCore.joinGroup(ids[16])
        assertEquals(listOf("crew 16"), again.identityCore.groups().map { it.name })
    }

    @Test
    fun atMostSixtyFourGroups() = withSodium {
        val mesh = mesh()
        val (asha, bilal, chen) = mesh.phones
        repeat(64) { assertNotNull(asha.identityCore.createGroup("crew $it", listOf(bilal.fingerprint, chen.fingerprint))) }
        assertNull(asha.identityCore.createGroup("one too many", listOf(bilal.fingerprint, chen.fingerprint)))
    }

    @Test
    fun anInviteFromABlockedFingerprintNeverAppears() = withSodium {
        val bilalKeys = Identity.generate()
        val blocked = Fingerprint.of(bilalKeys.noisePublicKey)
        val mesh = TestMesh(
            listOf(TestPhone("asha", blocked = { it == blocked }), TestPhone("bilal", bilalKeys), TestPhone("chen")),
            listOf(0 to 1, 1 to 2),
        ).opensNoiseByHand()
        val (asha, bilal, chen) = mesh.phones
        bilal.identityCore.createGroup("from bilal", listOf(asha.fingerprint, chen.fingerprint))
        mesh.run()
        assertTrue(invited(asha).isEmpty())
        assertTrue(asha.identityCore.pendingInvites().isEmpty())
        assertEquals(1, invited(chen).size)
    }

    @Test
    fun anyoneCanLeave() = withSodium {
        val mesh = mesh()
        val (_, bilal, _) = mesh.phones
        val groupId = mesh.formGroup()
        bilal.identityCore.leaveGroup(groupId)
        assertNull(bilal.group(groupId))
        assertNull(mesh.restart(1).group(groupId))
    }

    @Test
    fun anInviteWaitingForASessionThatFailsIsNotSentLater() = withSodium {
        val mesh = mesh()
        val (asha, bilal, _) = mesh.phones
        // Heard, but locked after a restart, so it answers no handshake.
        val chen = mesh.restart(2, locked = true)
        assertNotNull(asha.identityCore.createGroup("Gate 3 crew", listOf(bilal.fingerprint, chen.fingerprint)))
        mesh.run(11_000)
        assertTrue(IdentityEvent.SessionFailed(chen.fingerprint) in asha.identityEvents)

        chen.unlock()
        mesh.run(60_000) // past the handshake rate limit
        mesh.sendNoise(asha, chen, byteArrayOf(0x01))
        assertTrue(invited(chen).isEmpty(), "the outbox resends, not Identity")
    }

    @Test
    fun aBlockedCoAdminsKeyUpdateStillApplies() = withSodium {
        val yukiKeys = Identity.generate()
        val yukiFp = Fingerprint.of(yukiKeys.noisePublicKey)
        val mesh = TestMesh(
            listOf(TestPhone("asha", blocked = { it == yukiFp }), TestPhone("xia"), TestPhone("yuki", yukiKeys)),
            listOf(0 to 1, 0 to 2),
        ).opensNoiseByHand()
        val (asha, xia, yuki) = mesh.phones
        val groupId = Random.nextBytes(16)
        val roster = listOf(xia, yuki, asha).map { GroupMember(it.fingerprint, it.identity.signingPublicKey, it.nickname) }
        val admins = listOf(xia.fingerprint, yuki.fingerprint)
        fun state(signer: TestPhone, epoch: Long) =
            GroupState.signed(signer.identity, groupId, "bitchat crew", Random.nextBytes(32), epoch, roster, xia.fingerprint, admins).encode()
        mesh.sendNoise(xia, asha, byteArrayOf(0x06) + state(xia, 1))
        asha.identityCore.joinGroup(groupId)
        mesh.sendNoise(yuki, asha, byteArrayOf(0x07) + state(yuki, 2))
        assertEquals(2, asha.group(groupId)!!.epoch, "blocking hides a person, not the Group's key")
    }
}
