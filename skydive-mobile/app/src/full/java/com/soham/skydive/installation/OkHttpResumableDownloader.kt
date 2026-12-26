package com.soham.skydive.installation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.soham.skydive.discovery.HuggingFaceRepositoryAdapter
import com.soham.skydive.discovery.ModelDiscoveryService
import com.soham.skydive.discovery.awaitResponse
import com.soham.skydive.security.HashVerifier
import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.ValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Injectable connectivity policy used to enforce Wi-Fi-only downloads in both Android runtime
 * and pure-JVM unit tests.
 */
interface NetworkPolicyChecker {
    fun isNetworkConnected(): Boolean
    fun isMeteredNetwork(): Boolean
}

class AndroidNetworkPolicyChecker(
    private val context: Context,
) : NetworkPolicyChecker {
    override fun isNetworkConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun isMeteredNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return cm.isActiveNetworkMetered
    }
}

/**
 * Resumable HTTPS downloader backed by OkHttp (`full` flavor ONLY).
 *
 * Security & reliability guarantees:
 * - Writes to `<destinationFile>.part` in isolated staging; moves atomically only when complete.
 * - Sends HTTP `Range: bytes=<offset>-` to resume interrupted downloads cleanly.
 * - Computes streaming SHA-256 over the full file (including previously downloaded prefix bytes!).
 * - Manually follows up to 5 redirects and **NEVER** follows a redirect to non-HTTPS.
 * - Never sends `Authorization` headers across cross-origin redirects.
 * - Enforces Wi-Fi-only policy when `request.requireWifiOnly && !request.allowMobileData`.
 * - Handles `429` (`Retry-After`) and transient `5xx`/network errors with exponential backoff.
 * - Preserves `.part` file on cancellation so subsequent retries resume from the last flushed byte.
 */
