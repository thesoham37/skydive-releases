package com.soham.skydive.security

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

enum class VerificationStatus {
    PUBLISHER_VERIFIED,
    LOCAL_COMPUTED_ONLY,
    MISMATCH,
    MISSING,
}

data class HashVerificationResult(
    val status: VerificationStatus,
    val computedSha256: String?,
    val expectedSha256: String?,
    val detail: String,
) {
    val isTrustedForRegistration: Boolean
        get() = status == VerificationStatus.PUBLISHER_VERIFIED ||
            status == VerificationStatus.LOCAL_COMPUTED_ONLY
}

object HashVerifier {
    private const val ALGORITHM = "SHA-256"
    private const val BUFFER_SIZE_BYTES = 64 * 1024
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    fun normalizeSha256(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().removePrefix("sha256:").removePrefix("SHA256:").lowercase(Locale.ROOT)
        return cleaned.takeIf { SHA256_REGEX.matches(it) }
    }

    fun computeSha256(file: File): String {
        FileInputStream(file).use { input ->
            return computeSha256(input)
        }
    }

    fun computeSha256(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance(ALGORITHM)
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        while (true) {
            val read = inputStream.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return toHex(digest.digest())
    }

    fun constantTimeEquals(leftHex: String, rightHex: String): Boolean {
        val leftBytes = hexToBytesOrNull(leftHex.trim().lowercase(Locale.ROOT)) ?: return false
        val rightBytes = hexToBytesOrNull(rightHex.trim().lowercase(Locale.ROOT)) ?: return false
        return MessageDigest.isEqual(leftBytes, rightBytes)
    }

    fun verifyFile(file: File, expectedPublisherSha256: String?): HashVerificationResult {
        if (!file.exists() || !file.isFile) {
            return HashVerificationResult(
                status = VerificationStatus.MISSING,
                computedSha256 = null,
                expectedSha256 = normalizeSha256(expectedPublisherSha256),
                detail = "Target file is missing or not a regular file",
            )
        }

        val computed = computeSha256(file)
        if (expectedPublisherSha256.isNullOrBlank()) {
            return HashVerificationResult(
                status = VerificationStatus.LOCAL_COMPUTED_ONLY,
                computedSha256 = computed,
                expectedSha256 = null,
                detail = "No publisher SHA-256 provided; recorded locally computed digest only",
            )
        }

        val normalizedExpected = normalizeSha256(expectedPublisherSha256)
            ?: return HashVerificationResult(
                status = VerificationStatus.MISMATCH,
                computedSha256 = computed,
                expectedSha256 = null,
                detail = "Expected publisher SHA-256 digest is malformed",
            )

        return if (constantTimeEquals(computed, normalizedExpected)) {
            HashVerificationResult(
                status = VerificationStatus.PUBLISHER_VERIFIED,
                computedSha256 = computed,
                expectedSha256 = normalizedExpected,
                detail = "Computed SHA-256 matches publisher digest",
            )
        } else {
            HashVerificationResult(
                status = VerificationStatus.MISMATCH,
                computedSha256 = computed,
                expectedSha256 = normalizedExpected,
                detail = "Computed SHA-256 does not match publisher digest",
            )
        }
    }

    private fun toHex(bytes: ByteArray): String {
        val result = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            result[i * 2] = HEX_CHARS[v ushr 4]
            result[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(result)
    }

    private fun hexToBytesOrNull(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi == -1 || lo == -1) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
