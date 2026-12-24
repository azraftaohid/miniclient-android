package me.azraftaohid.miniclient.storage

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts short texts with AES-GCM. The result holds a new random IV, the encrypted text and a tag that
 * reveals any change.
 *
 * @param key called for every operation, on the caller's thread
 */
class SecretBox(private val key: () -> SecretKey) {

    /**
     * @param purpose what the text belongs to. It is not stored, and [decrypt] needs the same one, so the
     *   result cannot be used in place of another.
     */
    fun encrypt(text: String, purpose: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The cipher chooses the IV itself. The Android Keystore allows nothing else.
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == IV_BYTES)
        cipher.updateAAD(purpose.encodeToByteArray())
        return cipher.iv + cipher.doFinal(text.encodeToByteArray())
    }

    /** Returns null if the data was changed, or was encrypted with another key or for another [purpose]. */
    fun decrypt(encrypted: ByteArray, purpose: String): String? {
        if (encrypted.size < IV_BYTES + TAG_BITS / 8) return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, encrypted, 0, IV_BYTES))
            cipher.updateAAD(purpose.encodeToByteArray())
            cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES).decodeToString()
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: ProviderException) {
            // Some versions of the Android Keystore report an unusable key this way.
            null
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val KEYSTORE = "AndroidKeyStore"

        /** Uses a key that never leaves the Android Keystore. It is created when it is first needed. */
        fun withKeystoreKey(alias: String): SecretBox {
            val lock = Any()
            return SecretBox { synchronized(lock) { findKey(alias) ?: createKey(alias) } }
        }

        private fun findKey(alias: String): SecretKey? =
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.getKey(alias, null) as SecretKey?

        private fun createKey(alias: String): SecretKey {
            val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            val spec = KeyGenParameterSpec.Builder(alias, purposes)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            generator.init(spec)
            return generator.generateKey()
        }
    }
}
