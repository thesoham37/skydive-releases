package com.soham.skydive.modelhub

import com.soham.skydive.runtime.LlamaCppNativeBridge
import com.soham.skydive.storage.AccelerationChoice
import com.soham.skydive.storage.AdapterType
import com.soham.skydive.storage.InstallJobState
import com.soham.skydive.storage.ModelSessionState
import com.soham.skydive.storage.ModelState
import com.soham.skydive.storage.VerificationMethod
import com.soham.skydive.task.TaskState

/**
 * All 9 required AMO Model Hub screens/states.
 */
enum class ModelHubRoute(val label: String) {
    DISCOVER("Discover"),
    MODEL_DETAILS("Details"),
    COMPATIBILITY("Compatibility"),
    INSTALL_REVIEW("Install Review"),
    INSTALL_PROGRESS("Progress"),
    LIBRARY("Library"),
    RUNTIME_CONTROLS("Runtime"),
    SCHEDULER("Scheduler"),
    DIAGNOSTICS("Diagnostics"),
}

enum class CompatibilityVerdict(val label: String) {
    COMPATIBLE("COMPATIBLE"),
    CONDITIONAL("CONDITIONAL"),
    INCOMPATIBLE("INCOMPATIBLE"),
}

data class CompatibilityBreakdownItem(
    val label: String,
    val value: String,
    val formulaNote: String,
    val verdict: CompatibilityVerdict,
)

data class CompatibilityAssessmentUi(
    val modelKey: String,
    val modelName: String,
    val verdict: CompatibilityVerdict,
    val reasons: List<String>,
    val recommendations: List<String> = emptyList(),
    val estimatedWeightsBytes: Long = 0L,
    val estimatedKvCacheBytes: Long = 0L,
    val estimatedRuntimeOverheadBytes: Long = 0L,
    val estimatedTotalRamBytes: Long = 0L,
    val availableRamBytes: Long = 0L,
    val requiredStorageBytes: Long = 0L,
    val availableStorageBytes: Long = 0L,
    val breakdown: List<CompatibilityBreakdownItem> = emptyList(),
    val isMeasured: Boolean = false,
)

data class DiscoverFilterState(
    val query: String = "",
    val selectedTask: String? = null,
    val selectedFormat: String? = null,
    val selectedSizeBand: String? = null,
    val selectedQuant: String? = null,
    val selectedLicense: String? = null,
    val selectedCompatibility: CompatibilityVerdict? = null,
) {
    val activeFilterCount: Int
        get() = listOfNotNull(
            selectedTask,
            selectedFormat,
            selectedSizeBand,
            selectedQuant,
            selectedLicense,
            selectedCompatibility,
        ).size
}

data class CatalogFileUi(
    val relativePath: String,
    val displayName: String,
    val quantization: String? = null,
    val sizeBytes: Long = 0L,
    val hasPublisherSha256: Boolean = false,
)

data class CatalogModelUi(
    val modelKey: String,
    val publisher: String,
    val displayName: String,
    val pinnedRevision: String,
    val summaryPlainText: String,
    val architecture: String,
    val parameterCount: String? = null,
    val format: String = "GGUF",
    val quantization: String? = null,
    val capabilities: List<String> = emptyList(),
    val licenseId: String? = null,
    val sourceUrl: String? = null,
    val adapterType: AdapterType = AdapterType.LOCAL_SAF,
    val totalSizeBytes: Long = 0L,
    val requiredStorageBytes: Long = 0L,
    val estimatedRamBytes: Long = 0L,
    val provenanceNote: String = "Local catalog entry",
    val confidenceLabel: String = "Estimated",
    val compatibilityVerdict: CompatibilityVerdict = CompatibilityVerdict.CONDITIONAL,
    val isInstalled: Boolean = false,
    val installedState: ModelState = ModelState.NOT_INSTALLED,
    val availableFiles: List<CatalogFileUi> = emptyList(),
    val selectedFilePath: String? = null,
    val isLoadingDetails: Boolean = false,
    val storageOwnerLabel: String = "SKYDIVE Local Storage",
    val universalStatus: com.soham.skydive.marketplace.UniversalCompatibilityStatus =
        com.soham.skydive.marketplace.UniversalCompatibilityStatus.READY_TO_INSTALL,
    val universalExplanation: String = "",
    val targetRuntimeLabel: String = "llama.cpp (GGUF)",
    val canOneClickInstall: Boolean = true,
)

enum class InstallStepStatus {
    PENDING,
    ACTIVE,
    SUCCEEDED,
    FAILED,
    SKIPPED,
}

data class InstallStepUi(
    val stepNumber: Int,
    val title: String,
    val detail: String,
    val status: InstallStepStatus = InstallStepStatus.PENDING,
)

data class HashVerificationUi(
    val publisherSha256: String? = null,
    val localComputedSha256: String? = null,
    val method: VerificationMethod = VerificationMethod.UNVERIFIED,
    val isVerified: Boolean = false,
)

