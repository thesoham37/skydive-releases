package com.soham.skydive.app

import android.content.Context
import com.soham.skydive.actions.ActionBroker
import com.soham.skydive.actions.ActionPlatformAdapter
import com.soham.skydive.actions.AndroidActionPlatformAdapter
import com.soham.skydive.benchmark.BenchmarkConfig
import com.soham.skydive.benchmark.BenchmarkHarness
import com.soham.skydive.benchmark.DiagnosticsExporter
import com.soham.skydive.benchmark.LatencyTracker
import com.soham.skydive.compatibility.DeviceProfiler
import com.soham.skydive.discovery.FlavorDiscoveryFactory
import com.soham.skydive.discovery.FlavorDiscoveryProvider
import com.soham.skydive.discovery.LocalSafRepositoryAdapter
import com.soham.skydive.discovery.ModelDiscoveryService
import com.soham.skydive.installation.ModelDownloader
import com.soham.skydive.installation.ModelInstallWorkerDependencies
import com.soham.skydive.installation.ModelInstaller
import com.soham.skydive.installation.ModelTestLoadHook
import com.soham.skydive.installation.RoomModelPersistenceStore
import com.soham.skydive.installation.RuntimeCandidate
import com.soham.skydive.installation.TestLoadResult
import com.soham.skydive.memory.ContextAssembler
import com.soham.skydive.memory.MemoryRepository
import com.soham.skydive.memory.RoomMemoryRepository
import com.soham.skydive.orchestration.AdaptiveModelOrchestrator
import com.soham.skydive.overlay.OrbStateBridge
import com.soham.skydive.runtime.LlamaCppInferenceGateway
import com.soham.skydive.runtime.LlamaCppRuntime
import com.soham.skydive.runtime.PlannedRuntimeAdapters
import com.soham.skydive.runtime.RuntimeAdapterRegistry
import com.soham.skydive.runtime.RuntimeLoadConfig
import com.soham.skydive.session.DefaultSessionEngine
import com.soham.skydive.session.SessionEvent
import com.soham.skydive.storage.DataStoreUserPreferencesRepository
import com.soham.skydive.storage.ModelRootStorage
import com.soham.skydive.storage.SkydiveDatabase
import com.soham.skydive.storage.UserPreferencesRepository
import com.soham.skydive.task.RoomTaskRepository
import com.soham.skydive.task.TaskManager
import com.soham.skydive.task.TaskRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Application-scoped manual dependency graph for SKYDIVE MOBILE.
 *
 * All heavyweight components (Room DB, native llama.cpp runtime, orchestrator, installer)
 * are initialized lazily so [SkydiveApplication.onCreate] stays fast and never blocks the main
 * thread with native `.so` loading or disk I/O.
 */
class SkydiveAppContainer(context: Context) : AutoCloseable {

    val appContext: Context = context.applicationContext

    private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val orbBridgeStarted = AtomicBoolean(false)

    @Volatile
    private var orchestratorCreated = false

    @Volatile
    private var sessionEngineCreated = false

    @Volatile
    private var runtimeCreated = false

    // Storage & Preferences
    val database: SkydiveDatabase by lazy {
        SkydiveDatabase.getInstance(appContext)
    }

    val modelRootStorage: ModelRootStorage by lazy {
        ModelRootStorage(appContext)
    }

    val preferencesRepository: UserPreferencesRepository by lazy {
        DataStoreUserPreferencesRepository(appContext)
    }

    // Core workspace services
    val memoryRepository: MemoryRepository by lazy {
        RoomMemoryRepository(
            conversationDao = database.conversationDao(),
            memoryDao = database.memoryDao(),
        )
    }

    val taskRepository: TaskRepository by lazy {
        RoomTaskRepository(database.taskDao())
    }

    val taskManager: TaskManager by lazy {
        TaskManager(taskRepository)
    }

    val contextAssembler: ContextAssembler by lazy {
        ContextAssembler()
    }

    // Safe Android intent-based action broker (zero shell exec, zero AccessibilityService)
    val actionPlatformAdapter: ActionPlatformAdapter by lazy {
        AndroidActionPlatformAdapter(appContext)
    }

    val actionBroker: ActionBroker by lazy {
        ActionBroker(actionPlatformAdapter)
    }

