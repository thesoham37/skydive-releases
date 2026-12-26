package com.soham.skydive.discovery

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.soham.skydive.security.HashVerifier
import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.ValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

data class LocalSafInspectionResult(
    val uri: String,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String?,
    val format: String,
    val quantization: String?,
    val modelKey: String,
    val warnings: List<String> = emptyList(),
)

data class LocalSafStageResult(
    val stagedFile: File,
    val displayName: String,
    val bytesCopied: Long,
    val computedSha256: String,
)

/**
 * Local Android Storage Access Framework (SAF) adapter for inspecting and importing user-picked
 * `.gguf` (or allowed model data) files into isolated staging storage with streaming SHA-256.
 *
 * Works identically in BOTH `offline` and `full` flavors with ZERO network dependencies.
 */
class LocalSafRepositoryAdapter(
    private val contentResolver: ContentResolver?,
    override val repositoryId: String = DEFAULT_REPOSITORY_ID,
    override val displayName: String = "Local Storage (SAF)",
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ModelRepositoryAdapter {

    constructor(context: Context) : this(context.applicationContext.contentResolver)

    override val sourceType: ModelSourceType = ModelSourceType.LOCAL_SAF

    override val capabilities: Set<AdapterCapability> = setOf(
        AdapterCapability.MODEL_DETAILS,
        AdapterCapability.FILE_LISTING,
        AdapterCapability.METADATA,
    )

    override suspend fun search(query: DiscoveryQuery): DiscoveryResult<DiscoveryPage> {
        return DiscoveryResult.Success(
            DiscoveryPage(
                models = emptyList(),
                nextCursor = null,
                hasMore = false,
                sourceType = sourceType,
                repositoryId = repositoryId,
                totalEstimated = 0,
                warnings = listOf("Use Android file picker (SAF) to select local .gguf model files."),
            ),
        )
    }

    override suspend fun getModelDetails(repoId: String, revision: String?): DiscoveryResult<DiscoveredModel> {
        return inspectUri(repoId).let { result ->
            when (result) {
                is DiscoveryResult.Failure -> result
                is DiscoveryResult.Success -> {
                    val info = result.value
                    val file = DiscoveredFile(
                        relativePath = info.displayName,
                        displayName = info.displayName,
                        sizeBytes = info.sizeBytes,
                        sizeConfidence = if (info.sizeBytes > 0L) DataConfidence.VERIFIED else DataConfidence.UNKNOWN,
                        sha256 = null,
                        hashSource = HashSource.NONE,
                        downloadUrl = null,
                        isRequired = true,
                        mimeType = info.mimeType,
                        format = info.format,
                        quantization = info.quantization,
                        localSafUri = info.uri,
                    )
                    DiscoveryResult.Success(
                        DiscoveredModel(
                            modelKey = info.modelKey,
                            repoId = info.displayName,
                            repositoryId = repositoryId,
                            sourceType = ModelSourceType.LOCAL_SAF,
                            publisher = "local",
                            displayName = info.displayName.substringBeforeLast('.'),
                            description = "User-selected local model file imported via Android Storage Access Framework.",
                            pinnedRevision = LOCAL_REVISION_PENDING,
                            revisionPinned = false,
                            architecture = "unknown",
                            parameterCount = DiscoveryKeyBuilder.inferParameterCountFromText(info.displayName),
                            parameterCountConfidence = if (DiscoveryKeyBuilder.inferParameterCountFromText(info.displayName) != null) {
                                DataConfidence.ESTIMATED
                            } else {
                                DataConfidence.UNKNOWN
                            },
                            format = info.format,
                            quantization = info.quantization,
                            licenseId = null, // Requires explicit user acknowledgement per LicensePolicy
                            files = listOf(file),
                            totalSizeBytes = info.sizeBytes.coerceAtLeast(0L),
                            sizeConfidence = if (info.sizeBytes > 0L) DataConfidence.VERIFIED else DataConfidence.UNKNOWN,
                            metadataConfidence = DataConfidence.ESTIMATED,
                            sourceUrl = null,
                            requiresAuth = false,
                            gated = false,
                            warnings = info.warnings,
                        ),
                    )
                }
            }
        }
    }

    override suspend fun listRevisions(repoId: String): DiscoveryResult<List<String>> {
        return DiscoveryResult.Failure(DiscoveryError.UnsupportedCapability(AdapterCapability.REVISIONS))
    }

    override suspend fun listFiles(repoId: String, revision: String): DiscoveryResult<List<DiscoveredFile>> {
        return when (val details = getModelDetails(repoId, revision)) {
            is DiscoveryResult.Success -> DiscoveryResult.Success(details.value.files)
            is DiscoveryResult.Failure -> details
        }
    }

    override suspend fun resolveDownloadUrl(
        repoId: String,
        revision: String,
        relativePath: String,
    ): DiscoveryResult<String> {
        return DiscoveryResult.Failure(DiscoveryError.UnsupportedCapability(AdapterCapability.DOWNLOAD_RESOLUTION))
    }

    /**
     * Safely inspects metadata for a `content://` SAF URI without reading model weights into RAM.
     */
    suspend fun inspectUri(rawUri: String): DiscoveryResult<LocalSafInspectionResult> = withContext(ioDispatcher) {
        val resolver = contentResolver
            ?: return@withContext DiscoveryResult.Failure(DiscoveryError.IoFailure("ContentResolver unavailable"))
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith("content://", ignoreCase = true)) {
            return@withContext DiscoveryResult.Failure(
                DiscoveryError.UnsafeUrlRejected("Local import requires an Android content:// SAF URI"),
            )
        }
        val uri = try {
            Uri.parse(trimmed)
        } catch (e: Exception) {
            return@withContext DiscoveryResult.Failure(DiscoveryError.MalformedMetadata("Invalid SAF URI: ${e.message}"))
        }

        var displayName: String? = null
        var sizeBytes = -1L
        val warnings = mutableListOf<String>()

        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }
        } catch (e: SecurityException) {
            return@withContext DiscoveryResult.Failure(DiscoveryError.IoFailure("Permission denied reading SAF URI: ${e.message}"))
        } catch (e: Exception) {
            warnings += "Could not query SAF metadata columns: ${e.message}"
        }

        val resolvedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@withContext DiscoveryResult.Failure(
                DiscoveryError.MalformedMetadata("Selected document has no readable filename"),
            )

        val validation = PathSafetyValidator.validateFileName(resolvedName, requireAllowedModelExtension = true)
        if (validation is ValidationResult.Invalid) {
            return@withContext DiscoveryResult.Failure(
                DiscoveryError.MalformedMetadata("Rejected local file '$resolvedName': ${validation.reason}"),
            )
        }

        val ext = resolvedName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (sizeBytes == 0L) {
            return@withContext DiscoveryResult.Failure(
                DiscoveryError.MalformedMetadata("Selected file is empty (0 bytes)"),
            )
        }
        if (sizeBytes < 0L) {
            warnings += "Provider did not report exact file size; size will be measured during staging."
        }

        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
        val key = DiscoveryKeyBuilder.buildModelKey(
            sourceType = ModelSourceType.LOCAL_SAF,
            repoId = resolvedName.substringBeforeLast('.'),
            revision = DiscoveryKeyBuilder.shortHash("$trimmed:$sizeBytes"),
        )

        DiscoveryResult.Success(
            LocalSafInspectionResult(
                uri = trimmed,
                displayName = resolvedName,
                sizeBytes = sizeBytes,
                mimeType = mimeType,
                format = ext,
                quantization = DiscoveryKeyBuilder.inferQuantizationFromFilename(resolvedName),
                modelKey = key,
                warnings = warnings,
            ),
        )
    }

    /**
     * Streams a `content://` SAF document into [destinationFile] while computing its SHA-256 digest.
     * Supports cooperative coroutine cancellation and removes partial output on error/cancel.
     */
    suspend fun copyUriToStagingWithHash(
        rawUri: String,
        destinationFile: File,
        expectedSizeBytes: Long = -1L,
        onProgress: suspend (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): DiscoveryResult<LocalSafStageResult> = withContext(ioDispatcher) {
        val resolver = contentResolver
            ?: return@withContext DiscoveryResult.Failure(DiscoveryError.IoFailure("ContentResolver unavailable"))
        val inspection = inspectUri(rawUri)
        if (inspection is DiscoveryResult.Failure) return@withContext inspection
        val info = (inspection as DiscoveryResult.Success).value

        val uri = Uri.parse(info.uri)
        val total = when {
            expectedSizeBytes > 0L -> expectedSizeBytes
            info.sizeBytes > 0L -> info.sizeBytes
            else -> -1L
        }

        try {
            val input = resolver.openInputStream(uri)
                ?: return@withContext DiscoveryResult.Failure(DiscoveryError.IoFailure("Unable to open SAF input stream"))
            input.use { stream ->
                val result = copyStreamToFileWithSha256(
                    input = stream,
                    destinationFile = destinationFile,
                    displayName = info.displayName,
                    totalBytes = total,
                    onProgress = onProgress,
                )
                DiscoveryResult.Success(result)
            }
        } catch (ce: CancellationException) {
            destinationFile.delete()
            throw ce
        } catch (e: SecurityException) {
            destinationFile.delete()
            DiscoveryResult.Failure(DiscoveryError.IoFailure("SAF read permission denied: ${e.message}"))
        } catch (e: IOException) {
            destinationFile.delete()
            DiscoveryResult.Failure(DiscoveryError.IoFailure("Failed copying SAF document: ${e.message}"))
        }
    }

    /**
     * Pure-JVM helper for staging a local [File] with validation and streaming SHA-256.
     * Useful for tests and desktop-side local import pipelines.
     */
    suspend fun copyLocalFileToStagingWithHash(
        sourceFile: File,
        destinationFile: File,
        onProgress: suspend (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): DiscoveryResult<LocalSafStageResult> = withContext(ioDispatcher) {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return@withContext DiscoveryResult.Failure(DiscoveryError.IoFailure("Source file does not exist"))
        }
        val validation = PathSafetyValidator.validateFileName(sourceFile.name, requireAllowedModelExtension = true)
        if (validation is ValidationResult.Invalid) {
            return@withContext DiscoveryResult.Failure(
                DiscoveryError.MalformedMetadata("Rejected local file '${sourceFile.name}': ${validation.reason}"),
            )
        }
        try {
            FileInputStream(sourceFile).use { stream ->
                val result = copyStreamToFileWithSha256(
                    input = stream,
                    destinationFile = destinationFile,
                    displayName = sourceFile.name,
                    totalBytes = sourceFile.length(),
                    onProgress = onProgress,
                )
                DiscoveryResult.Success(result)
            }
        } catch (ce: CancellationException) {
            destinationFile.delete()
            throw ce
        } catch (e: IOException) {
            destinationFile.delete()
            DiscoveryResult.Failure(DiscoveryError.IoFailure("Failed copying local file: ${e.message}"))
        }
    }

    private suspend fun copyStreamToFileWithSha256(
        input: InputStream,
        destinationFile: File,
        displayName: String,
        totalBytes: Long,
        onProgress: suspend (bytesCopied: Long, totalBytes: Long) -> Unit,
    ): LocalSafStageResult {
        destinationFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Unable to create staging parent directory")
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var copied = 0L
        var lastReportedAt = 0L
        val ctx = currentCoroutineContext()

        FileOutputStream(destinationFile).use { output ->
            while (true) {
                ctx.ensureActive()
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
                copied += read
                val now = System.currentTimeMillis()
                if (now - lastReportedAt >= PROGRESS_INTERVAL_MS || (totalBytes > 0L && copied >= totalBytes)) {
                    lastReportedAt = now
                    onProgress(copied, totalBytes)
                }
            }
            output.flush()
            runCatching { output.fd.sync() }
        }

        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        // Ensure HashVerifier normalizes identically
        val verifiedHex = HashVerifier.normalizeSha256(hex) ?: hex
        return LocalSafStageResult(
            stagedFile = destinationFile,
            displayName = displayName,
            bytesCopied = copied,
            computedSha256 = verifiedHex,
        )
    }

    companion object {
        const val DEFAULT_REPOSITORY_ID = "local-saf"
        const val LOCAL_REVISION_PENDING = "local-pending"
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 120L
    }
}
