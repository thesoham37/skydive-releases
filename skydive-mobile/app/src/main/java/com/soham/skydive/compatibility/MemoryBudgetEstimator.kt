package com.soham.skydive.compatibility

import kotlinx.serialization.Serializable
import kotlin.math.ceil

/**
 * Input parameters describing a model's memory footprint geometry.
 * Fields may come from exact GGUF metadata or conservative estimates.
 */
@Serializable
data class ModelMemorySpec(
    val modelFileSizeBytes: Long,
    val nCtx: Int,
    val nBatch: Int = 256,
    val nLayers: Int = 0,
    val nEmbd: Int = 0,
    val headCount: Int = 0,
    val headCountKv: Int = 0,
    val parameterCountEstimate: Long = 0L,
    val useMmap: Boolean = true,
    val kvCacheBytesPerElement: Int = 2, // FP16 conservative default
    val measuredModelBytes: Long? = null,
    val isMetadataMeasured: Boolean = false,
)

/**
 * Full breakdown of the Master Prompt working-set formula:
 * `peakWorkingSet = modelWeights + kvCache + runtimeOverhead + scratchBuffers + appUiAndState + safetyHeadroom`
 */
@Serializable
data class MemoryWorkingSetBreakdown(
    val modelWeightsBytes: Long,
    val kvCacheBytes: Long,
    val runtimeOverheadBytes: Long,
    val scratchBuffersBytes: Long,
    val appUiAndStateBytes: Long,
    val safetyHeadroomBytes: Long,
    val confidence: ConfidenceLabel,
    val notes: List<String> = emptyList(),
) {
    val peakWorkingSetBytes: Long
        get() = modelWeightsBytes +
            kvCacheBytes +
            runtimeOverheadBytes +
            scratchBuffersBytes +
            appUiAndStateBytes +
            safetyHeadroomBytes
}

@Serializable
data class LiveMemoryBudget(
    val totalRamBytes: Long,
    val liveAvailableRamBytes: Long,
    val systemThresholdBytes: Long,
    val osReserveBytes: Long,
    val usableForModelsBytes: Long,
    val currentlyReservedBytes: Long,
    val remainingBudgetBytes: Long,
    val ramClass: RamClass,
    val confidence: ConfidenceLabel,
) {
    fun canFit(requiredBytes: Long): Boolean = requiredBytes in 0..remainingBudgetBytes
}

/**
 * Conservative memory estimator implementing the Master Prompt working-set formula:
 * `peakWorkingSet = modelWeights + kvCache + runtimeOverhead + scratchBuffers + appUiAndState + safetyHeadroom`
 *
 * Always calculates usable budget from LIVE available memory (never static marketing tables
 * and never virtual RAM / memory extension).
 */
class MemoryBudgetEstimator {

    fun calculateLiveBudget(
        deviceProfile: DeviceProfile,
        currentlyReservedBytes: Long = 0L,
    ): LiveMemoryBudget {
        val reserved = currentlyReservedBytes.coerceAtLeast(0L)
        val osReserve = when (deviceProfile.ramClass) {
            RamClass.RAM_2GB -> maxOf(deviceProfile.systemLowMemoryThresholdBytes, 384L * MiB)
            RamClass.RAM_4GB -> maxOf(deviceProfile.systemLowMemoryThresholdBytes, 640L * MiB)
            RamClass.RAM_6GB -> maxOf(deviceProfile.systemLowMemoryThresholdBytes, 896L * MiB)
            RamClass.RAM_8GB_PLUS -> maxOf(deviceProfile.systemLowMemoryThresholdBytes, 1024L * MiB)
        }
        val capRatio = when (deviceProfile.ramClass) {
            RamClass.RAM_2GB -> 0.55
            RamClass.RAM_4GB -> 0.65
            RamClass.RAM_6GB -> 0.70
            RamClass.RAM_8GB_PLUS -> 0.75
        }

        val liveAfterOsReserve = (deviceProfile.availableRamBytes - osReserve).coerceAtLeast(0L)
        val totalCapped = (deviceProfile.totalRamBytes * capRatio).toLong().coerceAtLeast(0L)
        val usable = if (deviceProfile.systemLowMemory) {
            0L
        } else {
            minOf(liveAfterOsReserve, totalCapped)
        }
        val remaining = (usable - reserved).coerceAtLeast(0L)

        return LiveMemoryBudget(
            totalRamBytes = deviceProfile.totalRamBytes,
            liveAvailableRamBytes = deviceProfile.availableRamBytes,
            systemThresholdBytes = deviceProfile.systemLowMemoryThresholdBytes,
            osReserveBytes = osReserve,
            usableForModelsBytes = usable,
            currentlyReservedBytes = reserved,
            remainingBudgetBytes = remaining,
            ramClass = deviceProfile.ramClass,
            confidence = deviceProfile.confidence,
        )
    }

