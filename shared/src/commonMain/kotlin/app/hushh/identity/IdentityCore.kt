package app.hushh.identity

import app.hushh.mesh.LocalPeer

/**
 * The Identity module (ADR-0005): the only owner of keys and the only code that signs. Runs on the
 * core thread. It is locked until [unlock] hands it the saved Identity, which happens once the
 * keystore can be read; while locked it has no keys, so the Mesh sends nothing of its own.
 */
class IdentityCore {
    var me: Me? = null
        private set

    /** This phone as the Mesh announces it, or null while locked. */
    var self: LocalPeer? = null
        private set

    fun unlock(me: Me) {
        this.me = me
        self = LocalPeer(me.nickname, me.identity.noisePublicKey, me.identity.signingPublicKey)
    }

    /** Signs packet bytes for the Mesh, which signs only while unlocked. */
    fun sign(data: ByteArray): ByteArray = checkNotNull(me) { "Identity is locked" }.identity.sign(data)

    fun verify(signature: ByteArray, data: ByteArray, signingKey: ByteArray) = Identity.verify(signature, data, signingKey)
}
