package com.soham.skydive.runtime

import com.soham.skydive.session.InferenceChunk
import com.soham.skydive.session.SessionError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Abstraction over [LlamaCppNativeBridge] so contract tests can verify behavior cleanly on JVM
 * without relying on loading an Android `.so`.
 */
interface NativeLlamaBackend {
    val isNativeLoaded: Boolean
    val loadError: String?
    val pinnedTag: String
    val pinnedCommit: String

    fun getRuntimeInfo(): String
    fun inspectGgufMetadata(modelPath: String): String
    fun loadModel(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nBatch: Int,
        useMmap: Boolean,
        useMlock: Boolean,
        nGpuLayers: Int,
    ): Long

    fun getLastError(): String
    fun getModelMemoryEstimateBytes(handle: Long): Long
    fun generateStream(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        stopSequences: Array<String>,
        callback: LlamaCppNativeBridge.TokenStreamCallback,
    ): Int

    fun requestCancel(handle: Long)
    fun freeModel(handle: Long)
}

object DefaultNativeLlamaBackend : NativeLlamaBackend {
    override val isNativeLoaded: Boolean get() = LlamaCppNativeBridge.isNativeLoaded
    override val loadError: String? get() = LlamaCppNativeBridge.loadError
    override val pinnedTag: String get() = LlamaCppNativeBridge.PINNED_LLAMA_TAG
    override val pinnedCommit: String get() = LlamaCppNativeBridge.PINNED_LLAMA_COMMIT

    override fun getRuntimeInfo(): String = LlamaCppNativeBridge.nativeGetRuntimeInfo()

    override fun inspectGgufMetadata(modelPath: String): String =
        LlamaCppNativeBridge.nativeInspectGgufMetadata(modelPath)

    override fun loadModel(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nBatch: Int,
        useMmap: Boolean,
        useMlock: Boolean,
        nGpuLayers: Int,
    ): Long = LlamaCppNativeBridge.nativeLoadModel(
        modelPath = modelPath,
        nCtx = nCtx,
        nThreads = nThreads,
        nBatch = nBatch,
        useMmap = useMmap,
        useMlock = useMlock,
        nGpuLayers = nGpuLayers,
    )

    override fun getLastError(): String = LlamaCppNativeBridge.nativeGetLastError()

    override fun getModelMemoryEstimateBytes(handle: Long): Long =
        LlamaCppNativeBridge.nativeGetModelMemoryEstimateBytes(handle)

    override fun generateStream(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        stopSequences: Array<String>,
        callback: LlamaCppNativeBridge.TokenStreamCallback,
    ): Int = LlamaCppNativeBridge.nativeGenerateStream(
        handle = handle,
        prompt = prompt,
        maxTokens = maxTokens,
        temperature = temperature,
        topP = topP,
        topK = topK,
        repeatPenalty = repeatPenalty,
        stopSequences = stopSequences,
        callback = callback,
    )

    override fun requestCancel(handle: Long) = LlamaCppNativeBridge.nativeRequestCancel(handle)

    override fun freeModel(handle: Long) = LlamaCppNativeBridge.nativeFreeModel(handle)
}

/**
 * Thread-safe handle wrapping an opaque llama.cpp native model pointer.
 * Calling [close] multiple times is safe and idempotent.
 */
class LlamaCppModelHandle internal constructor(
    override val handleId: Long,
    override val modelKey: String,
    override val modelPath: String,
    override val config: RuntimeLoadConfig,
    override val estimatedMemoryBytes: Long,
    override val loadedAtMs: Long,
    override val coldLoadDurationMs: Long,
    private val backend: NativeLlamaBackend,
    private val onClosed: (Long) -> Unit,
) : LoadedModelHandle {

    override val runtimeId: String = LlamaCppRuntime.RUNTIME_ID

    private val closed = AtomicBoolean(false)

    override val isClosed: Boolean
        get() = closed.get()

    override fun cancelActiveGeneration() {
        if (!closed.get()) {
            backend.requestCancel(handleId)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try {
                backend.requestCancel(handleId)
                if (backend.isNativeLoaded) {
                    backend.freeModel(handleId)
                }
            } finally {
                onClosed(handleId)
            }
        }
    }
}

