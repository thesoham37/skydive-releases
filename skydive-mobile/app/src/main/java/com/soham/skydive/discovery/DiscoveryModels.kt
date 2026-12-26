package com.soham.skydive.discovery

import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.ValidationResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.Locale

/**
 * Explicit capability contract declared by each [ModelRepositoryAdapter].
 * Callers must inspect [ModelRepositoryAdapter.capabilities] rather than assuming
 * all repositories support search, pagination, revisions, or auth.
 */
enum class AdapterCapability {
    SEARCH,
    MODEL_DETAILS,
    REVISIONS,
    FILE_LISTING,
    METADATA,
    DOWNLOAD_RESOLUTION,
    PAGINATION,
    AUTH,
    LICENSE_METADATA,
}

enum class ModelSourceType {
    HUGGING_FACE,
    GENERIC_REGISTRY,
    LOCAL_SAF,
}

/**
 * Distinguishes verified facts provided by a repository/local check from estimates
 * or missing metadata.
 */
enum class DataConfidence {
    VERIFIED,
    ESTIMATED,
    UNKNOWN,
}

enum class HashSource {
    PUBLISHER_SHA256,
    LOCAL_COMPUTED_ONLY,
    NONE,
}

enum class DiscoverySortOption {
    RELEVANCE,
    DOWNLOADS,
    LAST_MODIFIED,
    NAME,
}

data class DiscoveredFile(
    val relativePath: String,
    val displayName: String,
    val sizeBytes: Long,
    val sizeConfidence: DataConfidence,
    val sha256: String? = null,
    val hashSource: HashSource = HashSource.NONE,
    val downloadUrl: String? = null,
    val isRequired: Boolean = true,
    val mimeType: String? = null,
    val format: String = "gguf",
    val quantization: String? = null,
    val localSafUri: String? = null,
)

data class DiscoveredModel(
    val modelKey: String,
    val repoId: String,
    val repositoryId: String,
    val sourceType: ModelSourceType,
    val publisher: String,
    val displayName: String,
    val description: String = "",
    val pinnedRevision: String,
    val revisionPinned: Boolean,
    val architecture: String = "unknown",
    val parameterCount: String? = null,
    val parameterCountConfidence: DataConfidence = DataConfidence.UNKNOWN,
    val format: String = "gguf",
    val quantization: String? = null,
    val licenseId: String? = null,
    val licenseUrl: String? = null,
    val tags: List<String> = emptyList(),
    val files: List<DiscoveredFile> = emptyList(),
    val totalSizeBytes: Long = 0L,
    val sizeConfidence: DataConfidence = DataConfidence.UNKNOWN,
    val metadataConfidence: DataConfidence = DataConfidence.UNKNOWN,
    val sourceUrl: String? = null,
    val requiresAuth: Boolean = false,
    val gated: Boolean = false,
    val downloadsCount: Long? = null,
    val lastModifiedEpochMs: Long? = null,
    val warnings: List<String> = emptyList(),
)

data class DiscoveryQuery(
    val query: String = "",
    val formatFilter: String? = "gguf",
    val maxSizeBytes: Long? = null,
    val pageSize: Int = 20,
    val cursor: String? = null,
    val sortBy: DiscoverySortOption = DiscoverySortOption.DOWNLOADS,
    val repositoryId: String? = null,
    val includeGated: Boolean = false,
)

data class DiscoveryPage(
    val models: List<DiscoveredModel>,
    val nextCursor: String? = null,
    val hasMore: Boolean = nextCursor != null,
    val sourceType: ModelSourceType,
    val repositoryId: String,
    val totalEstimated: Int? = null,
    val warnings: List<String> = emptyList(),
    val fetchedAtEpochMs: Long = System.currentTimeMillis(),
)

sealed class DiscoveryError {
    data class NetworkUnavailable(val message: String = "Network unavailable") : DiscoveryError()
    data class RateLimited(
        val retryAfterSeconds: Long?,
        val message: String = "Repository rate limit reached",
    ) : DiscoveryError()
    data class HttpError(val code: Int, val message: String) : DiscoveryError()
    data class MalformedMetadata(val reason: String) : DiscoveryError()
    data class UnsafeUrlRejected(val reason: String) : DiscoveryError()
    data class AuthRequired(val message: String = "Authentication required for this repository or model") : DiscoveryError()
    data class UnsupportedCapability(val capability: AdapterCapability) : DiscoveryError()
    data object Cancelled : DiscoveryError()
    data class IoFailure(val message: String) : DiscoveryError()

    fun summaryMessage(): String = when (this) {
        is NetworkUnavailable -> message
        is RateLimited -> if (retryAfterSeconds != null) "$message (retry after ${retryAfterSeconds}s)" else message
        is HttpError -> "HTTP $code: $message"
        is MalformedMetadata -> "Malformed metadata: $reason"
        is UnsafeUrlRejected -> "Rejected unsafe URL: $reason"
        is AuthRequired -> message
        is UnsupportedCapability -> "Adapter does not support ${capability.name}"
        Cancelled -> "Discovery cancelled"
        is IoFailure -> message
    }
}