    fun estimateWorkingSet(
        spec: ModelMemorySpec,
        deviceProfile: DeviceProfile,
    ): MemoryWorkingSetBreakdown {
        val notes = mutableListOf<String>()
        val isMeasuredWeights = spec.measuredModelBytes != null && spec.measuredModelBytes > 0L

        val rawWeights = when {
            isMeasuredWeights -> spec.measuredModelBytes!!
            spec.modelFileSizeBytes > 0L -> spec.modelFileSizeBytes
            spec.parameterCountEstimate > 0L -> (spec.parameterCountEstimate * 0.65).toLong() // ~Q4_K_M conservative
            else -> 0L
        }

        // With mmap, resident pages are still conservatively budgeted at a high fraction because
        // inference touches nearly all weight tensors and Android LMK kills based on RSS/anon + pressure.
        val modelWeightsBytes = if (spec.useMmap) {
            (rawWeights * 0.90).toLong().also {
                notes += "mmap enabled: conservatively budgeting 90% of weights for active RSS"
            }
        } else {
            rawWeights.also {
                notes += "mmap disabled: budgeting 100% of weights in RAM"
            }
        }

        val (kvCacheBytes, kvMeasured) = estimateKvCacheBytes(spec, notes)

        val runtimeOverheadBytes = when (deviceProfile.ramClass) {
            RamClass.RAM_2GB -> 72L * MiB
            RamClass.RAM_4GB -> 96L * MiB
            RamClass.RAM_6GB -> 112L * MiB
            RamClass.RAM_8GB_PLUS -> 128L * MiB
        }

        // Compute graph / prompt eval scratch buffers scale with batch size and hidden dim.
        val effectiveEmbd = if (spec.nEmbd > 0) spec.nEmbd.toLong() else estimateHiddenDim(spec.modelFileSizeBytes)
        val scratchFromBatch = spec.nBatch.coerceAtLeast(32).toLong() * effectiveEmbd * 16L
        val scratchBuffersBytes = maxOf(24L * MiB, scratchFromBatch).coerceAtMost(256L * MiB)

        val appUiAndStateBytes = when (deviceProfile.ramClass) {
            RamClass.RAM_2GB -> 110L * MiB
            RamClass.RAM_4GB -> 140L * MiB
            RamClass.RAM_6GB -> 160L * MiB
            RamClass.RAM_8GB_PLUS -> 180L * MiB
        }

        // Headroom grows with model size + baseline floor to survive GC spikes and thermal throttling.
        val dynamicHeadroom = ((modelWeightsBytes + kvCacheBytes) * 0.12).toLong()
        val floorHeadroom = when (deviceProfile.ramClass) {
            RamClass.RAM_2GB -> 128L * MiB
            RamClass.RAM_4GB -> 192L * MiB
            RamClass.RAM_6GB -> 256L * MiB
            RamClass.RAM_8GB_PLUS -> 320L * MiB
        }
        val safetyHeadroomBytes = maxOf(floorHeadroom, dynamicHeadroom)

        val confidence = if (isMeasuredWeights && kvMeasured && deviceProfile.confidence == ConfidenceLabel.MEASURED) {
            ConfidenceLabel.MEASURED
        } else {
            ConfidenceLabel.ESTIMATE
        }

        return MemoryWorkingSetBreakdown(
            modelWeightsBytes = modelWeightsBytes,
            kvCacheBytes = kvCacheBytes,
            runtimeOverheadBytes = runtimeOverheadBytes,
            scratchBuffersBytes = scratchBuffersBytes,
            appUiAndStateBytes = appUiAndStateBytes,
            safetyHeadroomBytes = safetyHeadroomBytes,
            confidence = confidence,
            notes = notes,
        )
    }

    /**
     * Conservative KV cache formula:
     * `2 (K+V) * nLayers * nCtx * kvWidth * bytesPerElement`
     * where `kvWidth = (nEmbd / headCount) * headCountKv` for GQA/MQA, or `nEmbd` when head counts unavailable.
     */
    fun estimateKvCacheBytes(
        spec: ModelMemorySpec,
        notes: MutableList<String>? = null,
    ): Pair<Long, Boolean> {
        val ctx = spec.nCtx.coerceAtLeast(128).toLong()
        val bpe = spec.kvCacheBytesPerElement.coerceAtLeast(1).toLong()

        val hasExactGeometry = spec.nLayers > 0 && spec.nEmbd > 0
        if (hasExactGeometry) {
            val kvWidth = if (spec.headCount > 0 && spec.headCountKv in 1..spec.headCount) {
                val headDim = ceil(spec.nEmbd.toDouble() / spec.headCount.toDouble()).toLong()
                headDim * spec.headCountKv.toLong()
            } else {
                spec.nEmbd.toLong()
            }
            val bytes = 2L * spec.nLayers.toLong() * ctx * kvWidth * bpe
            notes?.add("KV cache computed from exact GGUF dims (${spec.nLayers} layers, kvWidth=$kvWidth, nCtx=$ctx, bpe=$bpe)")
            return bytes to spec.isMetadataMeasured
        }

        val estLayers = estimateLayers(spec.modelFileSizeBytes)
        val estEmbd = estimateHiddenDim(spec.modelFileSizeBytes)
        // Conservative factor (no optimistic GQA assumption when metadata is absent).
        val bytes = 2L * estLayers * ctx * estEmbd * bpe
        notes?.add("KV cache estimated conservatively (missing layer/embd metadata; estLayers=$estLayers, estEmbd=$estEmbd)")
        return bytes to false
    }

    private fun estimateLayers(fileSizeBytes: Long): Long = when {
        fileSizeBytes < 500L * MiB -> 16L
        fileSizeBytes < 1_200L * MiB -> 24L
        fileSizeBytes < 2_500L * MiB -> 28L
        fileSizeBytes < 5_000L * MiB -> 32L
        else -> 40L
    }

    private fun estimateHiddenDim(fileSizeBytes: Long): Long = when {
        fileSizeBytes < 500L * MiB -> 1024L
        fileSizeBytes < 1_200L * MiB -> 1536L
        fileSizeBytes < 2_500L * MiB -> 2048L
        fileSizeBytes < 5_000L * MiB -> 3072L
        else -> 4096L
    }

    companion object {
        const val MiB: Long = 1024L * 1024L
        const val GiB: Long = 1024L * 1024L * 1024L
    }
}
