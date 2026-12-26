package com.soham.skydive.installation

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.soham.skydive.discovery.FlavorDiscoveryFactory
import com.soham.skydive.discovery.HashSource
import com.soham.skydive.discovery.LocalSafRepositoryAdapter
import com.soham.skydive.discovery.ModelSourceType
import com.soham.skydive.security.DiagnosticRedactor
import com.soham.skydive.storage.InstallJobState
import com.soham.skydive.storage.ModelRootStorage
import com.soham.skydive.storage.SkydiveDatabase
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class SerializableInstallFileSpec(
    val relativePath: String,
    val downloadUrl: String? = null,
    val expectedSizeBytes: Long = -1L,
    val expectedSha256: String? = null,
    val hashSource: String = HashSource.NONE.name,
    val localSafUri: String? = null,
    val isRequired: Boolean = true,
)

@Serializable
data class SerializableInstallJobSpec(
    val jobId: String,
    val modelKey: String,
    val repositoryId: String? = null,
    val sourceType: String,
    val publisher: String,
    val displayName: String,
    val repoId: String,
    val requestedRevision: String,
    val architecture: String = "llama",
    val parameterCount: String? = null,
    val format: String = "gguf",
    val quantization: String? = null,
    val licenseId: String? = null,
    val sourceUrl: String? = null,
    val capabilities: List<String> = listOf("TEXT_GENERATION"),
    val files: List<SerializableInstallFileSpec>,
    val grantedApprovalGates: List<String> = emptyList(),
    val largeDownloadThresholdBytes: Long = InstallApprovalState.DEFAULT_LARGE_DOWNLOAD_THRESHOLD_BYTES,
    val requireWifiOnly: Boolean = true,
    val allowOverwriteExisting: Boolean = false,
)

/**
 * Optional application-level injector so `SkydiveApplication` can attach a real `LlamaCppRuntime`
 * test-load hook and custom runtime candidates without coupling `installation` to `runtime`.
 */
object ModelInstallWorkerDependencies {
    @Volatile
    var testLoadHookProvider: ((Context) -> ModelTestLoadHook?)? = null

    @Volatile
    var availableRuntimesProvider: ((Context) -> List<RuntimeCandidate>)? = null
}

/**
 * Durable WorkManager worker running the 12-step [ModelInstaller] with process-death-safe
 * job state persistence in Room (`InstallationJobEntity`) and serialized spec file storage
 * (avoids WorkManager's 10 KB `Data` payload limit).
 */
class ModelInstallWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID)
            ?: return Result.failure(errorData("MISSING_JOB_ID", "Missing installation jobId"))

        val storage = ModelRootStorage(applicationContext)
        val database = SkydiveDatabase.getInstance(applicationContext)
        val persistence = RoomModelPersistenceStore(database)
        val specFile = try {
            File(storage.stagingJobDir(jobId), SPEC_FILE_NAME)
        } catch (e: Exception) {
            return Result.failure(errorData("INVALID_JOB_ID", DiagnosticRedactor.redact(e.message.orEmpty())))
        }

        if (!specFile.exists()) {
            persistence.updateJobTerminal(
                jobId = jobId,
                state = InstallJobState.FAILED,
                errorCode = "MISSING_JOB_SPEC",
                errorMessage = "Persisted install job specification file is missing.",
                retryCount = runAttemptCount,
                finishedAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            return Result.failure(errorData("MISSING_JOB_SPEC", "Install spec file not found"))
        }

        val payload = try {
            json.decodeFromString<SerializableInstallJobSpec>(specFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            return Result.failure(errorData("CORRUPT_JOB_SPEC", DiagnosticRedactor.redact(e.message.orEmpty())))
        }

        val flavorProvider = FlavorDiscoveryFactory.provider()
        val safAdapter = LocalSafRepositoryAdapter(applicationContext)
        val downloader = flavorProvider.createDownloader(applicationContext)
        val testLoadHook = ModelInstallWorkerDependencies.testLoadHookProvider?.invoke(applicationContext)
        val installer = ModelInstaller(
            modelRootStorage = storage,
            persistence = persistence,
            downloader = downloader,
            testLoadHook = testLoadHook,
        )

        val request = buildInstallRequest(applicationContext, payload, safAdapter)
        return when (val outcome = installer.install(request)) {
            is InstallOutcome.Success -> {
                runCatching { specFile.delete() }
                Result.success(
                    Data.Builder()
                        .putString(KEY_JOB_ID, jobId)
                        .putString(KEY_MODEL_KEY, outcome.model.modelKey)
                        .putString(KEY_OUTCOME_STATUS, "SUCCESS")
                        .build(),
                )
            }

            is InstallOutcome.NeedsApproval -> {
                Result.failure(
                    Data.Builder()
                        .putString(KEY_JOB_ID, jobId)
                        .putString(KEY_MODEL_KEY, outcome.modelKey)
                        .putString(KEY_OUTCOME_STATUS, "NEEDS_APPROVAL")
                        .putString(KEY_ERROR_CODE, "APPROVAL_REQUIRED")
                        .putString(KEY_ERROR_MESSAGE, outcome.reasons.joinToString("; "))
                        .build(),
                )
            }

            is InstallOutcome.Cancelled -> {
                Result.failure(
                    Data.Builder()
                        .putString(KEY_JOB_ID, jobId)
                        .putString(KEY_MODEL_KEY, outcome.modelKey)
                        .putString(KEY_OUTCOME_STATUS, "CANCELLED")
                        .build(),
                )
            }

            is InstallOutcome.Failure -> {
                val retryable = outcome.errorCode in RETRYABLE_ERROR_CODES && runAttemptCount < MAX_WORKER_RETRIES
                if (retryable) {
                    Result.retry()
                } else {
                    Result.failure(
                        Data.Builder()
                            .putString(KEY_JOB_ID, jobId)
                            .putString(KEY_MODEL_KEY, outcome.modelKey)
                            .putString(KEY_OUTCOME_STATUS, "FAILED")
                            .putString(KEY_ERROR_CODE, outcome.errorCode)
                            .putString(KEY_ERROR_MESSAGE, DiagnosticRedactor.redact(outcome.message))
                            .build(),
                    )
                }
            }
        }
    }

    private fun buildInstallRequest(
        context: Context,
        payload: SerializableInstallJobSpec,
        safAdapter: LocalSafRepositoryAdapter,
    ): InstallRequest {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty().ifEmpty { listOf("arm64-v8a") }
        val totalMem = memInfo.totalMem
        val ramLabel = when {
            totalMem <= 0L -> "UNKNOWN"
            totalMem <= 3_000_000_000L -> "2GB"
            totalMem <= 5_200_000_000L -> "4GB"
            totalMem <= 7_200_000_000L -> "6GB"
            else -> "8GB+"
        }

        val runtimes = ModelInstallWorkerDependencies.availableRuntimesProvider?.invoke(context)
            ?: listOf(DevicePreflightContext.defaultBundledLlamaCppCandidate(abis))

        val gates = payload.grantedApprovalGates.mapNotNull {
            runCatching { InstallApprovalGate.valueOf(it) }.getOrNull()
        }.toSet()

        return InstallRequest(
            jobId = payload.jobId,
            modelKey = payload.modelKey,
            repositoryId = payload.repositoryId,
            sourceType = runCatching { ModelSourceType.valueOf(payload.sourceType) }.getOrDefault(ModelSourceType.LOCAL_SAF),
            publisher = payload.publisher,
            displayName = payload.displayName,
            repoId = payload.repoId,
            requestedRevision = payload.requestedRevision,
            architecture = payload.architecture,
            parameterCount = payload.parameterCount,
            format = payload.format,
            quantization = payload.quantization,
            licenseId = payload.licenseId,
            sourceUrl = payload.sourceUrl,
            capabilities = payload.capabilities.toSet(),
            files = payload.files.map { file ->
                InstallFileSpec(
                    relativePath = file.relativePath,
                    downloadUrl = file.downloadUrl,
                    expectedSizeBytes = file.expectedSizeBytes,
                    expectedSha256 = file.expectedSha256,
                    hashSource = runCatching { HashSource.valueOf(file.hashSource) }.getOrDefault(HashSource.NONE),
                    localSafUri = file.localSafUri,
                    isRequired = file.isRequired,
                )
            },
            approvals = InstallApprovalState(
                grantedGates = gates,
                largeDownloadThresholdBytes = payload.largeDownloadThresholdBytes,
                requireWifiOnly = payload.requireWifiOnly,
            ),
            allowOverwriteExisting = payload.allowOverwriteExisting,
            preflightContext = DevicePreflightContext(
                supportedAbis = abis,
                availableMemoryBytes = memInfo.availMem,
                totalMemoryBytes = totalMem,
                ramClassLabel = ramLabel,
                cpuCoreCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
                availableRuntimes = runtimes,
            ),
            safCopyHandler = { spec, dest, onProgress ->
                val uri = spec.localSafUri
                    ?: throw IllegalStateException("SAF URI missing for '${spec.relativePath}'")
                when (val res = safAdapter.copyUriToStagingWithHash(uri, dest, spec.expectedSizeBytes, onProgress)) {
                    is com.soham.skydive.discovery.DiscoveryResult.Success -> res.value.bytesCopied
                    is com.soham.skydive.discovery.DiscoveryResult.Failure ->
                        throw IllegalStateException(res.error.summaryMessage())
                }
            },
        )
    }

    private fun errorData(code: String, message: String): Data =
        Data.Builder()
            .putString(KEY_ERROR_CODE, code)
            .putString(KEY_ERROR_MESSAGE, message)
            .putString(KEY_OUTCOME_STATUS, "FAILED")
            .build()

    companion object {
        const val KEY_JOB_ID = "skydive_install_job_id"
        const val KEY_MODEL_KEY = "skydive_install_model_key"
        const val KEY_OUTCOME_STATUS = "skydive_install_status"
        const val KEY_ERROR_CODE = "skydive_install_error_code"
        const val KEY_ERROR_MESSAGE = "skydive_install_error_message"
        const val SPEC_FILE_NAME = ".install_job_spec.json"
        const val MAX_WORKER_RETRIES = 3

        private val RETRYABLE_ERROR_CODES = setOf(
            "NETWORK_ERROR",
            "HTTP_429",
            "HTTP_5XX",
            "DOWNLOAD_PAUSED",
            "TIMEOUT",
        )
    }
}