sealed class DiscoveryResult<out T> {
    data class Success<T>(val value: T) : DiscoveryResult<T>()
    data class Failure(val error: DiscoveryError) : DiscoveryResult<Nothing>()

    val isSuccess: Boolean get() = this is Success
    fun getOrNull(): T? = (this as? Success)?.value
}

/**
 * Provider-neutral repository adapter interface.
 *
 * Security invariants:
 * - Treat ALL remote and local metadata as untrusted input.
 * - Never execute scripts, download native libraries, or resolve non-HTTPS remote URLs.
 * - Honor rate limits via [RateLimitTracker].
 */
interface ModelRepositoryAdapter {
    val repositoryId: String
    val displayName: String
    val sourceType: ModelSourceType
    val capabilities: Set<AdapterCapability>

    fun supportsCapability(capability: AdapterCapability): Boolean = capability in capabilities

    suspend fun search(query: DiscoveryQuery): DiscoveryResult<DiscoveryPage>

    suspend fun getModelDetails(repoId: String, revision: String? = null): DiscoveryResult<DiscoveredModel>

    suspend fun listRevisions(repoId: String): DiscoveryResult<List<String>>

    suspend fun listFiles(repoId: String, revision: String): DiscoveryResult<List<DiscoveredFile>>

    suspend fun resolveDownloadUrl(
        repoId: String,
        revision: String,
        relativePath: String,
    ): DiscoveryResult<String>
}

/**
 * Per-adapter rate-limit coordinator honoring minimum request spacing and server `Retry-After`.
 */
class RateLimitTracker(
    private val minIntervalMs: Long = 200L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutex = Mutex()
    private var lastRequestMs: Long = 0L
    private var blockedUntilMs: Long = 0L

    suspend fun awaitSlot() {
        val waitMs = mutex.withLock {
            val now = clockMs()
            val earliest = maxOf(blockedUntilMs, if (lastRequestMs > 0L) lastRequestMs + minIntervalMs else now)
            val delayNeeded = (earliest - now).coerceAtLeast(0L)
            lastRequestMs = now + delayNeeded
            delayNeeded
        }
        if (waitMs > 0L) {
            sleeper(waitMs)
        }
    }

    suspend fun recordRateLimit(retryAfterSeconds: Long?) {
        val durationMs = ((retryAfterSeconds ?: 1L).coerceIn(1L, MAX_RETRY_AFTER_SECONDS)) * 1000L
        mutex.withLock {
            val candidate = clockMs() + durationMs
            if (candidate > blockedUntilMs) {
                blockedUntilMs = candidate
            }
        }
    }

    suspend fun remainingBlockMs(): Long = mutex.withLock {
        (blockedUntilMs - clockMs()).coerceAtLeast(0L)
    }

    companion object {
        const val MAX_RETRY_AFTER_SECONDS = 300L
    }
}

object DiscoveryKeyBuilder {
    private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")
    private val COLLAPSE_DASH = Regex("-{2,}")

    /**
     * Generates a deterministic, path-safe model key that satisfies [PathSafetyValidator.validateModelKey].
     */
    fun buildModelKey(
        sourceType: ModelSourceType,
        repoId: String,
        revision: String,
    ): String {
        val prefix = when (sourceType) {
            ModelSourceType.HUGGING_FACE -> "hf"
            ModelSourceType.GENERIC_REGISTRY -> "reg"
            ModelSourceType.LOCAL_SAF -> "saf"
        }
        val cleanRepo = repoId
            .replace('/', '-')
            .replace(UNSAFE_CHARS, "-")
            .replace("..", "-")
            .replace(COLLAPSE_DASH, "-")
            .trim('-', '.')
            .lowercase(Locale.ROOT)
            .ifEmpty { "model" }
            .take(64)

        val cleanRev = revision
            .replace(UNSAFE_CHARS, "")
            .replace("..", "")
            .lowercase(Locale.ROOT)
            .take(12)
            .ifEmpty { shortHash("$sourceType:$repoId:$revision") }

        val candidate = "$prefix-$cleanRepo-$cleanRev".take(120)
        return if (PathSafetyValidator.validateModelKey(candidate) is ValidationResult.Valid) {
            candidate
        } else {
            "$prefix-${shortHash("$repoId:$revision")}"
        }
    }

    fun inferQuantizationFromFilename(fileName: String): String? {
        val match = QUANTIZATION_REGEX.find(fileName.uppercase(Locale.ROOT))
        return match?.groupValues?.get(1)
    }

    fun inferParameterCountFromText(text: String): String? {
        val match = PARAM_COUNT_REGEX.find(text)
        return match?.groupValues?.get(1)?.uppercase(Locale.ROOT)
    }

    fun shortHash(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    private val QUANTIZATION_REGEX = Regex(
        """(?i)(?:^|[^A-Z0-9])(IQ[1-4]_(?:XXS|XS|S|M|NL)|Q[2-8]_(?:K(?:_[SML])?|0|1)|F16|F32|BF16|FP16)(?:$|[^A-Z0-9])""",
    )
    private val PARAM_COUNT_REGEX = Regex(
        """(?i)(?:^|[^A-Za-z0-9])(\d+(?:\.\d+)?[BM])(?:$|[^A-Za-z0-9])""",
    )
}
