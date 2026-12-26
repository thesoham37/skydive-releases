package com.soham.skydive.orchestration

import com.soham.skydive.compatibility.CompatibilityAssessment
import com.soham.skydive.compatibility.CompatibilityEvaluator
import com.soham.skydive.compatibility.CompatibilityStatus
import com.soham.skydive.compatibility.DeviceProfile
import com.soham.skydive.compatibility.DeviceProfiler
import com.soham.skydive.compatibility.MemoryBudgetEstimator
import com.soham.skydive.compatibility.ModelCandidate
import com.soham.skydive.runtime.InferenceRuntime
import com.soham.skydive.runtime.LoadedModelHandle
import com.soham.skydive.runtime.RuntimeAdapterRegistry
import com.soham.skydive.runtime.RuntimeLoadConfig
import com.soham.skydive.storage.AccelerationChoice
import com.soham.skydive.storage.ModelProfileEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ActiveModelState(
    val modelKey: String? = null,
    val runtimeId: String? = null,
    val config: RuntimeLoadConfig? = null,
    val loadedHandles: List<String> = emptyList(),
    val isLoading: Boolean = false,
    val lastError: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

sealed interface OrchestratorLoadResult {
    data class Loaded(
        val handle: LoadedModelHandle,
        val assessment: CompatibilityAssessment,
        val evictedModelKeys: List<String>,
    ) : OrchestratorLoadResult

    data class Queued(
        val queuePosition: Int,
        val reason: String,
    ) : OrchestratorLoadResult

    data class Failed(
        val errorCode: String,
        val message: String,
        val assessment: CompatibilityAssessment? = null,
    ) : OrchestratorLoadResult
}

/**
 * High-level Adaptive Model Orchestrator (AMO) API.
 *
 * Unifies:
 * - Runtime selection via [RuntimeAdapterRegistry]
 * - Device profiling & compatibility assessment via [DeviceProfiler] + [CompatibilityEvaluator]
 * - Profile generation respecting [ManualOverridePolicy] (user overrides are never silently reversed!)
 * - Resource-aware scheduling, model load/unload/switch, active state flow, and `onTrimMemory` hook
 * - Honest fallback/error reporting (never fakes inference when runtime or model is unavailable)
 */
class AdaptiveModelOrchestrator(
    val deviceProfiler: DeviceProfiler,
    val runtimeRegistry: RuntimeAdapterRegistry,
    val memoryEstimator: MemoryBudgetEstimator = MemoryBudgetEstimator(),
    val compatibilityEvaluator: CompatibilityEvaluator = CompatibilityEvaluator(memoryEstimator),
    val scheduler: ResourceAwareScheduler = ResourceAwareScheduler(
        memoryEstimator = memoryEstimator,
        deviceProfileProvider = { deviceProfiler.snapshot() },
    ),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AutoCloseable {

    private val loadMutex = Mutex()
    private val loadedHandles = ConcurrentHashMap<String, LoadedModelHandle>()
    private val handleRuntimes = ConcurrentHashMap<String, InferenceRuntime>()

    @Volatile
    private var primaryModelKey: String? = null

    private val _activeModelState = MutableStateFlow(ActiveModelState(updatedAtMs = clockMs()))
    val activeModelState: StateFlow<ActiveModelState> = _activeModelState.asStateFlow()

    val resourceBudget: StateFlow<ResourceBudgetSnapshot>
        get() = scheduler.snapshot

    val schedulerEvents: SharedFlow<SchedulerEvent>
        get() = scheduler.events

    fun activeHandle(): LoadedModelHandle? {
        val primary = primaryModelKey
        if (primary != null) {
            val h = loadedHandles[primary]
            if (h != null && !h.isClosed) return h
        }
        return loadedHandles.values.firstOrNull { !it.isClosed }
    }

    fun getHandle(modelKey: String): LoadedModelHandle? =
        loadedHandles[modelKey]?.takeIf { !it.isClosed }

    fun getLoadedModelKeys(): List<String> =
        loadedHandles.entries.filter { !it.value.isClosed }.map { it.key }

    fun evaluateModel(candidate: ModelCandidate): CompatibilityAssessment {
        val profile = deviceProfiler.snapshot()
        val reserved = scheduler.snapshot.value.reservedBytes
        val budget = memoryEstimator.calculateLiveBudget(profile, currentlyReservedBytes = reserved)
        return compatibilityEvaluator.evaluate(candidate, profile, budget, runtimeRegistry)
    }

    /**
     * Generates a recommended [ModelProfileEntity] while preserving any existing user override.
     */
    fun resolveModelProfile(
        candidate: ModelCandidate,
        existingProfile: ModelProfileEntity?,
    ): ModelProfileEntity {
        val assessment = evaluateModel(candidate)
        val recCfg = assessment.recommendedConfig
        val recommended = ModelProfileEntity(
            modelKey = candidate.modelKey,
            contextLimitTokens = recCfg.nCtx,
            outputLimitTokens = recCfg.maxOutputTokens,
            threadCount = recCfg.nThreads,
            memoryBudgetBytes = assessment.memoryBreakdown.peakWorkingSetBytes,
            accelerationChoice = AccelerationChoice.CPU,
            isUserOverridden = false,
            recommendationReason = assessment.reasons.joinToString("; "),
            revision = (existingProfile?.revision ?: 0L) + 1L,
            updatedAt = clockMs(),
        )
        return ManualOverridePolicy.resolveProfile(existingProfile, recommended)
    }

    suspend fun loadAndActivate(
        candidate: ModelCandidate,
        modelPath: String,
        existingProfile: ModelProfileEntity? = null,
        priority: TaskPriority = TaskPriority.INTERACTIVE,
        weightClass: ModelWeightClass = ModelWeightClass.HEAVYWEIGHT,
    ): OrchestratorLoadResult = loadMutex.withLock {
        val existingHandle = loadedHandles[candidate.modelKey]
        if (existingHandle != null && !existingHandle.isClosed) {
            primaryModelKey = candidate.modelKey
            scheduler.markModelActive(candidate.modelKey)
            publishActiveState(lastError = null)
            return@withLock OrchestratorLoadResult.Loaded(
                handle = existingHandle,
                assessment = evaluateModel(candidate),
                evictedModelKeys = emptyList(),
            )
        }

        val file = File(modelPath)
        if (!file.exists() || !file.isFile) {
            val msg = "Model file missing or unreadable for '${candidate.modelKey}'."
            publishActiveState(lastError = msg)
            return@withLock OrchestratorLoadResult.Failed(
                errorCode = "MODEL_FILE_MISSING",
                message = msg,
            )
        }

        val profileSnapshot = deviceProfiler.snapshot()
        val liveBudget = memoryEstimator.calculateLiveBudget(
            profileSnapshot,
            currentlyReservedBytes = scheduler.snapshot.value.reservedBytes,
        )
        val assessment = compatibilityEvaluator.evaluate(candidate, profileSnapshot, liveBudget, runtimeRegistry)

        if (assessment.status == CompatibilityStatus.INCOMPATIBLE) {
            val msg = assessment.reasons.joinToString(" | ")
            publishActiveState(lastError = msg)
            return@withLock OrchestratorLoadResult.Failed(
                errorCode = "INCOMPATIBLE_MODEL",
                message = msg,
                assessment = assessment,
            )
        }

        val runtime = assessment.runtimeId?.let { runtimeRegistry.getRuntime(it) }
            ?: runtimeRegistry.findCompatibleRuntime(
                format = candidate.format,
                architecture = candidate.architecture.ifBlank { null },
                deviceAbis = profileSnapshot.supportedAbis,
                requiredCapability = candidate.requiredCapability,
            )

        if (runtime == null || !runtime.checkAvailability().isAvailable) {
            val reason = runtime?.checkAvailability()?.detail
                ?: "No available runtime adapter supports format '${candidate.format}'."
            publishActiveState(lastError = reason)
            return@withLock OrchestratorLoadResult.Failed(
                errorCode = "RUNTIME_UNAVAILABLE",
                message = reason,
                assessment = assessment,
            )
        }

        // Honor existing user manual override when building the effective RuntimeLoadConfig.
        val effectiveConfig = if (existingProfile != null && existingProfile.isUserOverridden) {
            assessment.recommendedConfig.copy(
                nCtx = existingProfile.contextLimitTokens.coerceAtLeast(128),
                maxOutputTokens = existingProfile.outputLimitTokens.coerceAtLeast(64),
                nThreads = existingProfile.threadCount.coerceAtLeast(1),
            )
        } else {
            assessment.recommendedConfig
        }

        val request = LoadRequest(
            requestId = UUID.randomUUID().toString(),
            modelKey = candidate.modelKey,
            weightClass = weightClass,
            priority = priority,
            estimatedWorkingSetBytes = assessment.memoryBreakdown.peakWorkingSetBytes,
            requestedThreads = effectiveConfig.nThreads,
            requestedContextTokens = effectiveConfig.nCtx,
            requestedAtMs = clockMs(),
        )

        val decision = scheduler.requestSession(request, runtimeId = runtime.descriptor.runtimeId)
        return@withLock when (decision) {
            is ScheduleDecision.Rejected -> {
                publishActiveState(lastError = decision.reason)
                OrchestratorLoadResult.Failed(
                    errorCode = decision.errorCode,
                    message = decision.reason,
                    assessment = assessment,
                )
            }

            is ScheduleDecision.Queued -> {
                OrchestratorLoadResult.Queued(
                    queuePosition = decision.queuePosition,
                    reason = decision.reason,
                )
            }

            is ScheduleDecision.Granted -> {
                decision.evictedModelKeys.forEach { evictedKey ->
                    closeHandleInternal(evictedKey)
                }
                _activeModelState.value = _activeModelState.value.copy(
                    isLoading = true,
                    lastError = null,
                    updatedAtMs = clockMs(),
                )
                val loadResult = runtime.loadModel(candidate.modelKey, file.absolutePath, effectiveConfig)
                loadResult.fold(
                    onSuccess = { handle ->
                        loadedHandles[candidate.modelKey] = handle
                        handleRuntimes[candidate.modelKey] = runtime
                        primaryModelKey = candidate.modelKey
                        scheduler.markSessionLoaded(
                            sessionId = decision.sessionId,
                            measuredPeakBytes = handle.estimatedMemoryBytes,
                            active = true,
                        )
                        publishActiveState(lastError = null)
                        OrchestratorLoadResult.Loaded(
                            handle = handle,
                            assessment = assessment,
                            evictedModelKeys = decision.evictedModelKeys,
                        )
                    },
                    onFailure = { err ->
                        scheduler.releaseSessionById(decision.sessionId, reason = "load_failed")
                        val msg = err.message ?: "Failed loading model '${candidate.modelKey}'."
                        publishActiveState(lastError = msg)
                        OrchestratorLoadResult.Failed(
                            errorCode = "MODEL_LOAD_FAILED",
                            message = msg,
                            assessment = assessment,
                        )
                    },
                )
            }
        }
    }

    suspend fun unloadModel(modelKey: String, reason: String = "user_unload"): Boolean =
        loadMutex.withLock {
            val closed = closeHandleInternal(modelKey)
            scheduler.releaseSession(modelKey, reason)
            if (primaryModelKey == modelKey) {
                primaryModelKey = loadedHandles.entries.firstOrNull { !it.value.isClosed }?.key
            }
            publishActiveState(lastError = null)
            closed
        }

    fun markSessionActive(modelKey: String) {
        scheduler.markModelActive(modelKey)
    }

    fun markSessionIdle(modelKey: String) {
        scheduler.markModelIdle(modelKey)
    }

    fun onTrimMemory(level: Int) {
        scheduler.onTrimMemory(level)
        reconcileUnloadedHandles()
    }

    fun onMemoryPressure(level: MemoryPressureLevel, reason: String = "memory_pressure") {
        scheduler.onMemoryPressure(level, reason)
        reconcileUnloadedHandles()
    }

    private fun reconcileUnloadedHandles() {
        val scheduledKeys = scheduler.getActiveSessions().map { it.modelKey }.toSet()
        val staleKeys = loadedHandles.keys.filter { it !in scheduledKeys }
        staleKeys.forEach { closeHandleInternal(it) }
        val primary = primaryModelKey
        if (primary != null && !loadedHandles.containsKey(primary)) {
            primaryModelKey = loadedHandles.entries.firstOrNull { !it.value.isClosed }?.key
        }
        publishActiveState(lastError = _activeModelState.value.lastError)
    }

    private fun closeHandleInternal(modelKey: String): Boolean {
        val handle = loadedHandles.remove(modelKey)
        handleRuntimes.remove(modelKey)
        if (handle != null) {
            runCatching { handle.close() }
            return true
        }
        return false
    }

    private fun publishActiveState(lastError: String?) {
        val active = activeHandle()
        _activeModelState.value = ActiveModelState(
            modelKey = active?.modelKey,
            runtimeId = active?.runtimeId,
            config = active?.config,
            loadedHandles = getLoadedModelKeys(),
            isLoading = false,
            lastError = lastError,
            updatedAtMs = clockMs(),
        )
    }

    override fun close() {
        loadedHandles.keys.toList().forEach { closeHandleInternal(it) }
        primaryModelKey = null
        publishActiveState(lastError = null)
    }
}