    // Hardware profiling, runtime registry, AMO orchestrator, and session engine
    val deviceProfiler: DeviceProfiler by lazy {
        DeviceProfiler(
            context = appContext,
            storageDirProvider = { modelRootStorage.rootDir },
        )
    }

    val llamaCppRuntime: LlamaCppRuntime by lazy {
        runtimeCreated = true
        LlamaCppRuntime()
    }

    val runtimeRegistry: RuntimeAdapterRegistry by lazy {
        RuntimeAdapterRegistry(
            adapters = listOf(llamaCppRuntime),
            plannedDescriptors = PlannedRuntimeAdapters.ALL,
        )
    }

    val orchestrator: AdaptiveModelOrchestrator by lazy {
        orchestratorCreated = true
        AdaptiveModelOrchestrator(
            deviceProfiler = deviceProfiler,
            runtimeRegistry = runtimeRegistry,
        )
    }

    @Volatile
    private var pocketPalCreated = false

    @Volatile
    private var screenPerceptionCreated = false

    @Volatile
    private var ttsCreated = false

    // PocketPal AI PRIMARY model-management & inference engine
    val pocketPalManager: com.soham.skydive.pocketpal.PocketPalIntegrationManager by lazy {
        pocketPalCreated = true
        com.soham.skydive.pocketpal.PocketPalIntegrationManager(
            context = appContext,
            secureTokenStore = secureTokenStore,
            scope = containerScope,
        )
    }

    // Native llama.cpp BACKUP provider
    val nativeProvider: com.soham.skydive.provider.NativeInferenceProvider by lazy {
        com.soham.skydive.provider.NativeInferenceProvider(
            runtime = llamaCppRuntime,
            orchestrator = orchestrator,
        )
    }

    // Unified controlled-failover router (PocketPal PRIMARY -> Native BACKUP)
    val providerRouter: com.soham.skydive.provider.ProviderRouter by lazy {
        com.soham.skydive.provider.ProviderRouter(
            primaryProvider = pocketPalManager.provider,
            backupProvider = nativeProvider,
            extraProviders = listOf(
                com.soham.skydive.provider.FutureCompatibleProvider(
                    displayName = "Local Vision Adapter (Planned)",
                    reason = "No bundled vision-language adapter active yet",
                ),
            ),
        )
    }

    val multimodalGateway: com.soham.skydive.multimodal.SkydiveMultimodalGateway by lazy {
        com.soham.skydive.multimodal.SkydiveMultimodalGateway(
            context = appContext,
            providerRouter = providerRouter,
        )
    }

    val screenPerceptionEngine: com.soham.skydive.perception.ScreenPerceptionEngine by lazy {
        screenPerceptionCreated = true
        com.soham.skydive.perception.ScreenPerceptionEngine(appContext)
    }

    val ttsController: com.soham.skydive.voice.AndroidOfflineTtsController by lazy {
        ttsCreated = true
        com.soham.skydive.voice.AndroidOfflineTtsController(appContext)
    }

    val saieOrchestrator: com.soham.skydive.saie.SaieOrchestrator by lazy {
        com.soham.skydive.saie.SaieOrchestrator(
            providerRouter = providerRouter,
            multimodalGateway = multimodalGateway,
        )
    }

    // Router-backed InferenceGateway (PocketPal PRIMARY, Native llama.cpp BACKUP)
    val inferenceGateway: com.soham.skydive.session.InferenceGateway by lazy {
        com.soham.skydive.saie.RouterBackedInferenceGateway(providerRouter)
    }

    // Direct native gateway retained for local-only operations/benchmarking
    val nativeInferenceGateway: LlamaCppInferenceGateway by lazy {
        LlamaCppInferenceGateway(
            runtime = llamaCppRuntime,
            orchestrator = orchestrator,
        )
    }

    val sessionEngine: DefaultSessionEngine by lazy {
        sessionEngineCreated = true
        DefaultSessionEngine(
            inferenceGateway = inferenceGateway,
        ).also { engine ->
            attachOrbBridge(engine)
        }
    }

    // Benchmarking & diagnostics
    val latencyTracker: LatencyTracker by lazy {
        LatencyTracker()
    }

    val benchmarkHarness: BenchmarkHarness by lazy {
        BenchmarkHarness(
            runtime = llamaCppRuntime,
            deviceProfiler = deviceProfiler,
            benchmarkDao = database.benchmarkDao(),
            latencyTracker = latencyTracker,
        )
    }

