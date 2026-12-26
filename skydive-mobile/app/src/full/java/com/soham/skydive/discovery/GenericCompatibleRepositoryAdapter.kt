package com.soham.skydive.discovery

import com.soham.skydive.security.HashVerifier
import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.ValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.Locale

/**
 * Configurable adapter for documented HTTPS JSON model registries (`full` flavor ONLY).
 *
 * Expected JSON document (`schemaVersion == 1`):
 * ```json
 * {
 *   "schemaVersion": 1,
 *   "registryName": "Example Registry",
 *   "models": [
 *     {
 *       "repoId": "org/model-gguf",
 *       "displayName": "Model Name",
 *       "publisher": "org",
 *       "description": "Compact model",
 *       "revision": "pinned-sha-or-version",
 *       "architecture": "llama",
 *       "parameterCount": "1B",
 *       "format": "gguf",
 *       "quantization": "Q4_K_M",
 *       "license": "apache-2.0",
 *       "sourceUrl": "https://registry.example/models/org/model-gguf",
 *       "files": [
 *         {
 *           "relativePath": "model-q4_k_m.gguf",
 *           "downloadUrl": "https://registry.example/files/model-q4_k_m.gguf",
 *           "sizeBytes": 123456,
 *           "sha256": "64-hex-chars"
 *         }
 *       ]
 *     }
 *   ],
 *   "nextCursor": null
 * }
 * ```
 */
