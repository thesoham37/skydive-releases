package com.soham.skydive.marketplace

/**
 * Capability requested by the SKYDIVE agent (decoupled from model filenames).
 */
enum class AgentModelCapability(val label: String, val suggestedCategory: ModelCategory) {
    TEXT_GENERATION("Text generation", ModelCategory.LANGUAGE),
    REASONING("Reasoning", ModelCategory.REASONING),
    CODING("Coding", ModelCategory.CODING),
    VISION("Image / vision understanding", ModelCategory.VISION),
    OCR("Document / screen OCR", ModelCategory.OCR),
    SPEECH_TO_TEXT("Speech recognition (ASR)", ModelCategory.AUDIO_SPEECH),
    TEXT_TO_SPEECH("Speech synthesis (TTS)", ModelCategory.AUDIO_GEN),
    EMBEDDING("Semantic embeddings", ModelCategory.EMBEDDING),
    RERANKING("Passage reranking", ModelCategory.RERANKING),
    TRANSLATION("Translation", ModelCategory.TRANSLATION),
    IMAGE_GENERATION("Image generation", ModelCategory.IMAGE_GEN),
}

enum class RuntimeAdapterInstallState(val label: String) {
    BUNDLED_ACTIVE("Bundled & Ready"),
    EXTERNAL_BRIDGE("External App Bridge"),
    PLANNED_NOT_BUNDLED("Not Bundled Yet"),
}

data class UniversalRuntimeDescriptor(
    val runtimeId: String,
    val displayName: String,
    val version: String,
    val state: RuntimeAdapterInstallState,
    val supportedFormats: Set<String>,
    val supportedCapabilities: Set<AgentModelCapability>,
    val notes: String,
)

/**
 * Honest modular runtime registry & capability-based router.
 * Never claims unbundled runtimes (LiteRT-LM, LiteRT, ONNX Runtime Mobile) are active.
 */
object UniversalRuntimeRegistry {
    val ALL: List<UniversalRuntimeDescriptor> = listOf(
        UniversalRuntimeDescriptor(
            runtimeId = "llama-cpp-gguf",
            displayName = "llama.cpp (CPU Baseline)",
            version = "v1.2.0",
            state = RuntimeAdapterInstallState.BUNDLED_ACTIVE,
            supportedFormats = setOf("gguf"),
            supportedCapabilities = setOf(
                AgentModelCapability.TEXT_GENERATION,
                AgentModelCapability.REASONING,
                AgentModelCapability.CODING,
                AgentModelCapability.TRANSLATION,
            ),
            notes = "Bundled natively (arm64-v8a, x86_64), 16 KB aligned, CPU-only.",
        ),
        UniversalRuntimeDescriptor(
            runtimeId = "pocketpal-local-api",
            displayName = "PocketPal AI Local API",
            version = "v1.25.1",
            state = RuntimeAdapterInstallState.EXTERNAL_BRIDGE,
            supportedFormats = setOf("gguf"),
            supportedCapabilities = setOf(
                AgentModelCapability.TEXT_GENERATION,
                AgentModelCapability.REASONING,
                AgentModelCapability.CODING,
                AgentModelCapability.TRANSLATION,
            ),
            notes = "External loopback server (text-only; rejects image/audio/tools with HTTP 400).",
        ),
        UniversalRuntimeDescriptor(
            runtimeId = "litert-lm",
            displayName = "LiteRT-LM",
            version = "planned",
            state = RuntimeAdapterInstallState.PLANNED_NOT_BUNDLED,
            supportedFormats = setOf("litertlm"),
            supportedCapabilities = setOf(
                AgentModelCapability.TEXT_GENERATION,
                AgentModelCapability.REASONING,
                AgentModelCapability.CODING,
            ),
            notes = "Modular adapter slot ready; runtime dependency not yet bundled.",
        ),
        UniversalRuntimeDescriptor(
            runtimeId = "litert-core",
            displayName = "LiteRT (TensorFlow Lite)",
            version = "planned",
            state = RuntimeAdapterInstallState.PLANNED_NOT_BUNDLED,
            supportedFormats = setOf("tflite", "task"),
            supportedCapabilities = setOf(
                AgentModelCapability.VISION,
                AgentModelCapability.OCR,
                AgentModelCapability.EMBEDDING,
                AgentModelCapability.SPEECH_TO_TEXT,
            ),
            notes = "Planned for lightweight vision, OCR, and embedding pipelines.",
        ),
        UniversalRuntimeDescriptor(
            runtimeId = "onnx-runtime-mobile",
            displayName = "ONNX Runtime Mobile",
            version = "planned",
            state = RuntimeAdapterInstallState.PLANNED_NOT_BUNDLED,
            supportedFormats = setOf("onnx"),
            supportedCapabilities = setOf(
                AgentModelCapability.EMBEDDING,
                AgentModelCapability.RERANKING,
                AgentModelCapability.OCR,
                AgentModelCapability.SPEECH_TO_TEXT,
                AgentModelCapability.TRANSLATION,
            ),
            notes = "Planned for embeddings, rerankers, Whisper-ONNX, and OCR models.",
        ),
    )

