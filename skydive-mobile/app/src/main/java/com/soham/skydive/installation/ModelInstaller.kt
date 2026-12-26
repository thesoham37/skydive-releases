package com.soham.skydive.installation

import com.soham.skydive.discovery.ModelSourceType
import com.soham.skydive.security.DiagnosticRedactor
import com.soham.skydive.security.HashVerifier
import com.soham.skydive.security.LicensePolicy
import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.ValidationResult
import com.soham.skydive.security.VerificationStatus
import com.soham.skydive.storage.AccelerationChoice
import com.soham.skydive.storage.InstallJobState
import com.soham.skydive.storage.InstallationJobEntity
import com.soham.skydive.storage.ModelEntity
import com.soham.skydive.storage.ModelFileEntity
import com.soham.skydive.storage.ModelProfileEntity
import com.soham.skydive.storage.ModelRootStorage
import com.soham.skydive.storage.ModelState
import com.soham.skydive.storage.VerificationMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Transactional 12-step automatic-control model installer (Master Prompt §5.3).
 *
 * Security & reliability invariants:
 * - Never executes downloaded scripts, native libraries, or repository plugins.
 * - Model weights are treated strictly as untrusted data until verified and validated.
 * - Never overwrites a working model without explicit [InstallApprovalGate.DESTRUCTIVE_REPLACE].
 * - Never silently overwrites a user-overridden [ModelProfileEntity].
 * - On ANY error or cancellation, Step 12 rolls back staging and DB registration while restoring
 *   any previously working model intact.
 */
