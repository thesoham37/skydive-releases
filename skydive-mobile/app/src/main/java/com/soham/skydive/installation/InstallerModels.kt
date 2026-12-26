package com.soham.skydive.installation

import com.soham.skydive.discovery.HashSource
import com.soham.skydive.discovery.ModelSourceType
import com.soham.skydive.security.VerificationStatus
import com.soham.skydive.storage.InstallJobState
import com.soham.skydive.storage.InstallationJobEntity
import com.soham.skydive.storage.ModelEntity
import com.soham.skydive.storage.ModelFileEntity
import com.soham.skydive.storage.ModelProfileEntity
import com.soham.skydive.storage.ModelState
import com.soham.skydive.storage.SkydiveDatabase
import java.io.File

/**
 * Exact 12-step automatic-control installation workflow (Master Prompt §5.3).
 */
enum class InstallStep(val stepNumber: Int, val displayTitle: String) {
    RESOLVE_REVISION(1, "Resolve pinned revision and required files"),
    CHECK_LICENSE_AND_PROVENANCE(2, "Check license constraints and source provenance"),
    PREFLIGHT_CHECKS(3, "Preflight storage, ABI, memory budget, and runtime support"),
    SELECT_RUNTIME_ADAPTER(4, "Select bundled compatible runtime adapter"),
    STAGE_FILES(5, "Download or copy files to isolated staging directory"),
    VERIFY_INTEGRITY(6, "Verify SHA-256 checksums and provenance status"),
    VALIDATE_PATHS_AND_SIZES(7, "Validate canonical paths, extensions, and file sizes"),
    REGISTER_ATOMICALLY(8, "Move verified files and atomically register model"),
    GENERATE_PROFILE(9, "Generate runtime profile within device memory budget"),
    TEST_LOAD_AND_BENCHMARK(10, "Run bounded test load and collect metrics"),
    ACTIVATE_READY(11, "Activate model and mark READY"),
    ROLLBACK(12, "Roll back staging and registration on failure"),
    ;

    fun toPipelineStage(): InstallPipelineStage = when (this) {
        RESOLVE_REVISION -> InstallPipelineStage.DISCOVER
        CHECK_LICENSE_AND_PROVENANCE -> InstallPipelineStage.INSPECT
        PREFLIGHT_CHECKS, SELECT_RUNTIME_ADAPTER -> InstallPipelineStage.COMPATIBILITY_CHECK
        STAGE_FILES -> InstallPipelineStage.DOWNLOAD
        VERIFY_INTEGRITY, VALIDATE_PATHS_AND_SIZES -> InstallPipelineStage.VERIFY
        REGISTER_ATOMICALLY -> InstallPipelineStage.INSTALL
        GENERATE_PROFILE -> InstallPipelineStage.CONFIGURE
        TEST_LOAD_AND_BENCHMARK -> InstallPipelineStage.TEST
        ACTIVATE_READY -> InstallPipelineStage.ACTIVATE
        ROLLBACK -> InstallPipelineStage.VERIFY
    }
}

/**
 * User-facing 9-stage V2 installation workflow mapped onto the 12-step transactional [InstallStep] engine.
 */
enum class InstallPipelineStage(val stageNumber: Int, val label: String) {
    DISCOVER(1, "Discover"),
    INSPECT(2, "Inspect"),
    COMPATIBILITY_CHECK(3, "Compatibility"),
    DOWNLOAD(4, "Download"),
    VERIFY(5, "Verify"),
    INSTALL(6, "Install"),
    CONFIGURE(7, "Configure"),
    TEST(8, "Test"),
    ACTIVATE(9, "Activate"),
}

/**
 * Explicit user approval gates required before proceeding with sensitive actions.
 */
enum class InstallApprovalGate {
    LARGE_DOWNLOAD,
    MOBILE_DATA,
    STORAGE_CLEANUP,
    LICENSE_ACCEPTANCE,
    DESTRUCTIVE_REPLACE,
}

data class InstallApprovalState(
    val grantedGates: Set<InstallApprovalGate> = emptySet(),
    val largeDownloadThresholdBytes: Long = DEFAULT_LARGE_DOWNLOAD_THRESHOLD_BYTES,
    val requireWifiOnly: Boolean = true,
) {
    val allowMobileData: Boolean get() = InstallApprovalGate.MOBILE_DATA in grantedGates
    val licenseAccepted: Boolean get() = InstallApprovalGate.LICENSE_ACCEPTANCE in grantedGates
    val allowDestructiveReplace: Boolean get() = InstallApprovalGate.DESTRUCTIVE_REPLACE in grantedGates
    val allowLargeDownload: Boolean get() = InstallApprovalGate.LARGE_DOWNLOAD in grantedGates
    val allowStorageCleanup: Boolean get() = InstallApprovalGate.STORAGE_CLEANUP in grantedGates

    companion object {
        const val DEFAULT_LARGE_DOWNLOAD_THRESHOLD_BYTES = 250L * 1024L * 1024L
    }
}

