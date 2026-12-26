package com.soham.skydive.security

import java.net.URI
import java.util.Locale

sealed interface ValidationResult {
    data object Valid : ValidationResult
    data class Invalid(val reason: String) : ValidationResult

    val isValid: Boolean get() = this is Valid
}

/**
 * Validates repository URLs, controlled relative filenames, archive entries (anti-zip-slip),
 * and rejects executable scripts or native libraries from untrusted model sources.
 */
object PathSafetyValidator {
    val ALLOWED_MODEL_DATA_EXTENSIONS: Set<String> = setOf(
        "gguf",
        "safetensors",
        "litertlm",
        "tflite",
        "onnx",
        "task",
        "json",
        "txt",
        "md",
        "vocab",
        "model",
        "tiktoken",
    )

    val FORBIDDEN_EXECUTABLE_EXTENSIONS: Set<String> = setOf(
        "so",
        "dex",
        "odex",
        "vdex",
        "art",
        "apk",
        "aab",
        "sh",
        "bash",
        "zsh",
        "py",
        "pyc",
        "pyo",
        "js",
        "mjs",
        "ts",
        "bat",
        "cmd",
        "ps1",
        "exe",
        "dll",
        "dylib",
        "elf",
        "jar",
        "class",
        "bin",
        "pl",
        "rb",
        "php",
    )

    private const val MAX_PATH_LENGTH = 512
    private const val MAX_SEGMENT_LENGTH = 180
    private val INVALID_CONTROL_CHAR = Regex("[\\u0000-\\u001F\\u007F]")
    private val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:.*")
    private val SAFE_MODEL_KEY = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

    fun validateRepositoryUrl(rawUrl: String): ValidationResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ValidationResult.Invalid("Repository URL is empty")
        if (INVALID_CONTROL_CHAR.containsMatchIn(trimmed)) {
            return ValidationResult.Invalid("Repository URL contains control characters")
        }
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return ValidationResult.Invalid("Malformed repository URL: ${e.message}")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https") {
            return ValidationResult.Invalid("Remote repository URL must use HTTPS")
        }
        if (uri.userInfo != null) {
            return ValidationResult.Invalid("Repository URL must not embed credentials")
        }
        if (uri.host.isNullOrBlank()) {
            return ValidationResult.Invalid("Repository URL is missing a host")
        }
        if (uri.fragment != null) {
            return ValidationResult.Invalid("Repository URL must not contain fragments")
        }
        return ValidationResult.Valid
    }

    fun validateModelKey(modelKey: String): ValidationResult {
        if (!SAFE_MODEL_KEY.matches(modelKey)) {
            return ValidationResult.Invalid("Invalid model key format")
        }
        if (modelKey.contains("..")) {
            return ValidationResult.Invalid("Model key must not contain '..'")
        }
        return ValidationResult.Valid
    }

    fun validateRelativePath(relativePath: String, requireAllowedModelExtension: Boolean = false): ValidationResult {
        if (relativePath.isEmpty()) return ValidationResult.Invalid("Path is empty")
        if (relativePath.length > MAX_PATH_LENGTH) {
            return ValidationResult.Invalid("Path exceeds max length")
        }
        if (INVALID_CONTROL_CHAR.containsMatchIn(relativePath)) {
            return ValidationResult.Invalid("Path contains null or control character")
        }
        if (relativePath.contains('\\')) {
            return ValidationResult.Invalid("Backslashes are not permitted in relative paths")
        }
        if (relativePath.startsWith("/") || WINDOWS_DRIVE_PREFIX.matches(relativePath)) {
            return ValidationResult.Invalid("Absolute paths are not permitted")
        }
        if (relativePath.endsWith("/")) {
            return ValidationResult.Invalid("Path must reference a file, not a directory")
        }

        val segments = relativePath.split('/')
        for (segment in segments) {
            val segResult = validatePathSegment(segment)
            if (!segResult.isValid) return segResult
        }

        val fileName = segments.last()
        val extensionResult = validateFileExtension(fileName, requireAllowedModelExtension)
        if (!extensionResult.isValid) return extensionResult

        return ValidationResult.Valid
    }

    fun validateArchiveEntryPath(entryName: String, allowDirectory: Boolean = false): ValidationResult {
        if (entryName.isEmpty()) return ValidationResult.Invalid("Archive entry name is empty")
        if (INVALID_CONTROL_CHAR.containsMatchIn(entryName)) {
            return ValidationResult.Invalid("Archive entry contains control characters")
        }
        if (entryName.contains('\\')) {
            return ValidationResult.Invalid("Archive entry contains backslash")
        }
        if (entryName.startsWith("/") || WINDOWS_DRIVE_PREFIX.matches(entryName)) {
            return ValidationResult.Invalid("Archive entry uses absolute path")
        }
        val normalized = if (allowDirectory && entryName.endsWith("/")) {
            entryName.dropLast(1)
        } else {
            entryName
        }
        if (normalized.isEmpty()) return ValidationResult.Invalid("Archive entry resolves to root")
        return validateRelativePath(normalized, requireAllowedModelExtension = false)
    }

    fun validateFileName(fileName: String, requireAllowedModelExtension: Boolean = false): ValidationResult {
        if (fileName.contains('/') || fileName.contains('\\')) {
            return ValidationResult.Invalid("Filename must not contain path separators")
        }
        val segResult = validatePathSegment(fileName)
        if (!segResult.isValid) return segResult
        return validateFileExtension(fileName, requireAllowedModelExtension)
    }

    fun validateFileExtension(fileName: String, requireAllowedModelExtension: Boolean = false): ValidationResult {
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
        if (ext in FORBIDDEN_EXECUTABLE_EXTENSIONS) {
            return ValidationResult.Invalid("Executable or native binary extension '.$ext' is rejected")
        }
        if (requireAllowedModelExtension && ext !in ALLOWED_MODEL_DATA_EXTENSIONS) {
            return ValidationResult.Invalid("Extension '.$ext' is not in allowed model data formats")
        }
        return ValidationResult.Valid
    }

    private fun validatePathSegment(segment: String): ValidationResult {
        if (segment.isEmpty() || segment == "." || segment == "..") {
            return ValidationResult.Invalid("Path traversal or empty segment '$segment' is rejected")
        }
        if (segment.length > MAX_SEGMENT_LENGTH) {
            return ValidationResult.Invalid("Path segment exceeds maximum length")
        }
        if (segment.trim() != segment) {
            return ValidationResult.Invalid("Path segment must not have leading or trailing whitespace")
        }
        if (segment.contains('%')) {
            return ValidationResult.Invalid("Percent-encoded characters are not permitted in paths")
        }
        return ValidationResult.Valid
    }
}
