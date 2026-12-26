package com.soham.skydive.marketplace

import com.soham.skydive.discovery.DataConfidence
import com.soham.skydive.discovery.DiscoveredFile
import com.soham.skydive.discovery.DiscoveredModel
import com.soham.skydive.discovery.ModelSourceType
import com.soham.skydive.security.PathSafetyValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalMarketplaceTest {

    @Test
    fun categories_coverAllRequestedModelDomains() {
        val labels = ModelCategory.entries.map { it.label }.toSet()
        listOf(
            "Language", "Reasoning", "Coding", "Vision", "OCR",
            "Audio / Speech", "Video", "Image Gen", "Audio Gen",
            "Embedding", "Reranking", "Classification", "Translation",
            "Scientific", "All",
        ).forEach { expected ->
            assertTrue("Missing category $expected", expected in labels)
        }
    }

    @Test
    fun classifier_returnsAllEightHonestStatuses() {
        val gb = 1024L * 1024L * 1024L
        val mb = 1024L * 1024L

        // 1. READY_TO_INSTALL + prefers Q4_K_M
        val ggufReady = model(
            repoId = "bartowski/SmolLM2-360M-GGUF",
            files = listOf(
                file("model-Q8_0.gguf", 380 * mb, "Q8_0"),
                file("model-Q4_K_M.gguf", 200 * mb, "Q4_K_M"),
            ),
        )
        val r1 = UniversalCompatibilityClassifier.classify(ggufReady, 3 * gb, 6 * gb, 10 * gb, listOf("arm64-v8a"), false)
        assertEquals(UniversalCompatibilityStatus.READY_TO_INSTALL, r1.status)
        assertEquals("model-Q4_K_M.gguf", r1.recommendedFile?.relativePath)
        assertTrue(r1.canOneClickInstall)

        // 2. INSTALLABLE_WITH_RUNTIME (ONNX / LiteRT-LM / LiteRT)
        val onnxModel = model("org/bge-small-onnx", files = listOf(file("model.onnx", 90 * mb, format = "onnx")), format = "onnx")
        val r2 = UniversalCompatibilityClassifier.classify(onnxModel, 3 * gb, 6 * gb, 10 * gb, listOf("arm64-v8a"), false)
        assertEquals(UniversalCompatibilityStatus.INSTALLABLE_WITH_RUNTIME, r2.status)
        assertEquals("onnx-runtime-mobile", r2.runtimeId)
        assertFalse(r2.canOneClickInstall)

        // 3. REQUIRES_CONVERSION (safetensors)
        val stModel = model("org/llama-safetensors", files = listOf(file("model.safetensors", 500 * mb, format = "safetensors")), format = "safetensors")
        val r3 = UniversalCompatibilityClassifier.classify(stModel, 3 * gb, 6 * gb, 10 * gb, listOf("arm64-v8a"), false)
        assertEquals(UniversalCompatibilityStatus.REQUIRES_CONVERSION, r3.status)

        // 4. REQUIRES_UNSUPPORTED_HARDWARE (diffusion or bad ABI)
        val diffModel = model("org/sdxl", tags = listOf("text-to-image"), files = emptyList())
        assertEquals(
            UniversalCompatibilityStatus.REQUIRES_UNSUPPORTED_HARDWARE,
            UniversalCompatibilityClassifier.classify(diffModel, 3 * gb, 6 * gb, 10 * gb, listOf("arm64-v8a"), false).status,
        )
        assertEquals(
            UniversalCompatibilityStatus.REQUIRES_UNSUPPORTED_HARDWARE,
            UniversalCompatibilityClassifier.classify(ggufReady, 3 * gb, 6 * gb, 10 * gb, listOf("armeabi-v7a"), false).status,
        )

        // 5. REQUIRES_EXCESSIVE_MEMORY
        val hugeGguf = model("org/huge-70b-gguf", files = listOf(file("huge-Q4_K_M.gguf", 5 * gb, "Q4_K_M")))
        assertEquals(
            UniversalCompatibilityStatus.REQUIRES_EXCESSIVE_MEMORY,
            UniversalCompatibilityClassifier.classify(hugeGguf, 2 * gb, 4 * gb, 20 * gb, listOf("arm64-v8a"), false).status,
        )

        // 6. REQUIRES_UNAVAILABLE_DEPS (vision GGUF + mmproj)
        val vlmGguf = model(
            repoId = "org/qwen2-vl-gguf",
            tags = listOf("image-text-to-text"),
            files = listOf(file("qwen2-vl-Q4_K_M.gguf", 300 * mb, "Q4_K_M"), file("mmproj-f16.gguf", 150 * mb)),
        )
        assertEquals(
            UniversalCompatibilityStatus.REQUIRES_UNAVAILABLE_DEPS,
            UniversalCompatibilityClassifier.classify(vlmGguf, 3 * gb, 6 * gb, 10 * gb, listOf("arm64-v8a"), false).status,
        )

        // 7. GATED_OR_PRIVATE
        val gated = model("meta-llama/Llama-3.2-1B", gated = true, requiresAuth = true)
        assertEquals(
            UniversalCompatibilityStatus.GATED_OR_PRIVATE,
            UniversalCompatibilityClassifier.classify(gated, 3 * gb, 6 * gb, 10 * gb, listOf("arm64-v8a"), hasHuggingFaceToken = false).status,
        )

        // 8. UNSUPPORTED
        val empty = model("org/unknown-repo", tags = listOf("other"), files = emptyList(), format = "unknown")
        assertEquals(
            UniversalCompatibilityStatus.UNSUPPORTED,
            UniversalCompatibilityClassifier.classify(empty, 3 * gb, 6 * gb, 10 * gb, listOf("arm64-v8a"), false).status,
        )
    }

    @Test
    fun capabilityRouter_routesTextAndReportsUnbundledModalitiesHonestly() {
        val router = CapabilityModelRouter(
            isPocketPalTextReady = { true },
            isNativeGgufReady = { true },
            isOnDeviceAsrAvailable = { true },
            isOfflineTtsAvailable = { false },
        )
        val text = router.route(AgentModelCapability.TEXT_GENERATION)
        assertTrue(text is CapabilityRouteResult.Ready)
        assertEquals("pocketpal-local-api", (text as CapabilityRouteResult.Ready).runtimeId)

        val vision = router.route(AgentModelCapability.VISION)
        assertTrue(vision is CapabilityRouteResult.Unavailable)
        assertEquals(ModelCategory.VISION, (vision as CapabilityRouteResult.Unavailable).suggestedCategory)

        val embed = router.route(AgentModelCapability.EMBEDDING)
        assertTrue(embed is CapabilityRouteResult.Unavailable)
        assertEquals(ModelCategory.EMBEDDING, (embed as CapabilityRouteResult.Unavailable).suggestedCategory)

        val tts = router.route(AgentModelCapability.TEXT_TO_SPEECH)
        assertTrue(tts is CapabilityRouteResult.Unavailable)
    }

    @Test
    fun pathSafety_allowsSafeMobileFormatsAndStillBlocksExecutables() {
        assertTrue(PathSafetyValidator.validateRelativePath("model.onnx", true).isValid)
        assertTrue(PathSafetyValidator.validateRelativePath("model.tflite", true).isValid)
        assertTrue(PathSafetyValidator.validateRelativePath("model.litertlm", true).isValid)
        assertTrue(PathSafetyValidator.validateRelativePath("model.task", true).isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("exploit.so", true).isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("script.py", true).isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("payload.apk", true).isValid)
    }

    private fun model(
        repoId: String,
        tags: List<String> = emptyList(),
        files: List<DiscoveredFile> = emptyList(),
        format: String = "gguf",
        gated: Boolean = false,
        requiresAuth: Boolean = false,
    ) = DiscoveredModel(
        modelKey = repoId.replace('/', '_'),
        repoId = repoId,
        repositoryId = "hf",
        sourceType = ModelSourceType.HUGGING_FACE,
        publisher = repoId.substringBefore('/'),
        displayName = repoId.substringAfter('/'),
        pinnedRevision = "0123456789abcdef0123456789abcdef01234567",
        revisionPinned = true,
        format = format,
        tags = tags,
        files = files,
        totalSizeBytes = files.sumOf { it.sizeBytes },
        sizeConfidence = DataConfidence.VERIFIED,
        gated = gated,
        requiresAuth = requiresAuth,
    )

    private fun file(path: String, sizeBytes: Long, quant: String? = null, format: String = "gguf") = DiscoveredFile(
        relativePath = path,
        displayName = path.substringAfterLast('/'),
        sizeBytes = sizeBytes,
        sizeConfidence = DataConfidence.VERIFIED,
        format = format,
        quantization = quant,
    )
}
