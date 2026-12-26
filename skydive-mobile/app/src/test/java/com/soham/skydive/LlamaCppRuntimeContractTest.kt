package com.soham.skydive

import com.soham.skydive.benchmark.DiagnosticsExporter
import com.soham.skydive.compatibility.DeviceProfile
import com.soham.skydive.compatibility.DeviceThermalState
import com.soham.skydive.compatibility.RamClass
import com.soham.skydive.runtime.LlamaCppInferenceGateway
import com.soham.skydive.runtime.LlamaCppRuntime
import com.soham.skydive.runtime.NativeLlamaBackend
import com.soham.skydive.runtime.PlannedRuntimeAdapters
import com.soham.skydive.runtime.PlannedUnavailableRuntime
import com.soham.skydive.runtime.RuntimeAdapterStatus
import com.soham.skydive.runtime.RuntimeAvailability
import com.soham.skydive.runtime.RuntimeLoadConfig
import com.soham.skydive.runtime.LlamaCppNativeBridge
import com.soham.skydive.session.InferenceChunk
import com.soham.skydive.session.InferenceRequest
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LlamaCppRuntimeContractTest {

    private class UnavailableBackend : NativeLlamaBackend {
        override val isNativeLoaded: Boolean = false
        override val loadError: String = "libskydive_llama.so not present on host JVM"
        override val pinnedTag: String = "v1.2.0"
        override val pinnedCommit: String = "7b923e60af99239b876f33c192b736623ab573cf"

        override fun getRuntimeInfo(): String = error("Should not be called when unavailable")
        override fun inspectGgufMetadata(modelPath: String): String = error("Should not be called")
        override fun loadModel(
            modelPath: String,
            nCtx: Int,
            nThreads: Int,
            nBatch: Int,
            useMmap: Boolean,
            useMlock: Boolean,
            nGpuLayers: Int,
        ): Long = error("Should not be called")

        override fun getLastError(): String = loadError
        override fun getModelMemoryEstimateBytes(handle: Long): Long = -1L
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
        ): Int = error("Should not be called")

        override fun requestCancel(handle: Long) = Unit
        override fun freeModel(handle: Long) = Unit
    }

    @Test
    fun reportsHonestUnavailableErrorAndNeverFakesAiText() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = LlamaCppRuntime(backend = UnavailableBackend(), inferenceDispatcher = dispatcher)

        val availability = runtime.checkAvailability()
        assertFalse(availability.isAvailable)
        assertEquals(RuntimeAdapterStatus.UNAVAILABLE, availability.status)
        assertTrue(availability.detail.contains("not present"))

        val tempModel = File.createTempFile("dummy", ".gguf").apply { deleteOnExit() }
        val loadRes = runtime.loadModel("m1", tempModel.absolutePath, RuntimeLoadConfig())
        assertTrue(loadRes.isFailure)
        assertTrue(loadRes.exceptionOrNull()?.message?.contains("unavailable", ignoreCase = true) == true)

        val gateway = LlamaCppInferenceGateway(runtime)
        assertFalse(gateway.hasLoadedModel())
        val chunks = gateway.generate(InferenceRequest(prompt = "Hello")).toList()
        assertEquals(1, chunks.size)
        assertTrue("Expected Failed chunk, got $chunks", chunks.first() is InferenceChunk.Failed)
        runtime.close()
    }

    @Test
    fun defaultJvmBridgeHandlesMissingNativeLibraryGracefully() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = LlamaCppRuntime(inferenceDispatcher = dispatcher)
        val availability = runtime.checkAvailability()
        // On host JVM unit tests, libskydive_llama.so is absent — must report cleanly without crashing.
        if (!LlamaCppNativeBridge.isNativeLoaded) {
            assertFalse(availability.isAvailable)
            assertEquals(RuntimeAdapterStatus.UNAVAILABLE, availability.status)
        }
        runtime.close()
    }

    @Test
    fun plannedAdaptersAreHonestAndThrowUnsupportedOperationException() = runTest {
        for (desc in PlannedRuntimeAdapters.ALL) {
            assertFalse(desc.isAvailable)
            assertEquals(RuntimeAdapterStatus.PLANNED, desc.status)

            val stub = PlannedUnavailableRuntime(desc)
            assertFalse(stub.checkAvailability().isAvailable)
            assertTrue(stub.inspectModelMetadata("/tmp/x").exceptionOrNull() is UnsupportedOperationException)
            assertTrue(stub.loadModel("k", "/tmp/x", RuntimeLoadConfig()).exceptionOrNull() is UnsupportedOperationException)
            stub.close()
        }
    }

    @Test
    fun diagnosticsExporterRedactsPathsTokensAndPrivateFilenames() {
        val exporter = DiagnosticsExporter(clockMs = { 12345L })
        val profile = DeviceProfile(
            manufacturer = "Test",
            model = "Device",
            sdkInt = 35,
            supportedAbis = listOf("arm64-v8a"),
            cpuCores = 8,
            totalRamBytes = 4L * 1024 * 1024 * 1024,
            availableRamBytes = 2L * 1024 * 1024 * 1024,
            systemLowMemory = false,
            systemLowMemoryThresholdBytes = 128L * 1024 * 1024,
            freeStorageBytes = 10L * 1024 * 1024 * 1024,
            totalStorageBytes = 64L * 1024 * 1024 * 1024,
            ramClass = RamClass.RAM_4GB,
            thermalState = DeviceThermalState.NORMAL,
        )
        val exported = exporter.exportJson(
            deviceProfile = profile,
            runtimeAvailability = RuntimeAvailability(false, RuntimeAdapterStatus.UNAVAILABLE, "Missing /data/user/0/secret/model.gguf"),
            loadedModelKeys = listOf("private-chat.gguf"),
            recentErrors = listOf("Authorization: Bearer sk-1234567890abcdef1234567890 at /data/local/tmp/foo"),
        )
        assertFalse(exported.contains("/data/user/0/secret"))
        assertFalse(exported.contains("sk-1234567890abcdef1234567890"))
        assertFalse(exported.contains("private-chat.gguf"))
        assertTrue(exported.contains("[REDACTED"))
    }
}