    val diagnosticsExporter: DiagnosticsExporter by lazy {
        DiagnosticsExporter()
    }

    // Encrypted token store (Keystore AES-256-GCM; optional for gated/private HF repos & PocketPal API key)
    val secureTokenStore: com.soham.skydive.security.SecureTokenStore by lazy {
        com.soham.skydive.security.SecureTokenStore(appContext)
    }

    // V2 Hybrid Autonomous Planner & Executor (reuses existing TaskManager, MemoryRepository, ActionBroker, SAIE router)
    val naturalLanguagePlanner: com.soham.skydive.autonomy.NaturalLanguagePlanner by lazy {
        com.soham.skydive.autonomy.NaturalLanguagePlanner(
            inferenceGateway = inferenceGateway,
        )
    }

    val autonomousExecutor: com.soham.skydive.autonomy.AutonomousExecutor by lazy {
        com.soham.skydive.autonomy.AutonomousExecutor(
            planner = naturalLanguagePlanner,
            actionBroker = actionBroker,
            taskManager = taskManager,
            memoryRepository = memoryRepository,
            scope = containerScope,
            onStateTransition = { state, detail ->
                OrbStateBridge.updateState(state.toOrbState(), detail)
            },
        )
    }

    // Provider-independent structured Agent Protocol v1 orchestrator (PocketPal primary / Native backup)
    val agentOrchestrator: com.soham.skydive.agent.AgentOrchestrator by lazy {
        com.soham.skydive.agent.AgentOrchestrator(
            inferenceGateway = inferenceGateway,
            actionBroker = actionBroker,
            taskManager = taskManager,
            memoryRepository = memoryRepository,
        )
    }

    // Flavor-isolated discovery & 12-step installer
    val flavorDiscoveryProvider: FlavorDiscoveryProvider by lazy {
        FlavorDiscoveryFactory.provider()
    }

    val localSafAdapter: LocalSafRepositoryAdapter by lazy {
        flavorDiscoveryProvider.createLocalSafAdapter(appContext)
    }

    val modelDiscoveryService: ModelDiscoveryService by lazy {
        ModelDiscoveryService(
            adapters = flavorDiscoveryProvider.createAdapters(
                context = appContext,
                huggingFaceAuthTokenProvider = { secureTokenStore.getToken("hugging-face-hub") },
            ),
        )
    }

    val modelDownloader: ModelDownloader by lazy {
        flavorDiscoveryProvider.createDownloader(appContext)
    }

    val modelTestLoadHook: ModelTestLoadHook by lazy {
        ModelTestLoadHook { model, files, profile, modelDir ->
            val availability = llamaCppRuntime.checkAvailability()
            if (!availability.isAvailable) {
                return@ModelTestLoadHook TestLoadResult(
                    passed = false,
                    failureReason = "Native llama.cpp runtime unavailable: ${availability.detail}",
                    isMeasured = false,
                )
            }

            val primaryFileSpec = files.firstOrNull {
                it.relativePath.lowercase().endsWith(".gguf")
            } ?: files.firstOrNull()
                ?: return@ModelTestLoadHook TestLoadResult(
                    passed = false,
                    failureReason = "No installed model file found for test load.",
                    isMeasured = false,
                )

            val candidateFile = runCatching {
                modelRootStorage.resolveSafeRelativePath(
                    relativePath = primaryFileSpec.relativePath,
                    requireAllowedModelExtension = true,
                )
            }.getOrElse {
                File(modelDir, File(primaryFileSpec.relativePath).name)
            }

            if (!candidateFile.exists() || !candidateFile.isFile) {
                return@ModelTestLoadHook TestLoadResult(
                    passed = false,
                    failureReason = "Installed model file is missing or unreadable.",
                    isMeasured = false,
                )
            }

            val safeConfig = RuntimeLoadConfig(
                nCtx = profile.contextLimitTokens.coerceIn(128, 4096),
                nThreads = profile.threadCount.coerceAtLeast(1),
                nBatch = 128,
                useMmap = true,
                useMlock = false,
                nGpuLayers = 0,
                maxOutputTokens = profile.outputLimitTokens.coerceIn(16, 256),
            )

            val loadResult = llamaCppRuntime.loadModel(
                modelKey = model.modelKey,
                modelPath = candidateFile.absolutePath,
                config = safeConfig,
            )

            loadResult.fold(
                onFailure = { err ->
                    TestLoadResult(
                        passed = false,
                        failureReason = err.message ?: "Failed to load model during verification.",
                        isMeasured = false,
                    )
                },
                onSuccess = { handle ->
                    try {
                        val bench = benchmarkHarness.runBoundedBenchmark(
                            handle = handle,
                            config = BenchmarkConfig(
                                prompt = "Reply with OK.",
                                maxTokens = 8,
                                temperature = 0.0f,
                                timeoutMs = 45_000L,
                            ),
                        )
                        val entity = bench.entity
                        TestLoadResult(
                            passed = entity.passed,
                            outputPreview = if (entity.passed) {
                                "${bench.generatedTokenCount} token(s) generated"
                            } else {
                                null
                            },
                            ttftMs = entity.ttftMs,
                            tokensPerSec = entity.tokensPerSec,
                            peakMemoryBytes = entity.peakMemoryBytes,
                            loadTimeMs = entity.coldLoadMs,
                            failureReason = bench.errorDetail,
                            isMeasured = entity.isMeasured,
                        )
                    } finally {
                        llamaCppRuntime.unloadModel(handle)
                    }
                },
            )
        }
    }