/**
 * Helper to persist a [SerializableInstallJobSpec] and enqueue durable WorkManager execution.
 */
object ModelInstallWorkScheduler {
    private val json = Json { encodeDefaults = true }

    fun enqueue(
        context: Context,
        spec: SerializableInstallJobSpec,
        requireUnmeteredNetwork: Boolean = true,
        replaceExisting: Boolean = false,
    ) {
        val storage = ModelRootStorage(context)
        val specFile = File(storage.stagingJobDir(spec.jobId), ModelInstallWorker.SPEC_FILE_NAME)
        specFile.writeText(json.encodeToString(spec), Charsets.UTF_8)

        val isRemote = spec.sourceType != ModelSourceType.LOCAL_SAF.name
        val constraints = Constraints.Builder().apply {
            if (isRemote) {
                setRequiredNetworkType(
                    if (requireUnmeteredNetwork) NetworkType.UNMETERED else NetworkType.CONNECTED,
                )
            }
            setRequiresStorageNotLow(true)
        }.build()

        val request = OneTimeWorkRequestBuilder<ModelInstallWorker>()
            .setInputData(
                Data.Builder()
                    .putString(ModelInstallWorker.KEY_JOB_ID, spec.jobId)
                    .putString(ModelInstallWorker.KEY_MODEL_KEY, spec.modelKey)
                    .build(),
            )
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            .addTag("model_install")
            .addTag("job_${spec.jobId}")
            .build()

        val uniqueName = "skydive_install_${spec.modelKey}"
        val policy = if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniqueWork(uniqueName, policy, request)
    }

    fun cancel(context: Context, modelKey: String) {
        WorkManager.getInstance(context).cancelUniqueWork("skydive_install_$modelKey")
    }
}
