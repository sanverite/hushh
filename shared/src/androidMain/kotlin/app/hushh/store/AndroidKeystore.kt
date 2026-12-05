package app.hushh.store

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The data key, kept in [dir] encrypted by an AES-256-GCM key that never leaves the Android
 * Keystore (ADR-0006). No user authentication, so relaying works with the screen locked; the app
 * is excluded from backups in its manifest.
 */
class AndroidKeystore(private val dir: File) : Keystore {
    private val file = File(dir, "datakey")

    override fun load(): KeyResult {
        if (!file.exists()) return KeyResult.Absent
        return try {
            val wrappingKey = keyStore().getKey(ALIAS, null) as SecretKey? ?: return KeyResult.Absent
            val bytes = file.readBytes()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(TAG_BITS, bytes, 0, IV_SIZE))
            KeyResult.Present(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
        } catch (e: AEADBadTagException) {
            // The wrapped key no longer matches the Keystore key: it can never be read again.
            KeyResult.Absent
        } catch (e: GeneralSecurityException) {
            KeyResult.Unavailable
        } catch (e: IOException) {
            KeyResult.Unavailable
        }
    }

    override fun create(): ByteArray {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        val wrappingKey = generator.generateKey()
        val dataKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
        dir.mkdirs()
        val temp = File(dir, "datakey.tmp")
        temp.writeBytes(cipher.iv + cipher.doFinal(dataKey))
        if (!temp.renameTo(file)) throw IOException("Could not save the data key")
        return dataKey
    }

    override fun deleteAll() {
        keyStore().deleteEntry(ALIAS)
        file.delete()
    }

    private fun keyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "hushh-data-key-wrap"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