class GenericCompatibleRepositoryAdapter(
    override val repositoryId: String,
    override val displayName: String,
    private val indexUrl: String,
    private val authTokenProvider: (() -> String?)? = null,
    private val okHttpClient: OkHttpClient = HuggingFaceRepositoryAdapter.defaultHttpClient(),
    private val rateLimitTracker: RateLimitTracker = RateLimitTracker(minIntervalMs = 250L),
    private val allowLoopbackHttpForTests: Boolean = false,
) : ModelRepositoryAdapter {

    init {
        val check = validateUrl(indexUrl)
        require(check is ValidationResult.Valid) {
            "Invalid generic registry URL: ${(check as ValidationResult.Invalid).reason}"
        }
    }

    private val indexUri = URI(indexUrl.trim())
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    override val sourceType: ModelSourceType = ModelSourceType.GENERIC_REGISTRY

    override val capabilities: Set<AdapterCapability> = setOf(
        AdapterCapability.SEARCH,
        AdapterCapability.MODEL_DETAILS,
        AdapterCapability.FILE_LISTING,
        AdapterCapability.METADATA,
        AdapterCapability.DOWNLOAD_RESOLUTION,
        AdapterCapability.PAGINATION,
        AdapterCapability.AUTH,
        AdapterCapability.LICENSE_METADATA,
    )

    override suspend fun search(query: DiscoveryQuery): DiscoveryResult<DiscoveryPage> = withContext(Dispatchers.IO) {
        val targetUrl = if (!query.cursor.isNullOrBlank()) {
            val cursor = query.cursor.trim()
            val check = validateUrl(cursor)
            if (check is ValidationResult.Invalid) {
                return@withContext DiscoveryResult.Failure(DiscoveryError.UnsafeUrlRejected(check.reason))
            }
            cursor
        } else {
            indexUrl.trim()
        }

        val fetchResult = fetchCatalog(targetUrl)
        if (fetchResult is DiscoveryResult.Failure) return@withContext fetchResult
        val (models, nextCursor, warnings) = (fetchResult as DiscoveryResult.Success).value

        val q = query.query.trim().lowercase(Locale.ROOT)
        val filtered = models.filter { model ->
            val matchesText = q.isEmpty() ||
                model.displayName.lowercase(Locale.ROOT).contains(q) ||
                model.repoId.lowercase(Locale.ROOT).contains(q) ||
                model.description.lowercase(Locale.ROOT).contains(q)
            val matchesFormat = query.formatFilter.isNullOrBlank() ||
                model.format.equals(query.formatFilter.trim(), ignoreCase = true)
            val matchesSize = query.maxSizeBytes == null || model.totalSizeBytes <= 0L ||
                model.totalSizeBytes <= query.maxSizeBytes
            matchesText && matchesFormat && matchesSize
        }.take(query.pageSize.coerceIn(1, 100))

        DiscoveryResult.Success(
            DiscoveryPage(
                models = filtered,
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
            val fetchResult = fetchCatalog(indexUrl.trim())
            if (fetchResult is DiscoveryResult.Failure) return@withContext fetchResult
            val (models, _, _) = (fetchResult as DiscoveryResult.Success).value
            val match = models.firstOrNull {
                it.repoId.equals(repoId.trim(), ignoreCase = true) &&
                    (revision.isNullOrBlank() || it.pinnedRevision == revision.trim())
            } ?: return@withContext DiscoveryResult.Failure(
                DiscoveryError.HttpError(404, "Model '$repoId' not found in registry '$displayName'"),
            )
            DiscoveryResult.Success(match)
        }

    override suspend fun listRevisions(repoId: String): DiscoveryResult<List<String>> =
        withContext(Dispatchers.IO) {
            val fetchResult = fetchCatalog(indexUrl.trim())
            if (fetchResult is DiscoveryResult.Failure) return@withContext fetchResult
            val (models, _, _) = (fetchResult as DiscoveryResult.Success).value
            val revs = models.filter { it.repoId.equals(repoId.trim(), ignoreCase = true) }
                .map { it.pinnedRevision }
                .distinct()
            DiscoveryResult.Success(revs)
        }

    override suspend fun listFiles(repoId: String, revision: String): DiscoveryResult<List<DiscoveredFile>> =
        when (val details = getModelDetails(repoId, revision)) {
            is DiscoveryResult.Success -> DiscoveryResult.Success(details.value.files)
            is DiscoveryResult.Failure -> details
        }

    override suspend fun resolveDownloadUrl(
        repoId: String,
        revision: String,
        relativePath: String,
    ): DiscoveryResult<String> = when (val details = getModelDetails(repoId, revision)) {
        is DiscoveryResult.Failure -> details
        is DiscoveryResult.Success -> {
            val file = details.value.files.firstOrNull { it.relativePath == relativePath }
                ?: return DiscoveryResult.Failure(DiscoveryError.HttpError(404, "File '$relativePath' not found"))
            val url = file.downloadUrl
                ?: return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("File has no download URL"))
            val check = validateUrl(url)
            if (check is ValidationResult.Invalid) {
                DiscoveryResult.Failure(DiscoveryError.UnsafeUrlRejected(check.reason))
            } else {
                DiscoveryResult.Success(url)
            }
        }
    }

    private data class ParsedCatalog(
        val models: List<DiscoveredModel>,
        val nextCursor: String?,
        val warnings: List<String>,
    )

    private suspend fun fetchCatalog(url: String): DiscoveryResult<ParsedCatalog> {
        rateLimitTracker.awaitSlot()
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", "SkydiveMobile/0.1 (generic-registry)")

        val token = authTokenProvider?.invoke()?.trim()
        if (!token.isNullOrEmpty() && isSameOrigin(url)) {
            requestBuilder.header("Authorization", "Bearer $token")
        }

        val response = try {
            okHttpClient.newCall(requestBuilder.build()).awaitResponse()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            return DiscoveryResult.Failure(DiscoveryError.NetworkUnavailable(e.message ?: "Registry network failure"))
        }

        response.use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                return DiscoveryResult.Failure(DiscoveryError.AuthRequired("Registry returned HTTP ${resp.code}"))
            }
            if (resp.code == 429) {
                val retryAfter = HuggingFaceRepositoryAdapter.parseRetryAfterSeconds(resp.header("Retry-After"))
                rateLimitTracker.recordRateLimit(retryAfter)
                return DiscoveryResult.Failure(DiscoveryError.RateLimited(retryAfter))
            }
            if (resp.code in 300..399) {
                return DiscoveryResult.Failure(
                    DiscoveryError.UnsafeUrlRejected("Unexpected redirect from registry endpoint (HTTP ${resp.code})"),
                )
            }
            if (!resp.isSuccessful) {
                return DiscoveryResult.Failure(DiscoveryError.HttpError(resp.code, resp.message))
            }
            val body = resp.body ?: return DiscoveryResult.Failure(
                DiscoveryError.MalformedMetadata("Empty registry response"),
            )
            if (body.contentLength() > MAX_JSON_BODY_BYTES) {
                return DiscoveryResult.Failure(
                    DiscoveryError.MalformedMetadata("Registry JSON exceeds maximum size limit"),
                )
            }
            val rawText = try {
                readBoundedUtf8(body.byteStream(), MAX_JSON_BODY_BYTES)
            } catch (e: IOException) {
                return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata(e.message ?: "Failed reading registry JSON"))
            }
            return parseCatalogJson(rawText)
        }
    }

    private fun parseCatalogJson(raw: String): DiscoveryResult<ParsedCatalog> {
        val root = try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("Registry root must be a JSON object"))

        val schemaVersion = root.intOrNull("schemaVersion")
        if (schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            return DiscoveryResult.Failure(
                DiscoveryError.MalformedMetadata("Unsupported registry schemaVersion: $schemaVersion (expected $SUPPORTED_SCHEMA_VERSION)"),
            )
        }

        val modelsArray = root["models"] as? JsonArray
            ?: return DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("Registry missing 'models' array"))

        val warnings = mutableListOf<String>()
        val models = mutableListOf<DiscoveredModel>()

        for (item in modelsArray) {
            val obj = item as? JsonObject ?: continue
            val repoId = obj.stringOrNull("repoId")?.trim().orEmpty()
            val revision = obj.stringOrNull("revision")?.trim().orEmpty()
            if (repoId.isEmpty() || revision.isEmpty()) {
                warnings += "Skipped registry entry missing repoId or pinned revision"
                continue
            }

            val sourceUrl = obj.stringOrNull("sourceUrl")?.trim()
            if (sourceUrl != null && validateUrl(sourceUrl) is ValidationResult.Invalid) {
                warnings += "Skipped '$repoId': sourceUrl is not valid HTTPS"
                continue
            }

            val filesArray = obj["files"] as? JsonArray ?: continue
            val files = mutableListOf<DiscoveredFile>()
            for (fEl in filesArray) {
                val fObj = fEl as? JsonObject ?: continue
                val relPath = fObj.stringOrNull("relativePath")?.trim() ?: continue
                val downloadUrl = fObj.stringOrNull("downloadUrl")?.trim() ?: continue
                val sizeBytes = fObj.longOrNull("sizeBytes") ?: -1L
                val sha256Raw = fObj.stringOrNull("sha256")

                if (PathSafetyValidator.validateRelativePath(relPath, requireAllowedModelExtension = true) !is ValidationResult.Valid) {
                    warnings += "$repoId: rejected unsafe file '$relPath'"
                    continue
                }
                if (validateUrl(downloadUrl) !is ValidationResult.Valid) {
                    warnings += "$repoId: rejected non-HTTPS downloadUrl for '$relPath'"
                    continue
                }
                if (sizeBytes <= 0L) {
                    warnings += "$repoId: rejected invalid sizeBytes for '$relPath'"
                    continue
                }
                val normalizedSha = HashVerifier.normalizeSha256(sha256Raw)
                if (!sha256Raw.isNullOrBlank() && normalizedSha == null) {
                    warnings += "$repoId: ignored malformed sha256 for '$relPath'"
                }

                files += DiscoveredFile(
                    relativePath = relPath,
                    displayName = relPath.substringAfterLast('/'),
                    sizeBytes = sizeBytes,
                    sizeConfidence = DataConfidence.VERIFIED,
                    sha256 = normalizedSha,
                    hashSource = if (normalizedSha != null) HashSource.PUBLISHER_SHA256 else HashSource.NONE,
                    downloadUrl = downloadUrl,
                    isRequired = fObj.booleanOrNull("required") ?: true,
                    format = relPath.substringAfterLast('.', "unknown").lowercase(Locale.ROOT),
                    quantization = DiscoveryKeyBuilder.inferQuantizationFromFilename(relPath),
                )
            }

            if (files.isEmpty()) {
                warnings += "Skipped '$repoId': no valid model files remained after validation"
                continue
            }

            val totalBytes = files.sumOf { it.sizeBytes }
            val modelKey = DiscoveryKeyBuilder.buildModelKey(ModelSourceType.GENERIC_REGISTRY, repoId, revision)
            models += DiscoveredModel(
                modelKey = modelKey,
                repoId = repoId,
                repositoryId = repositoryId,
                sourceType = ModelSourceType.GENERIC_REGISTRY,
                publisher = obj.stringOrNull("publisher")?.trim().orEmpty().ifEmpty { "unknown" },
                displayName = obj.stringOrNull("displayName")?.trim().orEmpty().ifEmpty { repoId },
                description = obj.stringOrNull("description")?.trim().orEmpty(),
                pinnedRevision = revision,
                revisionPinned = true,
                architecture = obj.stringOrNull("architecture")?.trim().orEmpty().ifEmpty { "unknown" },
                parameterCount = obj.stringOrNull("parameterCount")?.trim()?.takeIf { it.isNotEmpty() },
                parameterCountConfidence = if (!obj.stringOrNull("parameterCount").isNullOrBlank()) DataConfidence.ESTIMATED else DataConfidence.UNKNOWN,
                format = obj.stringOrNull("format")?.trim()?.lowercase(Locale.ROOT).orEmpty().ifEmpty { files.first().format },
                quantization = obj.stringOrNull("quantization")?.trim()?.takeIf { it.isNotEmpty() } ?: files.first().quantization,
                licenseId = obj.stringOrNull("license")?.trim()?.takeIf { it.isNotEmpty() },
                files = files,
                totalSizeBytes = totalBytes,
                sizeConfidence = DataConfidence.VERIFIED,
                metadataConfidence = DataConfidence.VERIFIED,
                sourceUrl = sourceUrl,
            )
        }

        val nextCursor = root.stringOrNull("nextCursor")?.trim()?.takeIf {
            it.isNotEmpty() && validateUrl(it) is ValidationResult.Valid
        }

        return DiscoveryResult.Success(ParsedCatalog(models, nextCursor, warnings))
    }

    private fun readBoundedUtf8(stream: java.io.InputStream, maxBytes: Long): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) throw IOException("JSON exceeds $maxBytes bytes cap")
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun validateUrl(rawUrl: String): ValidationResult {
        val strict = PathSafetyValidator.validateRepositoryUrl(rawUrl)
        if (strict is ValidationResult.Valid) return strict
        if (allowLoopbackHttpForTests && ModelDiscoveryService.isLoopbackHttpUrl(rawUrl)) {
            return ValidationResult.Valid
        }
        return strict
    }

    private fun isSameOrigin(rawUrl: String): Boolean = try {
        val uri = URI(rawUrl)
        uri.scheme.equals(indexUri.scheme, ignoreCase = true) &&
            uri.host.equals(indexUri.host, ignoreCase = true) &&
            uri.port == indexUri.port
    } catch (_: Exception) {
        false
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.intOrNull(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    companion object {
        const val SUPPORTED_SCHEMA_VERSION = 1
        const val MAX_JSON_BODY_BYTES = 4L * 1024L * 1024L
    }
}
