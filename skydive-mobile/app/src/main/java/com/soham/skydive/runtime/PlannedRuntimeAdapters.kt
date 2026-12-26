package com.soham.skydive.runtime

import com.soham.skydive.session.InferenceChunk
import kotlinx.coroutines.flow.Flow

/**
 * Honest inactive descriptors for future runtime adapters (LiteRT-LM, ONNX Runtime).
 * They MUST report [isAvailable] = false and [status] = [RuntimeAdapterStatus.PLANNED],
 * and fail explicitly if any execution method is invoked.
 */
object PlannedRuntimeAdapters {

    val LITERT_LM_DESCRIPTOR: RuntimeAdapterDescriptor = RuntimeAdapterDescriptor(
        runtimeId = "litert-lm-planned",
        displayName = "LiteRT-LM (Planned)",
        version = "planned",
        pinnedCommit = null,
        licenseNotice = "Apache-2.0 (not bundled in this build)",
        provenanceNote = "Future adapter slot only. Not compiled or linked in the current SKYDIVE MOBILE build.",
        supportedFormats = setOf("litertlm", "task"),
        supportedArchitectures = setOf("gemma", "gemma2", "gemma3", "qwen2", "llama"),
        supportedAbis = setOf("arm64-v8a", "x86_64"),
        capabilities = setOf(RuntimeCapability.TEXT_GENERATION),
        status = RuntimeAdapterStatus.PLANNED,
        isAvailable = false,
        unavailabilityReason = "Planned future adapter; LiteRT-LM runtime is not bundled in this release. Use llama.cpp with GGUF models.",
    )

    val ONNX_RUNTIME_DESCRIPTOR: RuntimeAdapterDescriptor = RuntimeAdapterDescriptor(
        runtimeId = "onnx-runtime-planned",
        displayName = "ONNX Runtime (Planned)",
        version = "planned",
        pinnedCommit = null,
        licenseNotice = "MIT (not bundled in this build)",
        provenanceNote = "Future adapter slot only. Not compiled or linked in the current SKYDIVE MOBILE build.",
        supportedFormats = setOf("onnx"),
        supportedArchitectures = setOf("*"),
        supportedAbis = setOf("arm64-v8a", "x86_64"),
        capabilities = setOf(
            RuntimeCapability.TEXT_GENERATION,
            RuntimeCapability.EMBEDDINGS,
            RuntimeCapability.SPEECH_RECOGNITION,
            RuntimeCapability.RERANKING,
        ),
        status = RuntimeAdapterStatus.PLANNED,
        isAvailable = false,
        unavailabilityReason = "Planned future adapter; ONNX Runtime is not bundled in this release. Use llama.cpp with GGUF models.",
    )

    val ALL: List<RuntimeAdapterDescriptor> = listOf(
        LITERT_LM_DESCRIPTOR,
        ONNX_RUNTIME_DESCRIPTOR,
    )
}

/**
 * Guarded stub implementation for planned adapters that honestly refuses execution.
 */
class PlannedUnavailableRuntime(
    override val descriptor: RuntimeAdapterDescriptor,
) : InferenceRuntime {

    init {
        require(!descriptor.isAvailable) { "PlannedUnavailableRuntime must not claim isAvailable=true" }
        require(descriptor.status != RuntimeAdapterStatus.AVAILABLE) {
            "PlannedUnavailableRuntime must not claim AVAILABLE status"
        }
    }

    private fun unsupported(operation: String): UnsupportedOperationException =
        UnsupportedOperationException(
            "${descriptor.displayName} is not available in this build ($operation). " +
                (descriptor.unavailabilityReason ?: "Adapter status: ${descriptor.status}"),
        )

    override fun checkAvailability(): RuntimeAvailability = RuntimeAvailability(
        isAvailable = false,
        status = descriptor.status,
        detail = descriptor.unavailabilityReason ?: "${descriptor.displayName} is planned and not bundled.",
    )

    override suspend fun inspectModelMetadata(modelPath: String): Result<GgufMetadata> =
        Result.failure(unsupported("inspectModelMetadata"))

    override suspend fun loadModel(
        modelKey: String,
        modelPath: String,
        config: RuntimeLoadConfig,
    ): Result<LoadedModelHandle> =
        Result.failure(unsupported("loadModel"))

    override fun generateStream(
        handle: LoadedModelHandle,
        params: RuntimeGenerationParams,
    ): Flow<InferenceChunk> {
        throw unsupported("generateStream")
    }

    override suspend fun estimateLoadedMemoryBytes(handle: LoadedModelHandle): Result<Long> =
        Result.failure(unsupported("estimateLoadedMemoryBytes"))

    override fun requestCancel(handle: LoadedModelHandle) {
        throw unsupported("requestCancel")
    }

    override suspend fun unloadModel(handle: LoadedModelHandle) {
        throw unsupported("unloadModel")
    }

    override fun close() = Unit
}
