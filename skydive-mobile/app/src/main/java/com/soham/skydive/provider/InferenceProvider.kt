package com.soham.skydive.provider

import com.soham.skydive.orchestration.AdaptiveModelOrchestrator
import com.soham.skydive.runtime.LlamaCppRuntime
import com.soham.skydive.runtime.RuntimeGenerationParams
import com.soham.skydive.session.InferenceChunk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import java.util.UUID

enum class ProviderId(val displayName: String) {
    POCKETPAL("PocketPal AI"),
    NATIVE_LLAMA("SKYDIVE Native (llama.cpp)"),
    FUTURE_EXTENSIBLE("Future Provider"),
}

enum class CapabilityConfidence(val label: String) {
    VERIFIED("Verified"),
    INFERRED("Inferred"),
    UNAVAILABLE("Unavailable"),
    UNSUPPORTED("Unsupported"),
}

data class CapabilityState(
    val supported: Boolean,
    val confidence: CapabilityConfidence,
    val detail: String = "",
)

data class ProviderCapabilities(
    val modelId: String?,
    val textGeneration: CapabilityState,
    val imageUnderstanding: CapabilityState,
    val visionLanguage: CapabilityState,
    val audioInput: CapabilityState,
    val audioOutput: CapabilityState,
    val streaming: CapabilityState,
    val structuredOutput: CapabilityState,
    val toolCallCompatible: CapabilityState,
    val thinkingControl: CapabilityState,
    val contextLengthTokens: Int? = null,
    val contextLengthConfidence: CapabilityConfidence = CapabilityConfidence.UNAVAILABLE,
    val maxOutputTokens: Int = 1024,
    val isModelNameVisionHint: Boolean = false,
) {
    fun supports(modality: RequiredModality): Boolean = when (modality) {
        RequiredModality.TEXT -> textGeneration.supported
        RequiredModality.IMAGE_VISION -> imageUnderstanding.supported || visionLanguage.supported
        RequiredModality.AUDIO_INPUT -> audioInput.supported
        RequiredModality.AUDIO_OUTPUT -> audioOutput.supported
        RequiredModality.TOOL_CALLING -> toolCallCompatible.supported
    }
}

enum class RequiredModality(val label: String) {
    TEXT("Text generation"),
    IMAGE_VISION("Image / vision understanding"),
    AUDIO_INPUT("Audio input"),
    AUDIO_OUTPUT("Audio output"),
    TOOL_CALLING("Native tool calling"),
}

enum class ProviderHealthStatus(val label: String) {
    READY("Ready"),
    CONNECTED_NO_MODEL("Connected • No model loaded"),
    DISCONNECTED("Disconnected"),
    AUTH_REQUIRED("API key required"),
    OFFLINE_FLAVOR("Offline build"),
    UNAVAILABLE("Unavailable"),
    ERROR("Error"),
}

data class ProviderHealth(
    val status: ProviderHealthStatus,
    val modelId: String? = null,
    val latencyMs: Long? = null,
    val detail: String = "",
) {
    val isReady: Boolean get() = status == ProviderHealthStatus.READY
}

data class ProviderChatMessage(
    val role: String, // "system" | "user" | "assistant"
    val content: String,
)

data class ProviderInferenceRequest(
    val requestId: String = UUID.randomUUID().toString(),
    val messages: List<ProviderChatMessage>,
    val maxTokens: Int = 512,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f,
    val stopSequences: List<String> = emptyList(),
    val enableThinking: Boolean = false,
    val jsonResponseFormat: Boolean = false,
    val requiredModality: RequiredModality = RequiredModality.TEXT,
)

sealed interface ProviderStreamEvent {
    data class Token(val text: String, val index: Int) : ProviderStreamEvent
    data class Reasoning(val text: String) : ProviderStreamEvent
    data class Stats(
        val promptTokens: Int,
        val completionTokens: Int,
        val ttftMs: Long?,
        val totalMs: Long,
        val tokensPerSec: Double?,
    ) : ProviderStreamEvent
    data class Done(val providerId: ProviderId, val modelId: String?, val finishReason: String?) : ProviderStreamEvent
    data class Failed(
        val providerId: ProviderId,
        val code: String,
        val message: String,
        val hint: String? = null,
    ) : ProviderStreamEvent
}

/**
 * Common unified inference provider abstraction across:
 * - PRIMARY: `PocketPalInferenceProvider`
 * - BACKUP: [NativeInferenceProvider] (`llama.cpp` + `GGUF`)
 * - EXTENSIBLE: [FutureCompatibleProvider]
 */