data class InstallReviewUi(
    val model: CatalogModelUi,
    val compatibility: CompatibilityAssessmentUi,
    val downloadSizeBytes: Long,
    val requiredFreeStorageBytes: Long,
    val availableStorageBytes: Long,
    val wifiOnlyDefault: Boolean = true,
    val allowMobileData: Boolean = false,
    val licenseAccepted: Boolean = false,
    val notes: List<String> = emptyList(),
) {
    val storageCheckPassed: Boolean
        get() = availableStorageBytes >= requiredFreeStorageBytes
    val canStartInstall: Boolean
        get() = storageCheckPassed &&
            (model.licenseId.isNullOrBlank() || licenseAccepted) &&
            compatibility.verdict != CompatibilityVerdict.INCOMPATIBLE
}

data class InstallProgressUi(
    val jobId: String,
    val modelKey: String,
    val displayName: String,
    val pinnedRevision: String,
    val jobState: InstallJobState,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val retryCount: Int = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val allowMobileData: Boolean = false,
    val steps: List<InstallStepUi> = defaultTwelveStepPipeline(),
    val verification: HashVerificationUi = HashVerificationUi(),
) {
    val progressFraction: Float
        get() = if (totalBytes <= 0L) 0f else (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

fun defaultTwelveStepPipeline(
    activeStep: Int = 0,
    completedThrough: Int = 0,
    failedStep: Int? = null,
): List<InstallStepUi> {
    val labels = listOf(
        "Resolve metadata" to "Inspect exact revision and repository manifest",
        "Check license gate" to "Verify explicit license terms acceptance",
        "Preflight storage" to "Confirm free space for download + staging buffer",
        "Preflight memory" to "Evaluate compatibility formula against device RAM",
        "Reserve staging dir" to "Create isolated private staging workspace",
        "Check network policy" to "Enforce Wi-Fi-only or approved mobile data policy",
        "Fetch / import shards" to "Stream shards into staging directory with resume",
        "Verify byte length" to "Confirm exact transferred shard byte counts",
        "Verify SHA-256" to "Distinguish publisher digest vs local-computed hash",
        "Atomic register" to "Move verified files into immutable model root",
        "Write runtime profile" to "Persist recommended context, threads, and cap",
        "Mark library ready" to "Promote model to READY (or QUARANTINED on mismatch)",
    )
    return labels.mapIndexed { index, (title, detail) ->
        val num = index + 1
        val status = when {
            failedStep == num -> InstallStepStatus.FAILED
            num <= completedThrough -> InstallStepStatus.SUCCEEDED
            num == activeStep -> InstallStepStatus.ACTIVE
            else -> InstallStepStatus.PENDING
        }
        InstallStepUi(stepNumber = num, title = title, detail = detail, status = status)
    }
}

data class InstalledModelUi(
    val modelKey: String,
    val displayName: String,
    val publisher: String,
    val pinnedRevision: String,
    val format: String,
    val quantization: String?,
    val architecture: String,
    val sizeBytes: Long,
    val state: ModelState,
    val verificationMethod: VerificationMethod,
    val sha256Preview: String? = null,
    val isActive: Boolean = false,
    val isMeasured: Boolean = false,
    val provenanceNote: String? = null,
)

data class RuntimeProfileUi(
    val modelKey: String,
    val modelName: String,
    val contextLimitTokens: Int,
    val maxContextTokens: Int = 8192,
    val recommendedContextTokens: Int = 2048,
    val outputLimitTokens: Int,
    val maxOutputTokens: Int = 2048,
    val recommendedOutputTokens: Int = 512,
    val threadCount: Int,
    val maxThreads: Int = 8,
    val recommendedThreads: Int = 4,
    val memoryBudgetBytes: Long,
    val minMemoryBudgetBytes: Long = 512L * 1024L * 1024L,
    val maxMemoryBudgetBytes: Long = 8L * 1024L * 1024L * 1024L,
    val recommendedMemoryBudgetBytes: Long = 2L * 1024L * 1024L * 1024L,
    val accelerationChoice: AccelerationChoice = AccelerationChoice.CPU,
    val availableAccelerations: List<AccelerationChoice> = listOf(AccelerationChoice.AUTO, AccelerationChoice.CPU),
    val isUserOverridden: Boolean = false,
    val recommendationReason: String = "Derived from detected RAM class and CPU topology.",
)

data class SchedulerSessionUi(
    val sessionId: String,
    val modelKey: String,
    val modelName: String,
    val state: ModelSessionState,
    val priority: Int,
    val reservationBytes: Long,
    val measuredPeakMemoryBytes: Long = 0L,
    val threadCap: Int = 1,
    val contextLimitTokens: Int = 2048,
    val lastUsedAtLabel: String = "",
)

data class QueuedTaskUi(
    val taskId: String,
    val title: String,
    val modelKey: String?,
    val priority: Int,
    val state: TaskState,
    val estimatedMemoryBytes: Long = 0L,
    val reason: String = "Waiting for available memory budget",
)

data class SchedulerUiState(
    val totalBudgetBytes: Long = 0L,
    val reservedBytes: Long = 0L,
    val activeUsedBytes: Long = 0L,
    val maxConcurrentModels: Int = 1,
    val thermalNote: String = "Nominal",
    val activeSessions: List<SchedulerSessionUi> = emptyList(),
    val queuedTasks: List<QueuedTaskUi> = emptyList(),
)

data class BenchmarkRowUi(
    val id: Long,
    val modelName: String,
    val runtimeLabel: String,
    val ttftMs: Double? = null,
    val tokensPerSec: Double? = null,
    val peakMemoryBytes: Long? = null,
    val coldLoadMs: Long? = null,
    val warmLoadMs: Long? = null,
    val passed: Boolean = true,
    val failureReason: String? = null,
    val isMeasured: Boolean = false,
    val recordedAtLabel: String = "",
)

data class DiagnosticsErrorUi(
    val timestampLabel: String,
    val code: String,
    val component: String,
    val message: String,
)

data class DiagnosticsUiState(
    val runtimeName: String = "llama.cpp (local JNI)",
    val pinnedLlamaTag: String = LlamaCppNativeBridge.PINNED_LLAMA_TAG,
    val pinnedLlamaCommit: String = LlamaCppNativeBridge.PINNED_LLAMA_COMMIT,
    val nativeLibraryLoaded: Boolean = false,
    val nativeLoadError: String? = null,
    val deviceAbi: String = "unknown",
    val supportedAbis: List<String> = emptyList(),
    val flavorName: String = "offline",
    val isNetworkAllowed: Boolean = false,
    val benchmarks: List<BenchmarkRowUi> = emptyList(),
    val recentErrors: List<DiagnosticsErrorUi> = emptyList(),
    val lastExportPreview: String? = null,
)

data class ModelHubUiState(
    val currentRoute: ModelHubRoute = ModelHubRoute.DISCOVER,
    val isOfflineFlavor: Boolean = true,
    val isSearching: Boolean = false,
    val selectedCategory: com.soham.skydive.marketplace.ModelCategory = com.soham.skydive.marketplace.ModelCategory.LANGUAGE,
    val runtimeSummaryLine: String = com.soham.skydive.marketplace.UniversalRuntimeRegistry.summaryLine(),
    val filterState: DiscoverFilterState = DiscoverFilterState(),
    val availableTasks: List<String> = listOf("chat", "coding", "reasoning", "summarization"),
    val availableFormats: List<String> = listOf("GGUF", "ONNX", "LiteRT-LM", "LiteRT", "Safetensors"),
    val availableSizeBands: List<String> = listOf("<1 GB", "1-3 GB", "3-6 GB", ">6 GB"),
    val availableQuants: List<String> = listOf("Q4_K_M", "Q5_K_M", "Q6_K", "Q8_0"),
    val availableLicenses: List<String> = listOf("Apache-2.0", "MIT", "Gemma", "Llama"),
    val catalogModels: List<CatalogModelUi> = emptyList(),
    val selectedModel: CatalogModelUi? = null,
    val compatibilityAssessment: CompatibilityAssessmentUi? = null,
    val installReview: InstallReviewUi? = null,
    val installProgress: InstallProgressUi? = null,
    val installedModels: List<InstalledModelUi> = emptyList(),
    val runtimeProfile: RuntimeProfileUi? = null,
    val scheduler: SchedulerUiState = SchedulerUiState(),
    val diagnostics: DiagnosticsUiState = DiagnosticsUiState(),
    val noticeBanner: String? = null,
)

interface ModelHubActions {
    fun onNavigate(route: ModelHubRoute) {}
    fun onBack() {}
    fun onUpdateFilter(filter: DiscoverFilterState) {}
    fun onSelectCategory(category: com.soham.skydive.marketplace.ModelCategory) {}
    fun onSearchSubmit(query: String) {}
    fun onImportGgufSaf() {}
    fun onSelectCatalogModel(modelKey: String) {}
    fun onOpenCompatibility(modelKey: String) {}
    fun onOpenInstallReview(modelKey: String) {}
    fun onOneClickInstall(modelKey: String) {}
    fun onToggleAllowMobileData(allow: Boolean) {}
    fun onToggleLicenseAccepted(accepted: Boolean) {}
    fun onConfirmInstall(modelKey: String) {}
    fun onPauseInstall(jobId: String) {}
    fun onResumeInstall(jobId: String) {}
    fun onCancelInstall(jobId: String) {}
    fun onRetryInstall(jobId: String) {}
    fun onLoadModel(modelKey: String) {}
    fun onUnloadModel(modelKey: String) {}
    fun onActivateModel(modelKey: String) {}
    fun onConfigureModel(modelKey: String) {}
    fun onDeleteInstalledModel(modelKey: String) {}
    fun onUpdateRuntimeProfile(profile: RuntimeProfileUi) {}
    fun onResetRuntimeToRecommended(modelKey: String) {}
    fun onPauseSession(sessionId: String) {}
    fun onCancelSession(sessionId: String) {}
    fun onCancelQueuedTask(taskId: String) {}
    fun onRunBenchmark(modelKey: String?) {}
    fun onExportRedactedDiagnostics(redactedPayload: String) {}
    fun onOpenInPocketPal(modelKey: String) {}
    fun onSelectModelFile(modelKey: String, relativePath: String) {}
}
