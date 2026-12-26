package com.soham.skydive.discovery

import com.soham.skydive.security.HashVerifier
import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.ValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Official Hugging Face Hub REST API repository adapter (`full` flavor ONLY).
 *
 * Endpoints used:
 * - `GET {baseUrl}/api/models?search=...&filter=gguf&sort=...&direction=-1&limit=...&full=true`
 * - `GET {baseUrl}/api/models/{repoId}?blobs=true`
 * - `GET {baseUrl}/api/models/{repoId}/revision/{rev}?blobs=true`
 * - Download URL: `{baseUrl}/{repoId}/resolve/{rev}/{relativePath}`
 *
 * Security invariants:
 * - Strictly enforces HTTPS (unless [allowLoopbackHttpForTests] is explicitly set for local MockWebServer).
 * - Never follows non-HTTPS redirects.
 * - Caps response JSON size at [MAX_JSON_BODY_BYTES] to protect low-RAM devices.
 * - Treats all returned metadata, filenames, hashes, and URLs as untrusted input.
 * - Honors HTTP `429` + `Retry-After` via [RateLimitTracker].
 */
class HuggingFaceRepositoryAdapter(
    private val baseUrl: String = DEFAULT_BASE_URL,
    override val repositoryId: String = DEFAULT_REPOSITORY_ID,
    override val displayName: String = "Hugging Face Hub",
    private val authTokenProvider: (() -> String?)? = null,
    private val okHttpClient: OkHttpClient = defaultHttpClient(),
    private val rateLimitTracker: RateLimitTracker = RateLimitTracker(minIntervalMs = 200L),
    private val allowLoopbackHttpForTests: Boolean = false,
) : ModelRepositoryAdapter {

    init {
        val check = validateUrl(baseUrl)
        require(check is ValidationResult.Valid) {
            "Invalid Hugging Face base URL: ${(check as ValidationResult.Invalid).reason}"
        }
    }

    private val normalizedBaseUrl = baseUrl.trimEnd('/')
    private val baseUri = URI(normalizedBaseUrl)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    override val sourceType: ModelSourceType = ModelSourceType.HUGGING_FACE

    override val capabilities: Set<AdapterCapability> = setOf(
        AdapterCapability.SEARCH,
        AdapterCapability.MODEL_DETAILS,
        AdapterCapability.REVISIONS,
        AdapterCapability.FILE_LISTING,
        AdapterCapability.METADATA,
        AdapterCapability.DOWNLOAD_RESOLUTION,
        AdapterCapability.PAGINATION,
        AdapterCapability.AUTH,
        AdapterCapability.LICENSE_METADATA,
    )

    override suspend fun search(query: DiscoveryQuery): DiscoveryResult<DiscoveryPage> = withContext(Dispatchers.IO) {
        val targetUrl = if (!query.cursor.isNullOrBlank()) {
            val cursorUrl = query.cursor.trim()
            val cursorValidation = validateSameOriginUrl(cursorUrl)
            if (cursorValidation is ValidationResult.Invalid) {
                return@withContext DiscoveryResult.Failure(
                    DiscoveryError.UnsafeUrlRejected("Rejected pagination cursor: ${cursorValidation.reason}"),
                )
            }
            cursorUrl
        } else {
            val parsedBase = "$normalizedBaseUrl/api/models".toHttpUrlOrNull()
                ?: return@withContext DiscoveryResult.Failure(DiscoveryError.UnsafeUrlRejected("Malformed search URL"))
            parsedBase.newBuilder().apply {
                if (query.query.isNotBlank()) addQueryParameter("search", query.query.trim().take(120))
                if (!query.formatFilter.isNullOrBlank()) addQueryParameter("filter", query.formatFilter.trim().lowercase(Locale.ROOT))
                val sort = when (query.sortBy) {
                    DiscoverySortOption.DOWNLOADS -> "downloads"
                    DiscoverySortOption.LAST_MODIFIED -> "lastModified"
                    DiscoverySortOption.RELEVANCE, DiscoverySortOption.NAME -> "downloads"
                }
                addQueryParameter("sort", sort)
                addQueryParameter("direction", "-1")
                addQueryParameter("limit", query.pageSize.coerceIn(1, 50).toString())
                addQueryParameter("full", "true")
            }.build().toString()
        }

        val response = executeGetWithRedirects(targetUrl)
        if (response is DiscoveryResult.Failure) return@withContext response
        val http = (response as DiscoveryResult.Success).value

        val element = parseJsonSafely(http.body)
            ?: return@withContext DiscoveryResult.Failure(
                DiscoveryError.MalformedMetadata("Expected valid JSON array from Hugging Face search API"),
            )
        val array = (element as? JsonArray)
            ?: return@withContext DiscoveryResult.Failure(
                DiscoveryError.MalformedMetadata("Search response root is not a JSON array"),
            )

        val warnings = mutableListOf<String>()
        val models = array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            parseModelObject(obj, includeNonGguf = query.formatFilter != "gguf", warnings = warnings)
        }

        val nextCursor = extractNextLinkUrl(http.linkHeader)?.takeIf { url ->
            validateSameOriginUrl(url) is ValidationResult.Valid
        }

        DiscoveryResult.Success(
            DiscoveryPage(
                models = models,
                nextCursor = nextCursor,
                hasMore = nextCursor != null,
                sourceType = sourceType,
                repositoryId = repositoryId,
                warnings = warnings,
            ),
        )
    }

    override suspend fun getModelDetails(repoId: String, revision: String?): DiscoveryResult<DiscoveredModel> =
        withContext(Dispatchers.IO) {
            val encodedRepo = encodeRepoId(repoId)
                ?: return@withContext DiscoveryResult.Failure(
                    DiscoveryError.MalformedMetadata("Invalid Hugging Face repository ID '$repoId'"),
                )

            val url = if (!revision.isNullOrBlank()) {
                val cleanRev = revision.trim()
                if (!isSafeRevisionToken(cleanRev)) {
                    return@withContext DiscoveryResult.Failure(
                        DiscoveryError.MalformedMetadata("Invalid revision identifier '$cleanRev'"),
                    )
                }
                "$normalizedBaseUrl/api/models/$encodedRepo/revision/${urlEncodeSegment(cleanRev)}?blobs=true"
            } else {
                "$normalizedBaseUrl/api/models/$encodedRepo?blobs=true"
            }

            val response = executeGetWithRedirects(url)
            if (response is DiscoveryResult.Failure) return@withContext response
            val http = (response as DiscoveryResult.Success).value

            val obj = parseJsonSafely(http.body) as? JsonObject
                ?: return@withContext DiscoveryResult.Failure(
                    DiscoveryError.MalformedMetadata("Expected valid JSON object from Hugging Face model API"),
                )

            val warnings = mutableListOf<String>()
            val parsed = parseModelObject(obj, includeNonGguf = false, warnings = warnings)
                ?: return@withContext DiscoveryResult.Failure(
                    DiscoveryError.MalformedMetadata("Model details missing required repository ID or revision"),
                )

            DiscoveryResult.Success(parsed)
        }

    override suspend fun listRevisions(repoId: String): DiscoveryResult<List<String>> =
        withContext(Dispatchers.IO) {
            when (val details = getModelDetails(repoId, revision = null)) {
                is DiscoveryResult.Failure -> details
                is DiscoveryResult.Success -> {
                    val rev = details.value.pinnedRevision
                    DiscoveryResult.Success(if (rev.isNotBlank()) listOf(rev) else emptyList())
                }
            }
        }

    override suspend fun listFiles(repoId: String, revision: String): DiscoveryResult<List<DiscoveredFile>> =
        withContext(Dispatchers.IO) {
            when (val details = getModelDetails(repoId, revision)) {
                is DiscoveryResult.Failure -> details
                is DiscoveryResult.Success -> DiscoveryResult.Success(details.value.files)
            }
        }

    override suspend fun resolveDownloadUrl(
        repoId: String,
        revision: String,
        relativePath: String,
    ): DiscoveryResult<String> {
        val encodedRepo = encodeRepoId(repoId)
            ?: return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("Invalid repoId '$repoId'"))
        val cleanRev = revision.trim()
        if (!isSafeRevisionToken(cleanRev)) {
            return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("Invalid revision '$cleanRev'"))
        }
        val pathCheck = PathSafetyValidator.validateRelativePath(relativePath, requireAllowedModelExtension = true)
        if (pathCheck is ValidationResult.Invalid) {
            return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata(pathCheck.reason))
        }
        val encodedPath = relativePath.split('/').joinToString("/") { urlEncodeSegment(it) }
        val url = "$normalizedBaseUrl/$encodedRepo/resolve/${urlEncodeSegment(cleanRev)}/$encodedPath"
        val urlCheck = validateUrl(url)
        if (urlCheck is ValidationResult.Invalid) {
            return DiscoveryResult.Failure(DiscoveryError.UnsafeUrlRejected(urlCheck.reason))
        }
        return DiscoveryResult.Success(url)
    }

    private fun parseModelObject(
        obj: JsonObject,
        includeNonGguf: Boolean,
        warnings: MutableList<String>,
    ): DiscoveredModel? {
        val repoId = obj.stringOrNull("id") ?: obj.stringOrNull("modelId") ?: return null
        val cleanRepoId = ModelDiscoveryService.sanitizeText(repoId, 180)
        if (encodeRepoId(cleanRepoId) == null) {
            warnings += "Skipped repository with invalid ID format"
            return null
        }

        val sha = obj.stringOrNull("sha")?.trim().orEmpty()
        val revisionPinned = HEX_40.matches(sha.lowercase(Locale.ROOT))
        val effectiveRevision = when {
            revisionPinned -> sha.lowercase(Locale.ROOT)
            sha.isNotEmpty() && isSafeRevisionToken(sha) -> sha
            else -> "unpinned"
        }

        val publisher = cleanRepoId.substringBefore('/', missingDelimiterValue = obj.stringOrNull("author") ?: "unknown")
        val displayName = cleanRepoId.substringAfter('/', missingDelimiterValue = cleanRepoId)
        val tags = (obj["tags"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { it.isNotEmpty() }
            ?.take(64)
            .orEmpty()

        val cardLicense = (obj["cardData"] as? JsonObject)?.stringOrNull("license")
        val tagLicense = tags.firstOrNull { it.startsWith("license:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
        val licenseId = cardLicense?.trim()?.takeIf { it.isNotEmpty() } ?: tagLicense

        val gatedValue = obj["gated"]
        val isGated = when (gatedValue) {
            is JsonPrimitive -> gatedValue.booleanOrNull == true ||
                gatedValue.contentOrNull?.lowercase(Locale.ROOT) in setOf("auto", "manual", "true")
            else -> false
        }
        val isPrivate = (obj["private"] as? JsonPrimitive)?.booleanOrNull == true
        if (isPrivate) {
            warnings += "Private repository — requires an authorized Hugging Face access token"
        } else if (isGated) {
            warnings += "Gated repository — requires license acceptance on Hugging Face and an access token"
        }

        val siblings = (obj["siblings"] as? JsonArray).orEmpty()
        val parsedFiles = mutableListOf<DiscoveredFile>()
        for (siblingEl in siblings) {
            val sibling = siblingEl as? JsonObject ?: continue
            val rfilename = sibling.stringOrNull("rfilename")?.trim() ?: continue
            val ext = rfilename.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (!includeNonGguf && ext != "gguf") continue

            val pathCheck = PathSafetyValidator.validateRelativePath(rfilename, requireAllowedModelExtension = true)
            if (pathCheck is ValidationResult.Invalid) {
                warnings += "$cleanRepoId: skipped unsafe file '$rfilename' (${pathCheck.reason})"
                continue
            }

            val lfsObj = sibling["lfs"] as? JsonObject
            val sizeBytes = sibling.longOrNull("size")
                ?: lfsObj?.longOrNull("size")
                ?: -1L
            val rawSha = lfsObj?.stringOrNull("sha256") ?: lfsObj?.stringOrNull("oid")
            val normalizedSha = HashVerifier.normalizeSha256(rawSha)

            val encodedRepo = encodeRepoId(cleanRepoId) ?: continue
            val encodedPath = rfilename.split('/').joinToString("/") { urlEncodeSegment(it) }
            val downloadUrl = if (revisionPinned || effectiveRevision != "unpinned") {
                "$normalizedBaseUrl/$encodedRepo/resolve/${urlEncodeSegment(effectiveRevision)}/$encodedPath"
            } else {
                null
            }

            parsedFiles += DiscoveredFile(
                relativePath = rfilename,
                displayName = rfilename.substringAfterLast('/'),
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                sizeConfidence = if (sizeBytes > 0L) DataConfidence.VERIFIED else DataConfidence.UNKNOWN,
                sha256 = normalizedSha,
                hashSource = if (normalizedSha != null) HashSource.PUBLISHER_SHA256 else HashSource.NONE,
                downloadUrl = downloadUrl?.takeIf { validateUrl(it) is ValidationResult.Valid },
                isRequired = true,
                format = ext.ifEmpty { "unknown" },
                quantization = DiscoveryKeyBuilder.inferQuantizationFromFilename(rfilename),
            )
        }

        val allSizesVerified = parsedFiles.isNotEmpty() &&
            parsedFiles.all { it.sizeBytes > 0L && it.sizeConfidence == DataConfidence.VERIFIED }
        val totalSize = parsedFiles.sumOf { it.sizeBytes }
        val inferredArch = inferArchitecture(cleanRepoId, tags, obj)
        val inferredParam = DiscoveryKeyBuilder.inferParameterCountFromText("$cleanRepoId ${tags.joinToString(" ")}")
        val sourceUrl = "$normalizedBaseUrl/${encodeRepoId(cleanRepoId)}"

        val modelKey = DiscoveryKeyBuilder.buildModelKey(
            sourceType = ModelSourceType.HUGGING_FACE,
            repoId = cleanRepoId,
            revision = effectiveRevision,
        )

        val description = (obj["cardData"] as? JsonObject)?.stringOrNull("base_model")
            ?.let { "Base model: $it" }
            ?: obj.stringOrNull("pipeline_tag")?.let { "Task: $it" }
            ?: ""

        return DiscoveredModel(
            modelKey = modelKey,
            repoId = cleanRepoId,
            repositoryId = repositoryId,
            sourceType = ModelSourceType.HUGGING_FACE,
            publisher = publisher,
            displayName = displayName,
            description = ModelDiscoveryService.sanitizeText(description, 500),
            pinnedRevision = effectiveRevision,
            revisionPinned = revisionPinned,
            architecture = inferredArch,
            parameterCount = inferredParam,
            parameterCountConfidence = if (inferredParam != null) DataConfidence.ESTIMATED else DataConfidence.UNKNOWN,
            format = if (parsedFiles.isNotEmpty()) parsedFiles.first().format else "gguf",
            quantization = parsedFiles.firstOrNull()?.quantization,
            licenseId = licenseId,
            licenseUrl = null,
            tags = tags.take(24),
            files = parsedFiles,
            totalSizeBytes = totalSize,
            sizeConfidence = when {
                allSizesVerified -> DataConfidence.VERIFIED
                totalSize > 0L -> DataConfidence.ESTIMATED
                else -> DataConfidence.UNKNOWN
            },
            metadataConfidence = if (revisionPinned) DataConfidence.VERIFIED else DataConfidence.ESTIMATED,
            sourceUrl = sourceUrl.takeIf { validateUrl(it) is ValidationResult.Valid },
            requiresAuth = isGated || isPrivate,
            gated = isGated,
            downloadsCount = obj.longOrNull("downloads"),
            lastModifiedEpochMs = parseIsoTimestampMs(obj.stringOrNull("lastModified")),
            warnings = warnings.take(10),
        )
    }

    private data class HttpPayload(val body: String, val linkHeader: String?)

    private suspend fun executeGetWithRedirects(initialUrl: String): DiscoveryResult<HttpPayload> {
        var currentUrl = initialUrl
        var redirects = 0

        while (redirects <= MAX_REDIRECTS) {
            val urlCheck = validateUrl(currentUrl)
            if (urlCheck is ValidationResult.Invalid) {
                return DiscoveryResult.Failure(DiscoveryError.UnsafeUrlRejected(urlCheck.reason))
            }

            rateLimitTracker.awaitSlot()

            val requestBuilder = Request.Builder()
                .url(currentUrl)
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)

            val token = authTokenProvider?.invoke()?.trim()
            // Only send auth header to the same origin (never leak tokens on cross-origin redirect!)
            if (!token.isNullOrEmpty() && isSameOrigin(currentUrl)) {
                requestBuilder.header("Authorization", "Bearer $token")
            }

            val call = okHttpClient.newCall(requestBuilder.build())
            val response = try {
                call.awaitResponse()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: IOException) {
                return DiscoveryResult.Failure(DiscoveryError.NetworkUnavailable(e.message ?: "Network I/O error"))
            }

            response.use { resp ->
                if (resp.code in REDIRECT_CODES) {
                    val location = resp.header("Location")?.trim()
                        ?: return DiscoveryResult.Failure(DiscoveryError.HttpError(resp.code, "Redirect missing Location header"))
                    val resolved = runCatching { URI(currentUrl).resolve(location).toString() }.getOrNull()
                        ?: return DiscoveryResult.Failure(DiscoveryError.UnsafeUrlRejected("Malformed redirect URL"))
                    val check = validateUrl(resolved)
                    if (check is ValidationResult.Invalid) {
                        return DiscoveryResult.Failure(
                            DiscoveryError.UnsafeUrlRejected("Blocked redirect to unsafe URL: ${check.reason}"),
                        )
                    }
                    currentUrl = resolved
                    redirects++
                    return@use
                }

                if (resp.code == 401 || resp.code == 403) {
                    return DiscoveryResult.Failure(
                        DiscoveryError.AuthRequired("Hugging Face returned HTTP ${resp.code}"),
                    )
                }

                if (resp.code == 429) {
                    val retryAfterSec = parseRetryAfterSeconds(resp.header("Retry-After"))
                    rateLimitTracker.recordRateLimit(retryAfterSec)
                    return DiscoveryResult.Failure(
                        DiscoveryError.RateLimited(retryAfterSeconds = retryAfterSec),
                    )
                }

                if (!resp.isSuccessful) {
                    return DiscoveryResult.Failure(
                        DiscoveryError.HttpError(resp.code, resp.message.ifBlank { "Request failed" }),
                    )
                }

                val body = resp.body ?: return DiscoveryResult.Failure(
                    DiscoveryError.MalformedMetadata("Empty response body"),
                )
                val declaredLen = body.contentLength()
                if (declaredLen > MAX_JSON_BODY_BYTES) {
                    return DiscoveryResult.Failure(
                        DiscoveryError.MalformedMetadata("Response exceeds maximum allowed JSON size ($MAX_JSON_BODY_BYTES bytes)"),
                    )
                }

                val text = try {
                    readBoundedUtf8(body.byteStream(), MAX_JSON_BODY_BYTES)
                } catch (e: IOException) {
                    return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata(e.message ?: "Oversized or unreadable response"))
                }

                return DiscoveryResult.Success(HttpPayload(text, resp.header("Link")))
            }
        }

        return DiscoveryResult.Failure(DiscoveryError.HttpError(310, "Too many redirects"))
    }

    private fun readBoundedUtf8(stream: java.io.InputStream, maxBytes: Long): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("JSON response exceeded $maxBytes bytes cap")
            }
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun parseJsonSafely(raw: String): JsonElement? = try {
        json.parseToJsonElement(raw)
    } catch (_: Exception) {
        null
    }

    private fun inferArchitecture(repoId: String, tags: List<String>, obj: JsonObject): String {
        val configArch = (obj["config"] as? JsonObject)
            ?.get("model_type")
            ?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?.lowercase(Locale.ROOT)
        if (!configArch.isNullOrBlank()) return configArch

        val haystack = "$repoId ${tags.joinToString(" ")}".lowercase(Locale.ROOT)
        return when {
            "qwen" in haystack -> "qwen2"
            "gemma" in haystack -> "gemma"
            "phi" in haystack -> "phi3"
            "mistral" in haystack -> "mistral"
            "smollm" in haystack -> "llama"
            "llama" in haystack -> "llama"
            else -> "unknown"
        }
    }

    private fun validateUrl(rawUrl: String): ValidationResult {
        val strict = PathSafetyValidator.validateRepositoryUrl(rawUrl)
        if (strict is ValidationResult.Valid) return strict
        if (allowLoopbackHttpForTests && ModelDiscoveryService.isLoopbackHttpUrl(rawUrl)) {
            return ValidationResult.Valid
        }
        return strict
    }

    private fun validateSameOriginUrl(rawUrl: String): ValidationResult {
        val check = validateUrl(rawUrl)
        if (check is ValidationResult.Invalid) return check
        if (!isSameOrigin(rawUrl)) {
            return ValidationResult.Invalid("Cross-origin URL rejected")
        }
        return ValidationResult.Valid
    }

    private fun isSameOrigin(rawUrl: String): Boolean {
        return try {
            val uri = URI(rawUrl)
            uri.scheme.equals(baseUri.scheme, ignoreCase = true) &&
                uri.host.equals(baseUri.host, ignoreCase = true) &&
                effectivePort(uri) == effectivePort(baseUri)
        } catch (_: Exception) {
            false
        }
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port != -1 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://huggingface.co"
        const val DEFAULT_REPOSITORY_ID = "hugging-face-hub"
        const val MAX_JSON_BODY_BYTES = 4L * 1024L * 1024L
        private const val MAX_REDIRECTS = 5
        private const val USER_AGENT = "SkydiveMobile/0.2.0-alpha (local-first-model-hub)"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val HEX_40 = Regex("^[0-9a-f]{40}$")
        private val SAFE_REPO_SEGMENT = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$")
        private val SAFE_REVISION = Regex("^[A-Za-z0-9._-]{1,128}$")
        private val NEXT_LINK_REGEX = Regex("""<([^>]+)>\s*;\s*rel\s*=\s*"?next"?""", RegexOption.IGNORE_CASE)

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()

        fun extractNextLinkUrl(linkHeader: String?): String? {
            if (linkHeader.isNullOrBlank()) return null
            return NEXT_LINK_REGEX.find(linkHeader)?.groupValues?.get(1)?.trim()
        }

        fun parseRetryAfterSeconds(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val trimmed = header.trim()
            trimmed.toLongOrNull()?.let { return it.coerceAtLeast(1L) }
            return try {
                val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }
                val date = fmt.parse(trimmed) ?: return null
                val deltaSec = (date.time - System.currentTimeMillis()) / 1000L
                deltaSec.coerceAtLeast(1L)
            } catch (_: Exception) {
                null
            }
        }

        private fun encodeRepoId(repoId: String): String? {
            val cleaned = repoId.trim()
            val parts = cleaned.split('/')
            if (parts.isEmpty() || parts.size > 2) return null
            if (parts.any { !SAFE_REPO_SEGMENT.matches(it) || it.contains("..") }) return null
            return parts.joinToString("/") { urlEncodeSegment(it) }
        }

        private fun isSafeRevisionToken(rev: String): Boolean =
            SAFE_REVISION.matches(rev) && !rev.contains("..")

        private fun urlEncodeSegment(segment: String): String =
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

        private fun parseIsoTimestampMs(raw: String?): Long? {
            if (raw.isNullOrBlank()) return null
            val patterns = listOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
            )
            for (pattern in patterns) {
                try {
                    val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                    return fmt.parse(raw.trim())?.time
                } catch (_: Exception) {
                    // try next pattern
                }
            }
            return null
        }

        private fun JsonObject.stringOrNull(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.longOrNull(key: String): Long? =
            (this[key] as? JsonPrimitive)?.longOrNull
    }
}

internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) {
                cont.resume(response)
            } else {
                response.close()
            }
        }
    })
}
