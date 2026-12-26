package com.soham.skydive.runtime

import com.soham.skydive.orchestration.AdaptiveModelOrchestrator
import com.soham.skydive.session.InferenceChunk
import com.soham.skydive.session.InferenceGateway
import com.soham.skydive.session.InferenceRequest
import com.soham.skydive.session.SessionError
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.ConcurrentHashMap

/**
 * Adapts [LlamaCppRuntime] (optionally coordinated through [AdaptiveModelOrchestrator]) to the
 * session layer's [InferenceGateway] contract.
 *
 * Strictly refuses to fake output when no model is loaded or the native runtime is unavailable.
 */
class LlamaCppInferenceGateway(
    private val runtime: LlamaCppRuntime,
    private val orchestrator: AdaptiveModelOrchestrator? = null,
    private val activeHandleProvider: () -> LoadedModelHandle? = {
        orchestrator?.activeHandle() ?: runtime.getLoadedHandles().firstOrNull()
    },
) : InferenceGateway {

    private val activeRequests = ConcurrentHashMap<String, LoadedModelHandle>()

    override val activeModelKey: String?
        get() = activeHandleProvider()?.takeIf { !it.isClosed }?.modelKey

    override fun hasLoadedModel(): Boolean {
        val handle = activeHandleProvider() ?: return false
        return !handle.isClosed && runtime.checkAvailability().isAvailable
    }

    override fun generate(request: InferenceRequest): Flow<InferenceChunk> = flow {
        val handle = activeHandleProvider()
        if (handle == null || handle.isClosed) {
            emit(InferenceChunk.Failed(SessionError.NoModelLoadedError()))
            return@flow
        }

        val availability = runtime.checkAvailability()
        if (!availability.isAvailable) {
            emit(
                InferenceChunk.Failed(
                    SessionError.ModelLoadError(
                        modelKey = handle.modelKey,
                        message = availability.detail,
                    ),
                ),
            )
            return@flow
        }

        activeRequests[request.requestId] = handle
        orchestrator?.markSessionActive(handle.modelKey)
        try {
            val effectiveMaxTokens = request.maxTokens.coerceAtMost(handle.config.maxOutputTokens)
            val params = RuntimeGenerationParams(
                requestId = request.requestId,
                prompt = request.prompt,
                maxTokens = effectiveMaxTokens,
                temperature = request.temperature,
                topP = request.topP,
                topK = request.topK,
                repeatPenalty = request.repeatPenalty,
                stopSequences = request.stopSequences,
            )
            runtime.generateStream(handle, params).collect { chunk ->
                emit(chunk)
            }
        } finally {
            activeRequests.remove(request.requestId)
            orchestrator?.markSessionIdle(handle.modelKey)
        }
    }

    override fun requestCancel(requestId: String) {
        val handle = activeRequests[requestId]
        if (handle != null) {
            runtime.requestCancel(handle)
        } else {
            runtime.requestCancelByRequestId(requestId)
        }
    }
}
