package com.soham.skydive.marketplace

import com.soham.skydive.discovery.DiscoveredFile
import com.soham.skydive.discovery.DiscoveredModel
import java.util.Locale

/**
 * Classifies ANY Hugging Face repository into one of the 8 honest
 * [UniversalCompatibilityStatus] values using live device RAM, free storage,
 * supported ABIs, active runtimes, and token state.
 */
object UniversalCompatibilityClassifier {

    const val SUBSTANTIAL_DOWNLOAD_THRESHOLD_BYTES = 250L * 1024L * 1024L // 250 MiB
    const val SAFETY_STORAGE_RESERVE_BYTES = 256L * 1024L * 1024L // 256 MiB
    private const val MIN_RUNTIME_HEADROOM_BYTES = 320L * 1024L * 1024L // 320 MiB

    private val QUANT_PRIORITY = listOf(
        "Q4_K_M",
        "Q4_K_S",
        "Q4_0",
        "IQ4_XS",
        "Q3_K_M",
        "Q5_K_M",
        "Q5_0",
        "Q6_K",
        "Q8_0",
    )

    private val CONVERSION_EXTENSIONS = setOf("safetensors", "pt", "pth", "bin", "ckpt", "msgpack", "h5")
    private val RUNTIME_PENDING_EXTENSIONS = mapOf(
        "litertlm" to "litert-lm",
        "tflite" to "litert-core",
        "task" to "litert-core",
        "onnx" to "onnx-runtime-mobile",
    )

