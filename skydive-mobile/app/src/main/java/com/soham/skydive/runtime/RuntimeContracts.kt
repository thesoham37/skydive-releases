package com.soham.skydive.runtime

import com.soham.skydive.session.InferenceChunk
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * Capabilities a runtime adapter can advertise.
 * Keep claims honest: only advertise capabilities implemented and verified by the adapter.
 */
enum class RuntimeCapability {
    TEXT_GENERATION,
    EMBEDDINGS,
    VISION,
    SPEECH_RECOGNITION,
    TTS,
    RERANKING,
}

enum class RuntimeAdapterStatus {
    AVAILABLE,
    UNAVAILABLE,
    PLANNED,
}

@Serializable
data class RuntimeAvailability(
    val isAvailable: Boolean,
    val status: RuntimeAdapterStatus,
    val detail: String,
    val versionTag: String? = null,
    val commitSha: String? = null,
    val abi: String? = null,
    val simdFlags: String? = null,
    val vulkanCompiled: Boolean = false,
    val openclCompiled: Boolean = false,
)

@Serializable
data class RuntimeAdapterDescriptor(
    val runtimeId: String,
    val displayName: String,
    val version: String,
    val pinnedCommit: String? = null,
    val licenseNotice: String,
    val provenanceNote: String,
    val supportedFormats: Set<String>,
    val supportedArchitectures: Set<String>,
    val supportedAbis: Set<String>,
    val capabilities: Set<RuntimeCapability>,
    val status: RuntimeAdapterStatus,
    val isAvailable: Boolean,
    val unavailabilityReason: String? = null,
)

@Serializable
data class RuntimeLoadConfig(
    val nCtx: Int = 2048,
    val nThreads: Int = 4,
    val nBatch: Int = 256,
    val useMmap: Boolean = true,
    val useMlock: Boolean = false,
    val nGpuLayers: Int = 0,
    val maxOutputTokens: Int = 512,
) {
    init {
        require(nCtx > 0) { "nCtx must be positive" }
        require(nThreads > 0) { "nThreads must be positive" }
        require(nBatch > 0) { "nBatch must be positive" }
        require(nGpuLayers >= 0) { "nGpuLayers cannot be negative" }
        require(maxOutputTokens > 0) { "maxOutputTokens must be positive" }
    }
}

@Serializable
data class RuntimeGenerationParams(
    val requestId: String,
    val prompt: String,
    val maxTokens: Int = 512,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f,
    val stopSequences: List<String> = emptyList(),
)

enum class GenerationStopReason {
    COMPLETED,
    CANCELLED,
    CONTEXT_FULL,
    ERROR,
}

@Serializable
data class RuntimeGenerationResult(
    val requestId: String,
    val stopReason: GenerationStopReason,
    val statusCode: Int,
    val promptTokens: Int,
    val generatedTokens: Int,
    val ttftMs: Long?,
    val totalMs: Long,
    val tokensPerSec: Double?,
    val errorMessage: String? = null,
)

@Serializable
data class GgufMetadata(
    val ok: Boolean,
    val error: String? = null,
    val ggufVersion: Int = 0,
    val fileSizeBytes: Long = 0L,
    val architecture: String = "",
    val name: String = "",
    val author: String = "",
    val license: String = "",
    val fileType: Int = -1,
    val quantization: String = "UNKNOWN",
    val contextLength: Int = 0,
    val embeddingLength: Int = 0,
    val blockCount: Int = 0,
    val headCount: Int = 0,
    val headCountKv: Int = 0,
    val vocabSize: Long = 0L,
    val tensorCount: Long = 0L,
    val parameterCountEstimate: Long = 0L,
    val hasChatTemplate: Boolean = false,
    val chatTemplateTruncated: Boolean = false,
    val chatTemplate: String? = null,
)

/**
 * Represents a loaded resident model instance inside an [InferenceRuntime].
 * Always call [close] (idempotent) to deterministically release native memory.
 */
interface LoadedModelHandle : AutoCloseable {
    val handleId: Long
    val modelKey: String
    val modelPath: String
    val runtimeId: String
    val config: RuntimeLoadConfig
    val estimatedMemoryBytes: Long
    val loadedAtMs: Long
    val coldLoadDurationMs: Long
    val isClosed: Boolean