interface InferenceProvider {
    val providerId: ProviderId
    val displayName: String
    val isPrimary: Boolean
    val health: StateFlow<ProviderHealth>
    val capabilities: StateFlow<ProviderCapabilities>

    suspend fun refreshHealth(): ProviderHealth
    fun stream(request: ProviderInferenceRequest): Flow<ProviderStreamEvent>
    fun cancel(requestId: String)
}

/**
 * BACKUP provider backed by SKYDIVE's bundled native `llama.cpp v1.2.0` + `GGUF` runtime.
 */
class NativeInferenceProvider(
    private val runtime: LlamaCppRuntime,
    private val orchestrator: AdaptiveModelOrchestrator,
) : InferenceProvider {
    override val providerId: ProviderId = ProviderId.NATIVE_LLAMA
    override val displayName: String = ProviderId.NATIVE_LLAMA.displayName
    override val isPrimary: Boolean = false

    private val _health = MutableStateFlow(computeHealth())
    override val health: StateFlow<ProviderHealth> = _health.asStateFlow()

    private val _capabilities = MutableStateFlow(computeCapabilities())
    override val capabilities: StateFlow<ProviderCapabilities> = _capabilities.asStateFlow()

    override suspend fun refreshHealth(): ProviderHealth {
        val h = computeHealth()
        _health.value = h
        _capabilities.value = computeCapabilities()
        return h
    }

    private fun computeHealth(): ProviderHealth {
        val avail = runtime.checkAvailability()
        if (!avail.isAvailable) {
            return ProviderHealth(ProviderHealthStatus.UNAVAILABLE, detail = avail.detail)
        }
        val active = orchestrator.activeModelState.value
        val modelKey = active.modelKey
        val handle = modelKey?.let { orchestrator.getHandle(it) }
        return if (modelKey != null && handle != null) {
            ProviderHealth(
                status = ProviderHealthStatus.READY,
                modelId = modelKey,
                detail = "Native llama.cpp model loaded on device",
            )
        } else {
            ProviderHealth(
                status = ProviderHealthStatus.CONNECTED_NO_MODEL,
                detail = "Native llama.cpp available, but no GGUF model is loaded",
            )
        }
    }

    private fun computeCapabilities(): ProviderCapabilities {
        val modelKey = orchestrator.activeModelState.value.modelKey
        val loaded = modelKey != null && orchestrator.getHandle(modelKey) != null
        return ProviderCapabilities(
            modelId = modelKey,
            textGeneration = CapabilityState(
                supported = loaded,
                confidence = if (loaded) CapabilityConfidence.VERIFIED else CapabilityConfidence.UNAVAILABLE,
                detail = if (loaded) "Local llama.cpp GGUF inference" else "No GGUF model loaded",
            ),
            imageUnderstanding = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "CPU text-only llama.cpp baseline"),
            visionLanguage = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "No mmproj vision adapter bundled"),
            audioInput = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "Use SKYDIVE on-device SpeechRecognizer"),
            audioOutput = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "Use SKYDIVE Android TTS"),
            streaming = CapabilityState(loaded, if (loaded) CapabilityConfidence.VERIFIED else CapabilityConfidence.UNAVAILABLE),
            structuredOutput = CapabilityState(loaded, CapabilityConfidence.INFERRED, "Prompt-guided JSON + fail-closed parser"),
            toolCallCompatible = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "Uses declarative ActionProposal JSON"),
            thinkingControl = CapabilityState(false, CapabilityConfidence.UNAVAILABLE),
            contextLengthTokens = null,
            contextLengthConfidence = CapabilityConfidence.UNAVAILABLE,
            maxOutputTokens = 2048,
        )
    }

    override fun stream(request: ProviderInferenceRequest): Flow<ProviderStreamEvent> = flow {
        val h = refreshHealth()
        if (!h.isReady) {
            emit(
                ProviderStreamEvent.Failed(
                    providerId = providerId,
                    code = "native_no_model",
                    message = h.detail.ifBlank { "No native GGUF model is loaded." },
                ),
            )
            return@flow
        }
        val modelKey = h.modelId ?: return@flow
        val handle = orchestrator.getHandle(modelKey) ?: return@flow
        val flattenedPrompt = formatMessages(request.messages)
        var tokenIdx = 0
        runtime.generateStream(
            handle = handle,
            params = RuntimeGenerationParams(
                requestId = request.requestId,
                prompt = flattenedPrompt,
                maxTokens = request.maxTokens.coerceAtMost(handle.config.maxOutputTokens),
                temperature = request.temperature,
                topP = request.topP,
                topK = request.topK,
                repeatPenalty = request.repeatPenalty,
                stopSequences = request.stopSequences,
            ),
        ).collect { chunk ->
            when (chunk) {
                is InferenceChunk.Token -> emit(ProviderStreamEvent.Token(chunk.text, tokenIdx++))
                is InferenceChunk.Stats -> emit(
                    ProviderStreamEvent.Stats(
                        promptTokens = chunk.promptTokens,
                        completionTokens = chunk.generatedTokens,
                        ttftMs = chunk.ttftMs,
                        totalMs = chunk.totalMs,
                        tokensPerSec = chunk.tokensPerSec,
                    ),
                )
                is InferenceChunk.Failed -> emit(
                    ProviderStreamEvent.Failed(providerId, chunk.error.code, chunk.error.message),
                )
                is InferenceChunk.Done -> emit(ProviderStreamEvent.Done(providerId, modelKey, "stop"))
                is InferenceChunk.Loading,
                is InferenceChunk.Proposal,
                -> Unit
            }
        }
    }

    override fun cancel(requestId: String) {
        orchestrator.activeModelState.value.modelKey
            ?.let { orchestrator.getHandle(it) }
            ?.let { runtime.requestCancel(it) }
    }

    private fun formatMessages(messages: List<ProviderChatMessage>): String = buildString {
        messages.forEach { msg ->
            when (msg.role) {
                "system" -> appendLine("System: ${msg.content}")
                "assistant" -> appendLine("Assistant: ${msg.content}")
                else -> appendLine("User: ${msg.content}")
            }
        }
        append("Assistant: ")
    }
}