data class RuntimeCandidate(
    val runtimeId: String,
    val displayName: String,
    val supportedFormats: Set<String>,
    val supportedArchitectures: Set<String>,
    val supportedAbis: Set<String>,
    val isBundledAndAvailable: Boolean,
    val version: String,
    val pinnedCommit: String? = null,
)

data class DevicePreflightContext(
    val supportedAbis: List<String>,
    val availableMemoryBytes: Long,
    val totalMemoryBytes: Long,
    val ramClassLabel: String = "UNKNOWN",
    val cpuCoreCount: Int = 4,
    val isOnMeteredNetwork: Boolean = false,
    val freeStorageOverrideBytes: Long? = null,
    val availableRuntimes: List<RuntimeCandidate> = listOf(defaultBundledLlamaCppCandidate(supportedAbis)),
) {
    companion object {
        fun defaultBundledLlamaCppCandidate(abis: List<String> = listOf("arm64-v8a", "x86_64")): RuntimeCandidate {
            return RuntimeCandidate(
                runtimeId = "llama-cpp-gguf",
                displayName = "llama.cpp (GGUF)",
                supportedFormats = setOf("gguf"),
                supportedArchitectures = setOf("*"),
                supportedAbis = abis.toSet().ifEmpty { setOf("arm64-v8a", "x86_64") },
                isBundledAndAvailable = true,
                version = "pinned",
            )
        }
    }
}

data class InstallFileSpec(
    val relativePath: String,
    val downloadUrl: String? = null,
    val expectedSizeBytes: Long = -1L,
    val expectedSha256: String? = null,
    val hashSource: HashSource = HashSource.NONE,
    val localSourceFile: File? = null,
    val localSafUri: String? = null,
    val isRequired: Boolean = true,
    val authTokenProvider: (() -> String?)? = null,
)

data class InstallRequest(
    val jobId: String,
    val modelKey: String,
    val repositoryId: String?,
    val sourceType: ModelSourceType,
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
    val capabilities: Set<String> = setOf("TEXT_GENERATION"),
    val files: List<InstallFileSpec>,
    val approvals: InstallApprovalState = InstallApprovalState(),
    val allowOverwriteExisting: Boolean = false,
    val validateGgufMagicHeader: Boolean = true,
    val safetyStorageReserveBytes: Long = DEFAULT_STORAGE_RESERVE_BYTES,
    val preflightContext: DevicePreflightContext,
    val safCopyHandler: (suspend (spec: InstallFileSpec, destinationFile: File, onProgress: suspend (Long, Long) -> Unit) -> Long)? = null,
) {
    companion object {
        const val DEFAULT_STORAGE_RESERVE_BYTES = 256L * 1024L * 1024L
    }
}

data class TestLoadResult(
    val passed: Boolean,
    val outputPreview: String? = null,
    val ttftMs: Double? = null,
    val tokensPerSec: Double? = null,
    val peakMemoryBytes: Long? = null,
    val loadTimeMs: Long? = null,
    val failureReason: String? = null,
    val isMeasured: Boolean = true,
)

fun interface ModelTestLoadHook {
    suspend fun runTestLoad(
        model: ModelEntity,
        files: List<ModelFileEntity>,
        profile: ModelProfileEntity,
        modelDir: File,
    ): TestLoadResult
}

data class InstallProgressState(
    val jobId: String,
    val modelKey: String,
    val currentStep: InstallStep,
    val completedSteps: Set<InstallStep>,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val verificationStatuses: Map<String, VerificationStatus> = emptyMap(),
    val message: String = "",
    val isRollback: Boolean = false,
)

sealed class InstallEvent {
    data class StepStarted(val jobId: String, val modelKey: String, val step: InstallStep) : InstallEvent()
    data class StepCompleted(val jobId: String, val modelKey: String, val step: InstallStep, val detail: String) : InstallEvent()
    data class ProgressUpdated(
        val jobId: String,
        val modelKey: String,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long = 0L,
    ) : InstallEvent()
    data class ApprovalRequired(
        val jobId: String,
        val modelKey: String,
        val gates: Set<InstallApprovalGate>,
        val reasons: List<String>,
    ) : InstallEvent()
    data class RollbackStarted(val jobId: String, val modelKey: String, val reason: String) : InstallEvent()
    data class Completed(val jobId: String, val modelKey: String, val warnings: List<String>) : InstallEvent()
    data class Failed(
        val jobId: String,
        val modelKey: String,
        val failedStep: InstallStep,
        val errorCode: String,
        val message: String,
        val rolledBack: Boolean,
    ) : InstallEvent()
    data class Cancelled(val jobId: String, val modelKey: String, val rolledBack: Boolean) : InstallEvent()
}

sealed interface InstallOutcome {
    data class Success(
        val model: ModelEntity,
        val files: List<ModelFileEntity>,
        val profile: ModelProfileEntity,
        val testLoadResult: TestLoadResult?,
        val verificationStatuses: Map<String, VerificationStatus>,
        val selectedRuntime: RuntimeCandidate,
        val warnings: List<String> = emptyList(),
    ) : InstallOutcome