    fun classify(
        model: DiscoveredModel,
        availableRamBytes: Long,
        totalRamBytes: Long,
        freeStorageBytes: Long,
        supportedAbis: List<String>,
        hasHuggingFaceToken: Boolean,
        activeRuntimeIds: Set<String> = UniversalRuntimeRegistry.activeLocalRuntimeIds(),
    ): UniversalCompatibilityResult {
        val tagsLower = model.tags.map { it.lowercase(Locale.ROOT) }.toSet()
        val idLower = model.repoId.lowercase(Locale.ROOT)

        // 1. Gated / Private access check
        if (model.requiresAuth && !hasHuggingFaceToken) {
            return UniversalCompatibilityResult(
                status = UniversalCompatibilityStatus.GATED_OR_PRIVATE,
                runtimeId = null,
                recommendedFile = pickBestGguf(model.files),
                explanation = if (model.gated) {
                    "Gated Hugging Face repository. Accept the license on Hugging Face and add your token in Settings."
                } else {
                    "Private repository. Add an authorized Hugging Face access token in Settings to inspect and download."
                },
            )
        }

        // 2. Check available file artifacts (GGUF vs ONNX vs LiteRT vs desktop Safetensors/PyTorch)
        val ggufFiles = model.files.filter { it.relativePath.lowercase(Locale.ROOT).endsWith(".gguf") }
        val nonMmprojGgufs = ggufFiles.filterNot { it.relativePath.lowercase(Locale.ROOT).contains("mmproj") }
        val hasMmproj = ggufFiles.any { it.relativePath.lowercase(Locale.ROOT).contains("mmproj") }
        val isVisionTag = tagsLower.any { it in setOf("image-text-to-text", "visual-question-answering", "image-to-text") } ||
            idLower.contains("-vl") || idLower.contains("vision") || idLower.contains("llava")

        if (nonMmprojGgufs.isNotEmpty()) {
            val best = pickBestGguf(nonMmprojGgufs)!!
            val llamaActive = "llama-cpp-gguf" in activeRuntimeIds
            val abiOk = supportedAbis.isEmpty() || supportedAbis.any { it == "arm64-v8a" || it == "x86_64" }

            if (!abiOk) {
                return UniversalCompatibilityResult(
                    status = UniversalCompatibilityStatus.REQUIRES_UNSUPPORTED_HARDWARE,
                    runtimeId = "llama-cpp-gguf",
                    recommendedFile = best,
                    explanation = "Device ABI (${supportedAbis.joinToString()}) is not supported by bundled libskydive_llama.so (requires arm64-v8a or x86_64).",
                    estimatedDownloadBytes = best.sizeBytes,
                )
            }
            if (!llamaActive) {
                return UniversalCompatibilityResult(
                    status = UniversalCompatibilityStatus.INSTALLABLE_WITH_RUNTIME,
                    runtimeId = "llama-cpp-gguf",
                    recommendedFile = best,
                    explanation = "Compatible GGUF model, but native llama.cpp runtime is unavailable in this environment.",
                    estimatedDownloadBytes = best.sizeBytes,
                )
            }

            // Vision GGUF without bundled mmproj vision projector adapter
            if (isVisionTag && hasMmproj) {
                return UniversalCompatibilityResult(
                    status = UniversalCompatibilityStatus.REQUIRES_UNAVAILABLE_DEPS,
                    runtimeId = "llama-cpp-gguf",
                    recommendedFile = best,
                    explanation = "Vision-language GGUF requires a vision projector (mmproj) adapter, which is not yet active in SKYDIVE's CPU-only llama.cpp baseline.",
                    estimatedDownloadBytes = best.sizeBytes,
                )
            }

            val downloadBytes = best.sizeBytes.coerceAtLeast(0L)
            val estRamBytes = estimateWorkingSetBytes(downloadBytes, model.parameterCount)

            // Check excessive memory against real physical RAM (ignoring virtual RAM extension!)
            if (downloadBytes > 0L && totalRamBytes > 0L && estRamBytes > (totalRamBytes * 0.78).toLong()) {
                return UniversalCompatibilityResult(
                    status = UniversalCompatibilityStatus.REQUIRES_EXCESSIVE_MEMORY,
                    runtimeId = "llama-cpp-gguf",
                    recommendedFile = best,
                    explanation = "Estimated RAM (${mb(estRamBytes)}) exceeds safe physical RAM budget on this device (${mb(totalRamBytes)} total).",
                    estimatedDownloadBytes = downloadBytes,
                    estimatedRamBytes = estRamBytes,
                )
            }
            if (downloadBytes > 0L && availableRamBytes > 0L && estRamBytes > availableRamBytes) {
                return UniversalCompatibilityResult(
                    status = UniversalCompatibilityStatus.REQUIRES_EXCESSIVE_MEMORY,
                    runtimeId = "llama-cpp-gguf",
                    recommendedFile = best,
                    explanation = "Needs ~${mb(estRamBytes)} free RAM, but only ${mb(availableRamBytes)} is currently available. Close background apps or pick a smaller quant.",
                    estimatedDownloadBytes = downloadBytes,
                    estimatedRamBytes = estRamBytes,
                )
            }
            if (downloadBytes > 0L && freeStorageBytes > 0L && freeStorageBytes < downloadBytes + SAFETY_STORAGE_RESERVE_BYTES) {
                return UniversalCompatibilityResult(
                    status = UniversalCompatibilityStatus.REQUIRES_EXCESSIVE_MEMORY,
                    runtimeId = "llama-cpp-gguf",
                    recommendedFile = best,
                    explanation = "Needs ${mb(downloadBytes + SAFETY_STORAGE_RESERVE_BYTES)} free storage (model + safety reserve), only ${mb(freeStorageBytes)} free.",
                    estimatedDownloadBytes = downloadBytes,
                    estimatedRamBytes = estRamBytes,
                )
            }

            return UniversalCompatibilityResult(
                status = UniversalCompatibilityStatus.READY_TO_INSTALL,
                runtimeId = "llama-cpp-gguf",
                recommendedFile = best,
                explanation = "Compatible ${best.quantization ?: "GGUF"} variant ready for bundled llama.cpp v1.2.0.",
                estimatedDownloadBytes = downloadBytes,
                estimatedRamBytes = estRamBytes,
                requiresSubstantialStorageConfirm = downloadBytes > SUBSTANTIAL_DOWNLOAD_THRESHOLD_BYTES,
                canOneClickInstall = true,
            )
        }

        // 3. Check LiteRT-LM / LiteRT / ONNX artifacts (known Android runtime, not yet bundled)
        for (file in model.files) {
            val ext = file.relativePath.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val plannedRuntimeId = RUNTIME_PENDING_EXTENSIONS[ext]
            if (plannedRuntimeId != null) {
                val runtime = UniversalRuntimeRegistry.find(plannedRuntimeId)
                return UniversalCompatibilityResult(
                    status = UniversalCompatibilityStatus.INSTALLABLE_WITH_RUNTIME,
                    runtimeId = plannedRuntimeId,
                    recommendedFile = file,
                    explanation = "Uses .$ext format for ${runtime?.displayName ?: plannedRuntimeId}, which is not yet bundled in this build.",
                    estimatedDownloadBytes = file.sizeBytes.coerceAtLeast(0L),
                )
            }
        }

        // 4. Heavy diffusion/video/audio generation models without mobile artifacts
        if (tagsLower.any { it in setOf("text-to-image", "text-to-video", "image-to-video") }) {
            return UniversalCompatibilityResult(
                status = UniversalCompatibilityStatus.REQUIRES_UNSUPPORTED_HARDWARE,
                runtimeId = null,
                recommendedFile = null,
                explanation = "Desktop diffusion/video generation models require GPU/NPU acceleration and specialized mobile pipelines not bundled in this CPU-only build.",
            )
        }

        // 5. Repositories shipping only desktop weights (safetensors / PyTorch / bin)
        val hasConvertible = model.files.any { f ->
            f.relativePath.substringAfterLast('.', "").lowercase(Locale.ROOT) in CONVERSION_EXTENSIONS
        }
        if (hasConvertible || model.format.lowercase(Locale.ROOT) in CONVERSION_EXTENSIONS) {
            return UniversalCompatibilityResult(
                status = UniversalCompatibilityStatus.REQUIRES_CONVERSION,
                runtimeId = null,
                recommendedFile = null,
                explanation = "Ships desktop weights (safetensors/PyTorch) without an Android GGUF/ONNX/LiteRT artifact. Convert offline first or search GGUF models.",
            )
        }

        // 6. Search preview where HF didn't include sibling files yet, tagged `gguf`
        if ("gguf" in tagsLower || idLower.contains("gguf")) {
            return UniversalCompatibilityResult(
                status = UniversalCompatibilityStatus.READY_TO_INSTALL,
                runtimeId = "llama-cpp-gguf",
                recommendedFile = null,
                explanation = "GGUF repository detected — tap Download & Install to inspect exact variants, sizes, and verify fit.",
                requiresSubstantialStorageConfirm = true,
                canOneClickInstall = true,
            )
        }

        return UniversalCompatibilityResult(
            status = UniversalCompatibilityStatus.UNSUPPORTED,
            runtimeId = null,
            recommendedFile = null,
            explanation = "No compatible Android inference artifact (GGUF, ONNX, LiteRT-LM, or LiteRT) was found in this repository.",
        )
    }

