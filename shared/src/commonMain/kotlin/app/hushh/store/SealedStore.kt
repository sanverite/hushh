package app.hushh.store

import app.hushh.mesh.toHex
import com.ionspin.kotlin.crypto.aead.AuthenticatedEncryptionWithAssociatedData
import com.ionspin.kotlin.crypto.aead.crypto_aead_xchacha20poly1305_ietf_NPUBBYTES
import com.ionspin.kotlin.crypto.auth.Auth
import com.ionspin.kotlin.crypto.util.LibsodiumRandom
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/**
 * Everything hushh keeps across restarts: a few files in [dir], each sealed whole with
 * XChaCha20-Poly1305 under the data key and replaced atomically (ADR-0007). A file's name is
 * bound as associated data, so one file can't be swapped for another. libsodium must be initialised.
 */
@OptIn(ExperimentalUnsignedTypes::class)
class SealedStore(private val dir: Path, private val dataKey: ByteArray) {
    init {
        SystemFileSystem.createDirectories(dir)
    }

    /** The file name for one record of [kind], e.g. one conversation: an HMAC of [id], so it reveals nothing. */
    fun recordName(kind: String, id: ByteArray): String =
        "$kind-" + Auth.authHmacSha256(id.asUByteArray(), dataKey.asUByteArray()).asByteArray().toHex()

    /** Every record that opens, by file name. Files that don't open (corrupt, swapped, half-written) are deleted. */
    fun loadAll(): Map<String, ByteArray> {
        val records = mutableMapOf<String, ByteArray>()
        for (path in SystemFileSystem.list(dir)) {
            val opened = if (path.name.endsWith(TEMP_SUFFIX)) null else open(path.name, read(path))
            if (opened == null) SystemFileSystem.delete(path, mustExist = false) else records[path.name] = opened
        }
        return records
    }

    /** Seals [plaintext] as record [name], replacing any previous version only once the new one is fully written. */
    fun put(name: String, plaintext: ByteArray) {
        val temp = Path(dir, name + TEMP_SUFFIX)
        SystemFileSystem.sink(temp).buffered().use { it.write(seal(name, plaintext)) }
        SystemFileSystem.atomicMove(temp, Path(dir, name))
    }

    fun delete(name: String) {
        SystemFileSystem.delete(Path(dir, name), mustExist = false)
    }

    /** Zeroes the data key in memory, for Panic Wipe. The store can't be used afterwards. */
    fun erase() {
        dataKey.fill(0)
    }

    private fun seal(name: String, plaintext: ByteArray): ByteArray {
        val nonce = LibsodiumRandom.buf(crypto_aead_xchacha20poly1305_ietf_NPUBBYTES)
        val sealed = AuthenticatedEncryptionWithAssociatedData.xChaCha20Poly1305IetfEncrypt(
            plaintext.asUByteArray(), name.encodeToByteArray().asUByteArray(), nonce, dataKey.asUByteArray(),
        )
        return nonce.asByteArray() + sealed.asByteArray()
    }

    private fun open(name: String, bytes: ByteArray): ByteArray? {
        if (bytes.size <= crypto_aead_xchacha20poly1305_ietf_NPUBBYTES) return null
        val nonce = bytes.copyOfRange(0, crypto_aead_xchacha20poly1305_ietf_NPUBBYTES).asUByteArray()
        val sealed = bytes.copyOfRange(crypto_aead_xchacha20poly1305_ietf_NPUBBYTES, bytes.size).asUByteArray()
        return try {
            AuthenticatedEncryptionWithAssociatedData.xChaCha20Poly1305IetfDecrypt(
                sealed, name.encodeToByteArray().asUByteArray(), nonce, dataKey.asUByteArray(),
            ).asByteArray()
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private const val TEMP_SUFFIX = ".tmp"

        private fun read(path: Path): ByteArray = SystemFileSystem.source(path).buffered().use { it.readByteArray() }

        /** Whether [dir] holds no files, or doesn't exist. */
        fun isEmpty(dir: Path) = !SystemFileSystem.exists(dir) || SystemFileSystem.list(dir).isEmpty()

        /** Deletes every file in [dir]. */
        fun deleteAll(dir: Path) {
            if (!SystemFileSystem.exists(dir)) return
            for (path in SystemFileSystem.list(dir)) SystemFileSystem.delete(path, mustExist = false)
        }
    }
}
