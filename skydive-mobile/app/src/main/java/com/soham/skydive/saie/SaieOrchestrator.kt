package com.soham.skydive.saie

import com.soham.skydive.multimodal.MultimodalInput
import com.soham.skydive.multimodal.MultimodalRouteResult
import com.soham.skydive.multimodal.SkydiveMultimodalGateway
import com.soham.skydive.provider.InferenceProvider
import com.soham.skydive.provider.ProviderChatMessage
import com.soham.skydive.provider.ProviderId
import com.soham.skydive.provider.ProviderInferenceRequest
import com.soham.skydive.provider.ProviderRouter
import com.soham.skydive.provider.ProviderSelection
import com.soham.skydive.provider.ProviderStreamEvent
import com.soham.skydive.provider.RequiredModality
import com.soham.skydive.session.InferenceChunk
import com.soham.skydive.session.InferenceGateway
import com.soham.skydive.session.InferenceRequest
import com.soham.skydive.session.SessionError
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Adapts [ProviderRouter] (PRIMARY = PocketPal AI, BACKUP = Native llama.cpp) cleanly
 * into the existing [InferenceGateway] contract used by [com.soham.skydive.session.DefaultSessionEngine]
 * and [com.soham.skydive.autonomy.NaturalLanguagePlanner].
 */
class RouterBackedInferenceGateway(
    private val providerRouter: ProviderRouter,
) : InferenceGateway {

    override val activeModelKey: String?
        get() = providerRouter.activeState.value.activeModelId
            ?: providerRouter.primaryProvider.health.value.modelId
            ?: providerRouter.backupProvider.health.value.modelId

    override fun hasLoadedModel(): Boolean {
        return providerRouter.primaryProvider.health.value.isReady ||
            providerRouter.backupProvider.health.value.isReady
    }

    override fun generate(request: InferenceRequest): Flow<InferenceChunk> = flow {
        val sel = providerRouter.selectProvider(RequiredModality.TEXT)
        if (sel is ProviderSelection.Unavailable) {
            emit(InferenceChunk.Failed(SessionError.NoModelLoadedError(sel.message)))
            return@flow
        }
        val selected = sel as ProviderSelection.Selected
        val providerReq = ProviderInferenceRequest(
            requestId = request.requestId,
            messages = listOf(
                ProviderChatMessage("user", request.prompt),
            ),
            maxTokens = request.maxTokens,
            temperature = request.temperature,
            topP = request.topP,
            topK = request.topK,
            repeatPenalty = request.repeatPenalty,
            stopSequences = request.stopSequences,
        )
        selected.provider.stream(providerReq).collect { ev ->
            when (ev) {
                is ProviderStreamEvent.Token -> emit(InferenceChunk.Token(ev.text, ev.index))
                is ProviderStreamEvent.Reasoning -> Unit // kept out of action-parser plain text
                is ProviderStreamEvent.Stats -> emit(
                    InferenceChunk.Stats(
                        modelKey = selected.provider.health.value.modelId ?: activeModelKey,
                        promptTokens = ev.promptTokens,
                        generatedTokens = ev.completionTokens,
                        ttftMs = ev.ttftMs,
                        totalMs = ev.totalMs,
                        tokensPerSec = ev.tokensPerSec,
                    ),
                )
                is ProviderStreamEvent.Failed -> emit(
                    InferenceChunk.Failed(
                        SessionError.InferenceError(
                            statusCode = null,
                            message = "[${ev.code}] ${ev.message}",
                        ),
                    ),
                )
                is ProviderStreamEvent.Done -> emit(InferenceChunk.Done)
            }
        }
    }

    override fun requestCancel(requestId: String) {
        providerRouter.cancelActive(requestId)
    }
}

/**
 * SAIE (SKYDIVE Autonomous Intelligence Engine) — completely decoupled from PocketPal internals.
 * Orchestrates:
 * USER → VOICE/TEXT → SCREEN/IMAGE CONTEXT → MEMORY → SAIE → PROVIDER ROUTER (PocketPal primary / Native backup)
 * → PLAN → ACTION BROKER → VERIFY → RESPONSE.
 */
class SaieOrchestrator(
    val providerRouter: ProviderRouter,
    val multimodalGateway: SkydiveMultimodalGateway,
) {
    suspend fun routeInteraction(
        input: MultimodalInput,
        history: List<ProviderChatMessage>,
        memoryContext: String,
        enableThinking: Boolean = false,
        maxTokens: Int = 512,
    ): MultimodalRouteResult {
        val systemPrompt = buildSystemInstruction(memoryContext)
        return multimodalGateway.route(
            input = input,
            history = history,
            systemInstruction = systemPrompt,
            maxTokens = maxTokens,
            enableThinking = enableThinking,
        )
    }

    fun activeProviderSummary(): String {
        val state = providerRouter.activeState.value
        val model = state.activeModelId ?: "no model loaded"
        return if (state.isUsingFallback) {
            "${state.activeProviderName} (Backup) • $model"
        } else {
            "${state.activeProviderName} • $model"
        }
    }

    private fun buildSystemInstruction(memoryContext: String): String = buildString {
        appendLine("You are SKYDIVE MOBILE, a private, local-first Android AI assistant.")
        appendLine("Answer clearly, accurately, and concisely. Never invent capabilities or pretend actions ran without confirmation.")
        if (memoryContext.isNotBlank()) {
            appendLine("\nRelevant local memory:")
            appendLine(memoryContext.take(1200))
        }
    }

    companion object {
        fun providerBadgeLabel(providerId: ProviderId, isFallback: Boolean): String =
            if (isFallback) "${providerId.displayName} (Backup)" else providerId.displayName
    }
}
