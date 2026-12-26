package com.soham.skydive.runtime

/**
 * Low-level JNI bridge to the pinned native llama.cpp runtime (`libskydive_llama.so`).
 *
 * Designed to fail gracefully on host JVM unit tests or unsupported ABIs where the native
 * shared library is absent: inspect [isNativeLoaded] and [loadError] before invoking native calls.
 */
object LlamaCppNativeBridge {

    const val STATUS_OK: Int = 0
    const val STATUS_CANCELLED: Int = 1
    const val STATUS_CONTEXT_FULL: Int = 2

    const val STATUS_ERROR_INVALID_HANDLE: Int = -1
    const val STATUS_ERROR_INVALID_ARG: Int = -2
    const val STATUS_ERROR_BUSY: Int = -3
    const val STATUS_ERROR_DECODE: Int = -4
    const val STATUS_ERROR_CALLBACK: Int = -5
    const val STATUS_ERROR_TOKENIZE: Int = -6
    const val STATUS_ERROR_INTERNAL: Int = -7

    const val PINNED_LLAMA_TAG: String = "v1.2.0"
    const val PINNED_LLAMA_COMMIT: String = "7b923e60af99239b876f33c192b736623ab573cf"

    /**
     * Streaming callback invoked synchronously on the calling inference thread.
     *
     * @return `true` to continue generating, `false` to request cooperative cancellation.
     */
    interface TokenStreamCallback {
        fun onToken(token: String): Boolean
        fun onStats(
            promptTokens: Int,
            generatedTokens: Int,
            ttftMs: Long,
            totalMs: Long,
        )
    }

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var libraryLoadError: String? = null

    init {
        try {
            System.loadLibrary("skydive_llama")
            loaded = true
        } catch (t: UnsatisfiedLinkError) {
            loaded = false
            libraryLoadError = t.message ?: "Unable to load native library skydive_llama"
        } catch (t: SecurityException) {
            loaded = false
            libraryLoadError = t.message ?: "SecurityException loading skydive_llama"
        }
    }

    val isNativeLoaded: Boolean
        get() = loaded

    val loadError: String?
        get() = libraryLoadError

    fun availabilitySummary(): String =
        if (loaded) {
            "AVAILABLE (libskydive_llama.so loaded; llama.cpp $PINNED_LLAMA_TAG @ ${PINNED_LLAMA_COMMIT.take(12)})"
        } else {
            "UNAVAILABLE (${libraryLoadError ?: "unknown error"})"
        }

    /** Returns JSON runtime provenance, ABI, compiler, SIMD, and backend flags. */
    @JvmStatic
    external fun nativeGetRuntimeInfo(): String

    /**
     * Inspects GGUF header metadata without allocating or loading model weights.
     * Returns a JSON object containing `ok`, architecture, contextLength, vocabSize,
     * parameterCountEstimate, quantization, embeddingLength, blockCount, chatTemplate, etc.
     */
    @JvmStatic
    external fun nativeInspectGgufMetadata(modelPath: String): String

    /**
     * Loads a GGUF model and creates an inference context.
     * Returns an opaque positive handle (> 0) on success, or `0L` on failure (check [nativeGetLastError]).
     */
    @JvmStatic
    external fun nativeLoadModel(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nBatch: Int,
        useMmap: Boolean,
        useMlock: Boolean,
        nGpuLayers: Int,
    ): Long

    /** Returns the thread-local error message from the last native call on this thread. */
    @JvmStatic
    external fun nativeGetLastError(): String

    /**
     * Best-effort total memory estimate in bytes (model weights + KV cache + compute buffer).
     * Returns `-1L` if the handle is invalid or already freed.
     */
    @JvmStatic
    external fun nativeGetModelMemoryEstimateBytes(handle: Long): Long

    /**
     * Streams generated tokens to [callback]. Thread-safe against [nativeRequestCancel] and
     * [nativeFreeModel] on other threads; returns [STATUS_ERROR_BUSY] if called concurrently
     * on the same handle.
     *
     * Status codes: `0=OK`, `1=CANCELLED`, `2=CONTEXT_FULL`, `<0=ERROR`.
     */
    @JvmStatic
    external fun nativeGenerateStream(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        stopSequences: Array<String>,
        callback: TokenStreamCallback,
    ): Int

    /** Sets the atomic cancellation flag for [handle] so prompt eval and decoding stop promptly. */
    @JvmStatic
    external fun nativeRequestCancel(handle: Long)

    /**
     * Deterministically detaches and schedules release of [handle]. Safe to call multiple times
     * (idempotent) and safe while [nativeGenerateStream] is unwinding.
     */
    @JvmStatic
    external fun nativeFreeModel(handle: Long)
}
