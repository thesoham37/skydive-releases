package com.soham.skydive.discovery

import com.soham.skydive.security.HashVerifier
import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.ValidationResult
import kotlinx.coroutines.CancellationException
import java.util.Locale

data class AggregatedDiscoveryResult(
    val models: List<DiscoveredModel>,
    val nextCursorsByRepository: Map<String, String?>,
    val hasMore: Boolean,
    val warnings: List<String>,
    val errorsByRepository: Map<String, DiscoveryError>,
)

/**
 * Aggregates enabled [ModelRepositoryAdapter]s, enforces strict untrusted-metadata sanitization,
 * rejects non-HTTPS URLs, path traversal, and executable/native-lib extensions, and clearly
 * separates verified facts from estimates.
 */
class ModelDiscoveryService(
    private val adapters: List<ModelRepositoryAdapter>,
    private val allowLoopbackHttpForTests: Boolean = false,
) {
    fun getAdapters(): List<ModelRepositoryAdapter> = adapters.toList()

    fun getAdapter(repositoryId: String): ModelRepositoryAdapter? =
        adapters.firstOrNull { it.repositoryId == repositoryId }

    suspend fun search(
        query: DiscoveryQuery,
        cursorsByRepository: Map<String, String?> = emptyMap(),
    ): AggregatedDiscoveryResult {
        val targetAdapters = adapters.filter { adapter ->
            adapter.supportsCapability(AdapterCapability.SEARCH) &&
                (query.repositoryId == null || adapter.repositoryId == query.repositoryId)
        }

        val collected = LinkedHashMap<String, DiscoveredModel>()
        val nextCursors = LinkedHashMap<String, String?>()
        val warnings = mutableListOf<String>()
        val errors = LinkedHashMap<String, DiscoveryError>()

        for (adapter in targetAdapters) {
            val adapterCursor = cursorsByRepository[adapter.repositoryId] ?: query.cursor
            val result = try {
                adapter.search(query.copy(cursor = adapterCursor))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                DiscoveryResult.Failure(DiscoveryError.IoFailure(e.message ?: "Adapter failure"))
            }

            when (result) {
                is DiscoveryResult.Failure -> {
                    if (result.error is DiscoveryError.Cancelled) throw CancellationException("Discovery cancelled")
                    errors[adapter.repositoryId] = result.error
                    warnings += "${adapter.displayName}: ${result.error.summaryMessage()}"
                }

                is DiscoveryResult.Success -> {
                    val page = result.value
                    warnings += page.warnings
                    nextCursors[adapter.repositoryId] = page.nextCursor
                    for (rawModel in page.models) {
                        val sanitized = sanitizeModel(rawModel)
                        if (sanitized == null) {
                            warnings += "${adapter.displayName}: rejected model with unsafe or invalid metadata"
                            continue
                        }
                        if (query.maxSizeBytes != null && sanitized.totalSizeBytes > 0L &&
                            sanitized.totalSizeBytes > query.maxSizeBytes
                        ) {
                            continue
                        }
                        if (!query.includeGated && sanitized.gated) {
                            continue
                        }
                        collected.putIfAbsent(sanitized.modelKey, sanitized)
                    }
                }
            }
        }

        return AggregatedDiscoveryResult(
            models = collected.values.toList(),
            nextCursorsByRepository = nextCursors,
            hasMore = nextCursors.values.any { !it.isNullOrBlank() },
            warnings = warnings,
            errorsByRepository = errors,
        )
    }

    suspend fun getModelDetails(
        repositoryId: String,
        repoId: String,
        revision: String? = null,
    ): DiscoveryResult<DiscoveredModel> {
        val adapter = getAdapter(repositoryId)
            ?: return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("Unknown repository '$repositoryId'"))
        if (!adapter.supportsCapability(AdapterCapability.MODEL_DETAILS)) {
            return DiscoveryResult.Failure(DiscoveryError.UnsupportedCapability(AdapterCapability.MODEL_DETAILS))
        }
        return when (val result = adapter.getModelDetails(repoId, revision)) {
            is DiscoveryResult.Failure -> result
            is DiscoveryResult.Success -> {
                val sanitized = sanitizeModel(result.value)
                    ?: return DiscoveryResult.Failure(
                        DiscoveryError.MalformedMetadata("Model metadata failed safety sanitization"),
                    )
                DiscoveryResult.Success(sanitized)
            }
        }
    }

    suspend fun listFiles(
        repositoryId: String,
        repoId: String,
        revision: String,
    ): DiscoveryResult<List<DiscoveredFile>> {
        val adapter = getAdapter(repositoryId)
            ?: return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("Unknown repository '$repositoryId'"))
        if (!adapter.supportsCapability(AdapterCapability.FILE_LISTING)) {
            return DiscoveryResult.Failure(DiscoveryError.UnsupportedCapability(AdapterCapability.FILE_LISTING))
        }
        return when (val result = adapter.listFiles(repoId, revision)) {
            is DiscoveryResult.Failure -> result
            is DiscoveryResult.Success -> {
                val warnings = mutableListOf<String>()
                val sanitizedFiles = result.value.mapNotNull { sanitizeFile(it, result.value.firstOrNull()?.localSafUri != null, warnings) }
                DiscoveryResult.Success(sanitizedFiles)
            }
        }
    }

    suspend fun resolveDownloadUrl(
        repositoryId: String,
        repoId: String,
        revision: String,
        relativePath: String,
    ): DiscoveryResult<String> {
        val adapter = getAdapter(repositoryId)
            ?: return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("Unknown repository '$repositoryId'"))
        if (!adapter.supportsCapability(AdapterCapability.DOWNLOAD_RESOLUTION)) {
            return DiscoveryResult.Failure(DiscoveryError.UnsupportedCapability(AdapterCapability.DOWNLOAD_RESOLUTION))
        }
        val pathCheck = PathSafetyValidator.validateRelativePath(relativePath, requireAllowedModelExtension = true)
        if (pathCheck is ValidationResult.Invalid) {
            return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata(pathCheck.reason))
        }
        return when (val result = adapter.resolveDownloadUrl(repoId, revision, relativePath)) {
            is DiscoveryResult.Failure -> result
            is DiscoveryResult.Success -> {
                val url = result.value.trim()
                val validation = validateRemoteUrl(url)
                if (validation is ValidationResult.Invalid) {
                    DiscoveryResult.Failure(DiscoveryError.UnsafeUrlRejected(validation.reason))
                } else {
                    DiscoveryResult.Success(url)
                }
            }
        }
    }

    /**
     * Validates and sanitizes an untrusted [DiscoveredModel] returned by any repository adapter.
     * Returns `null` if required invariants fail (unsafe key, non-HTTPS sourceUrl on remote repo,
     * empty pinned revision on remote repo).
     */
    fun sanitizeModel(raw: DiscoveredModel): DiscoveredModel? {
        val key = sanitizeText(raw.modelKey, MAX_KEY_LEN)
        if (PathSafetyValidator.validateModelKey(key) !is ValidationResult.Valid) {
            return null
        }
        val isLocal = raw.sourceType == ModelSourceType.LOCAL_SAF
        val cleanRevision = sanitizeText(raw.pinnedRevision, MAX_REVISION_LEN)
        if (!isLocal && cleanRevision.isEmpty()) {
            return null
        }

        val cleanSourceUrl = raw.sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSourceUrl != null && !isLocal && validateRemoteUrl(cleanSourceUrl) !is ValidationResult.Valid) {
            return null
        }

        val warnings = raw.warnings.map { sanitizeText(it, MAX_WARNING_LEN) }.toMutableList()
        val safeFiles = raw.files.mapNotNull { sanitizeFile(it, isLocal, warnings) }
        if (raw.files.isNotEmpty() && safeFiles.isEmpty()) {
            // Every file was rejected by safety checks (e.g., all .so/.sh or bad URLs)
            return null
        }

        val computedTotal = safeFiles.filter { it.sizeBytes > 0L }.sumOf { it.sizeBytes }
        val (finalTotal, finalSizeConfidence) = when {
            safeFiles.isNotEmpty() && safeFiles.all { it.sizeBytes > 0L && it.sizeConfidence == DataConfidence.VERIFIED } ->
                computedTotal to DataConfidence.VERIFIED
            computedTotal > 0L -> computedTotal to DataConfidence.ESTIMATED
            raw.totalSizeBytes > 0L -> raw.totalSizeBytes to DataConfidence.ESTIMATED
            else -> 0L to DataConfidence.UNKNOWN
        }

        val cleanFormat = sanitizeText(raw.format, 32).lowercase(Locale.ROOT).ifEmpty { "unknown" }
        return raw.copy(
            modelKey = key,
            repoId = sanitizeText(raw.repoId, MAX_REPO_ID_LEN),
            publisher = sanitizeText(raw.publisher, MAX_LABEL_LEN).ifEmpty { "unknown" },
            displayName = sanitizeText(raw.displayName, MAX_TITLE_LEN).ifEmpty { key },
            description = sanitizeText(raw.description, MAX_DESCRIPTION_LEN),
            pinnedRevision = cleanRevision,
            architecture = sanitizeText(raw.architecture, 64).ifEmpty { "unknown" },
            parameterCount = raw.parameterCount?.let { sanitizeText(it, 32).ifEmpty { null } },
            format = cleanFormat,
            quantization = raw.quantization?.let { sanitizeText(it, 32).ifEmpty { null } },
            licenseId = raw.licenseId?.let { sanitizeText(it, 64).ifEmpty { null } },
            licenseUrl = raw.licenseUrl?.trim()?.takeIf {
                it.isNotEmpty() && validateRemoteUrl(it) is ValidationResult.Valid
            },
            tags = raw.tags.map { sanitizeText(it, 48) }.filter { it.isNotEmpty() }.take(32),
            files = safeFiles,
            totalSizeBytes = finalTotal,
            sizeConfidence = finalSizeConfidence,
            sourceUrl = cleanSourceUrl,
            warnings = warnings.take(MAX_WARNINGS),
        )
    }

    private fun sanitizeFile(
        raw: DiscoveredFile,
        isLocal: Boolean,
        warnings: MutableList<String>,
    ): DiscoveredFile? {
        val cleanPath = raw.relativePath.trim()
        val pathCheck = PathSafetyValidator.validateRelativePath(cleanPath, requireAllowedModelExtension = true)
        if (pathCheck is ValidationResult.Invalid) {
            warnings += "Rejected unsafe file '$cleanPath': ${pathCheck.reason}"
            return null
        }

        if (raw.sizeBytes < 0L) {
            warnings += "Rejected file '$cleanPath': negative file size"
            return null
        }

        val cleanUrl = raw.downloadUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanUrl != null && !isLocal && validateRemoteUrl(cleanUrl) !is ValidationResult.Valid) {
            warnings += "Rejected file '$cleanPath': download URL is not valid HTTPS"
            return null
        }

        val normalizedSha = HashVerifier.normalizeSha256(raw.sha256)
        val (sha, hashSource) = if (normalizedSha != null) {
            normalizedSha to raw.hashSource
        } else {
            if (!raw.sha256.isNullOrBlank()) {
                warnings += "Ignored malformed SHA-256 metadata for '$cleanPath'"
            }
            null to HashSource.NONE
        }

        val cleanDisplayName = sanitizeText(raw.displayName, MAX_TITLE_LEN)
            .ifEmpty { cleanPath.substringAfterLast('/') }

        return raw.copy(
            relativePath = cleanPath,
            displayName = cleanDisplayName,
            sha256 = sha,
            hashSource = hashSource,
            downloadUrl = cleanUrl,
            format = sanitizeText(raw.format, 32).lowercase(Locale.ROOT)
                .ifEmpty { cleanPath.substringAfterLast('.', "unknown").lowercase(Locale.ROOT) },
            quantization = raw.quantization?.let { sanitizeText(it, 32).ifEmpty { null } },
            localSafUri = raw.localSafUri?.trim()?.takeIf { it.startsWith("content://", ignoreCase = true) },
        )
    }

    private fun validateRemoteUrl(url: String): ValidationResult {
        val strict = PathSafetyValidator.validateRepositoryUrl(url)
        if (strict is ValidationResult.Valid) return strict
        if (allowLoopbackHttpForTests && isLoopbackHttpUrl(url)) {
            return ValidationResult.Valid
        }
        return strict
    }

    companion object {
        private const val MAX_KEY_LEN = 128
        private const val MAX_REPO_ID_LEN = 180
        private const val MAX_REVISION_LEN = 128
        private const val MAX_LABEL_LEN = 120
        private const val MAX_TITLE_LEN = 160
        private const val MAX_DESCRIPTION_LEN = 2000
        private const val MAX_WARNING_LEN = 300
        private const val MAX_WARNINGS = 20
        private val CONTROL_CHARS = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")

        fun sanitizeText(input: String, maxLen: Int): String =
            input.replace(CONTROL_CHARS, "").trim().take(maxLen)

        internal fun isLoopbackHttpUrl(rawUrl: String): Boolean {
            return try {
                val uri = java.net.URI(rawUrl.trim())
                val host = uri.host?.lowercase(Locale.ROOT)
                uri.scheme?.lowercase(Locale.ROOT) == "http" &&
                    (host == "127.0.0.1" || host == "localhost" || host == "::1") &&
                    uri.userInfo == null
            } catch (_: Exception) {
                false
            }
        }
    }
}
