package com.soham.skydive.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed interface CryptoResult<out T> {
    data class Success<T>(val value: T) : CryptoResult<T>
    data class KeyInvalidated(val message: String, val cause: Throwable? = null) : CryptoResult<Nothing>
    data class Failure(val message: String, val cause: Throwable? = null) : CryptoResult<Nothing>
}

/**
 * Android Keystore backed AES-256-GCM helper for sensitive local records and attachments.
 * Ciphertext format: [12-byte GCM IV][ciphertext + 128-bit auth tag].
 */
class KeystoreCrypto(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) {
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray? = null): CryptoResult<ByteArray> {
        return try {
            val key = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            if (associatedData != null && associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            val iv = cipher.iv
            require(iv.size == IV_LENGTH_BYTES) { "Unexpected GCM IV length: ${iv.size}" }
            val encrypted = cipher.doFinal(plaintext)
            val payload = ByteArray(IV_LENGTH_BYTES + encrypted.size)
            System.arraycopy(iv, 0, payload, 0, IV_LENGTH_BYTES)
            System.arraycopy(encrypted, 0, payload, IV_LENGTH_BYTES, encrypted.size)
            CryptoResult.Success(payload)
        } catch (e: KeyPermanentlyInvalidatedException) {
            CryptoResult.KeyInvalidated("Keystore key permanently invalidated", e)
        } catch (e: GeneralSecurityException) {
            CryptoResult.Failure("Encryption failed: ${e.javaClass.simpleName}", e)
        } catch (e: RuntimeException) {
            CryptoResult.Failure("Keystore unavailable: ${e.javaClass.simpleName}", e)
        }
    }

    fun decrypt(payload: ByteArray, associatedData: ByteArray? = null): CryptoResult<ByteArray> {
        if (payload.size <= IV_LENGTH_BYTES + MIN_TAG_BYTES) {
            return CryptoResult.Failure("Encrypted payload is truncated or malformed")
        }
        return try {
            val key = getExistingKey()
                ?: return CryptoResult.KeyInvalidated("Keystore key missing for alias")
            val iv = payload.copyOfRange(0, IV_LENGTH_BYTES)
            val ciphertext = payload.copyOfRange(IV_LENGTH_BYTES, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
            if (associatedData != null && associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            CryptoResult.Success(cipher.doFinal(ciphertext))
        } catch (e: KeyPermanentlyInvalidatedException) {
            CryptoResult.KeyInvalidated("Keystore key permanently invalidated", e)
        } catch (e: AEADBadTagException) {
            CryptoResult.Failure("Encrypted payload failed integrity verification", e)
        } catch (e: GeneralSecurityException) {
            CryptoResult.Failure("Decryption failed: ${e.javaClass.simpleName}", e)
        } catch (e: RuntimeException) {
            CryptoResult.Failure("Keystore unavailable: ${e.javaClass.simpleName}", e)
        }
    }

    fun rotateKey(): CryptoResult<Unit> {
        return try {
            val keyStore = loadKeyStore()
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
            createKey()
            CryptoResult.Success(Unit)
        } catch (e: GeneralSecurityException) {
            CryptoResult.Failure("Key rotation failed: ${e.javaClass.simpleName}", e)
        } catch (e: RuntimeException) {
            CryptoResult.Failure("Keystore unavailable during rotation", e)
        }
    }

    fun hasKey(): Boolean {
        return try {
            loadKeyStore().containsAlias(keyAlias)
        } catch (_: Exception) {
            false
        }
    }

    private fun getOrCreateKey(): SecretKey {
        return getExistingKey() ?: createKey()
    }

    private fun getExistingKey(): SecretKey? {
        val keyStore = loadKeyStore()
        val entry = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        return entry?.secretKey
    }

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun loadKeyStore(): KeyStore {
        return KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "skydive_local_data_aes256_gcm"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val IV_LENGTH_BYTES = 12
        private const val TAG_LENGTH_BITS = 128
        private const val MIN_TAG_BYTES = 16
    }
}