/**
 * Production runtime adapter backed by the pinned `llama.cpp` JNI bridge.
 *
 * Guarantees:
 * - All native calls are dispatched onto a dedicated single-thread/bounded inference dispatcher
 *   (never the Android main thread).
 * - Immediate cooperative cancellation propagation via [NativeLlamaBackend.requestCancel].
 * - Idempotent, mutex-guarded model lifecycle and deterministic native cleanup.
 * - Honest errors whenever `libskydive_llama.so` is absent, a file is missing/invalid, or
 *   native inference fails — never fabricates or echoes fake AI responses.
 */
class LlamaCppRuntime(
    private val backend: NativeLlamaBackend = DefaultNativeLlamaBackend,
    inferenceDispatcher: CoroutineDispatcher? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : InferenceRuntime {

    private val ownedExecutor: ExecutorCoroutineDispatcher? =
        if (inferenceDispatcher == null) {
            val threadIdx = AtomicInteger(1)
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "skydive-llama-infer-${threadIdx.getAndIncrement()}").apply {
                    isDaemon = true
                    priority = Thread.NORM_PRIORITY
                }
            }.asCoroutineDispatcher()
        } else {
            null
        }

    private val dispatcher: CoroutineDispatcher = inferenceDispatcher ?: ownedExecutor!!
    private val lifecycleMutex = Mutex()
    private val activeHandles = ConcurrentHashMap<Long, LlamaCppModelHandle>()
    private val activeRequestToHandle = ConcurrentHashMap<String, Long>()
    private val runtimeClosed = AtomicBoolean(false)

    private val json = Json { ignoreUnknownKeys = true }

    override val descriptor: RuntimeAdapterDescriptor
        get() {
            val available = backend.isNativeLoaded
            return RuntimeAdapterDescriptor(
                runtimeId = RUNTIME_ID,
                displayName = "llama.cpp (GGUF)",
                version = backend.pinnedTag,
                pinnedCommit = backend.pinnedCommit,
                licenseNotice = "MIT License (ggml-org/llama.cpp ${backend.pinnedTag} @ ${backend.pinnedCommit.take(12)})",
                provenanceNote = "Official ggml-org/llama.cpp CPU baseline (NEON/SSE4.2, portable, 16KB aligned). No GPU offload compiled in this build.",
                supportedFormats = setOf("gguf"),
                supportedArchitectures = setOf("*"),
                supportedAbis = setOf("arm64-v8a", "x86_64"),
                capabilities = setOf(RuntimeCapability.TEXT_GENERATION),
                status = if (available) RuntimeAdapterStatus.AVAILABLE else RuntimeAdapterStatus.UNAVAILABLE,
                isAvailable = available,
                unavailabilityReason = if (available) {
                    null
                } else {
                    backend.loadError ?: "Native library libskydive_llama.so is not loaded in this environment."
                },
            )
        }

    override fun checkAvailability(): RuntimeAvailability {
        if (!backend.isNativeLoaded) {
            return RuntimeAvailability(
                isAvailable = false,
                status = RuntimeAdapterStatus.UNAVAILABLE,
                detail = backend.loadError ?: "libskydive_llama.so unavailable (host JVM or unsupported ABI).",
                versionTag = backend.pinnedTag,
                commitSha = backend.pinnedCommit,
            )
        }
        return runCatching {
            val raw = backend.getRuntimeInfo()
            val obj = json.parseToJsonElement(raw).jsonObject
            RuntimeAvailability(
                isAvailable = true,
                status = RuntimeAdapterStatus.AVAILABLE,
                detail = "libskydive_llama.so loaded (${obj["abi"]?.jsonPrimitive?.content ?: "unknown abi"})",
                versionTag = obj["versionTag"]?.jsonPrimitive?.content ?: backend.pinnedTag,
                commitSha = obj["commitSha"]?.jsonPrimitive?.content ?: backend.pinnedCommit,
                abi = obj["abi"]?.jsonPrimitive?.content,
                simdFlags = obj["simdFlags"]?.jsonPrimitive?.content,
                vulkanCompiled = obj["vulkanCompiled"]?.jsonPrimitive?.booleanOrNull ?: false,
                openclCompiled = obj["openclCompiled"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }.getOrElse { err ->
            RuntimeAvailability(
                isAvailable = false,
                status = RuntimeAdapterStatus.UNAVAILABLE,
                detail = "Failed querying llama.cpp runtime info: ${err.message}",
                versionTag = backend.pinnedTag,
                commitSha = backend.pinnedCommit,
            )
        }
    }

    override suspend fun inspectModelMetadata(modelPath: String): Result<GgufMetadata> =
        withContext(dispatcher) {
            if (!backend.isNativeLoaded) {
                return@withContext Result.failure(unavailableException("inspectModelMetadata"))
            }
            val file = File(modelPath)
            if (!file.exists() || !file.isFile) {
                return@withContext Result.failure(IllegalArgumentException("Model file not found or not a regular file."))
            }
            runCatching {
                val raw = backend.inspectGgufMetadata(file.absolutePath)
                parseGgufMetadataJson(raw)
            }.fold(
                onSuccess = { meta ->
                    if (meta.ok) Result.success(meta)
                    else Result.failure(IllegalStateException(meta.error ?: "Invalid GGUF metadata."))
                },
                onFailure = { Result.failure(it) },
            )
        }

    override suspend fun loadModel(
        modelKey: String,
        modelPath: String,
        config: RuntimeLoadConfig,
    ): Result<LoadedModelHandle> = lifecycleMutex.withLock {
        withContext(dispatcher) {
            if (runtimeClosed.get()) {
                return@withContext Result.failure(IllegalStateException("LlamaCppRuntime is closed."))
            }
            if (!backend.isNativeLoaded) {
                return@withContext Result.failure(unavailableException("loadModel"))
            }
            val file = File(modelPath)
            if (!file.exists() || !file.isFile) {
                return@withContext Result.failure(
                    IllegalArgumentException("Cannot load model '$modelKey': file does not exist or is not readable."),
                )
            }
            val startMs = clockMs()
            val nativeHandle = try {
                backend.loadModel(
                    modelPath = file.absolutePath,
                    nCtx = config.nCtx,
                    nThreads = config.nThreads,
                    nBatch = config.nBatch,
                    useMmap = config.useMmap,
                    useMlock = config.useMlock,
                    nGpuLayers = config.nGpuLayers,
                )
            } catch (t: Throwable) {
                return@withContext Result.failure(
                    IllegalStateException("Native loadModel threw ${t.javaClass.simpleName}: ${t.message}", t),
                )
            }
            if (nativeHandle <= 0L) {
                val err = backend.getLastError().ifBlank { "Unknown native error loading GGUF model." }
                return@withContext Result.failure(
                    IllegalStateException("Failed to load model '$modelKey': $err"),
                )
            }
            val elapsedMs = (clockMs() - startMs).coerceAtLeast(0L)
            val memEstimate = runCatching {
                backend.getModelMemoryEstimateBytes(nativeHandle)
            }.getOrDefault(-1L).let { if (it > 0L) it else file.length() }

            val handle = LlamaCppModelHandle(
                handleId = nativeHandle,
                modelKey = modelKey,
                modelPath = file.absolutePath,
                config = config,
                estimatedMemoryBytes = memEstimate,
                loadedAtMs = clockMs(),
                coldLoadDurationMs = elapsedMs,
                backend = backend,
                onClosed = { id -> activeHandles.remove(id) },
            )
            activeHandles[nativeHandle] = handle
            Result.success(handle)
        }
    }

    override fun generateStream(
        handle: LoadedModelHandle,
        params: RuntimeGenerationParams,
    ): Flow<InferenceChunk> = callbackFlow {
        if (!backend.isNativeLoaded) {
            trySend(
                InferenceChunk.Failed(
                    SessionError.ModelLoadError(
                        modelKey = handle.modelKey,
                        message = unavailableMessage("generateStream"),
                    ),
                ),
            )
            close()
            return@callbackFlow
        }
        if (handle.isClosed || !activeHandles.containsKey(handle.handleId)) {
            trySend(
                InferenceChunk.Failed(
                    SessionError.NoModelLoadedError(
                        message = "Model handle for '${handle.modelKey}' is closed or no longer loaded.",
                    ),
                ),
            )
            close()
            return@callbackFlow
        }

        activeRequestToHandle[params.requestId] = handle.handleId
        val cancelledLocally = AtomicBoolean(false)
        val tokenCounter = AtomicInteger(0)

        val completionHandle = coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                cancelledLocally.set(true)
                if (!handle.isClosed && backend.isNativeLoaded) {
                    backend.requestCancel(handle.handleId)
                }
            }
        }

        val callback = object : LlamaCppNativeBridge.TokenStreamCallback {
            override fun onToken(token: String): Boolean {
                if (cancelledLocally.get() || handle.isClosed) {
                    return false
                }
                val idx = tokenCounter.getAndIncrement()
                val result = trySend(InferenceChunk.Token(text = token, index = idx))
                if (result.isClosed) {
                    cancelledLocally.set(true)
                    backend.requestCancel(handle.handleId)
                    return false
                }
                return true
            }

            override fun onStats(
                promptTokens: Int,
                generatedTokens: Int,
                ttftMs: Long,
                totalMs: Long,
            ) {
                val tps = if (generatedTokens > 0 && totalMs > 0L) {
                    val decodeWindowMs = if (ttftMs in 1 until totalMs) totalMs - ttftMs else totalMs
                    generatedTokens / (decodeWindowMs / 1000.0)
                } else {
                    null
                }
                trySend(
                    InferenceChunk.Stats(
                        modelKey = handle.modelKey,
                        promptTokens = promptTokens,
                        generatedTokens = generatedTokens,
                        ttftMs = ttftMs.takeIf { it >= 0L },
                        tokensPerSec = tps,
                        totalMs = totalMs.coerceAtLeast(0L),
                    ),
                )
            }
        }

        try {
            val statusCode = backend.generateStream(
                handle = handle.handleId,
                prompt = params.prompt,
                maxTokens = params.maxTokens,
                temperature = params.temperature,
                topP = params.topP,
                topK = params.topK,
                repeatPenalty = params.repeatPenalty,
                stopSequences = params.stopSequences.toTypedArray(),
                callback = callback,
            )

            when (statusCode) {
                LlamaCppNativeBridge.STATUS_OK -> trySend(InferenceChunk.Done)
                LlamaCppNativeBridge.STATUS_CANCELLED -> Unit
                LlamaCppNativeBridge.STATUS_CONTEXT_FULL -> trySend(
                    InferenceChunk.Failed(
                        SessionError.ContextOverflowError(
                            requiredTokens = params.maxTokens,
                            limitTokens = handle.config.nCtx,
                            message = "Model context limit (${handle.config.nCtx} tokens) reached during generation.",
                        ),
                    ),
                )
                else -> {
                    val err = backend.getLastError().ifBlank { "Native generation error (code=$statusCode)" }
                    trySend(
                        InferenceChunk.Failed(
                            SessionError.InferenceError(statusCode = statusCode, message = err),
                        ),
                    )
                }
            }
        } catch (ce: CancellationException) {
            cancelledLocally.set(true)
            backend.requestCancel(handle.handleId)
            throw ce
        } catch (t: Throwable) {
            trySend(
                InferenceChunk.Failed(
                    SessionError.InferenceError(
                        message = "Native inference failed: ${t.message ?: t.javaClass.simpleName}",
                    ),
                ),
            )
        } finally {
            completionHandle?.dispose()
            activeRequestToHandle.remove(params.requestId)
            close()
        }

        awaitClose {
            cancelledLocally.set(true)
            completionHandle?.dispose()
            activeRequestToHandle.remove(params.requestId)
            if (!handle.isClosed && backend.isNativeLoaded) {
                backend.requestCancel(handle.handleId)
            }
        }
    }.flowOn(dispatcher)

    override suspend fun estimateLoadedMemoryBytes(handle: LoadedModelHandle): Result<Long> =
        withContext(dispatcher) {
            if (!backend.isNativeLoaded) {
                return@withContext Result.failure(unavailableException("estimateLoadedMemoryBytes"))
            }
            if (handle.isClosed) {
                return@withContext Result.failure(IllegalStateException("Model handle is closed."))
            }
            val bytes = backend.getModelMemoryEstimateBytes(handle.handleId)
            if (bytes < 0L) {
                Result.failure(IllegalStateException("Invalid or unloaded native handle (${handle.handleId})."))
            } else {
                Result.success(bytes)
            }
        }

    override fun requestCancel(handle: LoadedModelHandle) {
        if (!handle.isClosed && backend.isNativeLoaded) {
            backend.requestCancel(handle.handleId)
        }
    }

    fun requestCancelByRequestId(requestId: String) {
        val handleId = activeRequestToHandle[requestId] ?: return
        val handle = activeHandles[handleId] ?: return
        requestCancel(handle)
    }

    override suspend fun unloadModel(handle: LoadedModelHandle) {
        lifecycleMutex.withLock {
            withContext(dispatcher) {
                handle.close()
            }
        }
    }

    fun activeHandleCount(): Int = activeHandles.size

    fun getLoadedHandles(): List<LoadedModelHandle> = activeHandles.values.toList()

    override fun close() {
        if (runtimeClosed.compareAndSet(false, true)) {
            val snapshot = activeHandles.values.toList()
            snapshot.forEach { runCatching { it.close() } }
            activeHandles.clear()
            activeRequestToHandle.clear()
            ownedExecutor?.close()
        }
    }

    private fun unavailableMessage(op: String): String =
        "llama.cpp native runtime is unavailable for '$op': " +
            (backend.loadError ?: "libskydive_llama.so is not loaded in this environment.")

    private fun unavailableException(op: String): IllegalStateException =
        IllegalStateException(unavailableMessage(op))

    private fun parseGgufMetadataJson(raw: String): GgufMetadata {
        val obj = json.parseToJsonElement(raw).jsonObject
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            return GgufMetadata(
                ok = false,
                error = obj["error"]?.jsonPrimitive?.content ?: "Unknown GGUF inspection error",
            )
        }
        return GgufMetadata(
            ok = true,
            ggufVersion = obj["ggufVersion"]?.jsonPrimitive?.intOrNull ?: 0,
            fileSizeBytes = obj["fileSizeBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
            architecture = obj["architecture"]?.jsonPrimitive?.content.orEmpty(),
            name = obj["name"]?.jsonPrimitive?.content.orEmpty(),
            author = obj["author"]?.jsonPrimitive?.content.orEmpty(),
            license = obj["license"]?.jsonPrimitive?.content.orEmpty(),
            fileType = obj["fileType"]?.jsonPrimitive?.intOrNull ?: -1,
            quantization = obj["quantization"]?.jsonPrimitive?.content ?: "UNKNOWN",
            contextLength = obj["contextLength"]?.jsonPrimitive?.intOrNull ?: 0,
            embeddingLength = obj["embeddingLength"]?.jsonPrimitive?.intOrNull ?: 0,
            blockCount = obj["blockCount"]?.jsonPrimitive?.intOrNull ?: 0,
            headCount = obj["headCount"]?.jsonPrimitive?.intOrNull ?: 0,
            headCountKv = obj["headCountKv"]?.jsonPrimitive?.intOrNull ?: 0,
            vocabSize = obj["vocabSize"]?.jsonPrimitive?.longOrNull ?: 0L,
            tensorCount = obj["tensorCount"]?.jsonPrimitive?.longOrNull ?: 0L,
            parameterCountEstimate = obj["parameterCountEstimate"]?.jsonPrimitive?.longOrNull ?: 0L,
            hasChatTemplate = obj["hasChatTemplate"]?.jsonPrimitive?.booleanOrNull ?: false,
            chatTemplateTruncated = obj["chatTemplateTruncated"]?.jsonPrimitive?.booleanOrNull ?: false,
            chatTemplate = obj["chatTemplate"]?.jsonPrimitive?.content?.takeIf { it != "null" },
        )
    }

    companion object {
        const val RUNTIME_ID: String = "llama-cpp-gguf"
    }
}