    data class NeedsApproval(
        val jobId: String,
        val modelKey: String,
        val requiredGates: Set<InstallApprovalGate>,
        val reasons: List<String>,
    ) : InstallOutcome

    data class Cancelled(
        val jobId: String,
        val modelKey: String,
        val rolledBack: Boolean,
    ) : InstallOutcome

    data class Failure(
        val jobId: String,
        val modelKey: String,
        val failedStep: InstallStep,
        val errorCode: String,
        val message: String,
        val rolledBack: Boolean,
        val preservedExistingModel: Boolean,
        val redactedDiagnostic: String,
    ) : InstallOutcome
}

/**
 * Storage/database abstraction for [ModelInstaller] enabling both Room-backed production installs
 * and fast deterministic JVM unit tests.
 */
interface ModelPersistenceStore {
    suspend fun getModel(modelKey: String): ModelEntity?
    suspend fun getModelFiles(modelKey: String): List<ModelFileEntity>
    suspend fun getModelProfile(modelKey: String): ModelProfileEntity?
    suspend fun upsertJob(job: InstallationJobEntity)
    suspend fun updateJobProgress(jobId: String, state: InstallJobState, bytesDownloaded: Long, totalBytes: Long, updatedAt: Long)
    suspend fun updateJobTerminal(
        jobId: String,
        state: InstallJobState,
        errorCode: String?,
        errorMessage: String?,
        retryCount: Int,
        finishedAt: Long?,
        updatedAt: Long,
    )
    suspend fun registerModelAtomically(
        model: ModelEntity,
        files: List<ModelFileEntity>,
        profile: ModelProfileEntity?,
    )
    suspend fun upsertProfile(profile: ModelProfileEntity)
    suspend fun updateModelReady(modelKey: String, isCompatibilityMeasured: Boolean, updatedAt: Long)
    suspend fun restoreModelSnapshot(
        modelKey: String,
        previousModel: ModelEntity?,
        previousFiles: List<ModelFileEntity>,
        previousProfile: ModelProfileEntity?,
    )
}

class RoomModelPersistenceStore(
    private val database: SkydiveDatabase,
) : ModelPersistenceStore {
    override suspend fun getModel(modelKey: String): ModelEntity? = database.modelDao().getByKey(modelKey)

    override suspend fun getModelFiles(modelKey: String): List<ModelFileEntity> =
        database.modelFileDao().getForModel(modelKey)

    override suspend fun getModelProfile(modelKey: String): ModelProfileEntity? =
        database.modelProfileDao().getByModelKey(modelKey)

    override suspend fun upsertJob(job: InstallationJobEntity) {
        database.installationJobDao().upsert(job)
    }

    override suspend fun updateJobProgress(
        jobId: String,
        state: InstallJobState,
        bytesDownloaded: Long,
        totalBytes: Long,
        updatedAt: Long,
    ) {
        database.installationJobDao().updateProgress(jobId, state, bytesDownloaded, totalBytes, updatedAt)
    }

    override suspend fun updateJobTerminal(
        jobId: String,
        state: InstallJobState,
        errorCode: String?,
        errorMessage: String?,
        retryCount: Int,
        finishedAt: Long?,
        updatedAt: Long,
    ) {
        database.installationJobDao().updateTerminalOrError(
            jobId = jobId,
            state = state,
            errorCode = errorCode,
            errorMessage = errorMessage,
            retryCount = retryCount,
            finishedAt = finishedAt,
            updatedAt = updatedAt,
        )
    }

    override suspend fun registerModelAtomically(
        model: ModelEntity,
        files: List<ModelFileEntity>,
        profile: ModelProfileEntity?,
    ) {
        database.registerModelAtomically(model, files, profile)
    }

    override suspend fun upsertProfile(profile: ModelProfileEntity) {
        database.modelProfileDao().upsert(profile)
    }

    override suspend fun updateModelReady(
        modelKey: String,
        isCompatibilityMeasured: Boolean,
        updatedAt: Long,
    ) {
        database.withSingleWriterTransaction {
            val current = database.modelDao().getByKey(modelKey) ?: return@withSingleWriterTransaction
            database.modelDao().update(
                current.copy(
                    state = ModelState.READY,
                    isCompatibilityMeasured = isCompatibilityMeasured,
                    revision = current.revision + 1L,
                    updatedAt = updatedAt,
                ),
            )
        }
    }

    override suspend fun restoreModelSnapshot(
        modelKey: String,
        previousModel: ModelEntity?,
        previousFiles: List<ModelFileEntity>,
        previousProfile: ModelProfileEntity?,
    ) {
        database.withSingleWriterTransaction {
            if (previousModel == null) {
                database.modelDao().deleteByKey(modelKey)
            } else {
                database.modelDao().upsert(previousModel)
                database.modelFileDao().deleteForModel(modelKey)
                if (previousFiles.isNotEmpty()) {
                    database.modelFileDao().insertAll(previousFiles)
                }
                if (previousProfile != null) {
                    database.modelProfileDao().upsert(previousProfile)
                } else {
                    database.modelProfileDao().deleteByModelKey(modelKey)
                }
            }
        }
    }
}