class ModelInstaller(
    private val modelRootStorage: ModelRootStorage,
    private val persistence: ModelPersistenceStore,
    private val downloader: ModelDownloader = NoOpOfflineDownloader,
    private val testLoadHook: ModelTestLoadHook? = null,
    private val allowLoopbackHttpForTests: Boolean = false,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _progress = MutableStateFlow<InstallProgressState?>(null)
    val progress: StateFlow<InstallProgressState?> = _progress.asStateFlow()

    private val _events = MutableSharedFlow<InstallEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<InstallEvent> = _events.asSharedFlow()

    private val json = Json { encodeDefaults = true }

    private class InstallStepException(
        val step: InstallStep,
        val errorCode: String,
        override val message: String,
        val retryable: Boolean = false,
    ) : Exception(message)

    suspend fun install(request: InstallRequest): InstallOutcome {
        val now = clockMs()
        val completedSteps = linkedSetOf<InstallStep>()
        val warnings = mutableListOf<String>()
        val verificationStatuses = linkedMapOf<String, VerificationStatus>()

        var stagingDir: File? = null
        var backupDir: File? = null
        var previousModel: ModelEntity? = null
        var previousFiles: List<ModelFileEntity> = emptyList()
        var previousProfile: ModelProfileEntity? = null
        var touchedInstalledFiles = false
        var touchedDbRegistration = false
        var activeStep = InstallStep.RESOLVE_REVISION
        val movedDestFiles = mutableListOf<File>()

        val expectedTotalBytes = request.files.filter { it.expectedSizeBytes > 0L }.sumOf { it.expectedSizeBytes }

        // Persist initial durable job row so WorkManager/UI can track across process death
        runCatching {
            persistence.upsertJob(
                InstallationJobEntity(
                    jobId = request.jobId,
                    modelKey = request.modelKey,
                    repositoryId = request.repositoryId,
                    pinnedRevision = request.requestedRevision.trim().ifEmpty { "unresolved" },
                    state = InstallJobState.PENDING,
                    bytesDownloaded = 0L,
                    totalBytes = expectedTotalBytes.coerceAtLeast(0L),
                    retryCount = 0,
                    stagingRelativeDir = "staging/${request.jobId}",
                    allowMobileData = request.approvals.allowMobileData,
                    licenseAccepted = request.approvals.licenseAccepted,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }

        suspend fun beginStep(step: InstallStep, detail: String = step.displayTitle) {
            coroutineContext.ensureActive()
            activeStep = step
            _progress.value = InstallProgressState(
                jobId = request.jobId,
                modelKey = request.modelKey,
                currentStep = step,
                completedSteps = completedSteps.toSet(),
                bytesDownloaded = _progress.value?.bytesDownloaded ?: 0L,
                totalBytes = expectedTotalBytes.coerceAtLeast(0L),
                verificationStatuses = verificationStatuses.toMap(),
                message = detail,
            )
            _events.emit(InstallEvent.StepStarted(request.jobId, request.modelKey, step))
        }

        suspend fun completeStep(step: InstallStep, detail: String) {
            completedSteps += step
            _progress.value = _progress.value?.copy(
                completedSteps = completedSteps.toSet(),
                message = detail,
            )
            _events.emit(InstallEvent.StepCompleted(request.jobId, request.modelKey, step, detail))
        }

        suspend fun rollback(
            reason: String,
            failedStep: InstallStep,
            errorCode: String,
            isCancellation: Boolean,
        ): InstallOutcome = withContext(NonCancellable) {
            _events.emit(InstallEvent.RollbackStarted(request.jobId, request.modelKey, reason))
            _progress.value = InstallProgressState(
                jobId = request.jobId,
                modelKey = request.modelKey,
                currentStep = InstallStep.ROLLBACK,
                completedSteps = completedSteps.toSet(),
                verificationStatuses = verificationStatuses.toMap(),
                message = "Rolling back: ${DiagnosticRedactor.redact(reason)}",
                isRollback = true,
            )

            var rollbackClean = true
            try {
                if (touchedInstalledFiles) {
                    // Remove newly placed destination files if this was a brand-new install,
                    // or clear replaced directory before restoring backup.
                    val modelDir = runCatching { modelRootStorage.modelDir(request.modelKey) }.getOrNull()
                    if (previousModel == null) {
                        movedDestFiles.forEach { file ->
                            runCatching { file.delete() }
                        }
                        if (modelDir != null && modelDir.exists()) {
                            runCatching { modelDir.deleteRecursively() }
                        }
                    } else if (backupDir != null && backupDir!!.exists() && modelDir != null) {
                        runCatching {
                            if (modelDir.exists()) modelDir.deleteRecursively()
                            moveDirectory(backupDir!!, modelDir)
                        }.onFailure { rollbackClean = false }
                    }
                }
                if (touchedDbRegistration) {
                    runCatching {
                        persistence.restoreModelSnapshot(
                            modelKey = request.modelKey,
                            previousModel = previousModel,
                            previousFiles = previousFiles,
                            previousProfile = previousProfile,
                        )
                    }.onFailure { rollbackClean = false }
                }
            } finally {
                // Always remove staging/backup artifacts
                runCatching { stagingDir?.deleteRecursively() }
                runCatching { backupDir?.deleteRecursively() }
            }

            val redacted = DiagnosticRedactor.redact(reason)
            val terminalState = when {
                isCancellation -> InstallJobState.CANCELLED
                rollbackClean -> InstallJobState.ROLLED_BACK
                else -> InstallJobState.FAILED
            }
            runCatching {
                persistence.updateJobTerminal(
                    jobId = request.jobId,
                    state = terminalState,
                    errorCode = errorCode,
                    errorMessage = redacted,
                    retryCount = 0,
                    finishedAt = clockMs(),
                    updatedAt = clockMs(),
                )
            }

            if (isCancellation) {
                _events.emit(InstallEvent.Cancelled(request.jobId, request.modelKey, rollbackClean))
                InstallOutcome.Cancelled(request.jobId, request.modelKey, rollbackClean)
            } else {
                _events.emit(
                    InstallEvent.Failed(
                        jobId = request.jobId,
                        modelKey = request.modelKey,
                        failedStep = failedStep,
                        errorCode = errorCode,
                        message = redacted,
                        rolledBack = rollbackClean,
                    ),
                )
                InstallOutcome.Failure(
                    jobId = request.jobId,
                    modelKey = request.modelKey,
                    failedStep = failedStep,
                    errorCode = errorCode,
                    message = redacted,
                    rolledBack = rollbackClean,
                    preservedExistingModel = previousModel != null && rollbackClean,
                    redactedDiagnostic = "step=${failedStep.name} code=$errorCode detail=$redacted",
                )
            }
        }

        try {
            // =====================================================================
            // STEP 1: Resolve exact pinned revision and required files
            // =====================================================================
            beginStep(InstallStep.RESOLVE_REVISION)
            val keyValidation = PathSafetyValidator.validateModelKey(request.modelKey)
            if (keyValidation is ValidationResult.Invalid) {
                throw InstallStepException(
                    InstallStep.RESOLVE_REVISION,
                    "INVALID_MODEL_KEY",
                    "Invalid modelKey: ${keyValidation.reason}",
                )
            }
            val jobIdValidation = PathSafetyValidator.validateModelKey(request.jobId)
            if (jobIdValidation is ValidationResult.Invalid) {
                throw InstallStepException(
                    InstallStep.RESOLVE_REVISION,
                    "INVALID_JOB_ID",
                    "Invalid jobId: ${jobIdValidation.reason}",
                )
            }
            val pinnedRevision = request.requestedRevision.trim()
            val isRemote = request.sourceType != ModelSourceType.LOCAL_SAF
            if (pinnedRevision.isEmpty() || (isRemote && pinnedRevision.lowercase(Locale.ROOT) in MUTABLE_REVISIONS)) {
                throw InstallStepException(
                    InstallStep.RESOLVE_REVISION,
                    "REVISION_NOT_PINNED",
                    "Remote installation requires an exact pinned revision (got '$pinnedRevision').",
                )
            }
            val requiredFiles = request.files.filter { it.isRequired }
            if (requiredFiles.isEmpty()) {
                throw InstallStepException(
                    InstallStep.RESOLVE_REVISION,
                    "NO_REQUIRED_FILES",
                    "Installation request contains no required model files.",
                )
            }
            for (spec in request.files) {
                val pathCheck = PathSafetyValidator.validateRelativePath(
                    spec.relativePath,
                    requireAllowedModelExtension = true,
                )
                if (pathCheck is ValidationResult.Invalid) {
                    throw InstallStepException(
                        InstallStep.RESOLVE_REVISION,
                        "UNSAFE_FILE_PATH",
                        "Rejected file '${spec.relativePath}': ${pathCheck.reason}",
                    )
                }
            }

            // Snapshot any existing model so rollback preserves previously working models
            previousModel = persistence.getModel(request.modelKey)
            previousFiles = if (previousModel != null) persistence.getModelFiles(request.modelKey) else emptyList()
            previousProfile = if (previousModel != null) persistence.getModelProfile(request.modelKey) else null

            val replacingWorkingModel = previousModel != null &&
                previousModel.state in setOf(ModelState.READY, ModelState.LOADED, ModelState.ACTIVE, ModelState.UNLOADED)
            if (replacingWorkingModel && !request.allowOverwriteExisting && !request.approvals.allowDestructiveReplace) {
                return emitApprovalNeeded(
                    request = request,
                    gates = setOf(InstallApprovalGate.DESTRUCTIVE_REPLACE),
                    reasons = listOf("Replacing existing working model '${previousModel.displayName}' requires explicit confirmation."),
                )
            }
            completeStep(InstallStep.RESOLVE_REVISION, "Pinned revision $pinnedRevision (${request.files.size} file(s))")

            // =====================================================================
            // STEP 2: Check license constraints and source provenance
            // =====================================================================
            beginStep(InstallStep.CHECK_LICENSE_AND_PROVENANCE)
            if (isRemote && !request.sourceUrl.isNullOrBlank()) {
                val urlCheck = validateRemoteUrl(request.sourceUrl)
                if (urlCheck is ValidationResult.Invalid) {
                    throw InstallStepException(
                        InstallStep.CHECK_LICENSE_AND_PROVENANCE,
                        "UNSAFE_SOURCE_URL",
                        "Rejected source URL: ${urlCheck.reason}",
                    )
                }
            }
            for (spec in request.files) {
                if (isRemote && spec.downloadUrl != null) {
                    val urlCheck = validateRemoteUrl(spec.downloadUrl)
                    if (urlCheck is ValidationResult.Invalid) {
                        throw InstallStepException(
                            InstallStep.CHECK_LICENSE_AND_PROVENANCE,
                            "UNSAFE_DOWNLOAD_URL",
                            "Rejected download URL for '${spec.relativePath}': ${urlCheck.reason}",
                        )
                    }
                }
            }

            val licenseAssessment = LicensePolicy.classify(request.licenseId)
            val missingGates = linkedSetOf<InstallApprovalGate>()
            val gateReasons = mutableListOf<String>()
            if (licenseAssessment.requiresExplicitAcceptance && !request.approvals.licenseAccepted) {
                missingGates += InstallApprovalGate.LICENSE_ACCEPTANCE
                gateReasons += licenseAssessment.summary
            }

            // Also inspect remote approval gates cleanly so UI can ask once in a single dialog!
            val requiresRemoteDownload = request.files.any { it.localSourceFile == null && it.localSafUri == null }
            if (requiresRemoteDownload && expectedTotalBytes > request.approvals.largeDownloadThresholdBytes &&
                !request.approvals.allowLargeDownload
            ) {
                missingGates += InstallApprovalGate.LARGE_DOWNLOAD
                gateReasons += "Download size (${formatMb(expectedTotalBytes)}) exceeds the confirmation threshold."
            }
            if (requiresRemoteDownload && request.preflightContext.isOnMeteredNetwork &&
                request.approvals.requireWifiOnly && !request.approvals.allowMobileData
            ) {
                missingGates += InstallApprovalGate.MOBILE_DATA
                gateReasons += "Device is on a metered/mobile network; approve mobile data or connect to Wi-Fi."
            }

            if (missingGates.isNotEmpty()) {
                return emitApprovalNeeded(request, missingGates, gateReasons)
            }
            completeStep(InstallStep.CHECK_LICENSE_AND_PROVENANCE, "License: ${licenseAssessment.classification.name}")

            // =====================================================================
            // STEP 3: Preflight storage, download size, ABI, memory budget, runtime
            // =====================================================================
            beginStep(InstallStep.PREFLIGHT_CHECKS)
            persistence.updateJobProgress(request.jobId, InstallJobState.PREFLIGHT, 0L, expectedTotalBytes, clockMs())

            if (requiresRemoteDownload && !downloader.supportsNetworkDownload) {
                throw InstallStepException(
                    InstallStep.PREFLIGHT_CHECKS,
                    NoOpOfflineDownloader.ERROR_OFFLINE_FLAVOR,
                    "This build flavor does not allow network downloads. Import a local model file via SAF.",
                )
            }

            val freeBytes = request.preflightContext.freeStorageOverrideBytes ?: modelRootStorage.getFreeSpaceBytes()
            val backupOverhead = if (replacingWorkingModel) previousModel!!.totalSizeBytes else 0L
            val requiredDiskBytes = expectedTotalBytes + backupOverhead + request.safetyStorageReserveBytes
            if (freeBytes < requiredDiskBytes) {
                throw InstallStepException(
                    InstallStep.PREFLIGHT_CHECKS,
                    "INSUFFICIENT_STORAGE",
                    "Insufficient storage: need ${formatMb(requiredDiskBytes)} free (model + backup + reserve), " +
                        "have ${formatMb(freeBytes)}.",
                )
            }

            // Conservative working-set estimate: weights + 256 MiB runtime/KV/safety headroom
            val estimatedWorkingSet = expectedTotalBytes + MIN_RUNTIME_HEADROOM_BYTES
            if (expectedTotalBytes > 0L && request.preflightContext.availableMemoryBytes > 0L &&
                request.preflightContext.availableMemoryBytes < estimatedWorkingSet
            ) {
                warnings += "Model working set estimate (${formatMb(estimatedWorkingSet)}) is tight for currently available RAM " +
                    "(${formatMb(request.preflightContext.availableMemoryBytes)})."
            }
            completeStep(InstallStep.PREFLIGHT_CHECKS, "Storage OK (${formatMb(freeBytes)} free)")

            // =====================================================================
            // STEP 4: Select bundled compatible runtime adapter
            // =====================================================================
            beginStep(InstallStep.SELECT_RUNTIME_ADAPTER)
            val normalizedFormat = request.format.trim().lowercase(Locale.ROOT)
            val normalizedArch = request.architecture.trim().lowercase(Locale.ROOT)
            val deviceAbis = request.preflightContext.supportedAbis.map { it.trim() }.toSet()

            val selectedRuntime = request.preflightContext.availableRuntimes.firstOrNull { runtime ->
                runtime.isBundledAndAvailable &&
                    normalizedFormat in runtime.supportedFormats.map { it.lowercase(Locale.ROOT) } &&
                    ("*" in runtime.supportedArchitectures || normalizedArch == "unknown" ||
                        normalizedArch in runtime.supportedArchitectures.map { it.lowercase(Locale.ROOT) }) &&
                    (deviceAbis.isEmpty() || runtime.supportedAbis.any { it in deviceAbis })
            } ?: throw InstallStepException(
                InstallStep.SELECT_RUNTIME_ADAPTER,
                "NO_COMPATIBLE_RUNTIME",
                "No bundled runtime supports format '$normalizedFormat', architecture '$normalizedArch', and ABI $deviceAbis.",
            )
            completeStep(InstallStep.SELECT_RUNTIME_ADAPTER, "Selected runtime: ${selectedRuntime.displayName}")

            // =====================================================================
            // STEP 5: Download or copy files into isolated staging dir
            // =====================================================================
            beginStep(InstallStep.STAGE_FILES)
            persistence.updateJobProgress(request.jobId, InstallJobState.DOWNLOADING, 0L, expectedTotalBytes, clockMs())
            stagingDir = modelRootStorage.stagingJobDir(request.jobId)

            val stagedFilesByRelPath = linkedMapOf<String, File>()
            var cumulativeBytes = 0L

            for (spec in request.files) {
                coroutineContext.ensureActive()
                val stagedFile = resolveInsideStaging(stagingDir!!, spec.relativePath)
                stagedFile.parentFile?.mkdirs()

                val bytesForFile = when {
                    spec.localSourceFile != null -> {
                        val src = spec.localSourceFile
                        if (!src.exists() || !src.isFile) {
                            throw InstallStepException(
                                InstallStep.STAGE_FILES,
                                "LOCAL_SOURCE_MISSING",
                                "Local source file missing for '${spec.relativePath}'.",
                            )
                        }
                        copyLocalFileCancellable(src, stagedFile) { copied, total ->
                            val currentTotal = cumulativeBytes + copied
                            _events.emit(
                                InstallEvent.ProgressUpdated(
                                    request.jobId,
                                    request.modelKey,
                                    currentTotal,
                                    expectedTotalBytes.coerceAtLeast(total),
                                ),
                            )
                        }
                    }

                    spec.localSafUri != null -> {
                        val handler = request.safCopyHandler
                            ?: throw InstallStepException(
                                InstallStep.STAGE_FILES,
                                "SAF_HANDLER_MISSING",
                                "No SAF copy handler configured for local URI import.",
                            )
                        handler(spec, stagedFile) { copied, total ->
                            val currentTotal = cumulativeBytes + copied
                            _events.emit(
                                InstallEvent.ProgressUpdated(
                                    request.jobId,
                                    request.modelKey,
                                    currentTotal,
                                    expectedTotalBytes.coerceAtLeast(total),
                                ),
                            )
                        }
                    }

                    spec.downloadUrl != null -> {
                        val downloadResult = downloader.download(
                            DownloadRequest(
                                url = spec.downloadUrl,
                                destinationFile = stagedFile,
                                expectedSizeBytes = spec.expectedSizeBytes,
                                expectedSha256 = spec.expectedSha256,
                                authTokenProvider = spec.authTokenProvider,
                                requireWifiOnly = request.approvals.requireWifiOnly && !request.approvals.allowMobileData,
                                allowMobileData = request.approvals.allowMobileData,
                                computeSha256WhileDownloading = true,
                            ),
                        ) { progress ->
                            val currentTotal = cumulativeBytes + progress.bytesDownloaded
                            _progress.value = _progress.value?.copy(
                                bytesDownloaded = currentTotal,
                                totalBytes = expectedTotalBytes.coerceAtLeast(progress.totalBytes),
                            )
                            _events.emit(
                                InstallEvent.ProgressUpdated(
                                    request.jobId,
                                    request.modelKey,
                                    currentTotal,
                                    expectedTotalBytes.coerceAtLeast(progress.totalBytes),
                                    progress.bytesPerSecond,
                                ),
                            )
                        }
                        when (downloadResult) {
                            is DownloadResult.Success -> downloadResult.bytesDownloaded
                            is DownloadResult.Cancelled -> throw CancellationException("Download cancelled")
                            is DownloadResult.Paused -> throw InstallStepException(
                                InstallStep.STAGE_FILES,
                                "DOWNLOAD_PAUSED",
                                downloadResult.reason,
                                retryable = true,
                            )
                            is DownloadResult.Failure -> throw InstallStepException(
                                InstallStep.STAGE_FILES,
                                downloadResult.errorCode,
                                downloadResult.message,
                                retryable = downloadResult.retryable,
                            )
                        }
                    }

                    else -> throw InstallStepException(
                        InstallStep.STAGE_FILES,
                        "NO_FILE_SOURCE",
                        "File '${spec.relativePath}' has no download URL or local source.",
                    )
                }

                cumulativeBytes += bytesForFile
                stagedFilesByRelPath[spec.relativePath] = stagedFile
                persistence.updateJobProgress(
                    request.jobId,
                    InstallJobState.DOWNLOADING,
                    cumulativeBytes,
                    expectedTotalBytes.coerceAtLeast(cumulativeBytes),
                    clockMs(),
                )
            }
            completeStep(InstallStep.STAGE_FILES, "Staged ${stagedFilesByRelPath.size} file(s) (${formatMb(cumulativeBytes)})")

            // =====================================================================
            // STEP 6: Verify SHA-256 checksums (publisher vs local-computed)
            // =====================================================================
            beginStep(InstallStep.VERIFY_INTEGRITY)
            persistence.updateJobProgress(
                request.jobId,
                InstallJobState.VERIFYING,
                cumulativeBytes,
                expectedTotalBytes.coerceAtLeast(cumulativeBytes),
                clockMs(),
            )
            val verifiedDigests = linkedMapOf<String, Pair<String?, VerificationMethod>>()

            for (spec in request.files) {
                coroutineContext.ensureActive()
                val stagedFile = stagedFilesByRelPath[spec.relativePath]
                    ?: throw InstallStepException(
                        InstallStep.VERIFY_INTEGRITY,
                        "STAGED_FILE_MISSING",
                        "Staged file missing for '${spec.relativePath}'.",
                    )
                val verification = HashVerifier.verifyFile(stagedFile, spec.expectedSha256)
                verificationStatuses[spec.relativePath] = verification.status
                when (verification.status) {
                    VerificationStatus.PUBLISHER_VERIFIED -> {
                        verifiedDigests[spec.relativePath] =
                            verification.computedSha256 to VerificationMethod.PUBLISHER_SHA256
                    }
                    VerificationStatus.LOCAL_COMPUTED_ONLY -> {
                        warnings += "'${spec.relativePath}': no publisher SHA-256 available; recorded locally computed digest only."
                        verifiedDigests[spec.relativePath] =
                            verification.computedSha256 to VerificationMethod.LOCAL_COMPUTED_SHA256
                    }
                    VerificationStatus.MISMATCH -> {
                        throw InstallStepException(
                            InstallStep.VERIFY_INTEGRITY,
                            "SHA256_MISMATCH",
                            "SHA-256 mismatch for '${spec.relativePath}': ${verification.detail}",
                        )
                    }
                    VerificationStatus.MISSING -> {
                        throw InstallStepException(
                            InstallStep.VERIFY_INTEGRITY,
                            "FILE_MISSING",
                            "Verification target missing for '${spec.relativePath}'.",
                        )
                    }
                }
            }
            completeStep(
                InstallStep.VERIFY_INTEGRITY,
                verificationStatuses.entries.joinToString { "${it.key}=${it.value.name}" },
            )

            // =====================================================================
            // STEP 7: Validate canonical paths, extensions, sizes, and GGUF header
            // =====================================================================
            beginStep(InstallStep.VALIDATE_PATHS_AND_SIZES)
            for (spec in request.files) {
                coroutineContext.ensureActive()
                val stagedFile = stagedFilesByRelPath.getValue(spec.relativePath)
                modelRootStorage.verifyInsideRoot(stagedFile)
                val extCheck = PathSafetyValidator.validateRelativePath(
                    spec.relativePath,
                    requireAllowedModelExtension = true,
                )
                if (extCheck is ValidationResult.Invalid) {
                    throw InstallStepException(
                        InstallStep.VALIDATE_PATHS_AND_SIZES,
                        "UNSAFE_PATH_OR_EXTENSION",
                        extCheck.reason,
                    )
                }
                if (Files.isSymbolicLink(stagedFile.toPath())) {
                    throw InstallStepException(
                        InstallStep.VALIDATE_PATHS_AND_SIZES,
                        "SYMLINK_REJECTED",
                        "Symbolic links are not permitted in staged model files.",
                    )
                }
                val actualSize = stagedFile.length()
                if (actualSize <= 0L) {
                    throw InstallStepException(
                        InstallStep.VALIDATE_PATHS_AND_SIZES,
                        "EMPTY_FILE",
                        "Staged file '${spec.relativePath}' is empty.",
                    )
                }
                if (spec.expectedSizeBytes > 0L && actualSize != spec.expectedSizeBytes) {
                    throw InstallStepException(
                        InstallStep.VALIDATE_PATHS_AND_SIZES,
                        "SIZE_MISMATCH",
                        "Size mismatch for '${spec.relativePath}': expected ${spec.expectedSizeBytes}, got $actualSize.",
                    )
                }
                if (request.validateGgufMagicHeader &&
                    spec.relativePath.lowercase(Locale.ROOT).endsWith(".gguf") &&
                    !hasValidGgufMagic(stagedFile)
                ) {
                    throw InstallStepException(
                        InstallStep.VALIDATE_PATHS_AND_SIZES,
                        "INVALID_GGUF_HEADER",
                        "File '${spec.relativePath}' does not start with a valid GGUF magic header.",
                    )
                }
            }
            completeStep(InstallStep.VALIDATE_PATHS_AND_SIZES, "All canonical paths, sizes, and headers valid")

            // =====================================================================
            // STEP 8: Move verified files and atomically register model
            // =====================================================================
            beginStep(InstallStep.REGISTER_ATOMICALLY)
            persistence.updateJobProgress(
                request.jobId,
                InstallJobState.REGISTERING,
                cumulativeBytes,
                expectedTotalBytes.coerceAtLeast(cumulativeBytes),
                clockMs(),
            )

            val installedModelDir = modelRootStorage.modelDir(request.modelKey)
            if (previousModel != null && installedModelDir.exists()) {
                backupDir = File(modelRootStorage.stagingRootDir(), "${request.jobId}-backup")
                modelRootStorage.verifyInsideRoot(backupDir!!)
                copyDirectory(installedModelDir, backupDir!!)
            }

            touchedInstalledFiles = true
            val fileEntities = mutableListOf<ModelFileEntity>()
            var installedTotalBytes = 0L
            val registerTime = clockMs()

            for (spec in request.files) {
                val stagedFile = stagedFilesByRelPath.getValue(spec.relativePath)
                val destRelativePath = "${ModelRootStorage.INSTALLED_DIR_NAME}/${request.modelKey}/${spec.relativePath}"
                val destFile = modelRootStorage.atomicMoveFromStaging(stagedFile, destRelativePath)
                movedDestFiles += destFile
                val size = destFile.length()
                installedTotalBytes += size
                val (digest, method) = verifiedDigests.getValue(spec.relativePath)
                fileEntities += ModelFileEntity(
                    modelKey = request.modelKey,
                    relativePath = destRelativePath,
                    sizeBytes = size,
                    sha256 = digest,
                    verificationMethod = method,
                    verifiedAt = registerTime,
                )
            }

            val modelEntity = ModelEntity(
                modelKey = request.modelKey,
                repositoryId = request.repositoryId,
                publisher = request.publisher,
                displayName = request.displayName,
                pinnedRevision = pinnedRevision,
                architecture = request.architecture,
                parameterCount = request.parameterCount,
                format = normalizedFormat,
                quantization = request.quantization,
                capabilitiesJson = json.encodeToString(request.capabilities.toList()),
                licenseId = request.licenseId,
                licenseAcceptedAt = if (request.approvals.licenseAccepted) registerTime else previousModel?.licenseAcceptedAt,
                sourceUrl = request.sourceUrl,
                state = ModelState.UPDATING, // Not READY until Steps 9 & 10 pass!
                installedRelativePath = "${ModelRootStorage.INSTALLED_DIR_NAME}/${request.modelKey}",
                totalSizeBytes = installedTotalBytes,
                provenanceNote = buildProvenanceNote(request, selectedRuntime, verifiedDigests.values.map { it.second }),
                isCompatibilityMeasured = false,
                revision = (previousModel?.revision ?: 0L) + 1L,
                createdAt = previousModel?.createdAt ?: registerTime,
                updatedAt = registerTime,
            )

            touchedDbRegistration = true
            persistence.registerModelAtomically(modelEntity, fileEntities, profile = null)
            completeStep(InstallStep.REGISTER_ATOMICALLY, "Registered ${fileEntities.size} verified file(s)")

            // =====================================================================
            // STEP 9: Generate recommended ModelProfileEntity (preserve overrides!)
            // =====================================================================
            beginStep(InstallStep.GENERATE_PROFILE)
            val existingProfile = previousProfile
            val profile = if (existingProfile != null && existingProfile.isUserOverridden) {
                warnings += "Preserved user-overridden runtime profile."
                existingProfile
            } else {
                generateRecommendedProfile(
                    modelKey = request.modelKey,
                    modelSizeBytes = installedTotalBytes,
                    preflight = request.preflightContext,
                    previousRevision = existingProfile?.revision ?: 0L,
                    nowMs = clockMs(),
                )
            }
            persistence.upsertProfile(profile)
            completeStep(
                InstallStep.GENERATE_PROFILE,
                if (existingProfile?.isUserOverridden == true) "Preserved user override" else "ctx=${profile.contextLimitTokens}, threads=${profile.threadCount}",
            )

            // =====================================================================
            // STEP 10: Bounded test load & benchmark hook
            // =====================================================================
            beginStep(InstallStep.TEST_LOAD_AND_BENCHMARK)
            persistence.updateJobProgress(
                request.jobId,
                InstallJobState.BENCHMARKING,
                installedTotalBytes,
                installedTotalBytes,
                clockMs(),
            )
            val testLoadResult = if (testLoadHook != null) {
                val res = testLoadHook.runTestLoad(modelEntity, fileEntities, profile, installedModelDir)
                if (!res.passed) {
                    throw InstallStepException(
                        InstallStep.TEST_LOAD_AND_BENCHMARK,
                        "TEST_LOAD_FAILED",
                        res.failureReason ?: "Bounded test inference failed.",
                    )
                }
                res
            } else {
                warnings += "No runtime test-load hook attached; compatibility remains unmeasured."
                null
            }
            completeStep(
                InstallStep.TEST_LOAD_AND_BENCHMARK,
                when {
                    testLoadResult == null -> "Skipped (no runtime hook attached)"
                    testLoadResult.isMeasured -> "Measured test load passed (TTFT=${testLoadResult.ttftMs ?: "n/a"}ms)"
                    else -> "Hook check passed (unmeasured)"
                },
            )

            // =====================================================================
            // STEP 11: Activate and mark READY
            // =====================================================================
            beginStep(InstallStep.ACTIVATE_READY)
            val finishedAt = clockMs()
            val measured = testLoadResult?.isMeasured == true
            persistence.updateModelReady(request.modelKey, isCompatibilityMeasured = measured, updatedAt = finishedAt)
            persistence.updateJobTerminal(
                jobId = request.jobId,
                state = InstallJobState.SUCCEEDED,
                errorCode = null,
                errorMessage = null,
                retryCount = 0,
                finishedAt = finishedAt,
                updatedAt = finishedAt,
            )

            // Clean staging and rollback backup now that activation succeeded
            runCatching { stagingDir?.deleteRecursively() }
            runCatching { backupDir?.deleteRecursively() }

            val readyModel = modelEntity.copy(
                state = ModelState.READY,
                isCompatibilityMeasured = measured,
                revision = modelEntity.revision + 1L,
                updatedAt = finishedAt,
            )
            completeStep(InstallStep.ACTIVATE_READY, "Model '${readyModel.displayName}' is READY")
            _events.emit(InstallEvent.Completed(request.jobId, request.modelKey, warnings))

            return InstallOutcome.Success(
                model = readyModel,
                files = fileEntities,
                profile = profile,
                testLoadResult = testLoadResult,
                verificationStatuses = verificationStatuses.toMap(),
                selectedRuntime = selectedRuntime,
                warnings = warnings,
            )
        } catch (ce: CancellationException) {
            rollback(
                reason = ce.message ?: "Installation cancelled",
                failedStep = activeStep,
                errorCode = "CANCELLED",
                isCancellation = true,
            )
            throw ce
        } catch (stepEx: InstallStepException) {
            return rollback(
                reason = stepEx.message,
                failedStep = stepEx.step,
                errorCode = stepEx.errorCode,
                isCancellation = false,
            )
        } catch (se: SecurityException) {
            return rollback(
                reason = se.message ?: "Security validation rejected installation",
                failedStep = activeStep,
                errorCode = "SECURITY_REJECTED",
                isCancellation = false,
            )
        } catch (e: Exception) {
            return rollback(
                reason = e.message ?: "Unexpected installation failure",
                failedStep = activeStep,
                errorCode = e::class.simpleName ?: "INSTALL_ERROR",
                isCancellation = false,
            )
        }
    }

    private suspend fun emitApprovalNeeded(
        request: InstallRequest,
        gates: Set<InstallApprovalGate>,
        reasons: List<String>,
    ): InstallOutcome.NeedsApproval {
        runCatching {
            persistence.updateJobTerminal(
                jobId = request.jobId,
                state = InstallJobState.PAUSED,
                errorCode = "APPROVAL_REQUIRED",
                errorMessage = reasons.joinToString("; ").take(400),
                retryCount = 0,
                finishedAt = null,
                updatedAt = clockMs(),
            )
        }
        _events.emit(InstallEvent.ApprovalRequired(request.jobId, request.modelKey, gates, reasons))
        return InstallOutcome.NeedsApproval(
            jobId = request.jobId,
            modelKey = request.modelKey,
            requiredGates = gates,
            reasons = reasons,
        )
    }

    private fun generateRecommendedProfile(
        modelKey: String,
        modelSizeBytes: Long,
        preflight: DevicePreflightContext,
        previousRevision: Long,
        nowMs: Long,
    ): ModelProfileEntity {
        val totalRam = preflight.totalMemoryBytes
        val availRam = preflight.availableMemoryBytes
        val isLowRam = totalRam in 1L..3_200_000_000L || preflight.ramClassLabel.contains("2GB")
        val isMidRam = totalRam in 3_200_000_001L..5_500_000_000L || preflight.ramClassLabel.contains("4GB")

        val contextTokens = when {
            isLowRam -> 1024
            isMidRam -> 2048
            else -> 4096
        }
        val outputTokens = when {
            isLowRam -> 256
            isMidRam -> 512
            else -> 768
        }
        val threads = (preflight.cpuCoreCount / 2).coerceIn(1, if (isLowRam) 2 else 4)
        val estimatedBudget = (modelSizeBytes + MIN_RUNTIME_HEADROOM_BYTES)
            .let { est -> if (availRam > 0L) minOf(est, (availRam * 0.75).toLong()) else est }
            .coerceAtLeast(128L * 1024L * 1024L)

        return ModelProfileEntity(
            modelKey = modelKey,
            contextLimitTokens = contextTokens,
            outputLimitTokens = outputTokens,
            threadCount = threads,
            memoryBudgetBytes = estimatedBudget,
            accelerationChoice = AccelerationChoice.AUTO,
            isUserOverridden = false,
            recommendationReason = "Auto-generated for ${preflight.ramClassLabel} (${preflight.cpuCoreCount} cores); estimate pending benchmark.",
            revision = previousRevision + 1L,
            updatedAt = nowMs,
        )
    }

    private fun buildProvenanceNote(
        request: InstallRequest,
        runtime: RuntimeCandidate,
        methods: List<VerificationMethod>,
    ): String {
        val allPublisher = methods.isNotEmpty() && methods.all { it == VerificationMethod.PUBLISHER_SHA256 }
        val verifyLabel = if (allPublisher) "publisher-sha256" else "local-computed-sha256"
        return "source=${request.sourceType.name}; repo=${request.repoId}; rev=${request.requestedRevision}; " +
            "runtime=${runtime.runtimeId}; verification=$verifyLabel"
    }

    private fun resolveInsideStaging(stagingDir: File, relativePath: String): File {
        val target = File(stagingDir, relativePath)
        modelRootStorage.verifyInsideRoot(target)
        val stagingCanonical = stagingDir.canonicalFile.path
        val targetCanonical = target.canonicalFile.path
        val prefix = if (stagingCanonical.endsWith(File.separator)) stagingCanonical else stagingCanonical + File.separator
        if (!targetCanonical.startsWith(prefix)) {
            throw SecurityException("Staged file escapes job staging directory")
        }
        return target
    }

    private suspend fun copyLocalFileCancellable(
        source: File,
        destination: File,
        onProgress: suspend (Long, Long) -> Unit,
    ): Long {
        val total = source.length()
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        FileInputStream(source).use { input ->
            FileOutputStream(destination).use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    copied += read
                }
                output.flush()
                runCatching { output.fd.sync() }
            }
        }
        onProgress(copied, total)
        return copied
    }

    private fun hasValidGgufMagic(file: File): Boolean {
        if (file.length() < 4L) return false
        return try {
            FileInputStream(file).use { input ->
                val magic = ByteArray(4)
                val read = input.read(magic)
                read == 4 &&
                    magic[0] == GGUF_MAGIC[0] &&
                    magic[1] == GGUF_MAGIC[1] &&
                    magic[2] == GGUF_MAGIC[2] &&
                    magic[3] == GGUF_MAGIC[3]
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun validateRemoteUrl(url: String): ValidationResult {
        val strict = PathSafetyValidator.validateRepositoryUrl(url)
        if (strict is ValidationResult.Valid) return strict
        if (allowLoopbackHttpForTests && com.soham.skydive.discovery.ModelDiscoveryService.isLoopbackHttpUrl(url)) {
            return ValidationResult.Valid
        }
        return strict
    }

    private fun copyDirectory(source: File, dest: File) {
        if (!dest.exists()) dest.mkdirs()
        source.walkTopDown().forEach { item ->
            val rel = item.relativeTo(source).path
            if (rel.isEmpty()) return@forEach
            val target = File(dest, rel)
            if (item.isDirectory) {
                target.mkdirs()
            } else {
                target.parentFile?.mkdirs()
                Files.copy(item.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    private fun moveDirectory(source: File, dest: File) {
        try {
            Files.move(source.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            copyDirectory(source, dest)
            source.deleteRecursively()
        }
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.ROOT, "%.1f MiB", mb)
    }

    companion object {
        private val GGUF_MAGIC = byteArrayOf(0x47, 0x47, 0x55, 0x46) // "GGUF"
        private val MUTABLE_REVISIONS = setOf("main", "master", "head", "latest", "default")
        const val MIN_RUNTIME_HEADROOM_BYTES = 256L * 1024L * 1024L
    }
}
