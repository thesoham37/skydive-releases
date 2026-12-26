package com.soham.skydive.installation

import java.io.File

data class DownloadRequest(
    val url: String,
    val destinationFile: File,
    val expectedSizeBytes: Long = -1L,
    val expectedSha256: String? = null,
    val requireWifiOnly: Boolean = true,
    val allowMobileData: Boolean = false,
    val authTokenProvider: (() -> String?)? = null,
    val headers: Map<String, String> = emptyMap(),
    val computeSha256WhileDownloading: Boolean = true,
    val maxRetries: Int = 3,
    val connectTimeoutMs: Long = 15_000L,
    val readTimeoutMs: Long = 30_000L,
)

data class DownloadProgress(
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long = 0L,
    val resumedFromBytes: Long = 0L,
    val attempt: Int = 1,
)

sealed interface DownloadResult {
    data class Success(
        val file: File,
        val bytesDownloaded: Long,
        val computedSha256: String?,
        val resumedFromBytes: Long,
        val durationMs: Long,
    ) : DownloadResult

    data class Paused(
        val bytesDownloaded: Long,
        val reason: String,
    ) : DownloadResult

    data class Cancelled(
        val bytesDownloaded: Long,
    ) : DownloadResult

    data class Failure(
        val errorCode: String,
        val message: String,
        val retryable: Boolean,
        val retryAfterSeconds: Long? = null,
        val bytesDownloaded: Long = 0L,
    ) : DownloadResult
}

/**
 * Flavor-neutral downloader interface.
 * - `offline` flavor uses [NoOpOfflineDownloader] (zero network libraries).
 * - `full` flavor uses `OkHttpResumableDownloader` (HTTP Range resume, TLS-only, Wi-Fi-only policy).
 */
interface ModelDownloader {
    val supportsNetworkDownload: Boolean

    suspend fun download(
        request: DownloadRequest,
        onProgress: suspend (DownloadProgress) -> Unit = {},
    ): DownloadResult
}

/**
 * Offline-flavor implementation guaranteeing zero network code or download attempts.
 */
object NoOpOfflineDownloader : ModelDownloader {
    override val supportsNetworkDownload: Boolean = false

    override suspend fun download(
        request: DownloadRequest,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): DownloadResult {
        return DownloadResult.Failure(
            errorCode = ERROR_OFFLINE_FLAVOR,
            message = "Network downloads are disabled in the Offline flavor. Import a local .gguf model via SAF.",
            retryable = false,
            bytesDownloaded = 0L,
        )
    }

    const val ERROR_OFFLINE_FLAVOR = "OFFLINE_FLAVOR_NO_NETWORK"
}
