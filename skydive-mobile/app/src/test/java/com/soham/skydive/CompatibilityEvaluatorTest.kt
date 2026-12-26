package com.soham.skydive

import com.soham.skydive.compatibility.CompatibilityEvaluator
import com.soham.skydive.compatibility.CompatibilityStatus
import com.soham.skydive.compatibility.ConfidenceLabel
import com.soham.skydive.compatibility.DeviceProfile
import com.soham.skydive.compatibility.DeviceProfiler
import com.soham.skydive.compatibility.DeviceThermalState
import com.soham.skydive.compatibility.MemoryBudgetEstimator
import com.soham.skydive.compatibility.ModelCandidate
import com.soham.skydive.runtime.GgufMetadata
import com.soham.skydive.runtime.InferenceRuntime
import com.soham.skydive.runtime.LoadedModelHandle
import com.soham.skydive.runtime.RuntimeAdapterDescriptor
import com.soham.skydive.runtime.RuntimeAdapterRegistry
import com.soham.skydive.runtime.RuntimeAdapterStatus
import com.soham.skydive.runtime.RuntimeAvailability
import com.soham.skydive.runtime.RuntimeCapability
import com.soham.skydive.runtime.RuntimeGenerationParams
import com.soham.skydive.runtime.RuntimeLoadConfig
import com.soham.skydive.session.InferenceChunk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityEvaluatorTest {

    private val estimator = MemoryBudgetEstimator()
    private val evaluator = CompatibilityEvaluator(estimator)
    private val mib = MemoryBudgetEstimator.MiB
    private val gib = MemoryBudgetEstimator.GiB

    private class FakeAvailableRuntime(
        supportedAbis: Set<String> = setOf("arm64-v8a", "x86_64"),
    ) : InferenceRuntime {
        override val descriptor = RuntimeAdapterDescriptor(
            runtimeId = "fake-llama",
            displayName = "Fake llama.cpp",
            version = "test",
            pinnedCommit = "abc",
            licenseNotice = "MIT",
            provenanceNote = "test",
            supportedFormats = setOf("gguf"),
            supportedArchitectures = setOf("*"),
            supportedAbis = supportedAbis,
            capabilities = setOf(RuntimeCapability.TEXT_GENERATION),
            status = RuntimeAdapterStatus.AVAILABLE,
            isAvailable = true,
        )

        override fun checkAvailability() = RuntimeAvailability(true, RuntimeAdapterStatus.AVAILABLE, "ok")
        override suspend fun inspectModelMetadata(modelPath: String) = Result.failure<GgufMetadata>(NotImplementedError())
        override suspend fun loadModel(modelKey: String, modelPath: String, config: RuntimeLoadConfig) =
            Result.failure<LoadedModelHandle>(NotImplementedError())
        override fun generateStream(handle: LoadedModelHandle, params: RuntimeGenerationParams): Flow<InferenceChunk> = emptyFlow()
        override suspend fun estimateLoadedMemoryBytes(handle: LoadedModelHandle) = Result.success(0L)
        override fun requestCancel(handle: LoadedModelHandle) = Unit
        override suspend fun unloadModel(handle: LoadedModelHandle) = Unit
        override fun close() = Unit
    }

    private fun device(
        totalRamBytes: Long,
        availRamBytes: Long,
        abis: List<String> = listOf("arm64-v8a"),
        cpuCores: Int = 8,
        thermal: DeviceThermalState = DeviceThermalState.NORMAL,
    ) = DeviceProfile(
        manufacturer = "Test",
        model = "Phone",
        sdkInt = 35,
        supportedAbis = abis,
        cpuCores = cpuCores,
        totalRamBytes = totalRamBytes,
        availableRamBytes = availRamBytes,
        systemLowMemory = false,
        systemLowMemoryThresholdBytes = 128L * mib,
        freeStorageBytes = 40L * gib,
        totalStorageBytes = 128L * gib,
        ramClass = DeviceProfiler.classifyRam(totalRamBytes),
        thermalState = thermal,
        confidence = ConfidenceLabel.MEASURED,
    )

    @Test
    fun incompatibleOnAbiMismatch() {
        val registry = RuntimeAdapterRegistry(listOf(FakeAvailableRuntime(supportedAbis = setOf("arm64-v8a"))))
        val x86Device = device(totalRamBytes = 8L * gib, availRamBytes = 5L * gib, abis = listOf("armeabi-v7a"))
        val candidate = ModelCandidate(modelKey = "small-gguf", format = "gguf", fileSizeBytes = 400L * mib)
        val budget = estimator.calculateLiveBudget(x86Device)

        val assessment = evaluator.evaluate(candidate, x86Device, budget, registry)
        assertEquals(CompatibilityStatus.INCOMPATIBLE, assessment.status)
        assertTrue(assessment.reasons.any { it.contains("runtime", ignoreCase = true) || it.contains("ABI", ignoreCase = true) })
    }

    @Test
    fun incompatibleOnPlannedFormatLitertOrOnnx() {
        val registry = RuntimeAdapterRegistry(listOf(FakeAvailableRuntime()))
        val dev = device(totalRamBytes = 8L * gib, availRamBytes = 5L * gib)
        val budget = estimator.calculateLiveBudget(dev)

        val litert = evaluator.evaluate(
            ModelCandidate(modelKey = "gemma-litert", format = "litertlm", fileSizeBytes = 800L * mib),
            dev,
            budget,
            registry,
        )
        assertEquals(CompatibilityStatus.INCOMPATIBLE, litert.status)
        assertTrue(litert.reasons.any { it.contains("planned", ignoreCase = true) })

        val onnx = evaluator.evaluate(
            ModelCandidate(modelKey = "whisper-onnx", format = "onnx", fileSizeBytes = 200L * mib),
            dev,
            budget,
            registry,
        )
        assertEquals(CompatibilityStatus.INCOMPATIBLE, onnx.status)
    }

    @Test
    fun recommendsSafeLowContextOn2GbAndLargerOn8GbWithoutMlock() {
        val registry = RuntimeAdapterRegistry(listOf(FakeAvailableRuntime()))
        val dev2g = device(totalRamBytes = 2L * gib, availRamBytes = 1_400L * mib, cpuCores = 4)
        val dev8g = device(totalRamBytes = 8L * gib, availRamBytes = 5_500L * mib, cpuCores = 8)

        val candidate = ModelCandidate(
            modelKey = "tiny-q4",
            format = "gguf",
            fileSizeBytes = 350L * mib,
            contextLength = 8192,
            nLayers = 22,
            nEmbd = 1024,
            headCount = 8,
            headCountKv = 2,
            measuredModelBytes = 350L * mib,
            isMetadataMeasured = true,
        )

        val a2g = evaluator.evaluate(candidate, dev2g, estimator.calculateLiveBudget(dev2g), registry)
        val a8g = evaluator.evaluate(candidate, dev8g, estimator.calculateLiveBudget(dev8g), registry)

        assertEquals(CompatibilityStatus.CONDITIONAL, a2g.status)
        assertEquals(CompatibilityStatus.COMPATIBLE, a8g.status)
        assertTrue(a2g.recommendedConfig.nCtx < a8g.recommendedConfig.nCtx)
        assertFalse(a2g.recommendedConfig.useMlock)
        assertFalse(a8g.recommendedConfig.useMlock)
        assertEquals(ConfidenceLabel.MEASURED, a8g.confidence)
    }

    @Test
    fun reportsEstimateConfidenceWhenModelMetadataUnmeasured() {
        val registry = RuntimeAdapterRegistry(listOf(FakeAvailableRuntime()))
        val dev8g = device(totalRamBytes = 8L * gib, availRamBytes = 5_500L * mib)
        val candidate = ModelCandidate(
            modelKey = "unmeasured-q4",
            format = "gguf",
            fileSizeBytes = 600L * mib,
            isMetadataMeasured = false,
        )

        val assessment = evaluator.evaluate(candidate, dev8g, estimator.calculateLiveBudget(dev8g), registry)
        assertEquals(CompatibilityStatus.COMPATIBLE, assessment.status)
        assertEquals(ConfidenceLabel.ESTIMATE, assessment.confidence)
    }
}