/**
 * EXTENSIBLE contract for future vision/audio/NPU/LiteRT-LM/ONNX providers.
 * Always reports `UNAVAILABLE` honestly until backed by a real adapter.
 */
class FutureCompatibleProvider(
    override val displayName: String,
    private val reason: String = "Planned adapter — not yet active in this build",
) : InferenceProvider {
    override val providerId: ProviderId = ProviderId.FUTURE_EXTENSIBLE
    override val isPrimary: Boolean = false

    private val _health = MutableStateFlow(ProviderHealth(ProviderHealthStatus.UNAVAILABLE, detail = reason))
    override val health: StateFlow<ProviderHealth> = _health.asStateFlow()

    private val _capabilities = MutableStateFlow(
        ProviderCapabilities(
            modelId = null,
            textGeneration = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
            imageUnderstanding = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
            visionLanguage = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
            audioInput = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
            audioOutput = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
            streaming = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
            structuredOutput = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
            toolCallCompatible = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
            thinkingControl = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, reason),
        ),
    )
    override val capabilities: StateFlow<ProviderCapabilities> = _capabilities.asStateFlow()

    override suspend fun refreshHealth(): ProviderHealth = _health.value

    override fun stream(request: ProviderInferenceRequest): Flow<ProviderStreamEvent> = flowOf(
        ProviderStreamEvent.Failed(providerId, "provider_unavailable", reason),
    )

    override fun cancel(requestId: String) = Unit
}

data class ActiveProviderState(
    val activeProviderId: ProviderId = ProviderId.POCKETPAL,
    val activeProviderName: String = ProviderId.POCKETPAL.displayName,
    val activeModelId: String? = null,
    val healthStatus: ProviderHealthStatus = ProviderHealthStatus.DISCONNECTED,
    val isUsingFallback: Boolean = false,
    val failoverReason: String? = null,
    val capabilities: ProviderCapabilities? = null,
)

sealed interface ProviderSelection {
    data class Selected(
        val provider: InferenceProvider,
        val isFallback: Boolean,
        val reason: String?,
    ) : ProviderSelection

    data class Unavailable(
        val message: String,
        val missingCapability: RequiredModality? = null,
        val hint: String? = null,
    ) : ProviderSelection
}

/**
 * Controlled failover router:
 * - Prefers [primaryProvider] (PocketPal AI).
 * - Falls back to [backupProvider] (SKYDIVE Native `llama.cpp`) ONLY when the backup is ready
 *   AND supports the requested [RequiredModality].
 * - NEVER silently downgrades vision/audio requests to a text-only provider!
 */