    fun cancelActiveGeneration()
    override fun close()
}

/**
 * Runtime-neutral interface for local on-device inference engines.
 * Implementations MUST execute blocking/native work off the main thread and
 * MUST NEVER fabricate or echo fake AI responses when unavailable or failing.
 */
interface InferenceRuntime : AutoCloseable {
    val descriptor: RuntimeAdapterDescriptor

    fun checkAvailability(): RuntimeAvailability

    suspend fun inspectModelMetadata(modelPath: String): Result<GgufMetadata>

    suspend fun loadModel(
        modelKey: String,
        modelPath: String,
        config: RuntimeLoadConfig,
    ): Result<LoadedModelHandle>

    fun generateStream(
        handle: LoadedModelHandle,
        params: RuntimeGenerationParams,
    ): Flow<InferenceChunk>

    suspend fun estimateLoadedMemoryBytes(handle: LoadedModelHandle): Result<Long>

    fun requestCancel(handle: LoadedModelHandle)

    suspend fun unloadModel(handle: LoadedModelHandle)
}

/**
 * Registry of known runtime adapters (active bundled runtimes and honest planned descriptors).
 */
class RuntimeAdapterRegistry(
    adapters: List<InferenceRuntime> = emptyList(),
    plannedDescriptors: List<RuntimeAdapterDescriptor> = PlannedRuntimeAdapters.ALL,
) {
    private val runtimeMap: LinkedHashMap<String, InferenceRuntime> = LinkedHashMap()
    private val plannedMap: LinkedHashMap<String, RuntimeAdapterDescriptor> = LinkedHashMap()

    init {
        adapters.forEach { runtimeMap[it.descriptor.runtimeId] = it }
        plannedDescriptors.forEach { plannedMap[it.runtimeId] = it }
    }

    fun register(runtime: InferenceRuntime) {
        synchronized(this) {
            runtimeMap[runtime.descriptor.runtimeId] = runtime
        }
    }

    fun getRuntime(runtimeId: String): InferenceRuntime? = synchronized(this) {
        runtimeMap[runtimeId]
    }

    fun allRuntimes(): List<InferenceRuntime> = synchronized(this) {
        runtimeMap.values.toList()
    }

    fun allDescriptors(): List<RuntimeAdapterDescriptor> = synchronized(this) {
        runtimeMap.values.map { it.descriptor } + plannedMap.values.filter { it.runtimeId !in runtimeMap }
    }

    fun availableDescriptors(): List<RuntimeAdapterDescriptor> =
        allDescriptors().filter { it.isAvailable && it.status == RuntimeAdapterStatus.AVAILABLE }

    fun findCompatibleRuntime(
        format: String,
        architecture: String? = null,
        deviceAbis: List<String> = emptyList(),
        requiredCapability: RuntimeCapability = RuntimeCapability.TEXT_GENERATION,
    ): InferenceRuntime? = synchronized(this) {
        val normFormat = format.trim().lowercase().removePrefix(".")
        val normArch = architecture?.trim()?.lowercase()
        val abiSet = deviceAbis.map { it.trim() }.toSet()

        runtimeMap.values.firstOrNull { runtime ->
            val d = runtime.descriptor
            val available = d.isAvailable && d.status == RuntimeAdapterStatus.AVAILABLE
            val formatOk = d.supportedFormats.any { it.equals(normFormat, ignoreCase = true) }
            val capOk = requiredCapability in d.capabilities
            val abiOk = abiSet.isEmpty() || d.supportedAbis.isEmpty() || d.supportedAbis.any { it in abiSet }
            val archOk = normArch.isNullOrEmpty() ||
                d.supportedArchitectures.contains("*") ||
                d.supportedArchitectures.any { it.equals(normArch, ignoreCase = true) }
            available && formatOk && capOk && abiOk && archOk
        }
    }

    fun findMatchingDescriptor(
        format: String,
        requiredCapability: RuntimeCapability = RuntimeCapability.TEXT_GENERATION,
    ): RuntimeAdapterDescriptor? {
        val normFormat = format.trim().lowercase().removePrefix(".")
        return allDescriptors().firstOrNull { d ->
            d.supportedFormats.any { it.equals(normFormat, ignoreCase = true) } &&
                requiredCapability in d.capabilities
        }
    }
}
