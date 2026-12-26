package com.soham.skydive.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.soham.skydive.actions.ActionExecutionOutcome
import com.soham.skydive.actions.ActionProposal
import com.soham.skydive.actions.ActionTarget
import com.soham.skydive.compatibility.CompatibilityAssessment
import com.soham.skydive.compatibility.CompatibilityStatus
import com.soham.skydive.compatibility.DeviceProfile
import com.soham.skydive.compatibility.DeviceThermalState
import com.soham.skydive.compatibility.ModelCandidate
import com.soham.skydive.discovery.DataConfidence
import com.soham.skydive.discovery.DiscoveredModel
import com.soham.skydive.discovery.DiscoveryQuery
import com.soham.skydive.discovery.DiscoveryResult
import com.soham.skydive.discovery.HashSource
import com.soham.skydive.discovery.ModelSourceType
import com.soham.skydive.installation.DevicePreflightContext
import com.soham.skydive.installation.InstallApprovalGate
import com.soham.skydive.installation.InstallApprovalState
import com.soham.skydive.installation.InstallEvent
import com.soham.skydive.installation.InstallFileSpec
import com.soham.skydive.installation.InstallOutcome
import com.soham.skydive.installation.InstallRequest
import com.soham.skydive.installation.InstallStep
import com.soham.skydive.memory.ContextBudget
import com.soham.skydive.memory.MemoryItemRecord
import com.soham.skydive.memory.MessageRecord
import com.soham.skydive.modelhub.BenchmarkRowUi
import com.soham.skydive.modelhub.CatalogModelUi
import com.soham.skydive.modelhub.CompatibilityAssessmentUi
import com.soham.skydive.modelhub.CompatibilityBreakdownItem
import com.soham.skydive.modelhub.CompatibilityVerdict
import com.soham.skydive.modelhub.DiagnosticsErrorUi
import com.soham.skydive.modelhub.DiagnosticsUiState
import com.soham.skydive.modelhub.DiscoverFilterState
import com.soham.skydive.modelhub.HashVerificationUi
import com.soham.skydive.modelhub.InstallProgressUi
import com.soham.skydive.modelhub.InstallReviewUi
import com.soham.skydive.modelhub.InstallStepStatus
import com.soham.skydive.modelhub.InstalledModelUi
import com.soham.skydive.modelhub.ModelHubActions
import com.soham.skydive.modelhub.ModelHubRoute
import com.soham.skydive.modelhub.ModelHubUiState
import com.soham.skydive.modelhub.QueuedTaskUi
import com.soham.skydive.modelhub.RuntimeProfileUi
import com.soham.skydive.modelhub.SchedulerSessionUi
import com.soham.skydive.modelhub.SchedulerUiState
import com.soham.skydive.modelhub.defaultTwelveStepPipeline
import com.soham.skydive.orchestration.OrchestratorLoadResult
import com.soham.skydive.overlay.FloatingOrbService
import com.soham.skydive.overlay.OrbStateBridge
import com.soham.skydive.overlay.OverlayPermissionHelper
import com.soham.skydive.runtime.LlamaCppNativeBridge
import com.soham.skydive.security.DiagnosticRedactor
import com.soham.skydive.security.VerificationStatus
import com.soham.skydive.session.InferenceRequest
import com.soham.skydive.session.SessionEvent
import com.soham.skydive.session.SessionState
import com.soham.skydive.storage.AccelerationChoice
import com.soham.skydive.storage.ActionExecutionStatus
import com.soham.skydive.storage.ActionProposalEntity
import com.soham.skydive.storage.ActionResultEntity
import com.soham.skydive.storage.AdapterType
import com.soham.skydive.storage.BenchmarkEntity
import com.soham.skydive.storage.ConversationEntity
import com.soham.skydive.storage.InstallJobState
import com.soham.skydive.storage.InstallMode
import com.soham.skydive.storage.MemorySource
import com.soham.skydive.storage.MessageRole
import com.soham.skydive.storage.ModelEntity
import com.soham.skydive.storage.ModelProfileEntity
import com.soham.skydive.storage.ModelState
import com.soham.skydive.storage.ThemeMode
import com.soham.skydive.storage.UserPreferences
import com.soham.skydive.storage.VerificationMethod
import com.soham.skydive.task.TaskRecord
import com.soham.skydive.task.TaskResult
import com.soham.skydive.task.TaskState
import com.soham.skydive.ui.ActionProposalUi
import com.soham.skydive.ui.ActiveModelBadgeUi
import com.soham.skydive.ui.ChatMessageUi
import com.soham.skydive.ui.ConversationSummaryUi
import com.soham.skydive.ui.DeviceSummaryUi
import com.soham.skydive.ui.MemoryItemUi
import com.soham.skydive.ui.SettingsUiState
import com.soham.skydive.ui.SkydiveUiActions
import com.soham.skydive.ui.SkydiveUiState
import com.soham.skydive.ui.TaskEventUi
import com.soham.skydive.ui.TaskUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface SkydiveHostEvent {
    data object LaunchSafDocumentPicker : SkydiveHostEvent
    data object LaunchOverlaySettings : SkydiveHostEvent
    data object RequestMicPermission : SkydiveHostEvent
    data object StartVoiceListening : SkydiveHostEvent
    data object StopVoiceListening : SkydiveHostEvent
    data object LaunchMediaProjectionConsent : SkydiveHostEvent
    data object LaunchImagePicker : SkydiveHostEvent
    data class SetOrbServiceRunning(val enabled: Boolean) : SkydiveHostEvent
    data class SharePlainText(val title: String, val text: String) : SkydiveHostEvent
}