class OkHttpResumableDownloader(
    private val networkPolicyChecker: NetworkPolicyChecker? = null,
    private val okHttpClient: OkHttpClient = defaultClient(),
    private val allowLoopbackHttpForTests: Boolean = false,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) : ModelDownloader {

    constructor(context: Context) : this(
        networkPolicyChecker = AndroidNetworkPolicyChecker(context.applicationContext),
    )

    override val supportsNetworkDownload: Boolean = true

    override suspend fun download(
        request: DownloadRequest,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val startMs = clockMs()
        val initialCheck = validateUrl(request.url)
        if (initialCheck is ValidationResult.Invalid) {
            return@withContext DownloadResult.Failure(
                errorCode = "UNSAFE_URL",
                message = "Rejected download URL: ${initialCheck.reason}",
                retryable = false,
            )
        }

        val partFile = File(request.destinationFile.parentFile, "${request.destinationFile.name}.part")
        partFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                return@withContext DownloadResult.Failure(
                    errorCode = "IO_ERROR",
                    message = "Unable to create staging directory for download",
                    retryable = false,
                )
            }
        }

        var attempt = 0
        var resetRangeRetryDone = false

        while (true) {
            coroutineContext.ensureActive()
            attempt++

            // Check connectivity & Wi-Fi-only policy before each attempt
            val checker = networkPolicyChecker
            if (checker != null) {
                if (!checker.isNetworkConnected()) {
                    return@withContext DownloadResult.Paused(
                        bytesDownloaded = partFile.length().takeIf { partFile.exists() } ?: 0L,
                        reason = "No active internet connection",
                    )
                }
                if (request.requireWifiOnly && !request.allowMobileData && checker.isMeteredNetwork()) {
                    return@withContext DownloadResult.Paused(
                        bytesDownloaded = partFile.length().takeIf { partFile.exists() } ?: 0L,
                        reason = "Wi-Fi-only mode enabled; paused on metered/mobile network",
                    )
                }
            }

            val existingBytes = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
            val client = okHttpClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(request.connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(request.readTimeoutMs, TimeUnit.MILLISECONDS)
                .build()

            val responseOutcome = executeWithSafeRedirects(
                client = client,
                initialUrl = request.url,
                existingBytes = existingBytes,
                request = request,
            )

            when (responseOutcome) {
                is RedirectOutcome.Failure -> {
                    val f = responseOutcome.failure
                    if (f.retryable && attempt <= request.maxRetries) {
                        val backoffMs = computeBackoffMs(attempt, f.retryAfterSeconds)
                        sleeper(backoffMs)
                        continue
                    }
                    return@withContext f.copy(bytesDownloaded = partFile.length().takeIf { partFile.exists() } ?: 0L)
                }

                is RedirectOutcome.Success -> {
                    val response = responseOutcome.response
                    try {
                        val outcome = handleResponse(
                            response = response,
                            partFile = partFile,
                            destinationFile = request.destinationFile,
                            existingBytes = existingBytes,
                            request = request,
                            attempt = attempt,
                            startMs = startMs,
                            onProgress = onProgress,
                        )
                        when (outcome) {
                            is HandleResult.Done -> return@withContext outcome.result
                            is HandleResult.ResetRangeAndRetry -> {
                                if (!resetRangeRetryDone) {
                                    resetRangeRetryDone = true
                                    partFile.delete()
                                    continue
                                }
                                return@withContext DownloadResult.Failure(
                                    errorCode = "HTTP_416",
                                    message = "Server rejected Range header repeatedly",
                                    retryable = false,
                                )
                            }
                            is HandleResult.Retry -> {
                                if (attempt <= request.maxRetries) {
                                    sleeper(computeBackoffMs(attempt, outcome.retryAfterSeconds))
                                    continue
                                }
                                return@withContext DownloadResult.Failure(
                                    errorCode = outcome.errorCode,
                                    message = outcome.message,
                                    retryable = true,
                                    retryAfterSeconds = outcome.retryAfterSeconds,
                                    bytesDownloaded = partFile.length().takeIf { partFile.exists() } ?: 0L,
                                )
                            }
                        }
                    } catch (ce: CancellationException) {
                        // Keep partial file intact so future retry resumes cleanly!
                        throw ce
                    } finally {
                        response.close()
                    }
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private sealed interface RedirectOutcome {
        data class Success(val response: Response) : RedirectOutcome
        data class Failure(val failure: DownloadResult.Failure) : RedirectOutcome
    }

    private suspend fun executeWithSafeRedirects(
        client: OkHttpClient,
        initialUrl: String,
        existingBytes: Long,
        request: DownloadRequest,
    ): RedirectOutcome {
        var currentUrl = initialUrl
        val originUri = runCatching { URI(initialUrl) }.getOrNull()
        var hops = 0

        while (hops <= MAX_REDIRECTS) {
            val check = validateUrl(currentUrl)
            if (check is ValidationResult.Invalid) {
                return RedirectOutcome.Failure(
                    DownloadResult.Failure(
                        errorCode = "UNSAFE_REDIRECT",
                        message = "Blocked redirect to non-HTTPS or unsafe URL: ${check.reason}",
                        retryable = false,
                    ),
                )
            }

            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .get()
                .header("User-Agent", USER_AGENT)

            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            request.headers.forEach { (k, v) ->
                if (!k.equals("Authorization", ignoreCase = true) && !k.equals("Range", ignoreCase = true)) {
                    reqBuilder.header(k, v)
                }
            }
            val token = request.authTokenProvider?.invoke()?.trim()
            if (!token.isNullOrEmpty() && originUri != null && isSameOrigin(originUri, currentUrl)) {
                reqBuilder.header("Authorization", "Bearer $token")
            }

            val response = try {
                client.newCall(reqBuilder.build()).awaitResponse()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: IOException) {
                return RedirectOutcome.Failure(
                    DownloadResult.Failure(
                        errorCode = "NETWORK_ERROR",
                        message = e.message ?: "Network I/O error during download",
                        retryable = true,
                    ),
                )
            }

            if (response.code in REDIRECT_CODES) {
                val location = response.header("Location")?.trim()
                response.close()
                if (location.isNullOrEmpty()) {
                    return RedirectOutcome.Failure(
                        DownloadResult.Failure(
                            errorCode = "INVALID_REDIRECT",
                            message = "Redirect response missing Location header",
                            retryable = false,
                        ),
                    )
                }
                val resolved = runCatching { URI(currentUrl).resolve(location).toString() }.getOrNull()
                    ?: return RedirectOutcome.Failure(
                        DownloadResult.Failure(
                            errorCode = "UNSAFE_REDIRECT",
                            message = "Malformed redirect URL",
                            retryable = false,
                        ),
                    )
                val targetCheck = validateUrl(resolved)
                if (targetCheck is ValidationResult.Invalid) {
                    return RedirectOutcome.Failure(
                        DownloadResult.Failure(
                            errorCode = "UNSAFE_REDIRECT",
                            message = "Refused redirect to unsafe URL: ${targetCheck.reason}",
                            retryable = false,
                        ),
                    )
                }
                currentUrl = resolved
                hops++
                continue
            }

            return RedirectOutcome.Success(response)
        }

        return RedirectOutcome.Failure(
            DownloadResult.Failure(
                errorCode = "TOO_MANY_REDIRECTS",
                message = "Exceeded maximum redirect limit ($MAX_REDIRECTS)",
                retryable = false,
            ),
        )
    }

    private sealed interface HandleResult {
        data class Done(val result: DownloadResult) : HandleResult
        data object ResetRangeAndRetry : HandleResult
        data class Retry(val errorCode: String, val message: String, val retryAfterSeconds: Long?) : HandleResult
    }

    private suspend fun handleResponse(
        response: Response,
        partFile: File,
        destinationFile: File,
        existingBytes: Long,
        request: DownloadRequest,
        attempt: Int,
        startMs: Long,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): HandleResult {
        when (response.code) {
            429 -> {
                val retryAfter = HuggingFaceRepositoryAdapter.parseRetryAfterSeconds(response.header("Retry-After"))
                return HandleResult.Retry("HTTP_429", "Rate limited by server", retryAfter)
            }
            416 -> {
                if (request.expectedSizeBytes > 0L && existingBytes == request.expectedSizeBytes && partFile.exists()) {
                    val digest = if (request.computeSha256WhileDownloading) HashVerifier.computeSha256(partFile) else null
                    moveAtomically(partFile, destinationFile)
                    return HandleResult.Done(
                        DownloadResult.Success(
                            file = destinationFile,
                            bytesDownloaded = existingBytes,
                            computedSha256 = digest,
                            resumedFromBytes = existingBytes,
                            durationMs = (clockMs() - startMs).coerceAtLeast(0L),
                        ),
                    )
                }
                return HandleResult.ResetRangeAndRetry
            }
            in 500..599 -> {
                return HandleResult.Retry("HTTP_5XX", "Transient server error HTTP ${response.code}", null)
            }
            401, 403 -> {
                return HandleResult.Done(
                    DownloadResult.Failure(
                        errorCode = "AUTH_REQUIRED",
                        message = "Server returned HTTP ${response.code}",
                        retryable = false,
                        bytesDownloaded = existingBytes,
                    ),
                )
            }
            200, 206 -> Unit
            else -> {
                return HandleResult.Done(
                    DownloadResult.Failure(
                        errorCode = "HTTP_${response.code}",
                        message = "Unexpected HTTP ${response.code}: ${response.message}",
                        retryable = false,
                        bytesDownloaded = existingBytes,
                    ),
                )
            }
        }

        val isPartial = response.code == 206 && existingBytes > 0L
        if (isPartial) {
            val contentRange = response.header("Content-Range")
            val rangeStart = parseContentRangeStart(contentRange)
            if (rangeStart == null || rangeStart != existingBytes) {
                return HandleResult.ResetRangeAndRetry
            }
        }

        val body = response.body ?: return HandleResult.Retry("EMPTY_BODY", "Empty download response body", null)
        val append = isPartial
        val resumedFrom = if (append) existingBytes else 0L
        val totalBytes = when {
            isPartial -> parseContentRangeTotal(response.header("Content-Range"))
                ?: request.expectedSizeBytes.takeIf { it > 0L }
                ?: (existingBytes + body.contentLength().coerceAtLeast(0L))
            body.contentLength() > 0L -> body.contentLength()
            request.expectedSizeBytes > 0L -> request.expectedSizeBytes
            else -> -1L
        }

        val digest = if (request.computeSha256WhileDownloading) MessageDigest.getInstance("SHA-256") else null
        if (append && digest != null && partFile.exists()) {
            // Hash the already-persisted prefix so the resulting SHA-256 covers the entire file
            feedExistingFileIntoDigest(partFile, digest)
        }

        var written = resumedFrom
        var lastReportMs = clockMs()
        var lastReportBytes = written
        val buffer = ByteArray(STREAM_BUFFER_BYTES)

        try {
            body.byteStream().use { input ->
                FileOutputStream(partFile, append).use { output ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest?.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        written += read

                        val now = clockMs()
                        val elapsed = now - lastReportMs
                        if (elapsed >= PROGRESS_INTERVAL_MS || (totalBytes > 0L && written >= totalBytes)) {
                            val bps = if (elapsed > 0L) ((written - lastReportBytes) * 1000L) / elapsed else 0L
                            lastReportMs = now
                            lastReportBytes = written
                            onProgress(
                                DownloadProgress(
                                    bytesDownloaded = written,
                                    totalBytes = totalBytes,
                                    bytesPerSecond = bps.coerceAtLeast(0L),
                                    resumedFromBytes = resumedFrom,
                                    attempt = attempt,
                                ),
                            )
                        }
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            return HandleResult.Retry("NETWORK_ERROR", e.message ?: "Stream interrupted during download", null)
        }

        if (request.expectedSizeBytes > 0L && written != request.expectedSizeBytes) {
            return HandleResult.Retry(
                "SIZE_MISMATCH",
                "Incomplete download: expected ${request.expectedSizeBytes} bytes, got $written bytes",
                null,
            )
        }

        val computedHex = digest?.digest()?.joinToString("") { "%02x".format(it) }
        moveAtomically(partFile, destinationFile)
        return HandleResult.Done(
            DownloadResult.Success(
                file = destinationFile,
                bytesDownloaded = written,
                computedSha256 = computedHex,
                resumedFromBytes = resumedFrom,
                durationMs = (clockMs() - startMs).coerceAtLeast(0L),
            ),
        )
    }

    private suspend fun feedExistingFileIntoDigest(file: File, digest: MessageDigest) {
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
    }

    private fun moveAtomically(source: File, destination: File) {
        destination.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        try {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun computeBackoffMs(attempt: Int, retryAfterSeconds: Long?): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
            return (retryAfterSeconds.coerceAtMost(60L)) * 1000L
        }
        val exp = 500L shl (attempt - 1).coerceIn(0, 5)
        return exp.coerceAtMost(30_000L)
    }

    private fun validateUrl(rawUrl: String): ValidationResult {
        val strict = PathSafetyValidator.validateRepositoryUrl(rawUrl)
        if (strict is ValidationResult.Valid) return strict
        if (allowLoopbackHttpForTests && ModelDiscoveryService.isLoopbackHttpUrl(rawUrl)) {
            return ValidationResult.Valid
        }
        return strict
    }

    private fun isSameOrigin(origin: URI, candidateUrl: String): Boolean = try {
        val cand = URI(candidateUrl)
        origin.scheme.equals(cand.scheme, ignoreCase = true) &&
            origin.host.equals(cand.host, ignoreCase = true) &&
            effectivePort(origin) == effectivePort(cand)
    } catch (_: Exception) {
        false
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port != -1 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 120L
        private const val USER_AGENT = "SkydiveMobile/0.1 (resumable-downloader)"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val CONTENT_RANGE_REGEX = Regex("""(?i)^bytes\s+(\d+)-(\d+)/(\d+|\*)$""")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        internal fun parseContentRangeStart(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            return CONTENT_RANGE_REGEX.matchEntire(header.trim())?.groupValues?.get(1)?.toLongOrNull()
        }

        internal fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val raw = CONTENT_RANGE_REGEX.matchEntire(header.trim())?.groupValues?.get(3) ?: return null
            return if (raw == "*") null else raw.toLongOrNull()
        }
    }
}
