package com.soham.skydive.security

import android.content.Context
import java.io.File

/**
 * Android Keystore-backed encrypted store for optional repository tokens
 * (e.g. Hugging Face access token for user-authorized gated/private repos).
 *
 * Security invariants:
 * - Public ungated Hugging Face models NEVER require a token.
 * - Tokens are encrypted via [KeystoreCrypto] (AES-256-GCM) and stored strictly in
 *   app-private `noBackupFilesDir` — never written in plaintext to Room, DataStore, or logs.
 */
class SecureTokenStore(
    context: Context,
    private val crypto: KeystoreCrypto = KeystoreCrypto(),
) {
    private val tokenDir = File(context.applicationContext.noBackupFilesDir, "secure_tokens")

    fun saveToken(repositoryId: String, token: String): Result<Unit> = runCatching {
        val cleanId = sanitizeId(repositoryId)
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            clearToken(cleanId)
            return@runCatching
        }
        if (!tokenDir.exists()) {
            tokenDir.mkdirs()
        }
        val encryptedResult = crypto.encrypt(trimmed.toByteArray(Charsets.UTF_8))
        val encrypted = when (encryptedResult) {
            is CryptoResult.Success -> encryptedResult.value
            is CryptoResult.KeyInvalidated -> error(encryptedResult.message)
            is CryptoResult.Failure -> error(encryptedResult.message)
        }
        val target = File(tokenDir, "$cleanId.bin")
        val tmp = File(tokenDir, "$cleanId.bin.tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(target)) {
            target.writeBytes(encrypted)
            tmp.delete()
        }
    }

    fun getToken(repositoryId: String): String? {
        val cleanId = runCatching { sanitizeId(repositoryId) }.getOrNull() ?: return null
        val target = File(tokenDir, "$cleanId.bin")
        if (!target.isFile) return null
        return runCatching {
            val encrypted = target.readBytes()
            val decrypted = crypto.decrypt(encrypted)
            if (decrypted is CryptoResult.Success) {
                String(decrypted.value, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
        }.getOrNull()
    }

    fun hasToken(repositoryId: String): Boolean = !getToken(repositoryId).isNullOrEmpty()

    fun clearToken(repositoryId: String) {
        val cleanId = runCatching { sanitizeId(repositoryId) }.getOrNull() ?: return
        File(tokenDir, "$cleanId.bin").delete()
        File(tokenDir, "$cleanId.bin.tmp").delete()
    }

    private fun sanitizeId(raw: String): String {
        val cleaned = raw.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "_")
        require(cleaned.isNotEmpty() && !cleaned.contains("..")) { "Invalid token store key" }
        return cleaned.take(64)
    }
}
