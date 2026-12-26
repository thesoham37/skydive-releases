package com.soham.skydive.pocketpal

import com.soham.skydive.provider.InferenceProvider
import com.soham.skydive.provider.ProviderCapabilities
import com.soham.skydive.provider.ProviderHealth
import com.soham.skydive.provider.ProviderHealthStatus
import com.soham.skydive.provider.ProviderId
import com.soham.skydive.provider.ProviderInferenceRequest
import com.soham.skydive.provider.ProviderStreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/**
 * PRIMARY [InferenceProvider] backed by PocketPal AI's official Local API Server.
 */
class PocketPalProvider(
    private val connectionManager: PocketPalConnectionManager,
    private val modelManager: PocketPalModelManager,
    private val capabilityRegistry: PocketPalCapabilityRegistry,
    private val healthMonitor: PocketPalHealthMonitor,
    private val transport: PocketPalTransport,
) : InferenceProvider {

    override val providerId: ProviderId = ProviderId.POCKETPAL
    override val displayName: String = ProviderId.POCKETPAL.displayName
    override val isPrimary: Boolean = true

    private val _health = MutableStateFlow(toProviderHealth(healthMonitor.snapshot.value))
    override val health: StateFlow<ProviderHealth> = _health.asStateFlow()

    override val capabilities: StateFlow<ProviderCapabilities> = capabilityRegistry.activeCapabilities

    /**
     * Synchronizes [health] immediately with the latest [PocketPalHealthMonitor] snapshot.
     * Prevents stale `DISCONNECTED` state between background health checks and inference requests.
     */
    fun syncHealthFromMonitor() {
        _health.value = toProviderHealth(healthMonitor.snapshot.value)
    }

    override suspend fun refreshHealth(): ProviderHealth {
        val snap = healthMonitor.checkNow()
        val mapped = toProviderHealth(snap)
        _health.value = mapped
        return mapped
    }

    fun diagnose(): PocketPalDiagnostics {
        val snap = healthMonitor.snapshot.value
        val cfg = connectionManager.config.value
        val caps = capabilityRegistry.activeCapabilities.value
        return PocketPalDiagnostics(
            isAppInstalled = snap.isAppInstalled,
            endpointUrl = cfg.baseUrl,
            httpSupported = transport.isHttpSupported,
            hasApiKeyConfigured = connectionManager.hasApiKey(),
            status = snap.status,
            loadedModelId = snap.loadedModel?.id,
            latencyMs = snap.lastLatencyMs,
            textSupported = caps.textGeneration.supported,
            imageSupportedOnApi = caps.imageUnderstanding.supported,
            audioSupportedOnApi = caps.audioInput.supported,
            nativeToolsSupportedOnApi = caps.toolCallCompatible.supported,
            detail = snap.detail,
            hint = snap.troubleshootingHint,
        )
    }

    override fun stream(request: ProviderInferenceRequest): Flow<ProviderStreamEvent> = flow {
        // Guard: NEVER send non-text modalities to PocketPal's text-only Local API Server.
        if (request.requiredModality != com.soham.skydive.provider.RequiredModality.TEXT) {
            emit(
                ProviderStreamEvent.Failed(
                    providerId = providerId,
                    code = "unsupported_modality",
                    message = "PocketPal's Local API Server rejects ${request.requiredModality.label} parts (HTTP 400).",
                    hint = "Use SKYDIVE's on-device OCR/perception text summary or switch to a multimodal provider.",
                ),
            )
            return@flow
        }

        val cfg = connectionManager.config.value
        val ppRequest = PocketPalChatRequest(
            requestId = request.requestId,
            messages = request.messages.map { PocketPalChatMessage(it.role, it.content) },
            maxTokens = request.maxTokens.coerceAtMost(PocketPalConstants.SERVER_MAX_TOKENS_CAP),
            stream = true,
            temperature = request.temperature,
            topP = request.topP,
            topK = request.topK,
            repeatPenalty = request.repeatPenalty,
            stopSequences = request.stopSequences,
            enableThinking = request.enableThinking,
            jsonResponseFormat = request.jsonResponseFormat,
        )

        var tokenIndex = 0
        var completionTokens = 0
        var promptTokens = 0
        var lastTtft: Long? = null

        transport.streamChatCompletion(cfg, connectionManager.getApiKey(), ppRequest).collect { ev ->
            when (ev) {
                is PocketPalStreamEvent.ContentDelta -> {
                    emit(ProviderStreamEvent.Token(ev.text, tokenIndex++))
                }

                is PocketPalStreamEvent.ReasoningDelta -> {
                    emit(ProviderStreamEvent.Reasoning(ev.text))
                }

                is PocketPalStreamEvent.Usage -> {
                    promptTokens = ev.promptTokens
                    completionTokens = ev.completionTokens
                }

                is PocketPalStreamEvent.Done -> {
                    lastTtft = ev.ttftMs
                    val tokPerSec = if (ev.totalMs > 0L && completionTokens > 0) {
                        completionTokens.toDouble() / (ev.totalMs.toDouble() / 1000.0)
                    } else {
                        null
                    }
                    emit(
                        ProviderStreamEvent.Stats(
                            promptTokens = promptTokens,
                            completionTokens = completionTokens,
                            ttftMs = lastTtft,
                            totalMs = ev.totalMs,
                            tokensPerSec = tokPerSec,
                        ),
                    )
                    emit(
                        ProviderStreamEvent.Done(
                            providerId = providerId,
                            modelId = modelManager.activeModel.value?.id,
                            finishReason = ev.finishReason,
                        ),
                    )
                }

                is PocketPalStreamEvent.Failed -> {
                    emit(
                        ProviderStreamEvent.Failed(
                            providerId = providerId,
                            code = ev.error.code,
                            message = ev.error.message,
                            hint = ev.error.hint,
                        ),
                    )
                }
            }
        }
    }

    override fun cancel(requestId: String) {
        transport.cancelRequest(requestId)
    }

    private fun toProviderHealth(snap: PocketPalHealthSnapshot): ProviderHealth {
        val status = when (snap.status) {
            PocketPalConnectionStatus.CONNECTED_READY -> ProviderHealthStatus.READY
            PocketPalConnectionStatus.CONNECTED_NO_MODEL -> ProviderHealthStatus.CONNECTED_NO_MODEL
            PocketPalConnectionStatus.AUTH_REQUIRED -> ProviderHealthStatus.AUTH_REQUIRED
            PocketPalConnectionStatus.OFFLINE_FLAVOR -> ProviderHealthStatus.OFFLINE_FLAVOR
            PocketPalConnectionStatus.ERROR,
            PocketPalConnectionStatus.WEB_APPS_BLOCKED,
            -> ProviderHealthStatus.ERROR
            PocketPalConnectionStatus.DISCONNECTED,
            PocketPalConnectionStatus.CONNECTING,
            -> ProviderHealthStatus.DISCONNECTED
        }
        return ProviderHealth(
            status = status,
            modelId = snap.loadedModel?.id,
            latencyMs = snap.lastLatencyMs,
            detail = snap.detail,
        )
    }
}