    val modelInstaller: ModelInstaller by lazy {
        ModelInstaller(
            modelRootStorage = modelRootStorage,
            persistence = RoomModelPersistenceStore(database),
            downloader = modelDownloader,
            testLoadHook = modelTestLoadHook,
        )
    }

    fun availableRuntimeCandidates(): List<RuntimeCandidate> {
        return runtimeRegistry.allDescriptors().map { descriptor ->
            RuntimeCandidate(
                runtimeId = descriptor.runtimeId,
                displayName = descriptor.displayName,
                supportedFormats = descriptor.supportedFormats,
                supportedArchitectures = descriptor.supportedArchitectures,
                supportedAbis = descriptor.supportedAbis,
                isBundledAndAvailable = descriptor.isAvailable,
                version = descriptor.version,
                pinnedCommit = descriptor.pinnedCommit,
            )
        }
    }

    /**
     * Registers lazy providers with WorkManager installer workers without forcing DB or native
     * library initialization during [SkydiveApplication.onCreate].
     */
    fun bindWorkerDependencies() {
        ModelInstallWorkerDependencies.testLoadHookProvider = { _ -> modelTestLoadHook }
        ModelInstallWorkerDependencies.availableRuntimesProvider = { _ -> availableRuntimeCandidates() }
    }

    fun onTrimMemory(level: Int) {
        if (orchestratorCreated) {
            orchestrator.onTrimMemory(level)
        }
    }

    private fun attachOrbBridge(engine: DefaultSessionEngine) {
        if (!orbBridgeStarted.compareAndSet(false, true)) return
        containerScope.launch {
            engine.orbState.collectLatest { orbState ->
                OrbStateBridge.updateState(orbState, OrbStateBridge.statusText.value)
            }
        }
        containerScope.launch {
            engine.events.collect { event ->
                val detail = when (event) {
                    is SessionEvent.ModelLoadingProgress -> event.stage
                    is SessionEvent.WaitingForResource -> event.reason
                    is SessionEvent.ProposalReady -> "Approval needed: ${event.proposal.humanSummary}"
                    is SessionEvent.ErrorOccurred -> event.error.message
                    is SessionEvent.Cancelled -> "Stopped"
                    is SessionEvent.Completed -> "Response ready"
                    is SessionEvent.TokenStreamed -> "Generating locally"
                    is SessionEvent.StateChanged,
                    is SessionEvent.ActionCompleted,
                    is SessionEvent.StatsRecorded,
                    -> null
                }
                if (detail != null) {
                    OrbStateBridge.updateState(engine.orbState.value, detail)
                }
            }
        }
    }

    override fun close() {
        if (sessionEngineCreated) {
            runCatching { sessionEngine.close() }
        }
        if (pocketPalCreated) {
            runCatching { pocketPalManager.close() }
        }
        if (screenPerceptionCreated) {
            runCatching { screenPerceptionEngine.stopImmediate() }
        }
        if (ttsCreated) {
            runCatching { ttsController.release() }
        }
        if (orchestratorCreated) {
            runCatching { orchestrator.close() }
        }
        if (runtimeCreated) {
            runCatching { llamaCppRuntime.close() }
        }
        containerScope.cancel()
    }
}
