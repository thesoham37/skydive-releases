package com.soham.skydive.benchmark

import com.soham.skydive.compatibility.DeviceProfiler
import com.soham.skydive.runtime.InferenceRuntime
import com.soham.skydive.runtime.LoadedModelHandle
import com.soham.skydive.runtime.RuntimeGenerationParams
import com.soham.skydive.session.InferenceChunk
import com.soham.skydive.storage.BenchmarkDao
import com.soham.skydive.storage.BenchmarkEntity
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

data class BenchmarkConfig(
    val prompt: String = "Respond briefly with OK.",
    val maxTokens: Int = 24,
    val temperature: Float = 0.0f,
    val timeoutMs: Long = 60_000L,
    val warmLoadMs: Long? = null,
)

data class BenchmarkRunResult(
    val entity: BenchmarkEntity,
    val generatedTokenCount: Int,
    val errorDetail: String? = null,
)

/**
 * Runs real bounded test inference against a loaded [LoadedModelHandle] and persists a
 * [BenchmarkEntity].
 *
 * Honesty invariant: `isMeasured = true` is set ONLY when real native inference executed
 * against a loaded model and produced real timing/token measurements. If the native runtime
 * is unavailable or inference fails/times out, the record honestly sets `passed = false`
 * (and `isMeasured = false` when no native inference actually ran).
 */
class BenchmarkHarness(
    private val runtime: InferenceRuntime,
    private val deviceProfiler: DeviceProfiler,
    private val benchmarkDao: BenchmarkDao? = null,
    private val latencyTracker: LatencyTracker? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { encodeDefaults = true }

    suspend fun runBoundedBenchmark(
        handle: LoadedModelHandle,
        config: BenchmarkConfig = BenchmarkConfig(),
    ): BenchmarkRunResult {
        val deviceProfile = deviceProfiler.snapshot()
        val deviceInfoJson = json.encodeToString(deviceProfile)
        val testConfigJson = buildJsonObject {
            put("nCtx", handle.config.nCtx)
            put("nThreads", handle.config.nThreads)
            put("nBatch", handle.config.nBatch)
            put("useMmap", handle.config.useMmap)
            put("useMlock", handle.config.useMlock)
            put("maxTokens", config.maxTokens)
            put("promptChars", config.prompt.length)
            put("thermalState", deviceProfile.thermalState.name)
        }.toString()

        val availability = runtime.checkAvailability()
        if (!availability.isAvailable) {
            val entity = BenchmarkEntity(
                modelKey = handle.modelKey,
                runtimeId = runtime.descriptor.runtimeId,
                deviceInfoJson = deviceInfoJson,
                coldLoadMs = handle.coldLoadDurationMs.takeIf { it > 0L },
                warmLoadMs = config.warmLoadMs,
                testConfigJson = testConfigJson,
                passed = false,
                failureReason = "Runtime unavailable: ${availability.detail}",
                isMeasured = false,
                recordedAt = clockMs(),
            )
            benchmarkDao?.insert(entity)
            return BenchmarkRunResult(entity, generatedTokenCount = 0, errorDetail = entity.failureReason)
        }

        if (handle.isClosed) {
            val entity = BenchmarkEntity(
                modelKey = handle.modelKey,
                runtimeId = runtime.descriptor.runtimeId,
                deviceInfoJson = deviceInfoJson,
                testConfigJson = testConfigJson,
                passed = false,
                failureReason = "Model handle is closed.",
                isMeasured = false,
                recordedAt = clockMs(),
            )
            benchmarkDao?.insert(entity)
            return BenchmarkRunResult(entity, generatedTokenCount = 0, errorDetail = entity.failureReason)
        }

        val submitMs = clockMs()
        var firstTokenMs: Long? = null
        var generatedTokens = 0
        var statsTtftMs: Long? = null
        var statsTps: Double? = null
        var errorMsg: String? = null
        var completedOk = false

        val params = RuntimeGenerationParams(
            requestId = "bench-${UUID.randomUUID()}",
            prompt = config.prompt,
            maxTokens = config.maxTokens,
            temperature = config.temperature,
            topP = 1.0f,
            topK = 1,
            repeatPenalty = 1.0f,
        )

        val finishedInTime = withTimeoutOrNull(config.timeoutMs) {
            runtime.generateStream(handle, params).collect { chunk ->
                when (chunk) {
                    is InferenceChunk.Token -> {
                        if (firstTokenMs == null) {
                            firstTokenMs = clockMs()
                        }
                        generatedTokens++
                    }
                    is InferenceChunk.Stats -> {
                        statsTtftMs = chunk.ttftMs
                        statsTps = chunk.tokensPerSec
                        if (chunk.generatedTokens > generatedTokens) {
                            generatedTokens = chunk.generatedTokens
                        }
                    }
                    is InferenceChunk.Failed -> {
                        errorMsg = chunk.error.message
                    }
                    InferenceChunk.Done -> {
                        completedOk = true
                    }
                    is InferenceChunk.Loading, is InferenceChunk.Proposal -> Unit
                }
            }
            true
        }

        val finishedMs = clockMs()
        if (finishedInTime == null) {
            runtime.requestCancel(handle)
            errorMsg = "Benchmark timed out after ${config.timeoutMs} ms."
        }

        val measuredPeakBytes = runtime.estimateLoadedMemoryBytes(handle)
            .getOrDefault(handle.estimatedMemoryBytes)
            .takeIf { it > 0L }

        val ttftMs = statsTtftMs?.toDouble()
            ?: firstTokenMs?.let { (it - submitMs).coerceAtLeast(0L).toDouble() }
        val totalMs = (finishedMs - submitMs).coerceAtLeast(1L)
        val tps = statsTps ?: if (generatedTokens > 0) {
            generatedTokens / (totalMs / 1000.0)
        } else {
            null
        }

        val actuallyRan = generatedTokens > 0 || (completedOk && errorMsg == null)
        val passed = completedOk && errorMsg == null && generatedTokens > 0

        if (actuallyRan) {
            val profileKey = "${deviceProfile.ramClass.name}_${deviceProfile.primaryAbi.ifBlank { "unknown" }}"
            latencyTracker?.record(
                modelKey = handle.modelKey,
                deviceProfileKey = profileKey,
                trace = LatencyTraceSnapshot(
                    t0UserSubmitMs = submitMs,
                    t1InputReceivedMs = submitMs,
                    t5ModelFirstTokenMs = firstTokenMs,
                    t11TaskCompletedMs = finishedMs,
                ),
            )
        }

        val entity = BenchmarkEntity(
            modelKey = handle.modelKey,
            runtimeId = runtime.descriptor.runtimeId,
            deviceInfoJson = deviceInfoJson,
            ttftMs = ttftMs,
            tokensPerSec = tps,
            peakMemoryBytes = measuredPeakBytes,
            coldLoadMs = handle.coldLoadDurationMs.takeIf { it > 0L },
            warmLoadMs = config.warmLoadMs,
            testConfigJson = testConfigJson,
            passed = passed,
            failureReason = errorMsg,
            isMeasured = actuallyRan,
            recordedAt = finishedMs,
        )
        benchmarkDao?.insert(entity)

        return BenchmarkRunResult(
            entity = entity,
            generatedTokenCount = generatedTokens,
            errorDetail = errorMsg,
        )
    }
}
