package com.soham.skydive

import com.soham.skydive.compatibility.ConfidenceLabel
import com.soham.skydive.compatibility.DeviceProfile
import com.soham.skydive.compatibility.DeviceProfiler
import com.soham.skydive.compatibility.DeviceThermalState
import com.soham.skydive.compatibility.MemoryBudgetEstimator
import com.soham.skydive.compatibility.ModelMemorySpec
import com.soham.skydive.compatibility.RamClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryBudgetEstimatorTest {

    private val estimator = MemoryBudgetEstimator()
    private val mib = MemoryBudgetEstimator.MiB
    private val gib = MemoryBudgetEstimator.GiB

    private fun profile(
        totalRamBytes: Long,
        availableRamBytes: Long,
        lowMemory: Boolean = false,
        thresholdBytes: Long = 128L * mib,
        confidence: ConfidenceLabel = ConfidenceLabel.MEASURED,
    ): DeviceProfile = DeviceProfile(
        manufacturer = "TestOEM",
        model = "TestDevice",
        sdkInt = 35,
        supportedAbis = listOf("arm64-v8a"),
        cpuCores = 8,
        totalRamBytes = totalRamBytes,
        availableRamBytes = availableRamBytes,
        systemLowMemory = lowMemory,
        systemLowMemoryThresholdBytes = thresholdBytes,
        freeStorageBytes = 32L * gib,
        totalStorageBytes = 128L * gib,
        ramClass = DeviceProfiler.classifyRam(totalRamBytes),
        thermalState = DeviceThermalState.NORMAL,
        confidence = confidence,
    )

    @Test
    fun workingSetMatchesExactSumFormula() {
        val device = profile(totalRamBytes = 6L * gib, availableRamBytes = 3_500L * mib)
        val spec = ModelMemorySpec(
            modelFileSizeBytes = 900L * mib,
            nCtx = 2048,
            nBatch = 256,
            nLayers = 24,
            nEmbd = 1536,
            headCount = 12,
            headCountKv = 2,
            useMmap = true,
            isMetadataMeasured = true,
            measuredModelBytes = 900L * mib,
        )

        val breakdown = estimator.estimateWorkingSet(spec, device)
        val expectedPeak = breakdown.modelWeightsBytes +
            breakdown.kvCacheBytes +
            breakdown.runtimeOverheadBytes +
            breakdown.scratchBuffersBytes +
            breakdown.appUiAndStateBytes +
            breakdown.safetyHeadroomBytes

        assertEquals(expectedPeak, breakdown.peakWorkingSetBytes)
        assertEquals(ConfidenceLabel.MEASURED, breakdown.confidence)
    }

    @Test
    fun kvCacheScalesLinearlyWithContextLengthAndReportsEstimateWhenDimsMissing() {
        val specShort = ModelMemorySpec(modelFileSizeBytes = 800L * mib, nCtx = 512)
        val specLong = ModelMemorySpec(modelFileSizeBytes = 800L * mib, nCtx = 2048)

        val (kvShort, measuredShort) = estimator.estimateKvCacheBytes(specShort)
        val (kvLong, measuredLong) = estimator.estimateKvCacheBytes(specLong)

        assertFalse(measuredShort)
        assertFalse(measuredLong)
        assertEquals(kvShort * 4L, kvLong)
    }

    @Test
    fun lowMemoryDeviceRejectsOversizedModelBudget() {
        val lowRamDevice = profile(
            totalRamBytes = 2L * gib,
            availableRamBytes = 750L * mib,
        )
        val budget = estimator.calculateLiveBudget(lowRamDevice)
        val spec = ModelMemorySpec(
            modelFileSizeBytes = 1_500L * mib,
            nCtx = 2048,
            nLayers = 28,
            nEmbd = 2048,
        )
        val breakdown = estimator.estimateWorkingSet(spec, lowRamDevice)

        assertEquals(RamClass.RAM_2GB, lowRamDevice.ramClass)
        assertFalse(budget.canFit(breakdown.peakWorkingSetBytes))
        assertTrue(budget.remainingBudgetBytes < breakdown.peakWorkingSetBytes)
    }

    @Test
    fun systemLowMemoryFlagZeroesUsableModelBudget() {
        val device = profile(
            totalRamBytes = 8L * gib,
            availableRamBytes = 4L * gib,
            lowMemory = true,
        )
        val budget = estimator.calculateLiveBudget(device)
        assertEquals(0L, budget.usableForModelsBytes)
        assertEquals(0L, budget.remainingBudgetBytes)
        assertFalse(budget.canFit(1L))
    }

    @Test
    fun classifyRamUsesPhysicalBoundariesConservatively() {
        assertEquals(RamClass.RAM_2GB, DeviceProfiler.classifyRam((2.0 * gib).toLong()))
        assertEquals(RamClass.RAM_4GB, DeviceProfiler.classifyRam((3.6 * gib).toLong()))
        assertEquals(RamClass.RAM_6GB, DeviceProfiler.classifyRam((5.5 * gib).toLong()))
        assertEquals(RamClass.RAM_8GB_PLUS, DeviceProfiler.classifyRam((7.4 * gib).toLong()))
    }
}