class ProviderRouter(
    val primaryProvider: InferenceProvider,
    val backupProvider: InferenceProvider,
    private val extraProviders: List<InferenceProvider> = emptyList(),
) {
    private val _activeState = MutableStateFlow(ActiveProviderState())
    val activeState: StateFlow<ActiveProviderState> = _activeState.asStateFlow()

    @Volatile
    private var lastProviderId: ProviderId? = null

    suspend fun selectProvider(
        requiredModality: RequiredModality = RequiredModality.TEXT,
        preferPrimary: Boolean = true,
    ): ProviderSelection {
        val primaryHealth = primaryProvider.refreshHealth()
        val primaryCaps = primaryProvider.capabilities.value
        val backupHealth = backupProvider.refreshHealth()
        val backupCaps = backupProvider.capabilities.value

        if (preferPrimary && primaryHealth.isReady) {
            if (primaryCaps.supports(requiredModality)) {
                updateState(primaryProvider, primaryHealth, primaryCaps, isFallback = false, reason = null)
                return ProviderSelection.Selected(primaryProvider, isFallback = false, reason = null)
            }
            // Primary is connected, but lacks this modality — check if backup genuinely supports it.
            if (backupHealth.isReady && backupCaps.supports(requiredModality)) {
                val reason = "${primaryProvider.displayName} does not support ${requiredModality.label} on its current API; routing to ${backupProvider.displayName}."
                updateState(backupProvider, backupHealth, backupCaps, isFallback = true, reason = reason)
                return ProviderSelection.Selected(backupProvider, isFallback = true, reason = reason)
            }
            // Check extensible providers.
            for (extra in extraProviders) {
                val eh = extra.refreshHealth()
                if (eh.isReady && extra.capabilities.value.supports(requiredModality)) {
                    val reason = "Routing ${requiredModality.label} to ${extra.displayName}."
                    updateState(extra, eh, extra.capabilities.value, isFallback = true, reason = reason)
                    return ProviderSelection.Selected(extra, isFallback = true, reason = reason)
                }
            }
            return ProviderSelection.Unavailable(
                message = "Active model in ${primaryProvider.displayName} (${primaryHealth.modelId ?: "loaded"}) does not support ${requiredModality.label} over its current Local API Server.",
                missingCapability = requiredModality,
                hint = primaryCaps.imageUnderstanding.detail.ifBlank {
                    "Switch to a provider/runtime that genuinely supports ${requiredModality.label}."
                },
            )
        }

        // Primary unavailable — controlled failover to backup ONLY if backup supports modality.
        if (backupHealth.isReady && backupCaps.supports(requiredModality)) {
            val reason = "${primaryProvider.displayName} is ${primaryHealth.status.label.lowercase()}; failing over to backup ${backupProvider.displayName}."
            updateState(backupProvider, backupHealth, backupCaps, isFallback = true, reason = reason)
            return ProviderSelection.Selected(backupProvider, isFallback = true, reason = reason)
        }

        updateState(primaryProvider, primaryHealth, primaryCaps, isFallback = false, reason = primaryHealth.detail)
        return ProviderSelection.Unavailable(
            message = "No ready provider supports ${requiredModality.label}. ${primaryProvider.displayName}: ${primaryHealth.status.label}. ${backupProvider.displayName}: ${backupHealth.status.label}.",
            missingCapability = requiredModality,
            hint = "Start PocketPal → Settings → Local API server and load a model (disable Auto Offload/Load), or load a local GGUF model in SKYDIVE.",
        )
    }

    fun cancelActive(requestId: String) {
        when (lastProviderId) {
            primaryProvider.providerId -> primaryProvider.cancel(requestId)
            backupProvider.providerId -> backupProvider.cancel(requestId)
            else -> {
                primaryProvider.cancel(requestId)
                backupProvider.cancel(requestId)
            }
        }
    }

    private fun updateState(
        provider: InferenceProvider,
        health: ProviderHealth,
        caps: ProviderCapabilities,
        isFallback: Boolean,
        reason: String?,
    ) {
        lastProviderId = provider.providerId
        _activeState.value = ActiveProviderState(
            activeProviderId = provider.providerId,
            activeProviderName = provider.displayName,
            activeModelId = health.modelId,
            healthStatus = health.status,
            isUsingFallback = isFallback,
            failoverReason = reason,
            capabilities = caps,
        )
    }
}