    fun pickBestGguf(files: List<DiscoveredFile>): DiscoveredFile? {
        val candidates = files.filter {
            val lower = it.relativePath.lowercase(Locale.ROOT)
            lower.endsWith(".gguf") && !lower.contains("mmproj")
        }
        if (candidates.isEmpty()) return null

        for (q in QUANT_PRIORITY) {
            candidates.firstOrNull {
                it.quantization.equals(q, ignoreCase = true) ||
                    it.relativePath.contains(q, ignoreCase = true)
            }?.let { return it }
        }
        return candidates.filter { it.sizeBytes > 0L }.minByOrNull { it.sizeBytes }
            ?: candidates.first()
    }

    private fun estimateWorkingSetBytes(weightsBytes: Long, parameterCount: String?): Long {
        if (weightsBytes > 0L) {
            return (weightsBytes * 1.25).toLong() + MIN_RUNTIME_HEADROOM_BYTES
        }
        val b = parameterCount?.let {
            Regex("""(\d+(?:\.\d+)?)\s*b""", RegexOption.IGNORE_CASE)
                .find(it)?.groupValues?.get(1)?.toDoubleOrNull()
        } ?: return 0L
        // Rough Q4 estimate: ~0.62 GB/B weights + runtime headroom
        return (b * 620_000_000.0).toLong() + MIN_RUNTIME_HEADROOM_BYTES
    }

    private fun mb(bytes: Long): String = "${(bytes / (1024L * 1024L)).coerceAtLeast(0L)} MB"
}
