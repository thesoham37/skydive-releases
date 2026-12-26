package com.soham.skydive.marketplace

import com.soham.skydive.discovery.DiscoveredFile

/**
 * Universal AI model marketplace categories spanning Hugging Face Hub.
 * Each category carries its honest Hugging Face `filter` / `pipeline_tag` hint
 * and whether bundled `llama.cpp v1.2.0` can execute compatible GGUF models directly.
 */
enum class ModelCategory(
    val label: String,
    val hfFilter: String?,
    val defaultSearchQuery: String,
    val preferGguf: Boolean,
    val description: String,
) {
    LANGUAGE(
        label = "Language",
        hfFilter = "gguf",
        defaultSearchQuery = "gguf",
        preferGguf = true,
        description = "General chat & instruction language models (GGUF ready for llama.cpp)",
    ),
    REASONING(
        label = "Reasoning",
        hfFilter = "gguf",
        defaultSearchQuery = "reasoning gguf",
        preferGguf = true,
        description = "Step-by-step reasoning & math models",
    ),
    CODING(
        label = "Coding",
        hfFilter = "gguf",
        defaultSearchQuery = "coder gguf",
        preferGguf = true,
        description = "Code generation & assistance models",
    ),
    VISION(
        label = "Vision",
        hfFilter = "image-text-to-text",
        defaultSearchQuery = "vision",
        preferGguf = false,
        description = "Image understanding & VLM models (requires vision projector / VLM runtime)",
    ),
    OCR(
        label = "OCR",
        hfFilter = "image-to-text",
        defaultSearchQuery = "ocr",
        preferGguf = false,
        description = "Optical character recognition & document text extraction",
    ),
    AUDIO_SPEECH(
        label = "Audio / Speech",
        hfFilter = "automatic-speech-recognition",
        defaultSearchQuery = "whisper",
        preferGguf = false,
        description = "Speech-to-text & audio recognition models",
    ),
    VIDEO(
        label = "Video",
        hfFilter = "video-classification",
        defaultSearchQuery = "video",
        preferGguf = false,
        description = "Video analysis & understanding models",
    ),
    IMAGE_GEN(
        label = "Image Gen",
        hfFilter = "text-to-image",
        defaultSearchQuery = "diffusion",
        preferGguf = false,
        description = "Text-to-image generation models (typically require GPU/NPU)",
    ),
    AUDIO_GEN(
        label = "Audio Gen",
        hfFilter = "text-to-speech",
        defaultSearchQuery = "tts",
        preferGguf = false,
        description = "Text-to-speech & audio generation models",
    ),
    EMBEDDING(
        label = "Embedding",
        hfFilter = "feature-extraction",
        defaultSearchQuery = "embedding",
        preferGguf = false,
        description = "Vector embedding models for semantic memory & RAG",
    ),
    RERANKING(
        label = "Reranking",
        hfFilter = "text-classification",
        defaultSearchQuery = "reranker",
        preferGguf = false,
        description = "Search result & passage reranking models",
    ),
    CLASSIFICATION(
        label = "Classification",
        hfFilter = "text-classification",
        defaultSearchQuery = "classification",
        preferGguf = false,
        description = "Sentiment, intent, and text classification models",
    ),
    TRANSLATION(
        label = "Translation",
        hfFilter = "translation",
        defaultSearchQuery = "translation",
        preferGguf = false,
        description = "Language translation models",
    ),
    SCIENTIFIC(
        label = "Scientific",
        hfFilter = null,
        defaultSearchQuery = "scientific",
        preferGguf = false,
        description = "Bio, chemistry, math, and specialized research models",
    ),
    ALL(
        label = "All",
        hfFilter = null,
        defaultSearchQuery = "",
        preferGguf = false,
        description = "Browse every public category on Hugging Face Hub",
    ),
}

/**
 * Exact 8-state Universal Compatibility Classification.
 * Never treats a repository's existence as proof of Android compatibility.
 */
enum class UniversalCompatibilityStatus(
    val label: String,
    val isDirectlyInstallable: Boolean,
) {
    READY_TO_INSTALL("Ready to install", true),
    INSTALLABLE_WITH_RUNTIME("Needs runtime", false),
    REQUIRES_CONVERSION("Needs conversion", false),
    REQUIRES_UNSUPPORTED_HARDWARE("Hardware limit", false),
    REQUIRES_EXCESSIVE_MEMORY("Too much RAM", false),
    REQUIRES_UNAVAILABLE_DEPS("Missing deps", false),
    GATED_OR_PRIVATE("Gated / Private", false),
    UNSUPPORTED("Unsupported", false),
}

data class UniversalCompatibilityResult(
    val status: UniversalCompatibilityStatus,
    val runtimeId: String?,
    val recommendedFile: DiscoveredFile?,
    val explanation: String,
    val estimatedDownloadBytes: Long = 0L,
    val estimatedRamBytes: Long = 0L,
    val requiresSubstantialStorageConfirm: Boolean = false,
    val canOneClickInstall: Boolean = status.isDirectlyInstallable,
)
