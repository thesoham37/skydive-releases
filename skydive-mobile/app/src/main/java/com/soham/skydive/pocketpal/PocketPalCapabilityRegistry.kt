package com.soham.skydive.pocketpal

import com.soham.skydive.provider.CapabilityConfidence
import com.soham.skydive.provider.CapabilityState
import com.soham.skydive.provider.ProviderCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Universal capability registry for models served by PocketPal AI.
 *
 * Strictly distinguishes:
 * - [CapabilityConfidence.VERIFIED]: confirmed from PocketPal's official wire protocol (`v1.25.1`).
 * - [CapabilityConfidence.INFERRED]: inferred from model ID naming (e.g. `-VL`, `vision`, `lfm2-vl`)
 *   and clearly marked when PocketPal's current Local API Server cannot expose that modality.
 * - [CapabilityConfidence.UNSUPPORTED]: explicitly rejected by PocketPal's Local API Server (`HTTP 400`).
 * - [CapabilityConfidence.UNAVAILABLE]: not reported by `/v1/models`.
 */
class PocketPalCapabilityRegistry {

    private val _activeCapabilities = MutableStateFlow(emptyCapabilities())
    val activeCapabilities: StateFlow<ProviderCapabilities> = _activeCapabilities.asStateFlow()

    private val _notes = MutableStateFlow<List<String>>(emptyList())
    val notes: StateFlow<List<String>> = _notes.asStateFlow()

    fun evaluateModel(model: PocketPalModelInfo?): ProviderCapabilities {
        if (model == null) {
            val empty = emptyCapabilities()
            _activeCapabilities.value = empty
            _notes.value = listOf("No model currently loaded in PocketPal.")
            return empty
        }

        val lowerId = model.id.lowercase(Locale.ROOT)
        val modelNameHintsVision = VISION_NAME_TOKENS.any { it in lowerId }
        val modelNameHintsReasoning = REASONING_NAME_TOKENS.any { it in lowerId }
        val modelNameHintsAudio = AUDIO_NAME_TOKENS.any { it in lowerId }

        val notesList = mutableListOf<String>()
        notesList += "Text generation, SSE streaming, response_format, and thinking toggle verified via PocketPal Local API Server (v1.25.1 wire spec)."
        notesList += "max_tokens is capped at ${PocketPalConstants.SERVER_MAX_TOKENS_CAP} by PocketPal's Local API Server."

        if (modelNameHintsVision) {
            notesList += "Model ID suggests vision weights, BUT PocketPal's current Local API Server rejects image content parts (HTTP 400). Use PocketPal directly for image chat or extract screen/image text before sending."
        } else {
            notesList += "PocketPal's Local API Server is text-only and rejects image/audio content parts (HTTP 400)."
        }

        if (modelNameHintsAudio) {
            notesList += "Audio input/output parts are rejected by PocketPal's Local API Server (HTTP 400). SKYDIVE uses Android on-device SpeechRecognizer instead."
        }

        notesList += "OpenAI `tools` parameter is rejected by PocketPal (HTTP 400). SKYDIVE SAIE uses declarative JSON planning + fail-closed ActionProposalParser."

        if (modelNameHintsReasoning) {
            notesList += "Model ID suggests reasoning support; PocketPal exposes `chat_template_kwargs.enable_thinking` and returns `reasoning_content` separately."
        }

        val caps = ProviderCapabilities(
            modelId = model.id,
            textGeneration = CapabilityState(true, CapabilityConfidence.VERIFIED, "POST /v1/chat/completions"),
            imageUnderstanding = CapabilityState(
                supported = false,
                confidence = CapabilityConfidence.UNSUPPORTED,
                detail = if (modelNameHintsVision) {
                    "Weights may support vision in PocketPal UI, but Local API Server rejects image parts (HTTP 400)"
                } else {
                    "PocketPal Local API Server is text-only (HTTP 400 on image parts)"
                },
            ),
            visionLanguage = CapabilityState(
                supported = false,
                confidence = CapabilityConfidence.UNSUPPORTED,
                detail = "Not exposed by PocketPal Local API Server (HTTP 400 on non-text parts)",
            ),
            audioInput = CapabilityState(
                supported = false,
                confidence = CapabilityConfidence.UNSUPPORTED,
                detail = "Not exposed by PocketPal Local API Server; SKYDIVE uses on-device SpeechRecognizer",
            ),
            audioOutput = CapabilityState(
                supported = false,
                confidence = CapabilityConfidence.UNSUPPORTED,
                detail = "Not exposed by PocketPal Local API Server; SKYDIVE uses Android TTS where available",
            ),
            streaming = CapabilityState(true, CapabilityConfidence.VERIFIED, "SSE stream: true supported"),
            structuredOutput = CapabilityState(true, CapabilityConfidence.VERIFIED, "response_format passed through"),
            toolCallCompatible = CapabilityState(
                supported = false,
                confidence = CapabilityConfidence.UNSUPPORTED,
                detail = "OpenAI `tools` rejected (HTTP 400); SAIE uses JSON ActionProposal parsing instead",
            ),
            thinkingControl = CapabilityState(
                supported = true,
                confidence = if (modelNameHintsReasoning) CapabilityConfidence.VERIFIED else CapabilityConfidence.INFERRED,
                detail = "chat_template_kwargs.enable_thinking supported by server",
            ),
            contextLengthTokens = null,
            contextLengthConfidence = CapabilityConfidence.UNAVAILABLE,
            maxOutputTokens = PocketPalConstants.SERVER_MAX_TOKENS_CAP,
            isModelNameVisionHint = modelNameHintsVision,
        )

        _activeCapabilities.value = caps
        _notes.value = notesList
        return caps
    }

    fun emptyCapabilities(): ProviderCapabilities = ProviderCapabilities(
        modelId = null,
        textGeneration = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, "No model loaded"),
        imageUnderstanding = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "PocketPal Local API Server is text-only"),
        visionLanguage = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "PocketPal Local API Server is text-only"),
        audioInput = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "Use SKYDIVE on-device SpeechRecognizer"),
        audioOutput = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "Use SKYDIVE Android TTS"),
        streaming = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, "No model loaded"),
        structuredOutput = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, "No model loaded"),
        toolCallCompatible = CapabilityState(false, CapabilityConfidence.UNSUPPORTED, "OpenAI `tools` rejected by PocketPal (HTTP 400)"),
        thinkingControl = CapabilityState(false, CapabilityConfidence.UNAVAILABLE, "No model loaded"),
        contextLengthTokens = null,
        contextLengthConfidence = CapabilityConfidence.UNAVAILABLE,
        maxOutputTokens = PocketPalConstants.SERVER_MAX_TOKENS_CAP,
    )

    companion object {
        private val VISION_NAME_TOKENS = listOf("-vl", "_vl", "vl-", "vision", "llava", "gemma-3", "gemma3", "gemma-4", "minicpm-v", "qwen2-vl", "qwen2.5-vl", "internvl", "moondream", "lfm2-vl", "lfm3vl", "mmproj")
        private val REASONING_NAME_TOKENS = listOf("r1", "think", "reason", "qwq", "qwen3", "deepseek-r1")
        private val AUDIO_NAME_TOKENS = listOf("whisper", "audio", "omni", "speech")
    }
}