    fun find(runtimeId: String): UniversalRuntimeDescriptor? =
        ALL.firstOrNull { it.runtimeId == runtimeId }

    fun activeLocalRuntimeIds(): Set<String> =
        ALL.filter { it.state == RuntimeAdapterInstallState.BUNDLED_ACTIVE }
            .map { it.runtimeId }
            .toSet()

    fun summaryLine(): String = buildString {
        append("Active: llama.cpp v1.2.0 (GGUF) + PocketPal AI (text-only bridge)")
        append(" • Planned: LiteRT-LM, LiteRT, ONNX Runtime Mobile")
    }
}

sealed interface CapabilityRouteResult {
    data class Ready(
        val runtimeId: String,
        val runtimeName: String,
        val detail: String,
    ) : CapabilityRouteResult

    data class Unavailable(
        val capability: AgentModelCapability,
        val reason: String,
        val suggestedCategory: ModelCategory,
    ) : CapabilityRouteResult
}

/**
 * Capability-based intelligent model router for the SKYDIVE agent.
 * Requests a capability rather than a filename, and never fakes unsupported pipelines.
 */
class CapabilityModelRouter(
    private val isPocketPalTextReady: () -> Boolean,
    private val isNativeGgufReady: () -> Boolean,
    private val isOnDeviceAsrAvailable: () -> Boolean = { true },
    private val isOfflineTtsAvailable: () -> Boolean = { false },
) {
    fun route(capability: AgentModelCapability): CapabilityRouteResult {
        return when (capability) {
            AgentModelCapability.TEXT_GENERATION,
            AgentModelCapability.REASONING,
            AgentModelCapability.CODING,
            AgentModelCapability.TRANSLATION,
            -> when {
                isPocketPalTextReady() -> CapabilityRouteResult.Ready(
                    runtimeId = "pocketpal-local-api",
                    runtimeName = "PocketPal AI (Primary)",
                    detail = "Routed ${capability.label} to active PocketPal model.",
                )
                isNativeGgufReady() -> CapabilityRouteResult.Ready(
                    runtimeId = "llama-cpp-gguf",
                    runtimeName = "SKYDIVE Native (llama.cpp)",
                    detail = "Routed ${capability.label} to loaded local GGUF model.",
                )
                else -> CapabilityRouteResult.Unavailable(
                    capability = capability,
                    reason = "No active text model is loaded. Connect PocketPal AI or one-click install a GGUF model in Model Center.",
                    suggestedCategory = capability.suggestedCategory,
                )
            }

            AgentModelCapability.SPEECH_TO_TEXT -> if (isOnDeviceAsrAvailable()) {
                CapabilityRouteResult.Ready(
                    runtimeId = "android-on-device-asr",
                    runtimeName = "Android On-Device SpeechRecognizer",
                    detail = "Uses device speech recognition without silent cloud uploads.",
                )
            } else {
                CapabilityRouteResult.Unavailable(
                    capability = capability,
                    reason = "On-device speech recognition is unavailable on this device.",
                    suggestedCategory = ModelCategory.AUDIO_SPEECH,
                )
            }

            AgentModelCapability.TEXT_TO_SPEECH -> if (isOfflineTtsAvailable()) {
                CapabilityRouteResult.Ready(
                    runtimeId = "android-offline-tts",
                    runtimeName = "Android Offline TTS",
                    detail = "Uses installed offline TTS voice pack.",
                )
            } else {
                CapabilityRouteResult.Unavailable(
                    capability = capability,
                    reason = "No offline TTS voice pack installed on this device.",
                    suggestedCategory = ModelCategory.AUDIO_GEN,
                )
            }

            AgentModelCapability.VISION,
            AgentModelCapability.OCR,
            AgentModelCapability.EMBEDDING,
            AgentModelCapability.RERANKING,
            AgentModelCapability.IMAGE_GENERATION,
            -> CapabilityRouteResult.Unavailable(
                capability = capability,
                reason = "${capability.label} requires a compatible LiteRT / ONNX / VLM runtime adapter not yet bundled in this build.",
                suggestedCategory = capability.suggestedCategory,
            )
        }
    }
}