private data class StreamingDraft(
    val requestId: String,
    val conversationId: String,
    val buffer: StringBuilder = StringBuilder(),
    val modelLabel: String? = null,
    val ttftMs: Long? = null,
    val tokensPerSec: Double? = null,
    val startedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Unified ViewModel wiring all live flows across SessionEngine, AMO orchestrator, Room DB,
 * DataStore preferences, ModelDiscoveryService, ModelInstaller, BenchmarkHarness, and
 * DiagnosticsExporter into [SkydiveUiState].
 *
 * Strictly honest: never fabricates AI replies, benchmark numbers, or fake install successes.
 */
class SkydiveViewModel(
    private val container: SkydiveAppContainer,
) : ViewModel(), SkydiveUiActions, ModelHubActions {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val _uiState = MutableStateFlow(
        SkydiveUiState(
            modelHubState = ModelHubUiState(
                isOfflineFlavor = !VariantConfig.IS_NETWORK_ALLOWED,
                diagnostics = DiagnosticsUiState(
                    flavorName = VariantConfig.FLAVOR_NAME,
                    isNetworkAllowed = VariantConfig.IS_NETWORK_ALLOWED,
                ),
            ),
        ),
    )
    val uiState: StateFlow<SkydiveUiState> = _uiState.asStateFlow()

    private val _hostEvents = MutableSharedFlow<SkydiveHostEvent>(extraBufferCapacity = 16)
    val hostEvents: SharedFlow<SkydiveHostEvent> = _hostEvents.asSharedFlow()

    private val activeConversationId = MutableStateFlow<String?>(null)
    private val activeConversationTitle = MutableStateFlow("Local Chat")
    private val streamingMessage = MutableStateFlow<ChatMessageUi?>(null)
    private val memoryQueryFlow = MutableStateFlow("")
    private val discoveredModelsMap = ConcurrentHashMap<String, DiscoveredModel>()
    private val selectedModelFileMap = ConcurrentHashMap<String, String>()
    private val proposalsById = ConcurrentHashMap<String, ActionProposal>()
    private val taskEventsMap = MutableStateFlow<Map<String, List<TaskEventUi>>>(emptyMap())
    private val conversationCountsMap = MutableStateFlow<Map<String, Int>>(emptyMap())
    private val modelVerificationMap = MutableStateFlow<Map<String, Pair<VerificationMethod, String?>>>(emptyMap())
    private val recentErrors = MutableStateFlow<List<DiagnosticsErrorUi>>(emptyList())
    private val routeStack = MutableStateFlow(listOf(ModelHubRoute.DISCOVER))
    private val nextCursors = ConcurrentHashMap<String, String?>()

    @Volatile
    private var pendingVoiceTurn: Boolean = false

    @Volatile
    private var activeDraft: StreamingDraft? = null

    @Volatile
    private var lastInstallRequest: InstallRequest? = null

    @Volatile
    private var activeInstallJob: Job? = null

    @Volatile
    private var activeSearchJob: Job? = null

    @Volatile
    private var messagesCollectorJob: Job? = null

    private var latestPrefs: UserPreferences = UserPreferences()
    private var latestInstalledEntities: List<ModelEntity> = emptyList()
    private var latestBenchmarks: List<BenchmarkEntity> = emptyList()
    private var latestTasks: List<TaskRecord> = emptyList()
    private var latestConversations: List<ConversationEntity> = emptyList()
    private var latestProposals: List<ActionProposalEntity> = emptyList()

    @Volatile
    private var autonomousMode: com.soham.skydive.autonomy.AutonomousExecutionMode =
        com.soham.skydive.autonomy.AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK

    init {
        observeCoreStreams()
        refreshDeviceAndRuntimeSnapshot()
        refreshVoiceAndTokenStatus()
    }

    private fun observeCoreStreams() {
        // V2 PocketPal AI PRIMARY engine health & capability stream
        viewModelScope.launch {
            container.pocketPalManager.healthSnapshot.collect { snap ->
                val cfg = container.pocketPalManager.config.value
                val routerState = container.providerRouter.activeState.value
                val ppUi = com.soham.skydive.ui.PocketPalUiState(
                    status = snap.status,
                    host = cfg.host,
                    port = cfg.port,
                    isAppInstalled = snap.isAppInstalled,
                    loadedModelId = snap.loadedModel?.id,
                    hasApiKey = container.pocketPalManager.connectionManager.hasApiKey(),
                    lastLatencyMs = snap.lastLatencyMs,
                    activeProviderLabel = routerState.activeProviderName,
                    isUsingFallback = routerState.isUsingFallback,
                    statusDetail = snap.detail,
                    troubleshootingHint = snap.troubleshootingHint,
                    capabilitySummary = container.pocketPalManager.capabilityNotes.value,
                    handoffNote = container.pocketPalManager.lastHandoffNote.value,
                )
                _uiState.update { state ->
                    state.copy(
                        pocketPalStatus = ppUi,
                        settings = state.settings.copy(pocketPal = ppUi),
                    )
                }
            }
        }

        // Screen Perception (MediaProjection) live state
        viewModelScope.launch {
            com.soham.skydive.perception.ScreenPerceptionBridge.state.collect { screenSnap ->
                _uiState.update { state ->
                    state.copy(
                        screenCaptureActive = screenSnap.state == com.soham.skydive.perception.ScreenCaptureState.ACTIVE,
                        settings = state.settings.copy(screenCaptureState = screenSnap.state),
                    )
                }
            }
        }

        // V2 Hybrid Autonomous Execution live progress
        viewModelScope.launch {
            container.autonomousExecutor.progress.collect { snap ->
                _uiState.update { state ->
                    state.copy(
                        autonomousProgress = snap,
                        activeSessionState = if (snap.isActive) snap.sessionState else state.activeSessionState,
                    )
                }
            }
        }

        // Preferences
        viewModelScope.launch(Dispatchers.IO) {
            container.preferencesRepository.preferencesFlow.collect { prefs ->
                latestPrefs = prefs
                updateSettingsState(prefs)
            }
        }

        // Orb state bridge
        viewModelScope.launch {
            OrbStateBridge.orbState.collect { orbState ->
                _uiState.update { state ->
                    state.copy(
                        orbState = orbState,
                        settings = state.settings.copy(orbState = orbState),
                    )
                }
            }
        }
        viewModelScope.launch {
            OrbStateBridge.statusText.collect { detail ->
                _uiState.update { it.copy(statusDetail = detail) }
            }
        }

        // Session engine state & events (initialized lazily off main thread)
        viewModelScope.launch(Dispatchers.IO) {
            val engine = container.sessionEngine
            launch {
                engine.state.collect { sessionState ->
                    val generating = sessionState == SessionState.REASONING ||
                        sessionState == SessionState.LOADING_MODEL ||
                        sessionState == SessionState.EXECUTING
                    _uiState.update {
                        it.copy(
                            activeSessionState = sessionState,
                            isGenerating = generating,
                        )
                    }
                }
            }
            launch {
                engine.events.collect { event ->
                    handleSessionEvent(event)
                }
            }
        }

        // Active model & orchestrator resource budget
        viewModelScope.launch(Dispatchers.IO) {
            val orchestrator = container.orchestrator
            launch {
                orchestrator.activeModelState.collect { activeState ->
                    refreshInstalledModelsUi(latestInstalledEntities, activeState.modelKey)
                    if (!activeState.lastError.isNullOrBlank()) {
                        recordError("MODEL_ORCHESTRATOR", "orchestrator", activeState.lastError)
                    }
                }
            }
            launch {
                orchestrator.resourceBudget.collect { budget ->
                    _uiState.update { state ->
                        state.copy(
                            modelHubState = state.modelHubState.copy(
                                scheduler = state.modelHubState.scheduler.copy(
                                    totalBudgetBytes = budget.usableForModelsBytes,
                                    reservedBytes = budget.reservedBytes,
                                    activeUsedBytes = budget.reservedBytes,
                                    maxConcurrentModels = budget.maxHeavyweightModels,
                                    thermalNote = formatThermal(budget.thermalState),
                                ),
                            ),
                        )
                    }
                }
            }
        }

        // Conversations
        viewModelScope.launch(Dispatchers.IO) {
            container.database.conversationDao().observeActive().collect { convos ->
                latestConversations = convos
                if (activeConversationId.value == null && convos.isNotEmpty()) {
                    selectActiveConversation(convos.first().id, convos.first().title)
                }
                val counts = convos.associate { convo ->
                    convo.id to container.database.conversationDao().countMessages(convo.id)
                }
                conversationCountsMap.value = counts
                publishConversations(convos, counts)
            }
        }

        // Tasks & events
        viewModelScope.launch(Dispatchers.IO) {
            container.taskManager.observeTasks().collect { tasks ->
                latestTasks = tasks
                val events = LinkedHashMap<String, List<TaskEventUi>>()
                tasks.forEach { task ->
                    val rawEvents = container.database.taskDao().getEvents(task.id)
                    events[task.id] = rawEvents.map { ev ->
                        TaskEventUi(
                            id = ev.id,
                            revision = ev.revision,
                            eventType = ev.eventType,
                            fromState = ev.fromState,
                            toState = ev.toState,
                            detail = ev.detail,
                            timestampLabel = formatTime(ev.timestamp),
                        )
                    }
                }
                taskEventsMap.value = events
                publishTasks(tasks, events)
                publishQueuedTasks(tasks)
            }
        }

        // Memory items + FTS search
        viewModelScope.launch(Dispatchers.IO) {
            container.database.memoryDao().observeAll().collectLatest { allEntities ->
                val q = memoryQueryFlow.value.trim()
                if (q.isEmpty()) {
                    publishMemoryEntities(allEntities)
                } else {
                    val hits = container.memoryRepository.searchMemory(q, limit = 30)
                    publishMemoryRecords(hits, allEntities.associateBy { it.memoryKey })
                }
            }
        }

        // Action proposals
        viewModelScope.launch(Dispatchers.IO) {
            container.database.actionDao().observeRecent(limit = 50).collect { proposals ->
                latestProposals = proposals
                publishMessagesWithProposals()
            }
        }

        // Installed models
        viewModelScope.launch(Dispatchers.IO) {
            container.database.modelDao().observeAll().collect { entities ->
                latestInstalledEntities = entities
                val verificationInfo = entities.associate { entity ->
                    val files = container.database.modelFileDao().getForModel(entity.modelKey)
                    val first = files.firstOrNull()
                    entity.modelKey to Pair(
                        first?.verificationMethod ?: VerificationMethod.UNVERIFIED,
                        first?.sha256?.take(12),
                    )
                }
                modelVerificationMap.value = verificationInfo
                refreshInstalledModelsUi(entities, container.orchestrator.activeModelState.value.modelKey)
            }
        }

        // Model sessions (scheduler view)
        viewModelScope.launch(Dispatchers.IO) {
            container.database.modelSessionDao().observeAll().collect { sessions ->
                val modelNames = latestInstalledEntities.associate { it.modelKey to it.displayName }
                val uiSessions = sessions.map { s ->
                    SchedulerSessionUi(
                        sessionId = s.sessionId,
                        modelKey = s.modelKey,
                        modelName = modelNames[s.modelKey] ?: s.modelKey,
                        state = s.state,
                        priority = s.priority,
                        reservationBytes = s.reservationBytes,
                        measuredPeakMemoryBytes = s.measuredPeakMemoryBytes,
                        threadCap = s.threadCap,
                        contextLimitTokens = s.contextLimitTokens,
                        lastUsedAtLabel = formatTime(s.lastUsedAt),
                    )
                }
                _uiState.update { state ->
                    state.copy(
                        modelHubState = state.modelHubState.copy(
                            scheduler = state.modelHubState.scheduler.copy(
                                activeSessions = uiSessions,
                            ),
                        ),
                    )
                }
            }
        }

        // Benchmarks (diagnostics)
        viewModelScope.launch(Dispatchers.IO) {
            container.database.benchmarkDao().observeAll().collect { rows ->
                latestBenchmarks = rows
                val modelNames = latestInstalledEntities.associate { it.modelKey to it.displayName }
                val uiRows = rows.map { b ->
                    BenchmarkRowUi(
                        id = b.id,
                        modelName = b.modelKey?.let { modelNames[it] ?: it } ?: "Unknown model",
                        runtimeLabel = b.runtimeId,
                        ttftMs = b.ttftMs,
                        tokensPerSec = b.tokensPerSec,
                        peakMemoryBytes = b.peakMemoryBytes,
                        coldLoadMs = b.coldLoadMs,
                        warmLoadMs = b.warmLoadMs,
                        passed = b.passed,
                        failureReason = b.failureReason,
                        isMeasured = b.isMeasured,
                        recordedAtLabel = formatTime(b.recordedAt),
                    )
                }
                _uiState.update { state ->
                    state.copy(
                        modelHubState = state.modelHubState.copy(
                            diagnostics = state.modelHubState.diagnostics.copy(
                                benchmarks = uiRows,
                            ),
                        ),
                    )
                }
            }
        }

        // Installer progress & events
        viewModelScope.launch {
            container.modelInstaller.events.collect { event ->
                handleInstallEvent(event)
            }
        }
        viewModelScope.launch {
            container.modelInstaller.progress.collect { progress ->
                if (progress == null) return@collect
                val activeStepNum = progress.currentStep.stepNumber
                val completedMax = progress.completedSteps.maxOfOrNull { it.stepNumber } ?: 0
                val existing = _uiState.value.modelHubState.installProgress
                val verificationMethod = when {
                    progress.verificationStatuses.values.any { it == VerificationStatus.MISMATCH } ->
                        VerificationMethod.MISMATCH
                    progress.verificationStatuses.values.any { it == VerificationStatus.PUBLISHER_VERIFIED } ->
                        VerificationMethod.PUBLISHER_SHA256
                    progress.verificationStatuses.values.any { it == VerificationStatus.LOCAL_COMPUTED_ONLY } ->
                        VerificationMethod.LOCAL_COMPUTED_SHA256
                    else -> VerificationMethod.UNVERIFIED
                }
                val jobState = when {
                    progress.isRollback -> InstallJobState.ROLLED_BACK
                    progress.currentStep == InstallStep.VERIFY_INTEGRITY -> InstallJobState.VERIFYING
                    progress.currentStep == InstallStep.REGISTER_ATOMICALLY -> InstallJobState.REGISTERING
                    progress.currentStep == InstallStep.TEST_LOAD_AND_BENCHMARK -> InstallJobState.BENCHMARKING
                    progress.currentStep == InstallStep.PREFLIGHT_CHECKS -> InstallJobState.PREFLIGHT
                    progress.currentStep == InstallStep.ACTIVATE_READY && completedMax >= 11 -> InstallJobState.SUCCEEDED
                    else -> InstallJobState.DOWNLOADING
                }
                val updated = InstallProgressUi(
                    jobId = progress.jobId,
                    modelKey = progress.modelKey,
                    displayName = existing?.displayName ?: progress.modelKey,
                    pinnedRevision = existing?.pinnedRevision ?: "pinned",
                    jobState = jobState,
                    bytesDownloaded = progress.bytesDownloaded,
                    totalBytes = progress.totalBytes,
                    steps = defaultTwelveStepPipeline(
                        activeStep = activeStepNum.coerceIn(1, 12),
                        completedThrough = completedMax.coerceIn(0, 12),
                        failedStep = if (progress.isRollback) 12 else null,
                    ),
                    verification = (existing?.verification ?: HashVerificationUi()).copy(
                        method = verificationMethod,
                        isVerified = verificationMethod == VerificationMethod.PUBLISHER_SHA256,
                    ),
                )
                _uiState.update { state ->
                    state.copy(
                        modelHubState = state.modelHubState.copy(installProgress = updated),
                    )
                }
            }
        }
    }

    fun refreshDeviceAndRuntimeSnapshot() {
        viewModelScope.launch(Dispatchers.IO) {
            val profile = container.deviceProfiler.snapshot()
            val availability = container.llamaCppRuntime.checkAvailability()
            val overlayGranted = OverlayPermissionHelper.canDrawOverlays(container.appContext)
            val deviceSummary = profile.toDeviceSummaryUi(overlayGranted)
            _uiState.update { state ->
                state.copy(
                    settings = state.settings.copy(deviceSummary = deviceSummary),
                    modelHubState = state.modelHubState.copy(
                        diagnostics = state.modelHubState.diagnostics.copy(
                            nativeLibraryLoaded = availability.isAvailable,
                            nativeLoadError = if (availability.isAvailable) null else availability.detail,
                            deviceAbi = profile.primaryAbi.ifBlank { "unknown" },
                            supportedAbis = profile.supportedAbis,
                            flavorName = VariantConfig.FLAVOR_NAME,
                            isNetworkAllowed = VariantConfig.IS_NETWORK_ALLOWED,
                            pinnedLlamaTag = availability.versionTag ?: LlamaCppNativeBridge.PINNED_LLAMA_TAG,
                            pinnedLlamaCommit = availability.commitSha ?: LlamaCppNativeBridge.PINNED_LLAMA_COMMIT,
                        ),
                    ),
                )
            }
        }
    }

    fun refreshOverlayPermissionStatus() {
        val granted = OverlayPermissionHelper.canDrawOverlays(container.appContext)
        _uiState.update { state ->
            state.copy(
                settings = state.settings.copy(
                    deviceSummary = state.settings.deviceSummary.copy(
                        overlayPermissionGranted = granted,
                    ),
                ),
            )
        }
        if (granted && latestPrefs.orbEnabled && !OrbStateBridge.isServiceRunning.value) {
            _hostEvents.tryEmit(SkydiveHostEvent.SetOrbServiceRunning(true))
        }
    }

    fun handleSafUriSelected(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                container.appContext.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                // Provider may grant transient read permission only; staging copy still works immediately.
            }
            when (val details = container.localSafAdapter.getModelDetails(uri.toString())) {
                is DiscoveryResult.Failure -> {
                    val msg = details.error.summaryMessage()
                    recordError("SAF_IMPORT", "discovery", msg)
                    showError("Could not inspect local model: $msg")
                }
                is DiscoveryResult.Success -> {
                    val model = details.value
                    discoveredModelsMap[model.modelKey] = model
                    val assessment = evaluateDiscoveredModel(model)
                    val catalogUi = model.toCatalogUi(assessment.verdict)
                    val freeBytes = container.modelRootStorage.getFreeSpaceBytes()
                    val requiredBytes = model.totalSizeBytes + InstallRequest.DEFAULT_STORAGE_RESERVE_BYTES
                    val review = InstallReviewUi(
                        model = catalogUi,
                        compatibility = assessment,
                        downloadSizeBytes = model.totalSizeBytes,
                        requiredFreeStorageBytes = requiredBytes,
                        availableStorageBytes = freeBytes,
                        wifiOnlyDefault = latestPrefs.wifiOnlyDefault,
                        allowMobileData = false,
                        licenseAccepted = false,
                        notes = buildList {
                            add("Local SAF import copies the file into private app storage and verifies GGUF magic header.")
                            add("No publisher SHA-256 is attached; SKYDIVE will record a locally computed SHA-256 digest.")
                            if (model.warnings.isNotEmpty()) addAll(model.warnings)
                        },
                    )
                    _uiState.update { state ->
                        state.copy(
                            modelHubState = state.modelHubState.copy(
                                catalogModels = (listOf(catalogUi) + state.modelHubState.catalogModels)
                                    .distinctBy { it.modelKey },
                                selectedModel = catalogUi,
                                compatibilityAssessment = assessment,
                                installReview = review,
                                currentRoute = ModelHubRoute.INSTALL_REVIEW,
                            ),
                        )
                    }
                    pushRoute(ModelHubRoute.INSTALL_REVIEW)
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // SkydiveUiActions: Chat & Session
    // -------------------------------------------------------------------------

    private fun effectiveActiveModelKey(): String? {
        val pp = container.pocketPalManager.activeModel.value
        val ppReady = container.pocketPalManager.healthSnapshot.value.status ==
            com.soham.skydive.pocketpal.PocketPalConnectionStatus.CONNECTED_READY
        if (ppReady && pp != null) return pp.id
        return container.orchestrator.activeModelState.value.modelKey
            ?: container.inferenceGateway.activeModelKey
    }

    private fun effectiveActiveModelLabel(modelKey: String?): String? {
        if (modelKey == null) return null
        val pp = container.pocketPalManager.activeModel.value
        if (pp != null && pp.id == modelKey) return "PocketPal • ${pp.id}"
        return latestInstalledEntities.firstOrNull { it.modelKey == modelKey }?.displayName ?: modelKey
    }

    override fun onSendMessage(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val isVoiceTurn = pendingVoiceTurn
        pendingVoiceTurn = false

        viewModelScope.launch(Dispatchers.IO) {
            val activeModelKey = effectiveActiveModelKey()
            val modelLabel = effectiveActiveModelLabel(activeModelKey)
            val convoId = activeConversationId.value ?: run {
                val created = container.memoryRepository.createConversation(
                    title = clean.take(40),
                    modelKey = activeModelKey,
                )
                selectActiveConversation(created.id, created.title)
                created.id
            }

            // Always persist the user's message honestly in local conversation history.
            val userMsg = container.memoryRepository.appendMessage(
                conversationId = convoId,
                role = MessageRole.USER,
                content = clean,
                modelKey = activeModelKey,
            )

            // 1. Fast path: unambiguous direct/multi-step commands run via AutonomousExecutor.
            val directPlanCheck = container.naturalLanguagePlanner.parseDirectMultiStepCommand(
                instruction = clean,
                taskId = "preview",
                executionMode = autonomousMode,
            )
            if (directPlanCheck.isNotEmpty()) {
                container.autonomousExecutor.submit(
                    instruction = clean,
                    executionMode = autonomousMode,
                    fromVoice = isVoiceTurn,
                )
                if (isVoiceTurn) {
                    container.ttsController.speakIfOfflineAvailable("Working on ${clean.take(80)}.")
                }
                return@launch
            }

            // Refuse fake AI responses when neither PocketPal nor Native GGUF model is loaded.
            if (!container.inferenceGateway.hasLoadedModel()) {
                val msg = "No AI model is loaded. Connect PocketPal AI (Settings → Local API server ON, disable Auto Offload/Load) or download/import a .gguf model in Model Hub."
                recordError("NO_MODEL_LOADED", "session", msg)
                showError(msg)
                if (isVoiceTurn) {
                    container.ttsController.speakIfOfflineAvailable("No AI model is loaded yet. Please connect PocketPal or load a local model.")
                }
                return@launch
            }

            // 2. Provider-independent structured Agent Protocol v1 for action-oriented commands.
            if (com.soham.skydive.agent.AgentProtocolParser.looksLikeActionRequest(clean)) {
                val relevantMem = container.memoryRepository.searchMemory(clean, limit = 4)
                    .joinToString("; ") { "${it.title}: ${it.content.take(120)}" }
                OrbStateBridge.updateState(com.soham.skydive.session.OrbState.THINKING, "Planning agent actions…")
                val planCheck = container.agentOrchestrator.planWithRepair(clean, relevantMem)
                if (planCheck is com.soham.skydive.agent.AgentPlanParseResult.Valid) {
                    val outcome = container.agentOrchestrator.executePlan(
                        plan = planCheck.plan,
                        executionMode = autonomousMode,
                    )
                    val replyText = when (outcome) {
                        is com.soham.skydive.agent.AgentRunOutcome.Completed -> outcome.summary
                        is com.soham.skydive.agent.AgentRunOutcome.Partial -> outcome.summary
                        is com.soham.skydive.agent.AgentRunOutcome.NeedsConfirmation ->
                            "${outcome.summary} Please confirm the sensitive action before I continue."
                        is com.soham.skydive.agent.AgentRunOutcome.Failed ->
                            "Could not complete action plan: ${outcome.message}"
                        is com.soham.skydive.agent.AgentRunOutcome.Cancelled -> outcome.message
                    }
                    OrbStateBridge.updateState(
                        when (outcome) {
                            is com.soham.skydive.agent.AgentRunOutcome.Completed -> com.soham.skydive.session.OrbState.COMPLETED
                            is com.soham.skydive.agent.AgentRunOutcome.NeedsConfirmation -> com.soham.skydive.session.OrbState.PAUSED
                            is com.soham.skydive.agent.AgentRunOutcome.Failed -> com.soham.skydive.session.OrbState.ERROR
                            else -> com.soham.skydive.session.OrbState.IDLE
                        },
                        replyText.take(80),
                    )
                    container.memoryRepository.appendMessage(
                        conversationId = convoId,
                        role = MessageRole.ASSISTANT,
                        content = replyText,
                        modelKey = activeModelKey,
                    )
                    publishMessagesWithProposals()
                    if (isVoiceTurn) {
                        container.ttsController.speakIfOfflineAvailable(replyText)
                    }
                    return@launch
                }
                // Fall through cleanly to normal conversational inference if not a valid action plan.
            }

            // 3. Normal streaming conversation via unified ProviderRouter (PocketPal PRIMARY / Native BACKUP).
            val isPocketPalActive = container.pocketPalManager.healthSnapshot.value.status ==
                com.soham.skydive.pocketpal.PocketPalConnectionStatus.CONNECTED_READY
            val profile = activeModelKey?.let { container.database.modelProfileDao().getByModelKey(it) }
            val contextLimit = profile?.contextLimitTokens ?: 2048
            val outputLimit = if (isPocketPalActive) {
                (profile?.outputLimitTokens ?: 1024).coerceAtMost(com.soham.skydive.pocketpal.PocketPalConstants.SERVER_MAX_TOKENS_CAP)
            } else {
                profile?.outputLimitTokens ?: 512
            }
            val recent = container.memoryRepository.getRecentMessages(convoId, limit = 24)
                .filter { it.id != userMsg.id }
            val relevantMemory = container.memoryRepository.searchMemory(clean, limit = 6)

            val assembled = container.contextAssembler.assemble(
                systemPrompt = "You are SKYDIVE MOBILE, a private local-first Android assistant. Answer accurately and concisely. Never invent capabilities.",
                recentMessages = recent,
                relevantMemory = relevantMemory,
                budget = ContextBudget(
                    contextLimitTokens = contextLimit,
                    reservedOutputTokens = outputLimit,
                ),
                currentUserMessage = userMsg,
            )

            val request = InferenceRequest(
                prompt = assembled.promptText,
                maxTokens = outputLimit,
                contextLimitTokens = contextLimit,
                estimatedPromptTokens = assembled.estimatedPromptTokens,
            )

            // Restore pendingVoiceTurn solely for this streaming reply so SessionEvent.Completed can speak it.
            pendingVoiceTurn = isVoiceTurn

            activeDraft = StreamingDraft(
                requestId = request.requestId,
                conversationId = convoId,
                modelLabel = modelLabel,
            )
            streamingMessage.value = ChatMessageUi(
                id = "streaming-${request.requestId}",
                role = MessageRole.ASSISTANT,
                content = "",
                timestampLabel = formatTime(System.currentTimeMillis()),
                isStreaming = true,
                modelLabel = modelLabel,
            )
            publishMessagesWithProposals()

            val result = container.sessionEngine.submitPrompt(request)
            if (result.isFailure) {
                pendingVoiceTurn = false
                activeDraft = null
                streamingMessage.value = null
                publishMessagesWithProposals()
                val errMsg = result.exceptionOrNull()?.message ?: "Failed to queue inference request."
                recordError("SUBMIT_FAILED", "session", errMsg)
                showError(errMsg)
            }
        }
    }

    override fun onStopSession() {
        pendingVoiceTurn = false
        container.ttsController.stopSpeakingImmediate()
        _hostEvents.tryEmit(SkydiveHostEvent.StopVoiceListening)
        container.autonomousExecutor.cancel()
        container.sessionEngine.stop("user_stop")
        val draft = activeDraft
        if (draft != null && draft.buffer.isNotEmpty()) {
            activeDraft = null
            streamingMessage.value = null
            viewModelScope.launch(Dispatchers.IO) {
                container.memoryRepository.appendMessage(
                    conversationId = draft.conversationId,
                    role = MessageRole.ASSISTANT,
                    content = draft.buffer.toString(),
                    modelKey = effectiveActiveModelKey(),
                    ttftMs = draft.ttftMs,
                    tokensPerSec = draft.tokensPerSec,
                    isCancelled = true,
                )
                publishMessagesWithProposals()
            }
        } else {
            activeDraft = null
            streamingMessage.value = null
        }
        _uiState.update { it.copy(isVoiceListening = false, voiceStatusDetail = "") }
    }

    // -------------------------------------------------------------------------
    // V2 Voice, Hybrid Autonomy & Optional Encrypted HF Token Actions
    // -------------------------------------------------------------------------

    fun refreshVoiceAndTokenStatus() {
        val desc = com.soham.skydive.voice.AndroidOnDeviceVoiceProvider.evaluateDescriptor(container.appContext)
        val hasMic = desc.status == com.soham.skydive.capture.CapabilityStatus.READY
        val available = desc.status != com.soham.skydive.capture.CapabilityStatus.UNAVAILABLE
        val hasToken = container.secureTokenStore.hasToken("hugging-face-hub")
        _uiState.update { state ->
            state.copy(
                settings = state.settings.copy(
                    micPermissionGranted = hasMic,
                    onDeviceVoiceAvailable = available,
                    hasHuggingFaceToken = hasToken,
                    autonomousMode = autonomousMode,
                ),
            )
        }
    }

    fun onVoiceSnapshot(snapshot: com.soham.skydive.voice.VoiceSnapshot) {
        val listening = snapshot.status == com.soham.skydive.voice.VoiceStatus.LISTENING ||
            snapshot.status == com.soham.skydive.voice.VoiceStatus.TRANSCRIBING
        val sessionState = when (snapshot.status) {
            com.soham.skydive.voice.VoiceStatus.LISTENING -> SessionState.LISTENING
            com.soham.skydive.voice.VoiceStatus.TRANSCRIBING -> SessionState.TRANSCRIBING
            com.soham.skydive.voice.VoiceStatus.READY -> SessionState.UNDERSTANDING
            com.soham.skydive.voice.VoiceStatus.ERROR -> SessionState.ERROR
            else -> if (_uiState.value.autonomousProgress.isActive) _uiState.value.activeSessionState else SessionState.IDLE
        }
        OrbStateBridge.updateState(sessionState.toOrbState(), snapshot.detail.ifBlank { null })
        OrbStateBridge.updateRmsLevel(snapshot.rmsNormalized)
        _uiState.update { state ->
            state.copy(
                isVoiceListening = listening,
                voiceTranscript = snapshot.partialTranscript.ifBlank { snapshot.finalTranscript },
                voiceStatusDetail = snapshot.detail,
                activeSessionState = sessionState,
            )
        }
    }

    fun onVoiceTranscriptReady(transcript: String) {
        val clean = transcript.trim()
        if (clean.isEmpty()) return
        pendingVoiceTurn = true
        onSendMessage(clean)
    }

    override fun onStartVoiceCommand() {
        // Lazily initialize offline-only Android TTS on first voice interaction.
        container.ttsController.initialize()
        val desc = com.soham.skydive.voice.AndroidOnDeviceVoiceProvider.evaluateDescriptor(container.appContext)
        when (desc.status) {
            com.soham.skydive.capture.CapabilityStatus.REQUIRES_PERMISSION ->
                _hostEvents.tryEmit(SkydiveHostEvent.RequestMicPermission)
            com.soham.skydive.capture.CapabilityStatus.UNAVAILABLE ->
                showError(desc.detail)
            else -> _hostEvents.tryEmit(SkydiveHostEvent.StartVoiceListening)
        }
    }

    override fun onStopVoiceCommand() {
        _hostEvents.tryEmit(SkydiveHostEvent.StopVoiceListening)
    }

    override fun onRequestMicPermission() {
        _hostEvents.tryEmit(SkydiveHostEvent.RequestMicPermission)
    }

    override fun onPauseAutonomous() {
        container.autonomousExecutor.pause()
    }

    override fun onResumeAutonomous() {
        container.autonomousExecutor.resume()
    }

    override fun onApproveAutonomousStep() {
        container.autonomousExecutor.approveCurrentStep()
    }

    override fun onRejectAutonomousStep() {
        container.autonomousExecutor.rejectCurrentStep()
    }

    override fun onDismissAutonomousCard() {
        if (!container.autonomousExecutor.progress.value.isActive) {
            _uiState.update {
                it.copy(autonomousProgress = com.soham.skydive.autonomy.AutonomousProgressSnapshot())
            }
        }
    }

    override fun onSetAutonomousMode(mode: com.soham.skydive.autonomy.AutonomousExecutionMode) {
        autonomousMode = mode
        _uiState.update { it.copy(settings = it.settings.copy(autonomousMode = mode)) }
        showSnackbar("Execution mode: ${mode.label}")
    }

    override fun onSaveHuggingFaceToken(token: String) {
        val res = container.secureTokenStore.saveToken("hugging-face-hub", token)
        refreshVoiceAndTokenStatus()
        if (res.isSuccess) {
            showSnackbar("Hugging Face token encrypted & saved via Android Keystore")
        } else {
            showError("Failed to save token securely: ${res.exceptionOrNull()?.message}")
        }
    }

    override fun onClearHuggingFaceToken() {
        container.secureTokenStore.clearToken("hugging-face-hub")
        refreshVoiceAndTokenStatus()
        showSnackbar("Saved Hugging Face token cleared")
    }

    // -------------------------------------------------------------------------
    // PocketPal AI PRIMARY Engine & Screen Perception Actions
    // -------------------------------------------------------------------------

    override fun onRefreshPocketPal() {
        viewModelScope.launch(Dispatchers.IO) {
            val snap = container.pocketPalManager.reconnectAndRefresh()
            container.providerRouter.selectProvider(com.soham.skydive.provider.RequiredModality.TEXT)
            val routerState = container.providerRouter.activeState.value
            val ppUi = com.soham.skydive.ui.PocketPalUiState(
                status = snap.status,
                host = container.pocketPalManager.config.value.host,
                port = container.pocketPalManager.config.value.port,
                isAppInstalled = snap.isAppInstalled,
                loadedModelId = snap.loadedModel?.id,
                hasApiKey = container.pocketPalManager.connectionManager.hasApiKey(),
                lastLatencyMs = snap.lastLatencyMs,
                activeProviderLabel = routerState.activeProviderName,
                isUsingFallback = routerState.isUsingFallback,
                statusDetail = snap.detail,
                troubleshootingHint = snap.troubleshootingHint,
                capabilitySummary = container.pocketPalManager.capabilityNotes.value,
                handoffNote = container.pocketPalManager.lastHandoffNote.value,
            )
            _uiState.update { state ->
                state.copy(
                    pocketPalStatus = ppUi,
                    settings = state.settings.copy(pocketPal = ppUi),
                )
            }
        }
    }

    override fun onOpenPocketPalApp() {
        val opened = container.pocketPalManager.modelManager.openPocketPalApp()
        val note = container.pocketPalManager.lastHandoffNote.value
        if (opened) {
            showSnackbar(note ?: "Opened PocketPal AI")
        } else {
            showError(note ?: "PocketPal AI (com.pocketpalai) is not installed.")
        }
    }

    override fun onOpenModelInPocketPal(repoId: String, filename: String?) {
        val opened = container.pocketPalManager.modelManager.handoffModelDownloadToPocketPal(repoId, filename)
        val note = container.pocketPalManager.lastHandoffNote.value
        if (opened) {
            showSnackbar(note ?: "Opened $repoId in PocketPal Hub")
        } else {
            showError(note ?: "PocketPal AI (com.pocketpalai) is not installed.")
        }
    }

    override fun onUpdatePocketPalEndpoint(host: String, port: Int) {
        val updated = container.pocketPalManager.config.value.copy(host = host, port = port)
        val res = container.pocketPalManager.connectionManager.updateConfig(updated)
        if (res.isSuccess) {
            showSnackbar("PocketPal endpoint updated to ${updated.baseUrl}")
            onRefreshPocketPal()
        } else {
            showError(res.exceptionOrNull()?.message ?: "Invalid PocketPal endpoint")
        }
    }

    override fun onSavePocketPalApiKey(apiKey: String) {
        val res = container.pocketPalManager.connectionManager.saveApiKey(apiKey)
        if (res.isSuccess) {
            showSnackbar("PocketPal API key encrypted & saved via Android Keystore")
            onRefreshPocketPal()
        } else {
            showError("Failed to save PocketPal API key: ${res.exceptionOrNull()?.message}")
        }
    }

    override fun onClearPocketPalApiKey() {
        container.pocketPalManager.connectionManager.clearApiKey()
        showSnackbar("Saved PocketPal API key cleared")
        onRefreshPocketPal()
    }

    override fun onStartScreenSharing() {
        _hostEvents.tryEmit(SkydiveHostEvent.LaunchMediaProjectionConsent)
    }

    override fun onPauseScreenSharing() {
        container.screenPerceptionEngine.pause()
    }

    override fun onResumeScreenSharing() {
        container.screenPerceptionEngine.resume()
    }

    override fun onStopScreenSharing() {
        container.screenPerceptionEngine.stopImmediate()
        showSnackbar("Screen sharing stopped & volatile frame released")
    }

    fun handleScreenCaptureConsentResult(resultCode: Int, data: Intent) {
        val started = container.screenPerceptionEngine.startWithConsent(resultCode, data)
        if (started) {
            showSnackbar("Screen sharing active (volatile RAM only, 1 fps adaptive)")
        } else {
            showError("Could not start MediaProjection screen capture.")
        }
    }

    fun handleScreenCaptureCancelled(reason: String = "Screen sharing consent cancelled.") {
        showSnackbar(reason)
    }

    override fun onPickImageForAnalysis() {
        _hostEvents.tryEmit(SkydiveHostEvent.LaunchImagePicker)
    }

    fun handleImageSelected(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val summary = container.multimodalGateway.inspectImage(uri)
            val routeResult = container.multimodalGateway.route(
                input = com.soham.skydive.multimodal.MultimodalInput.Image(
                    uri = uri,
                    widthPx = summary.widthPx,
                    heightPx = summary.heightPx,
                    mimeType = summary.mimeType,
                ),
                history = emptyList(),
                systemInstruction = "",
            )
            when (routeResult) {
                is com.soham.skydive.multimodal.MultimodalRouteResult.UnsupportedModality -> {
                    showError("${routeResult.message} ${routeResult.hint}")
                }

                is com.soham.skydive.multimodal.MultimodalRouteResult.Streaming -> {
                    showSnackbar("Image ready for ${routeResult.selection.provider.displayName}")
                }
            }
        }
    }

    override fun onNewConversation() {
        viewModelScope.launch(Dispatchers.IO) {
            val activeModelKey = container.orchestrator.activeModelState.value.modelKey
            val convo = container.memoryRepository.createConversation("Local Chat", activeModelKey)
            selectActiveConversation(convo.id, convo.title)
            showSnackbar("Started new conversation")
        }
    }

    override fun onApproveProposal(actionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val proposal = proposalsById[actionId]
                ?: latestProposals.firstOrNull { it.actionId == actionId }?.toProposalOrNull()
            if (proposal == null) {
                showError("Action proposal '$actionId' is no longer available.")
                return@launch
            }
            val now = System.currentTimeMillis()
            container.database.actionDao().updateProposalStatus(actionId, ActionExecutionStatus.APPROVED, now)
            val outcome = container.actionBroker.execute(proposal, userApproved = true)
            persistActionOutcome(actionId, outcome, now)
            container.sessionEngine.reportActionOutcome(outcome)
            showSnackbar(outcomeSummary(outcome))
        }
    }

    override fun onRejectProposal(actionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            container.database.actionDao().updateProposalStatus(actionId, ActionExecutionStatus.REJECTED, null)
            container.database.actionDao().insertResult(
                ActionResultEntity(
                    actionId = actionId,
                    outcome = ActionExecutionStatus.REJECTED,
                    detail = "Rejected by user",
                    executedAt = now,
                ),
            )
            container.sessionEngine.reportActionOutcome(
                ActionExecutionOutcome.Rejected(actionId, "Rejected by user", "USER_REJECTED"),
            )
            showSnackbar("Action proposal rejected")
        }
    }

    override fun onManualHandoffProposal(actionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val proposal = proposalsById[actionId]
                ?: latestProposals.firstOrNull { it.actionId == actionId }?.toProposalOrNull()
            val summary = proposal?.humanSummary ?: "Complete this step manually."
            val now = System.currentTimeMillis()
            container.database.actionDao().updateProposalStatus(actionId, ActionExecutionStatus.MANUAL_HANDOFF, null)
            container.database.actionDao().insertResult(
                ActionResultEntity(
                    actionId = actionId,
                    outcome = ActionExecutionStatus.MANUAL_HANDOFF,
                    detail = summary,
                    executedAt = now,
                ),
            )
            container.sessionEngine.reportActionOutcome(
                ActionExecutionOutcome.ManualHandoff(actionId, "User selected manual handoff", summary),
            )
            showSnackbar("Manual handoff: $summary")
        }
    }

    // -------------------------------------------------------------------------
    // SkydiveUiActions: Tasks
    // -------------------------------------------------------------------------

    override fun onCreateTask(title: String, description: String, priority: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            when (
                val res = container.taskManager.create(
                    title = title,
                    description = description,
                    modelKey = container.orchestrator.activeModelState.value.modelKey,
                    conversationId = activeConversationId.value,
                    priority = priority,
                    queueImmediately = false,
                )
            ) {
                is TaskResult.Success -> showSnackbar("Task created: ${res.value.title}")
                is TaskResult.ValidationError -> showError(res.message)
                else -> showError("Could not create task.")
            }
        }
    }

    override fun onTransitionTask(
        taskId: String,
        expectedRevision: Long,
        targetState: TaskState,
        detail: String,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = when (targetState) {
                TaskState.QUEUED -> container.taskManager.queue(taskId, expectedRevision, detail.ifBlank { "Queued" })
                TaskState.RUNNING -> container.taskManager.start(taskId, expectedRevision, detail.ifBlank { "Running" })
                TaskState.PAUSED -> container.taskManager.pause(taskId, expectedRevision, detail.ifBlank { "Paused" })
                TaskState.WAITING_APPROVAL -> container.taskManager.waitForApproval(taskId, expectedRevision, detail.ifBlank { "Awaiting approval" })
                TaskState.COMPLETED -> container.taskManager.complete(taskId, detail.ifBlank { "Completed" }, expectedRevision)
                TaskState.FAILED -> container.taskManager.fail(taskId, "USER_MARKED_FAILED", detail.ifBlank { "Failed" }, expectedRevision)
                TaskState.CANCELLED -> container.taskManager.cancel(taskId, expectedRevision, detail.ifBlank { "Cancelled" })
                TaskState.DRAFT -> TaskResult.InvalidTransition(taskId, TaskState.DRAFT, targetState)
            }
            when (res) {
                is TaskResult.Success -> showSnackbar("Task moved to ${res.value.state.name}")
                is TaskResult.InvalidTransition -> showError("Invalid transition: ${res.from} -> ${res.to}")
                is TaskResult.StaleRevision -> showError("Task updated concurrently (expected rev ${res.expectedRevision}); please retry.")
                is TaskResult.NotFound -> showError("Task no longer exists.")
                is TaskResult.ValidationError -> showError(res.message)
            }
        }
    }

    override fun onDeleteTask(taskId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val deleted = container.taskManager.delete(taskId)
            if (deleted) showSnackbar("Task deleted")
        }
    }

    // -------------------------------------------------------------------------
    // SkydiveUiActions: Memory & History
    // -------------------------------------------------------------------------

    override fun onMemorySearchChange(query: String) {
        memoryQueryFlow.value = query
        _uiState.update { it.copy(memoryQuery = query) }
        viewModelScope.launch(Dispatchers.IO) {
            val allEntities = container.database.memoryDao().getAll()
            if (query.isBlank()) {
                publishMemoryEntities(allEntities)
            } else {
                val hits = container.memoryRepository.searchMemory(query, limit = 30)
                publishMemoryRecords(hits, allEntities.associateBy { it.memoryKey })
            }
        }
    }

    override fun onAddMemory(title: String, content: String, tags: String, pinned: Boolean) {
        if (title.isBlank() || content.isBlank()) {
            showError("Memory title and content are required.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            container.memoryRepository.saveMemoryItem(
                title = title,
                content = content,
                source = MemorySource.USER_EXPLICIT,
                tags = tags,
                pinned = pinned,
            )
            showSnackbar("Saved memory item")
        }
    }

    override fun onDeleteMemory(memoryKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.memoryRepository.deleteMemoryItem(memoryKey)
            showSnackbar("Deleted memory item")
        }
    }

    override fun onOpenConversation(conversationId: String) {
        val convo = latestConversations.firstOrNull { it.id == conversationId }
        selectActiveConversation(conversationId, convo?.title ?: "Local Chat")
        showSnackbar("Opened conversation")
    }

    override fun onDeleteConversation(conversationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.memoryRepository.deleteConversation(conversationId)
            if (activeConversationId.value == conversationId) {
                activeConversationId.value = null
                activeConversationTitle.value = "Local Chat"
                messagesCollectorJob?.cancel()
                currentMessages = emptyList()
                publishMessagesWithProposals()
            }
            showSnackbar("Conversation deleted")
        }
    }

    override fun onExportMemoryJson() {
        viewModelScope.launch(Dispatchers.IO) {
            val payload = container.memoryRepository.exportConversationsJson(redacted = true)
            _hostEvents.tryEmit(SkydiveHostEvent.SharePlainText("SKYDIVE Redacted Export", payload))
            showSnackbar("Prepared redacted JSON export")
        }
    }

    override fun onClearMemories() {
        viewModelScope.launch(Dispatchers.IO) {
            container.memoryRepository.clearMemory()
            showSnackbar("Cleared all local memories")
        }
    }

    override fun onClearConversationHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            container.memoryRepository.clearConversationHistory()
            activeConversationId.value = null
            activeConversationTitle.value = "Local Chat"
            messagesCollectorJob?.cancel()
            currentMessages = emptyList()
            publishMessagesWithProposals()
            showSnackbar("Cleared conversation history")
        }
    }

    // -------------------------------------------------------------------------
    // SkydiveUiActions: Settings & Orb
    // -------------------------------------------------------------------------

    override fun onSetOrbEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled && !OverlayPermissionHelper.canDrawOverlays(container.appContext)) {
                refreshOverlayPermissionStatus()
                showSnackbar("Grant \"Display over other apps\" to enable the floating orb")
                _hostEvents.tryEmit(SkydiveHostEvent.LaunchOverlaySettings)
                return@launch
            }
            container.preferencesRepository.setOrbEnabled(enabled)
            _hostEvents.tryEmit(SkydiveHostEvent.SetOrbServiceRunning(enabled))
        }
    }

    override fun onRequestOverlayPermission() {
        _hostEvents.tryEmit(SkydiveHostEvent.LaunchOverlaySettings)
    }

    override fun onSetInstallMode(mode: InstallMode) {
        viewModelScope.launch(Dispatchers.IO) {
            container.preferencesRepository.setInstallMode(mode)
        }
    }

    override fun onSetWifiOnlyDefault(wifiOnly: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            container.preferencesRepository.setWifiOnlyDefault(wifiOnly)
        }
    }

    override fun onSetThemeMode(mode: ThemeMode) {
        viewModelScope.launch(Dispatchers.IO) {
            container.preferencesRepository.setThemeMode(mode)
        }
    }

    override fun onAcceptPrivacyDisclosures() {
        viewModelScope.launch(Dispatchers.IO) {
            container.preferencesRepository.setPrivacyDisclosuresAccepted(true)
            showSnackbar("Privacy disclosures accepted")
        }
    }

    override fun onClearCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val cacheOk = container.memoryRepository.clearCacheDirectory(container.appContext.cacheDir)
            val stagingOk = container.modelRootStorage.clearStagingDirectory()
            refreshDeviceAndRuntimeSnapshot()
            if (cacheOk && stagingOk) {
                showSnackbar("Cleared app cache and staging directory")
            } else {
                showError("Some temporary cache files could not be removed.")
            }
        }
    }

    override fun onResetWorkspace() {
        viewModelScope.launch(Dispatchers.IO) {
            container.sessionEngine.stop("workspace_reset")
            container.orchestrator.getLoadedModelKeys().forEach { key ->
                container.orchestrator.unloadModel(key, "workspace_reset")
            }
            container.memoryRepository.clearConversationHistory()
            container.memoryRepository.clearMemory()
            container.database.taskDao().clearAll()
            container.database.actionDao().clearAll()
            container.preferencesRepository.clearAll()
            activeConversationId.value = null
            activeConversationTitle.value = "Local Chat"
            messagesCollectorJob?.cancel()
            currentMessages = emptyList()
            publishMessagesWithProposals()
            _hostEvents.tryEmit(SkydiveHostEvent.SetOrbServiceRunning(false))
            showSnackbar("Workspace reset (installed models kept)")
        }
    }

    override fun onDismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    override fun onDismissSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    // -------------------------------------------------------------------------
    // ModelHubActions
    // -------------------------------------------------------------------------

    override fun onNavigate(route: ModelHubRoute) {
        pushRoute(route)
        if (route == ModelHubRoute.DIAGNOSTICS || route == ModelHubRoute.SCHEDULER) {
            refreshDeviceAndRuntimeSnapshot()
        }
    }

    override fun onBack() {
        val current = routeStack.value
        val nextStack = if (current.size > 1) current.dropLast(1) else listOf(ModelHubRoute.DISCOVER)
        routeStack.value = nextStack
        _uiState.update { state ->
            state.copy(modelHubState = state.modelHubState.copy(currentRoute = nextStack.last()))
        }
    }

    override fun onUpdateFilter(filter: DiscoverFilterState) {
        _uiState.update { state ->
            state.copy(modelHubState = state.modelHubState.copy(filterState = filter))
        }
    }

    override fun onSelectCategory(category: com.soham.skydive.marketplace.ModelCategory) {
        _uiState.update { state ->
            state.copy(
                modelHubState = state.modelHubState.copy(
                    selectedCategory = category,
                    filterState = state.modelHubState.filterState.copy(query = category.defaultSearchQuery),
                ),
            )
        }
        onSearchSubmit(category.defaultSearchQuery)
    }

    private fun classifyUniversal(model: DiscoveredModel): com.soham.skydive.marketplace.UniversalCompatibilityResult {
        val profile = container.deviceProfiler.snapshot()
        val freeBytes = container.modelRootStorage.getFreeSpaceBytes()
        val hasToken = container.secureTokenStore.hasToken("hugging-face-hub")
        val activeRuntimes = buildSet {
            if (container.llamaCppRuntime.checkAvailability().isAvailable) {
                add("llama-cpp-gguf")
            }
        }
        return com.soham.skydive.marketplace.UniversalCompatibilityClassifier.classify(
            model = model,
            availableRamBytes = profile.availableRamBytes,
            totalRamBytes = profile.totalRamBytes,
            freeStorageBytes = freeBytes,
            supportedAbis = profile.supportedAbis,
            hasHuggingFaceToken = hasToken,
            activeRuntimeIds = activeRuntimes,
        )
    }

    override fun onOneClickInstall(modelKey: String) {
        if (!VariantConfig.SUPPORTS_RESUMABLE_DOWNLOAD) {
            showError("Offline build has zero INTERNET permission. Import a local .gguf file via SAF.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            showSnackbar("Inspecting model repository & checking device fit…")
            val fresh = ensureFreshRemoteDetails(modelKey) ?: run {
                showError("Could not load repository metadata for installation.")
                return@launch
            }
            val uResult = classifyUniversal(fresh)
            if (!uResult.canOneClickInstall) {
                showError("${uResult.status.label}: ${uResult.explanation}")
                onSelectCatalogModel(fresh.modelKey)
                return@launch
            }

            // Pre-select the best compatible mobile quantization automatically.
            uResult.recommendedFile?.let { best ->
                selectedModelFileMap[fresh.modelKey] = best.relativePath
            }

            val licenseAssessment = com.soham.skydive.security.LicensePolicy.classify(fresh.licenseId)
            val needsUserConfirm = uResult.requiresSubstantialStorageConfirm ||
                licenseAssessment.requiresExplicitAcceptance ||
                fresh.requiresAuth

            if (needsUserConfirm) {
                onOpenInstallReview(fresh.modelKey)
                return@launch
            }

            // Safe, permissive, fits live RAM & storage under threshold -> full automated install!
            val chosenFile = uResult.recommendedFile ?: pickBestDefaultGgufFile(fresh)
            if (chosenFile == null) {
                onOpenInstallReview(fresh.modelKey)
                return@launch
            }

            val profile = container.deviceProfiler.snapshot()
            val req = InstallRequest(
                jobId = "job-${UUID.randomUUID().toString().take(12)}",
                modelKey = fresh.modelKey,
                repositoryId = fresh.repositoryId,
                sourceType = fresh.sourceType,
                publisher = fresh.publisher,
                displayName = fresh.displayName,
                repoId = fresh.repoId,
                requestedRevision = fresh.pinnedRevision,
                architecture = fresh.architecture,
                parameterCount = fresh.parameterCount,
                format = chosenFile.format,
                quantization = chosenFile.quantization,
                licenseId = fresh.licenseId,
                sourceUrl = fresh.sourceUrl,
                files = listOf(
                    InstallFileSpec(
                        relativePath = chosenFile.relativePath,
                        downloadUrl = chosenFile.downloadUrl,
                        expectedSizeBytes = chosenFile.sizeBytes,
                        expectedSha256 = chosenFile.sha256,
                        hashSource = chosenFile.hashSource,
                        isRequired = true,
                        authTokenProvider = if (fresh.sourceType == ModelSourceType.HUGGING_FACE) {
                            { container.secureTokenStore.getToken("hugging-face-hub") }
                        } else {
                            null
                        },
                    ),
                ),
                approvals = InstallApprovalState(
                    grantedGates = setOf(InstallApprovalGate.LICENSE_ACCEPTANCE),
                    requireWifiOnly = latestPrefs.wifiOnlyDefault,
                ),
                preflightContext = DevicePreflightContext(
                    supportedAbis = profile.supportedAbis,
                    availableMemoryBytes = profile.availableRamBytes,
                    totalMemoryBytes = profile.totalRamBytes,
                    ramClassLabel = profile.ramClass.name,
                    cpuCoreCount = profile.cpuCores,
                    availableRuntimes = container.availableRuntimeCandidates(),
                ),
            )
            startInstall(req, fresh)
        }
    }

    override fun onSearchSubmit(query: String) {
        if (!VariantConfig.SUPPORTS_REMOTE_DISCOVERY) {
            _uiState.update { state ->
                state.copy(
                    modelHubState = state.modelHubState.copy(
                        filterState = state.modelHubState.filterState.copy(query = query),
                        noticeBanner = "Offline build has no INTERNET permission. Use Import .gguf (SAF) to add local models.",
                    ),
                )
            }
            return
        }

        activeSearchJob?.cancel()
        activeSearchJob = viewModelScope.launch(Dispatchers.IO) {
            val category = _uiState.value.modelHubState.selectedCategory
            _uiState.update { state ->
                state.copy(
                    modelHubState = state.modelHubState.copy(
                        isSearching = true,
                        filterState = state.modelHubState.filterState.copy(query = query),
                        noticeBanner = null,
                    ),
                )
            }
            try {
                val maxSize = sizeBandToBytes(_uiState.value.modelHubState.filterState.selectedSizeBand)
                val result = container.modelDiscoveryService.search(
                    query = DiscoveryQuery(
                        query = query.trim(),
                        formatFilter = category.hfFilter,
                        maxSizeBytes = maxSize,
                    ),
                )
                nextCursors.clear()
                nextCursors.putAll(result.nextCursorsByRepository)
                result.models.forEach { discoveredModelsMap[it.modelKey] = it }

                val catalogItems = result.models.map { model ->
                    val verdict = evaluateDiscoveredModel(model).verdict
                    val uResult = classifyUniversal(model)
                    val rtLabel = uResult.runtimeId
                        ?.let { com.soham.skydive.marketplace.UniversalRuntimeRegistry.find(it)?.displayName }
                        ?: "No active Android runtime"
                    model.toCatalogUi(verdict).copy(
                        universalStatus = uResult.status,
                        universalExplanation = uResult.explanation,
                        targetRuntimeLabel = rtLabel,
                        canOneClickInstall = uResult.canOneClickInstall,
                        quantization = uResult.recommendedFile?.quantization ?: model.quantization,
                        totalSizeBytes = uResult.estimatedDownloadBytes.takeIf { it > 0L } ?: model.totalSizeBytes,
                        estimatedRamBytes = uResult.estimatedRamBytes,
                    )
                }
                val notice = when {
                    result.warnings.isNotEmpty() -> result.warnings.joinToString(" • ")
                    catalogItems.isEmpty() -> "No matching ${category.label} models returned by Hugging Face Hub."
                    else -> null
                }
                _uiState.update { state ->
                    state.copy(
                        modelHubState = state.modelHubState.copy(
                            isSearching = false,
                            catalogModels = catalogItems,
                            noticeBanner = notice,
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = DiagnosticRedactor.redact(e.message ?: "Discovery search failed")
                recordError("DISCOVERY_SEARCH", "discovery", msg)
                _uiState.update { state ->
                    state.copy(
                        modelHubState = state.modelHubState.copy(
                            isSearching = false,
                            noticeBanner = msg,
                        ),
                    )
                }
            }
        }
    }

    override fun onImportGgufSaf() {
        _hostEvents.tryEmit(SkydiveHostEvent.LaunchSafDocumentPicker)
    }

    private fun pickBestDefaultGgufFile(discovered: DiscoveredModel): com.soham.skydive.discovery.DiscoveredFile? {
        val ggufs = discovered.files.filter { it.relativePath.lowercase(Locale.US).endsWith(".gguf") }
        if (ggufs.isEmpty()) return discovered.files.firstOrNull()
        val chosenPath = selectedModelFileMap[discovered.modelKey]
        if (chosenPath != null) {
            ggufs.firstOrNull { it.relativePath == chosenPath }?.let { return it }
        }
        return ggufs.firstOrNull { it.quantization.equals("Q4_K_M", ignoreCase = true) }
            ?: ggufs.firstOrNull { it.relativePath.contains("q4_k_m", ignoreCase = true) }
            ?: ggufs.firstOrNull { it.relativePath.contains("q4_0", ignoreCase = true) || it.relativePath.contains("q4_k_s", ignoreCase = true) }
            ?: ggufs.filter { it.sizeBytes > 0L }.minByOrNull { it.sizeBytes }
            ?: ggufs.first()
    }

    private fun toDetailedCatalogUi(discovered: DiscoveredModel, verdict: CompatibilityVerdict, loading: Boolean = false): CatalogModelUi {
        val base = discovered.toCatalogUi(verdict)
        val bestFile = pickBestDefaultGgufFile(discovered)
        if (bestFile != null) {
            selectedModelFileMap.putIfAbsent(discovered.modelKey, bestFile.relativePath)
        }
        val selectedPath = bestFile?.relativePath
        val selectedBytes = bestFile?.sizeBytes?.takeIf { it > 0L } ?: discovered.totalSizeBytes
        val fileUis = discovered.files
            .filter { it.relativePath.lowercase(Locale.US).endsWith(".gguf") || discovered.sourceType == ModelSourceType.LOCAL_SAF }
            .map { f ->
                com.soham.skydive.modelhub.CatalogFileUi(
                    relativePath = f.relativePath,
                    displayName = f.displayName,
                    quantization = f.quantization,
                    sizeBytes = f.sizeBytes,
                    hasPublisherSha256 = f.sha256 != null,
                )
            }
        return base.copy(
            quantization = bestFile?.quantization ?: base.quantization,
            totalSizeBytes = selectedBytes,
            requiredStorageBytes = selectedBytes + InstallRequest.DEFAULT_STORAGE_RESERVE_BYTES,
            availableFiles = fileUis,
            selectedFilePath = selectedPath,
            isLoadingDetails = loading,
            storageOwnerLabel = "SKYDIVE Local Storage",
        )
    }

    private suspend fun ensureFreshRemoteDetails(modelKey: String): DiscoveredModel? {
        val existing = discoveredModelsMap[modelKey] ?: return null
        if (existing.sourceType == ModelSourceType.LOCAL_SAF) return existing
        val hasVerifiedSizes = existing.files.isNotEmpty() && existing.files.any { it.sizeBytes > 0L }
        if (hasVerifiedSizes && existing.revisionPinned) return existing
        val repoId = existing.repoId.ifBlank { return existing }
        val detailsRes = container.modelDiscoveryService.getModelDetails(
            repositoryId = existing.repositoryId,
            repoId = repoId,
            revision = existing.pinnedRevision.takeIf { existing.revisionPinned },
        )
        return when (detailsRes) {
            is DiscoveryResult.Success -> {
                val fresh = detailsRes.value
                // Keep both keys pointing at fresh metadata if revision refined from unpinned -> SHA.
                discoveredModelsMap[modelKey] = fresh
                discoveredModelsMap[fresh.modelKey] = fresh
                fresh
            }
            is DiscoveryResult.Failure -> existing
        }
    }

    override fun onSelectCatalogModel(modelKey: String) {
        val discovered = discoveredModelsMap[modelKey]
        val initial = if (discovered != null) {
            toDetailedCatalogUi(
                discovered,
                _uiState.value.modelHubState.catalogModels.firstOrNull { it.modelKey == modelKey }?.compatibilityVerdict
                    ?: CompatibilityVerdict.CONDITIONAL,
                loading = discovered.sourceType != ModelSourceType.LOCAL_SAF && discovered.files.none { it.sizeBytes > 0L },
            )
        } else {
            _uiState.value.modelHubState.catalogModels.firstOrNull { it.modelKey == modelKey } ?: return
        }
        _uiState.update { state ->
            state.copy(
                modelHubState = state.modelHubState.copy(selectedModel = initial),
            )
        }
        pushRoute(ModelHubRoute.MODEL_DETAILS)

        if (discovered != null && discovered.sourceType != ModelSourceType.LOCAL_SAF) {
            viewModelScope.launch(Dispatchers.IO) {
                val fresh = ensureFreshRemoteDetails(modelKey) ?: return@launch
                val assessment = evaluateDiscoveredModel(fresh)
                val detailedUi = toDetailedCatalogUi(fresh, assessment.verdict, loading = false)
                _uiState.update { state ->
                    if (state.modelHubState.selectedModel?.modelKey != modelKey) return@update state
                    state.copy(
                        modelHubState = state.modelHubState.copy(
                            selectedModel = detailedUi,
                            compatibilityAssessment = assessment,
                        ),
                    )
                }
            }
        }
    }

    override fun onSelectModelFile(modelKey: String, relativePath: String) {
        selectedModelFileMap[modelKey] = relativePath
        val discovered = discoveredModelsMap[modelKey] ?: return
        val assessment = evaluateDiscoveredModel(discovered)
        val detailed = toDetailedCatalogUi(discovered, assessment.verdict, loading = false)
        _uiState.update { state ->
            val currentReview = state.modelHubState.installReview
            val updatedReview = if (currentReview?.model?.modelKey == modelKey) {
                currentReview.copy(
                    model = detailed,
                    downloadSizeBytes = detailed.totalSizeBytes,
                    requiredFreeStorageBytes = detailed.requiredStorageBytes,
                )
            } else {
                currentReview
            }
            state.copy(
                modelHubState = state.modelHubState.copy(
                    selectedModel = if (state.modelHubState.selectedModel?.modelKey == modelKey) detailed else state.modelHubState.selectedModel,
                    installReview = updatedReview,
                ),
            )
        }
    }

    override fun onOpenInPocketPal(modelKey: String) {
        val discovered = discoveredModelsMap[modelKey]
        if (discovered == null) {
            showError("Model metadata not found for PocketPal handoff.")
            return
        }
        val repoId = discovered.repoId.ifBlank { discovered.modelKey }
        val ggufFile = pickBestDefaultGgufFile(discovered)?.relativePath?.substringAfterLast('/')
        onOpenModelInPocketPal(repoId = repoId, filename = ggufFile)
    }

    override fun onOpenCompatibility(modelKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val discovered = discoveredModelsMap[modelKey]
            val assessment = if (discovered != null) {
                evaluateDiscoveredModel(discovered)
            } else {
                val entity = latestInstalledEntities.firstOrNull { it.modelKey == modelKey } ?: return@launch
                evaluateInstalledEntity(entity)
            }
            _uiState.update { state ->
                state.copy(
                    modelHubState = state.modelHubState.copy(
                        compatibilityAssessment = assessment,
                    ),
                )
            }
            pushRoute(ModelHubRoute.COMPATIBILITY)
        }
    }

    override fun onOpenInstallReview(modelKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val fresh = ensureFreshRemoteDetails(modelKey) ?: run {
                showError("Model metadata not found for install review.")
                return@launch
            }
            val selectedFile = pickBestDefaultGgufFile(fresh)
            val downloadBytes = selectedFile?.sizeBytes?.takeIf { it > 0L } ?: fresh.totalSizeBytes
            val assessment = evaluateDiscoveredModel(fresh)
            val freeBytes = container.modelRootStorage.getFreeSpaceBytes()
            val detailedUi = toDetailedCatalogUi(fresh, assessment.verdict, loading = false)
            val review = InstallReviewUi(
                model = detailedUi,
                compatibility = assessment,
                downloadSizeBytes = downloadBytes,
                requiredFreeStorageBytes = downloadBytes + InstallRequest.DEFAULT_STORAGE_RESERVE_BYTES,
                availableStorageBytes = freeBytes,
                wifiOnlyDefault = latestPrefs.wifiOnlyDefault,
                allowMobileData = false,
                licenseAccepted = false,
                notes = buildList {
                    if (selectedFile != null) {
                        add("Selected file: ${selectedFile.displayName} (SKYDIVE Local Storage)")
                    }
                    if (fresh.warnings.isNotEmpty()) addAll(fresh.warnings)
                    if (fresh.requiresAuth && !container.secureTokenStore.hasToken("hugging-face-hub")) {
                        add("This repository is gated/private. Add an authorized Hugging Face token in Settings before downloading.")
                    }
                },
            )
            _uiState.update { state ->
                state.copy(
                    modelHubState = state.modelHubState.copy(
                        selectedModel = detailedUi,
                        compatibilityAssessment = assessment,
                        installReview = review,
                    ),
                )
            }
            pushRoute(ModelHubRoute.INSTALL_REVIEW)
        }
    }

    override fun onToggleAllowMobileData(allow: Boolean) {
        _uiState.update { state ->
            val current = state.modelHubState.installReview ?: return@update state
            state.copy(
                modelHubState = state.modelHubState.copy(
                    installReview = current.copy(allowMobileData = allow),
                ),
            )
        }
    }

    override fun onToggleLicenseAccepted(accepted: Boolean) {
        _uiState.update { state ->
            val current = state.modelHubState.installReview ?: return@update state
            state.copy(
                modelHubState = state.modelHubState.copy(
                    installReview = current.copy(licenseAccepted = accepted),
                ),
            )
        }
    }

    override fun onConfirmInstall(modelKey: String) {
        val review = _uiState.value.modelHubState.installReview ?: return
        val discovered = discoveredModelsMap[modelKey] ?: run {
            showError("Model metadata unavailable.")
            return
        }
        if (discovered.sourceType != ModelSourceType.LOCAL_SAF && !VariantConfig.SUPPORTS_RESUMABLE_DOWNLOAD) {
            showError("Offline build cannot download remote models. Import a local .gguf via SAF.")
            return
        }
        if (!review.storageCheckPassed) {
            showError("Insufficient free storage for model + staging reserve.")
            return
        }

        // Select ONLY the chosen single GGUF file when downloading from a multi-quant HF repo.
        val chosenFile = if (discovered.sourceType == ModelSourceType.LOCAL_SAF) {
            null
        } else {
            pickBestDefaultGgufFile(discovered)
        }
        val filesToInstall = if (chosenFile != null) listOf(chosenFile) else discovered.files
        if (filesToInstall.isEmpty()) {
            showError("No compatible .gguf file found in this repository.")
            return
        }

        val granted = buildSet {
            if (review.licenseAccepted) add(InstallApprovalGate.LICENSE_ACCEPTANCE)
            if (review.allowMobileData) add(InstallApprovalGate.MOBILE_DATA)
            add(InstallApprovalGate.LARGE_DOWNLOAD)
        }

        val jobId = "job-${UUID.randomUUID().toString().take(12)}"
        val profile = container.deviceProfiler.snapshot()
        val request = InstallRequest(
            jobId = jobId,
            modelKey = discovered.modelKey,
            repositoryId = discovered.repositoryId,
            sourceType = discovered.sourceType,
            publisher = discovered.publisher,
            displayName = discovered.displayName,
            repoId = discovered.repoId,
            requestedRevision = discovered.pinnedRevision,
            architecture = discovered.architecture,
            parameterCount = discovered.parameterCount,
            format = chosenFile?.format ?: discovered.format,
            quantization = chosenFile?.quantization ?: discovered.quantization,
            licenseId = discovered.licenseId,
            sourceUrl = discovered.sourceUrl,
            files = filesToInstall.map { f ->
                InstallFileSpec(
                    relativePath = f.relativePath,
                    downloadUrl = f.downloadUrl,
                    expectedSizeBytes = f.sizeBytes,
                    expectedSha256 = f.sha256,
                    hashSource = f.hashSource,
                    localSafUri = f.localSafUri,
                    isRequired = f.isRequired,
                    authTokenProvider = if (discovered.sourceType == ModelSourceType.HUGGING_FACE) {
                        { container.secureTokenStore.getToken("hugging-face-hub") }
                    } else {
                        null
                    },
                )
            },
            approvals = InstallApprovalState(
                grantedGates = granted,
                requireWifiOnly = latestPrefs.wifiOnlyDefault && !review.allowMobileData,
            ),
            preflightContext = DevicePreflightContext(
                supportedAbis = profile.supportedAbis,
                availableMemoryBytes = profile.availableRamBytes,
                totalMemoryBytes = profile.totalRamBytes,
                ramClassLabel = profile.ramClass.name,
                cpuCoreCount = profile.cpuCores,
                availableRuntimes = container.availableRuntimeCandidates(),
            ),
            safCopyHandler = { spec, dest, onProgress ->
                val uri = spec.localSafUri ?: throw IllegalStateException("Missing SAF URI")
                when (val res = container.localSafAdapter.copyUriToStagingWithHash(uri, dest, spec.expectedSizeBytes, onProgress)) {
                    is DiscoveryResult.Success -> res.value.bytesCopied
                    is DiscoveryResult.Failure -> throw IllegalStateException(res.error.summaryMessage())
                }
            },
        )
        startInstall(request, discovered)
    }

    private fun startInstall(request: InstallRequest, discovered: DiscoveredModel?) {
        lastInstallRequest = request
        val initialProgress = InstallProgressUi(
            jobId = request.jobId,
            modelKey = request.modelKey,
            displayName = discovered?.displayName ?: request.displayName,
            pinnedRevision = request.requestedRevision,
            jobState = InstallJobState.PENDING,
            totalBytes = request.files.filter { it.expectedSizeBytes > 0L }.sumOf { it.expectedSizeBytes },
            allowMobileData = request.approvals.allowMobileData,
            steps = defaultTwelveStepPipeline(activeStep = 1, completedThrough = 0),
        )
        _uiState.update { state ->
            state.copy(
                modelHubState = state.modelHubState.copy(
                    installProgress = initialProgress,
                ),
            )
        }
        pushRoute(ModelHubRoute.INSTALL_PROGRESS)

        activeInstallJob?.cancel()
        activeInstallJob = viewModelScope.launch(Dispatchers.IO) {
            when (val outcome = container.modelInstaller.install(request)) {
                is InstallOutcome.Success -> {
                    showSnackbar("Installed '${outcome.model.displayName}' (READY) — activating…")
                    onLoadModel(outcome.model.modelKey)
                    pushRoute(ModelHubRoute.LIBRARY)
                }
                is InstallOutcome.NeedsApproval -> {
                    showError(outcome.reasons.joinToString(" • "))
                    _uiState.update { state ->
                        val p = state.modelHubState.installProgress ?: return@update state
                        state.copy(
                            modelHubState = state.modelHubState.copy(
                                installProgress = p.copy(
                                    jobState = InstallJobState.PAUSED,
                                    errorCode = "APPROVAL_REQUIRED",
                                    errorMessage = outcome.reasons.joinToString(" • "),
                                ),
                            ),
                        )
                    }
                }
                is InstallOutcome.Cancelled -> {
                    showSnackbar("Installation cancelled & staging cleaned")
                    _uiState.update { state ->
                        val p = state.modelHubState.installProgress ?: return@update state
                        state.copy(
                            modelHubState = state.modelHubState.copy(
                                installProgress = p.copy(jobState = InstallJobState.CANCELLED),
                            ),
                        )
                    }
                }
                is InstallOutcome.Failure -> {
                    recordError(outcome.errorCode, "installer", outcome.message)
                    showError("Install failed: ${outcome.message}")
                    _uiState.update { state ->
                        val p = state.modelHubState.installProgress ?: return@update state
                        state.copy(
                            modelHubState = state.modelHubState.copy(
                                installProgress = p.copy(
                                    jobState = if (outcome.rolledBack) InstallJobState.ROLLED_BACK else InstallJobState.FAILED,
                                    errorCode = outcome.errorCode,
                                    errorMessage = outcome.message,
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }

    override fun onPauseInstall(jobId: String) {
        activeInstallJob?.cancel()
        _uiState.update { state ->
            val p = state.modelHubState.installProgress?.takeIf { it.jobId == jobId } ?: return@update state
            state.copy(
                modelHubState = state.modelHubState.copy(
                    installProgress = p.copy(jobState = InstallJobState.PAUSED),
                ),
            )
        }
        showSnackbar("Install paused (partial staging preserved if resumable)")
    }

    override fun onResumeInstall(jobId: String) {
        val req = lastInstallRequest ?: run {
            showError("No paused install request available to resume.")
            return
        }
        startInstall(req, discoveredModelsMap[req.modelKey])
    }

    override fun onCancelInstall(jobId: String) {
        activeInstallJob?.cancel()
        val req = lastInstallRequest
        if (req != null) {
            viewModelScope.launch(Dispatchers.IO) {
                container.modelRootStorage.clearStagingDirectory()
                container.database.installationJobDao().updateTerminalOrError(
                    jobId = jobId,
                    state = InstallJobState.CANCELLED,
                    errorCode = "USER_CANCELLED",
                    errorMessage = "Cancelled by user",
                    retryCount = 0,
                    finishedAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis(),
                )
            }
        }
        showSnackbar("Install cancelled")
    }

    override fun onRetryInstall(jobId: String) {
        val req = lastInstallRequest ?: run {
            showError("No previous install request available to retry.")
            return
        }
        startInstall(
            req.copy(jobId = "job-${UUID.randomUUID().toString().take(12)}"),
            discoveredModelsMap[req.modelKey],
        )
    }

    override fun onLoadModel(modelKey: String) {
        loadOrActivateModel(modelKey)
    }

    override fun onActivateModel(modelKey: String) {
        loadOrActivateModel(modelKey)
    }

    private fun loadOrActivateModel(modelKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entity = container.database.modelDao().getByKey(modelKey) ?: run {
                showError("Model '$modelKey' not found.")
                return@launch
            }
            val files = container.database.modelFileDao().getForModel(modelKey)
            val primaryFile = files.firstOrNull { it.relativePath.lowercase().endsWith(".gguf") }
                ?: files.firstOrNull()
            if (primaryFile == null) {
                showError("No model files registered for '${entity.displayName}'.")
                return@launch
            }
            val resolvedFile = runCatching {
                container.modelRootStorage.resolveSafeRelativePath(
                    relativePath = primaryFile.relativePath,
                    requireAllowedModelExtension = true,
                )
            }.getOrNull()
            if (resolvedFile == null || !resolvedFile.exists()) {
                showError("Model file missing on disk for '${entity.displayName}'.")
                return@launch
            }

            val profile = container.database.modelProfileDao().getByModelKey(modelKey)
            val candidate = entity.toModelCandidate()
            container.database.modelDao().updateState(modelKey, ModelState.LOADING, System.currentTimeMillis())

            when (val result = container.orchestrator.loadAndActivate(candidate, resolvedFile.absolutePath, profile)) {
                is OrchestratorLoadResult.Loaded -> {
                    container.database.modelDao().updateState(modelKey, ModelState.ACTIVE, System.currentTimeMillis())
                    container.preferencesRepository.setPreferredModelKey(modelKey)
                    showSnackbar("Loaded '${entity.displayName}'")
                }
                is OrchestratorLoadResult.Queued -> {
                    container.database.modelDao().updateState(modelKey, ModelState.READY, System.currentTimeMillis())
                    showSnackbar("Queued at position ${result.queuePosition}: ${result.reason}")
                }
                is OrchestratorLoadResult.Failed -> {
                    container.database.modelDao().updateState(modelKey, ModelState.FAILED, System.currentTimeMillis())
                    recordError(result.errorCode, "orchestrator", result.message)
                    showError(result.message)
                }
            }
        }
    }

    override fun onUnloadModel(modelKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.orchestrator.unloadModel(modelKey, "user_unload")
            container.database.modelDao().updateState(modelKey, ModelState.UNLOADED, System.currentTimeMillis())
            showSnackbar("Unloaded model")
        }
    }

    override fun onConfigureModel(modelKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entity = container.database.modelDao().getByKey(modelKey) ?: return@launch
            val existing = container.database.modelProfileDao().getByModelKey(modelKey)
            val recommended = container.orchestrator.resolveModelProfile(entity.toModelCandidate(), null)
            val effective = existing ?: recommended
            val profile = container.deviceProfiler.snapshot()
            val maxThreads = profile.cpuCores.coerceAtLeast(1)
            val maxMem = (profile.totalRamBytes * 0.8).toLong().coerceAtLeast(1024L * 1024L * 1024L)
            val ui = RuntimeProfileUi(
                modelKey = modelKey,
                modelName = entity.displayName,
                contextLimitTokens = effective.contextLimitTokens,
                maxContextTokens = 8192,
                recommendedContextTokens = recommended.contextLimitTokens,
                outputLimitTokens = effective.outputLimitTokens,
                maxOutputTokens = 2048,
                recommendedOutputTokens = recommended.outputLimitTokens,
                threadCount = effective.threadCount.coerceIn(1, maxThreads),
                maxThreads = maxThreads,
                recommendedThreads = recommended.threadCount.coerceIn(1, maxThreads),
                memoryBudgetBytes = effective.memoryBudgetBytes,
                maxMemoryBudgetBytes = maxMem,
                recommendedMemoryBudgetBytes = recommended.memoryBudgetBytes,
                accelerationChoice = effective.accelerationChoice,
                availableAccelerations = listOf(AccelerationChoice.AUTO, AccelerationChoice.CPU),
                isUserOverridden = effective.isUserOverridden,
                recommendationReason = effective.recommendationReason ?: "Derived from detected device RAM class.",
            )
            _uiState.update { state ->
                state.copy(modelHubState = state.modelHubState.copy(runtimeProfile = ui))
            }
            pushRoute(ModelHubRoute.RUNTIME_CONTROLS)
        }
    }

    override fun onDeleteInstalledModel(modelKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entity = container.database.modelDao().getByKey(modelKey)
            container.orchestrator.unloadModel(modelKey, "model_deleted")
            entity?.installedRelativePath?.let { relPath ->
                runCatching { container.modelRootStorage.deleteSafely(relPath) }
            }
            container.database.modelDao().deleteByKey(modelKey)
            showSnackbar("Deleted installed model")
        }
    }

    override fun onUpdateRuntimeProfile(profile: RuntimeProfileUi) {
        viewModelScope.launch(Dispatchers.IO) {
            val existing = container.database.modelProfileDao().getByModelKey(profile.modelKey)
            val entity = ModelProfileEntity(
                modelKey = profile.modelKey,
                contextLimitTokens = profile.contextLimitTokens,
                outputLimitTokens = profile.outputLimitTokens,
                threadCount = profile.threadCount,
                memoryBudgetBytes = profile.memoryBudgetBytes,
                accelerationChoice = profile.accelerationChoice,
                isUserOverridden = true,
                recommendationReason = "User manual override saved",
                revision = (existing?.revision ?: 0L) + 1L,
                updatedAt = System.currentTimeMillis(),
            )
            container.database.modelProfileDao().upsert(entity)
            _uiState.update { state ->
                state.copy(
                    modelHubState = state.modelHubState.copy(
                        runtimeProfile = profile.copy(
                            isUserOverridden = true,
                            recommendationReason = "User manual override saved",
                        ),
                    ),
                )
            }
            showSnackbar("Saved manual runtime profile override")
        }
    }

    override fun onResetRuntimeToRecommended(modelKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entity = container.database.modelDao().getByKey(modelKey) ?: return@launch
            val recommended = container.orchestrator.resolveModelProfile(entity.toModelCandidate(), existingProfile = null)
            container.database.modelProfileDao().upsert(recommended)
            onConfigureModel(modelKey)
            showSnackbar("Reset runtime profile to recommended defaults")
        }
    }

    override fun onPauseSession(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.database.modelSessionDao().getById(sessionId)?.let { session ->
                container.database.modelSessionDao().updateStateAndMemory(
                    sessionId = sessionId,
                    state = com.soham.skydive.storage.ModelSessionState.PAUSED,
                    peakBytes = session.measuredPeakMemoryBytes,
                    lastUsedAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis(),
                )
            }
        }
    }

    override fun onCancelSession(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val session = container.database.modelSessionDao().getById(sessionId) ?: return@launch
            container.orchestrator.unloadModel(session.modelKey, "session_cancelled")
            container.database.modelSessionDao().deleteById(sessionId)
            showSnackbar("Unloaded scheduled session")
        }
    }

    override fun onCancelQueuedTask(taskId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.taskManager.cancel(taskId, reason = "Cancelled from Scheduler")
            showSnackbar("Cancelled queued task")
        }
    }

    override fun onRunBenchmark(modelKey: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            val handle = if (modelKey != null) {
                container.orchestrator.getHandle(modelKey)
            } else {
                container.orchestrator.activeHandle()
            }
            if (handle == null) {
                val msg = "Load a model first to run a real measured benchmark."
                showError(msg)
                return@launch
            }
            showSnackbar("Running bounded on-device benchmark...")
            val result = container.benchmarkHarness.runBoundedBenchmark(handle)
            if (result.entity.passed) {
                val ttft = result.entity.ttftMs?.let { "%.0fms".format(it) } ?: "n/a"
                val tps = result.entity.tokensPerSec?.let { "%.1f tok/s".format(it) } ?: "n/a"
                showSnackbar("Measured benchmark passed: TTFT $ttft • $tps")
            } else {
                val reason = result.errorDetail ?: "Benchmark did not pass"
                recordError("BENCHMARK_FAILED", "benchmark", reason)
                showError(reason)
            }
        }
    }

    override fun onExportRedactedDiagnostics(redactedPayload: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val bundleJson = container.diagnosticsExporter.exportJson(
                deviceProfile = container.deviceProfiler.snapshot(),
                runtimeAvailability = container.llamaCppRuntime.checkAvailability(),
                loadedModelKeys = container.orchestrator.getLoadedModelKeys(),
                schedulerBudget = container.orchestrator.resourceBudget.value,
                activeSessions = container.orchestrator.scheduler.getActiveSessions(),
                benchmarks = latestBenchmarks,
                latencyTracker = container.latencyTracker,
                recentErrors = recentErrors.value.map { "[${it.code}] ${it.component}: ${it.message}" },
            )
            _uiState.update { state ->
                state.copy(
                    modelHubState = state.modelHubState.copy(
                        diagnostics = state.modelHubState.diagnostics.copy(
                            lastExportPreview = bundleJson,
                        ),
                    ),
                )
            }
            _hostEvents.tryEmit(SkydiveHostEvent.SharePlainText("SKYDIVE Diagnostics (Redacted)", bundleJson))
            showSnackbar("Exported redacted diagnostics bundle")
        }
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private var currentMessages: List<MessageRecord> = emptyList()

    private fun selectActiveConversation(conversationId: String, title: String) {
        activeConversationId.value = conversationId
        activeConversationTitle.value = title
        _uiState.update { it.copy(activeConversationTitle = title) }
        messagesCollectorJob?.cancel()
        messagesCollectorJob = viewModelScope.launch(Dispatchers.IO) {
            container.memoryRepository.observeMessages(conversationId).collect { messages ->
                currentMessages = messages
                publishMessagesWithProposals()
            }
        }
    }

    private fun handleSessionEvent(event: SessionEvent) {
        when (event) {
            is SessionEvent.TokenStreamed -> {
                val draft = activeDraft
                if (draft != null && draft.requestId == event.requestId) {
                    draft.buffer.append(event.token)
                    streamingMessage.value = ChatMessageUi(
                        id = "streaming-${draft.requestId}",
                        role = MessageRole.ASSISTANT,
                        content = draft.buffer.toString(),
                        timestampLabel = formatTime(draft.startedAtMs),
                        isStreaming = true,
                        modelLabel = draft.modelLabel,
                    )
                    publishMessagesWithProposals()
                }
            }

            is SessionEvent.StatsRecorded -> {
                val draft = activeDraft
                if (draft != null) {
                    activeDraft = draft.copy(
                        ttftMs = event.stats.ttftMs,
                        tokensPerSec = event.stats.tokensPerSec,
                    )
                }
            }

            is SessionEvent.Completed -> {
                val draft = activeDraft
                val speakReply = pendingVoiceTurn
                pendingVoiceTurn = false
                activeDraft = null
                streamingMessage.value = null
                if (draft != null && event.fullText.isNotEmpty()) {
                    viewModelScope.launch(Dispatchers.IO) {
                        container.memoryRepository.appendMessage(
                            conversationId = draft.conversationId,
                            role = MessageRole.ASSISTANT,
                            content = event.fullText,
                            modelKey = effectiveActiveModelKey(),
                            ttftMs = draft.ttftMs,
                            tokensPerSec = draft.tokensPerSec,
                            isCancelled = false,
                        )
                        publishMessagesWithProposals()
                    }
                    if (speakReply) {
                        container.ttsController.speakIfOfflineAvailable(event.fullText)
                    }
                } else {
                    publishMessagesWithProposals()
                }
            }

            is SessionEvent.Cancelled -> {
                val draft = activeDraft
                pendingVoiceTurn = false
                activeDraft = null
                streamingMessage.value = null
                if (draft != null && draft.buffer.isNotEmpty()) {
                    viewModelScope.launch(Dispatchers.IO) {
                        container.memoryRepository.appendMessage(
                            conversationId = draft.conversationId,
                            role = MessageRole.ASSISTANT,
                            content = draft.buffer.toString(),
                            modelKey = effectiveActiveModelKey(),
                            ttftMs = draft.ttftMs,
                            tokensPerSec = draft.tokensPerSec,
                            isCancelled = true,
                        )
                        publishMessagesWithProposals()
                    }
                } else {
                    publishMessagesWithProposals()
                }
            }

            is SessionEvent.ProposalReady -> {
                val proposal = event.proposal
                proposalsById[proposal.actionId] = proposal
                viewModelScope.launch(Dispatchers.IO) {
                    container.database.actionDao().upsertProposal(
                        ActionProposalEntity(
                            actionId = proposal.actionId,
                            taskId = proposal.taskId.takeIf { it.isNotBlank() && latestTasks.any { t -> t.id == it } },
                            schemaVersion = proposal.schemaVersion,
                            kind = proposal.kind,
                            targetJson = json.encodeToString(proposal.target),
                            argumentsJson = json.encodeToString(proposal.arguments),
                            expectedState = proposal.expectedState,
                            risk = proposal.risk,
                            approvalRequired = event.requiresApproval,
                            humanSummary = proposal.humanSummary,
                            status = if (event.requiresApproval) {
                                ActionExecutionStatus.AWAITING_APPROVAL
                            } else {
                                ActionExecutionStatus.PROPOSED
                            },
                            createdAt = event.timestampMs,
                        ),
                    )
                }
            }

            is SessionEvent.ErrorOccurred -> {
                pendingVoiceTurn = false
                activeDraft = null
                streamingMessage.value = null
                publishMessagesWithProposals()
                recordError(event.error.code, "session", event.error.message)
                showError(event.error.message)
            }

            is SessionEvent.ModelLoadingProgress,
            is SessionEvent.WaitingForResource,
            is SessionEvent.ActionCompleted,
            is SessionEvent.StateChanged,
            -> Unit
        }
    }

    private fun handleInstallEvent(event: InstallEvent) {
        when (event) {
            is InstallEvent.ProgressUpdated -> {
                val remaining = (event.totalBytes - event.bytesDownloaded).coerceAtLeast(0L)
                val etaSec = if (event.bytesPerSecond > 0L && event.totalBytes > 0L) {
                    remaining / event.bytesPerSecond
                } else {
                    null
                }
                _uiState.update { state ->
                    val p = state.modelHubState.installProgress ?: return@update state
                    if (p.jobId != event.jobId) return@update state
                    state.copy(
                        modelHubState = state.modelHubState.copy(
                            installProgress = p.copy(
                                bytesDownloaded = event.bytesDownloaded,
                                totalBytes = event.totalBytes,
                                speedBytesPerSec = event.bytesPerSecond,
                                etaSeconds = etaSec,
                            ),
                        ),
                    )
                }
            }
            is InstallEvent.Completed -> {
                showSnackbar("Model installation complete")
            }
            is InstallEvent.Failed -> {
                recordError(event.errorCode, "installer", event.message)
            }
            else -> Unit
        }
    }

    private fun publishMessagesWithProposals() {
        val modelNames = latestInstalledEntities.associate { it.modelKey to it.displayName }
        val base = currentMessages.map { msg ->
            ChatMessageUi(
                id = msg.id,
                role = msg.role,
                content = msg.content,
                timestampLabel = formatTime(msg.createdAt),
                isStreaming = false,
                isCancelled = msg.isCancelled,
                ttftMs = msg.ttftMs,
                tokensPerSec = msg.tokensPerSec,
                modelLabel = msg.modelKey?.let { modelNames[it] ?: it },
            )
        }
        val proposalMessages = latestProposals
            .filter { it.status == ActionExecutionStatus.AWAITING_APPROVAL || it.status == ActionExecutionStatus.PROPOSED }
            .map { entity ->
                val target = runCatching { json.decodeFromString<ActionTarget>(entity.targetJson) }.getOrNull()
                val args = runCatching { json.decodeFromString<Map<String, String>>(entity.argumentsJson) }.getOrDefault(emptyMap())
                ChatMessageUi(
                    id = "proposal-${entity.actionId}",
                    role = MessageRole.TOOL_PROPOSAL,
                    content = entity.humanSummary,
                    timestampLabel = formatTime(entity.createdAt),
                    proposal = ActionProposalUi(
                        actionId = entity.actionId,
                        taskId = entity.taskId.orEmpty(),
                        kind = entity.kind,
                        targetLabel = target?.label ?: target?.packageName ?: target?.url ?: entity.kind.name,
                        risk = entity.risk,
                        approvalRequired = entity.approvalRequired,
                        humanSummary = entity.humanSummary,
                        expectedState = entity.expectedState,
                        status = entity.status,
                        arguments = args,
                    ),
                )
            }
        val combined = buildList {
            addAll(base)
            streamingMessage.value?.let { add(it) }
            addAll(proposalMessages)
        }
        _uiState.update { it.copy(messages = combined) }
    }

    private fun publishConversations(
        convos: List<ConversationEntity>,
        counts: Map<String, Int>,
    ) {
        val modelNames = latestInstalledEntities.associate { it.modelKey to it.displayName }
        _uiState.update { state ->
            state.copy(
                conversations = convos.map { c ->
                    ConversationSummaryUi(
                        id = c.id,
                        title = c.title,
                        messageCount = counts[c.id] ?: 0,
                        modelLabel = c.modelKey?.let { modelNames[it] ?: it },
                        updatedAtLabel = formatTime(c.updatedAt),
                    )
                },
            )
        }
    }

    private fun publishTasks(tasks: List<TaskRecord>, eventsMap: Map<String, List<TaskEventUi>>) {
        _uiState.update { state ->
            state.copy(
                tasks = tasks.map { t ->
                    TaskUi(
                        id = t.id,
                        title = t.title,
                        description = t.description,
                        state = t.state,
                        priority = t.priority,
                        revision = t.revision,
                        currentStep = t.currentStep,
                        outcomeSummary = t.outcomeSummary,
                        errorCode = t.errorCode,
                        modelKey = t.modelKey,
                        updatedAtLabel = formatTime(t.updatedAt),
                        events = eventsMap[t.id].orEmpty(),
                    )
                },
            )
        }
    }

    private fun publishQueuedTasks(tasks: List<TaskRecord>) {
        val queued = tasks.filter { it.state == TaskState.QUEUED || it.state == TaskState.WAITING_APPROVAL }
            .map { t ->
                QueuedTaskUi(
                    taskId = t.id,
                    title = t.title,
                    modelKey = t.modelKey,
                    priority = t.priority,
                    state = t.state,
                    reason = t.currentStep ?: "Waiting for model execution slot",
                )
            }
        _uiState.update { state ->
            state.copy(
                modelHubState = state.modelHubState.copy(
                    scheduler = state.modelHubState.scheduler.copy(queuedTasks = queued),
                ),
            )
        }
    }

    private fun publishMemoryEntities(entities: List<com.soham.skydive.storage.MemoryItemEntity>) {
        _uiState.update { state ->
            state.copy(
                memoryItems = entities.map { e ->
                    MemoryItemUi(
                        id = e.id,
                        memoryKey = e.memoryKey,
                        title = e.title,
                        content = e.content,
                        tags = e.tags,
                        source = e.source,
                        pinned = e.pinned,
                        timestampLabel = formatTime(e.updatedAt),
                    )
                },
            )
        }
    }

    private fun publishMemoryRecords(
        records: List<MemoryItemRecord>,
        byKey: Map<String, com.soham.skydive.storage.MemoryItemEntity>,
    ) {
        _uiState.update { state ->
            state.copy(
                memoryItems = records.map { r ->
                    MemoryItemUi(
                        id = byKey[r.memoryKey]?.id ?: r.memoryKey.hashCode().toLong(),
                        memoryKey = r.memoryKey,
                        title = r.title,
                        content = r.content,
                        tags = r.tags,
                        source = r.source,
                        pinned = r.pinned,
                        timestampLabel = formatTime(r.updatedAt),
                    )
                },
            )
        }
    }

    private fun refreshInstalledModelsUi(entities: List<ModelEntity>, activeModelKey: String?) {
        val verInfo = modelVerificationMap.value
        val installedUi = entities.map { e ->
            val (method, shaPreview) = verInfo[e.modelKey] ?: (VerificationMethod.UNVERIFIED to null)
            InstalledModelUi(
                modelKey = e.modelKey,
                displayName = e.displayName,
                publisher = e.publisher,
                pinnedRevision = e.pinnedRevision,
                format = e.format.uppercase(Locale.ROOT),
                quantization = e.quantization,
                architecture = e.architecture,
                sizeBytes = e.totalSizeBytes,
                state = if (e.modelKey == activeModelKey) ModelState.ACTIVE else e.state,
                verificationMethod = method,
                sha256Preview = shaPreview,
                isActive = e.modelKey == activeModelKey,
                isMeasured = e.isCompatibilityMeasured,
                provenanceNote = e.provenanceNote,
            )
        }
        val activeEntity = entities.firstOrNull { it.modelKey == activeModelKey }
        val profile = container.deviceProfiler.snapshot()
        val activeBadge = activeEntity?.let {
            ActiveModelBadgeUi(
                modelKey = it.modelKey,
                displayName = it.displayName,
                quantization = it.quantization,
                ramClassLabel = profile.ramClass.name.replace("RAM_", ""),
                stateLabel = if (it.isCompatibilityMeasured) "ACTIVE • MEASURED" else "ACTIVE",
                isMeasured = it.isCompatibilityMeasured,
            )
        }
        _uiState.update { state ->
            state.copy(
                activeModel = activeBadge,
                modelHubState = state.modelHubState.copy(installedModels = installedUi),
            )
        }
    }

    private fun updateSettingsState(prefs: UserPreferences) {
        _uiState.update { state ->
            state.copy(
                settings = state.settings.copy(
                    orbEnabled = prefs.orbEnabled,
                    installMode = prefs.installMode,
                    wifiOnlyDefault = prefs.wifiOnlyDefault,
                    themeMode = prefs.themeMode,
                    privacyDisclosuresAccepted = prefs.privacyDisclosuresAccepted,
                ),
            )
        }
    }

    private suspend fun persistActionOutcome(
        actionId: String,
        outcome: ActionExecutionOutcome,
        nowMs: Long,
    ) {
        val (status, detail, errCode) = when (outcome) {
            is ActionExecutionOutcome.Executed -> Triple(ActionExecutionStatus.EXECUTED, outcome.detail, null)
            is ActionExecutionOutcome.ManualHandoff -> Triple(ActionExecutionStatus.MANUAL_HANDOFF, outcome.userInstruction, null)
            is ActionExecutionOutcome.ApprovalRequired -> Triple(ActionExecutionStatus.AWAITING_APPROVAL, outcome.summary, null)
            is ActionExecutionOutcome.PermissionMissing -> Triple(ActionExecutionStatus.PERMISSION_MISSING, outcome.reason, outcome.permission)
            is ActionExecutionOutcome.Rejected -> Triple(ActionExecutionStatus.REJECTED, outcome.reason, outcome.errorCode)
            is ActionExecutionOutcome.Unsupported -> Triple(ActionExecutionStatus.UNSUPPORTED, outcome.reason, null)
            is ActionExecutionOutcome.Failed -> Triple(ActionExecutionStatus.FAILED, outcome.reason, null)
        }
        container.database.actionDao().updateProposalStatus(actionId, status, if (status == ActionExecutionStatus.EXECUTED) nowMs else null)
        container.database.actionDao().insertResult(
            ActionResultEntity(
                actionId = actionId,
                outcome = status,
                detail = detail,
                errorCode = errCode,
                executedAt = nowMs,
            ),
        )
    }

    private fun evaluateDiscoveredModel(model: DiscoveredModel): CompatibilityAssessmentUi {
        val candidate = ModelCandidate(
            modelKey = model.modelKey,
            format = model.format,
            architecture = model.architecture,
            fileSizeBytes = model.totalSizeBytes,
            quantization = model.quantization,
        )
        return container.orchestrator.evaluateModel(candidate).toUi(
            modelName = model.displayName,
            requiredStorageBytes = model.totalSizeBytes + InstallRequest.DEFAULT_STORAGE_RESERVE_BYTES,
            availableStorageBytes = container.modelRootStorage.getFreeSpaceBytes(),
        )
    }

    private fun evaluateInstalledEntity(entity: ModelEntity): CompatibilityAssessmentUi {
        return container.orchestrator.evaluateModel(entity.toModelCandidate()).toUi(
            modelName = entity.displayName,
            requiredStorageBytes = entity.totalSizeBytes + InstallRequest.DEFAULT_STORAGE_RESERVE_BYTES,
            availableStorageBytes = container.modelRootStorage.getFreeSpaceBytes(),
        )
    }

    private fun pushRoute(route: ModelHubRoute) {
        val next = (routeStack.value.filterNot { it == route } + route).takeLast(12)
        routeStack.value = next
        _uiState.update { state ->
            state.copy(modelHubState = state.modelHubState.copy(currentRoute = route))
        }
    }

    private fun recordError(code: String, component: String, rawMessage: String) {
        val entry = DiagnosticsErrorUi(
            timestampLabel = formatTime(System.currentTimeMillis()),
            code = code,
            component = component,
            message = DiagnosticRedactor.redact(rawMessage),
        )
        recentErrors.update { (listOf(entry) + it).take(30) }
        _uiState.update { state ->
            state.copy(
                modelHubState = state.modelHubState.copy(
                    diagnostics = state.modelHubState.diagnostics.copy(
                        recentErrors = recentErrors.value,
                    ),
                ),
            )
        }
    }

    private fun showError(message: String) {
        _uiState.update { it.copy(errorMessage = DiagnosticRedactor.redact(message)) }
    }

    private fun showSnackbar(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    private fun formatTime(epochMs: Long): String = runCatching {
        timeFormat.format(Date(epochMs))
    }.getOrDefault("")

    private fun outcomeSummary(outcome: ActionExecutionOutcome): String = when (outcome) {
        is ActionExecutionOutcome.Executed -> outcome.detail
        is ActionExecutionOutcome.ManualHandoff -> "Manual handoff: ${outcome.userInstruction}"
        is ActionExecutionOutcome.ApprovalRequired -> "Approval required: ${outcome.summary}"
        is ActionExecutionOutcome.PermissionMissing -> "Permission missing: ${outcome.reason}"
        is ActionExecutionOutcome.Rejected -> "Rejected: ${outcome.reason}"
        is ActionExecutionOutcome.Unsupported -> "Unsupported: ${outcome.reason}"
        is ActionExecutionOutcome.Failed -> "Failed: ${outcome.reason}"
    }

    private fun sizeBandToBytes(band: String?): Long? = when (band) {
        "<1 GB" -> 1L * 1024L * 1024L * 1024L
        "1-3 GB" -> 3L * 1024L * 1024L * 1024L
        "3-6 GB" -> 6L * 1024L * 1024L * 1024L
        else -> null
    }

    private fun formatThermal(state: DeviceThermalState): String = when (state) {
        DeviceThermalState.NORMAL -> "Nominal"
        DeviceThermalState.LIGHT -> "Warm (Light)"
        DeviceThermalState.MODERATE -> "Throttling (Moderate)"
        DeviceThermalState.SEVERE -> "Severe thermal pressure"
        DeviceThermalState.CRITICAL -> "Critical thermal limit"
        DeviceThermalState.UNKNOWN -> "Unknown"
    }

    private fun ActionProposalEntity.toProposalOrNull(): ActionProposal? = runCatching {
        val target = json.decodeFromString<ActionTarget>(targetJson)
        val args = json.decodeFromString<Map<String, String>>(argumentsJson)
        ActionProposal(
            schemaVersion = schemaVersion,
            taskId = taskId.orEmpty(),
            actionId = actionId,
            kind = kind,
            target = target,
            arguments = args,
            expectedState = expectedState,
            risk = risk,
            approvalRequired = approvalRequired,
            humanSummary = humanSummary,
        )
    }.getOrNull()

    private fun ModelEntity.toModelCandidate(): ModelCandidate = ModelCandidate(
        modelKey = modelKey,
        format = format,
        architecture = architecture,
        fileSizeBytes = totalSizeBytes,
        quantization = quantization,
        isMetadataMeasured = isCompatibilityMeasured,
    )

    private fun DiscoveredModel.toCatalogUi(verdict: CompatibilityVerdict): CatalogModelUi {
        val installed = latestInstalledEntities.firstOrNull { it.modelKey == modelKey }
        return CatalogModelUi(
            modelKey = modelKey,
            publisher = publisher,
            displayName = displayName,
            pinnedRevision = pinnedRevision,
            summaryPlainText = description,
            architecture = architecture,
            parameterCount = parameterCount,
            format = format.uppercase(Locale.ROOT),
            quantization = quantization,
            capabilities = tags.take(6),
            licenseId = licenseId,
            sourceUrl = sourceUrl,
            adapterType = when (sourceType) {
                ModelSourceType.HUGGING_FACE -> AdapterType.HUGGING_FACE
                ModelSourceType.GENERIC_REGISTRY -> AdapterType.GENERIC_HTTP
                ModelSourceType.LOCAL_SAF -> AdapterType.LOCAL_SAF
            },
            totalSizeBytes = totalSizeBytes,
            requiredStorageBytes = totalSizeBytes + InstallRequest.DEFAULT_STORAGE_RESERVE_BYTES,
            estimatedRamBytes = (totalSizeBytes * 1.35).toLong(),
            provenanceNote = "${sourceType.name} • rev ${pinnedRevision.take(12)}",
            confidenceLabel = if (sizeConfidence == DataConfidence.VERIFIED) "Verified" else "Estimated",
            compatibilityVerdict = verdict,
            isInstalled = installed != null,
            installedState = installed?.state ?: ModelState.NOT_INSTALLED,
        )
    }

    private fun CompatibilityAssessment.toUi(
        modelName: String,
        requiredStorageBytes: Long,
        availableStorageBytes: Long,
    ): CompatibilityAssessmentUi {
        val verdict = when (status) {
            CompatibilityStatus.COMPATIBLE -> CompatibilityVerdict.COMPATIBLE
            CompatibilityStatus.CONDITIONAL -> CompatibilityVerdict.CONDITIONAL
            CompatibilityStatus.INCOMPATIBLE -> CompatibilityVerdict.INCOMPATIBLE
        }
        val b = memoryBreakdown
        val breakdownItems = listOf(
            CompatibilityBreakdownItem("Model Weights", formatBytesCompact(b.modelWeightsBytes), "File size / resident weights", verdict),
            CompatibilityBreakdownItem("KV Cache", formatBytesCompact(b.kvCacheBytes), "Context window allocation", verdict),
            CompatibilityBreakdownItem("Runtime + Scratch", formatBytesCompact(b.runtimeOverheadBytes + b.scratchBuffersBytes), "llama.cpp buffers", verdict),
            CompatibilityBreakdownItem("Headroom + UI", formatBytesCompact(b.appUiAndStateBytes + b.safetyHeadroomBytes), "OS & UI safety margin", verdict),
        )
        return CompatibilityAssessmentUi(
            modelKey = modelKey,
            modelName = modelName,
            verdict = verdict,
            reasons = reasons,
            recommendations = warnings,
            estimatedWeightsBytes = b.modelWeightsBytes,
            estimatedKvCacheBytes = b.kvCacheBytes,
            estimatedRuntimeOverheadBytes = b.runtimeOverheadBytes + b.scratchBuffersBytes,
            estimatedTotalRamBytes = b.peakWorkingSetBytes,
            availableRamBytes = liveBudget.usableForModelsBytes,
            requiredStorageBytes = requiredStorageBytes,
            availableStorageBytes = availableStorageBytes,
            breakdown = breakdownItems,
            isMeasured = false,
        )
    }

    private fun DeviceProfile.toDeviceSummaryUi(overlayGranted: Boolean): DeviceSummaryUi =
        DeviceSummaryUi(
            manufacturer = manufacturer.ifBlank { "Unknown" },
            modelName = model.ifBlank { "Android Device" },
            totalRamBytes = totalRamBytes,
            availableRamBytes = availableRamBytes,
            ramClassLabel = ramClass.name.replace("RAM_", ""),
            supportedAbis = supportedAbis,
            thermalStatusLabel = formatThermal(thermalState),
            availableStorageBytes = freeStorageBytes,
            flavorName = VariantConfig.flavorDisplayName,
            isNetworkAllowed = VariantConfig.IS_NETWORK_ALLOWED,
            overlayPermissionGranted = overlayGranted,
            androidVersionLabel = "Android API ${Build.VERSION.SDK_INT}",
        )

    private fun formatBytesCompact(bytes: Long): String {
        val mib = bytes / (1024.0 * 1024.0)
        return if (mib >= 1024.0) "%.2f GiB".format(mib / 1024.0) else "%.0f MiB".format(mib)
    }

    class Factory(
        private val container: SkydiveAppContainer,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(SkydiveViewModel::class.java))
            return SkydiveViewModel(container) as T
        }
    }
}
