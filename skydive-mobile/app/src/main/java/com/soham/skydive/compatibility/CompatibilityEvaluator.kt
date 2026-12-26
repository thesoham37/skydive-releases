package com.soham.skydive.compatibility

import com.soham.skydive.runtime.GgufMetadata
import com.soham.skydive.runtime.RuntimeAdapterRegistry
import com.soham.skydive.runtime.RuntimeAdapterStatus
import com.soham.skydive.runtime.RuntimeCapability
import com.soham.skydive.runtime.RuntimeLoadConfig
import kotlinx.serialization.Serializable

enum class CompatibilityStatus {
    COMPATIBLE,
    CONDITIONAL,
    INCOMPATIBLE,
}

@Serializable
data class ModelCandidate(
    val modelKey: String,
    val format: String,
    val architecture: String = "",
    val fileSizeBytes: Long,
    val quantization: String? = null,
    val contextLength: Int = 2048,
    val nLayers: Int = 0,
    val nEmbd: Int = 0,
    val headCount: Int = 0,
    val headCountKv: Int = 0,
    val parameterCountEstimate: Long = 0L,
    val requiredCapability: RuntimeCapability = RuntimeCapability.TEXT_GENERATION,
    val measuredModelBytes: Long? = null,
    val isMetadataMeasured: Boolean = false,
) {
    companion object {
        fun fromGgufMetadata(
            modelKey: String,
            metadata: GgufMetadata,
            requiredCapability: RuntimeCapability = RuntimeCapability.TEXT_GENERATION,
        ): ModelCandidate = ModelCandidate(
            modelKey = modelKey,
            format = "gguf",
            architecture = metadata.architecture,
            fileSizeBytes = metadata.fileSizeBytes,
            quantization = metadata.quantization,
            contextLength = metadata.contextLength.takeIf { it > 0 } ?: 2048,
            nLayers = metadata.blockCount,
            nEmbd = metadata.embeddingLength,
            headCount = metadata.headCount,
            headCountKv = metadata.headCountKv,
            parameterCountEstimate = metadata.parameterCountEstimate,
            requiredCapability = requiredCapability,
            isMetadataMeasured = metadata.ok && metadata.blockCount > 0 && metadata.embeddingLength > 0,
        )
    }
}

@Serializable
data class CompatibilityAssessment(
    val modelKey: String,
    val status: CompatibilityStatus,
    val runtimeId: String?,
    val reasons: List<String>,
    val warnings: List<String>,
    val memoryBreakdown: MemoryWorkingSetBreakdown,
    val liveBudget: LiveMemoryBudget,
    val recommendedConfig: RuntimeLoadConfig,
    val confidence: ConfidenceLabel,
)

/**
 * Evaluates a model candidate against real [DeviceProfile], live [LiveMemoryBudget],
 * and registered [RuntimeAdapterRegistry]. Produces honest [CompatibilityStatus],
 * explicit human-readable reasons, and safe hardware-tuned [RuntimeLoadConfig].
 */
class CompatibilityEvaluator(
    private val memoryEstimator: MemoryBudgetEstimator = MemoryBudgetEstimator(),
) {

    fun evaluate(
        candidate: ModelCandidate,
        deviceProfile: DeviceProfile,
        liveBudget: LiveMemoryBudget,
        registry: RuntimeAdapterRegistry,
        requireStorageHeadroom: Boolean = false,
    ): CompatibilityAssessment {
        val reasons = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var incompatible = false
        var conditional = false

        val normalizedFormat = candidate.format.trim().lowercase().removePrefix(".")
        val matchedRuntime = registry.findCompatibleRuntime(
            format = normalizedFormat,
            architecture = candidate.architecture.ifBlank { null },
            deviceAbis = deviceProfile.supportedAbis,
            requiredCapability = candidate.requiredCapability,
        )
        val descriptorMatch = registry.findMatchingDescriptor(
            format = normalizedFormat,
            requiredCapability = candidate.requiredCapability,
        )

        if (matchedRuntime == null) {
            incompatible = true
            when {
                descriptorMatch != null && descriptorMatch.status == RuntimeAdapterStatus.PLANNED -> {
                    reasons += "Format '.$normalizedFormat' requires planned adapter '${descriptorMatch.displayName}', which is not bundled in this build."
                }
                descriptorMatch != null && !descriptorMatch.isAvailable -> {
                    val abiSupported = deviceProfile.supportedAbis.isEmpty() ||
                        descriptorMatch.supportedAbis.any { it in deviceProfile.supportedAbis }
                    if (!abiSupported) {
                        reasons += "Device ABIs (${deviceProfile.supportedAbis.joinToString()}) are incompatible with ${descriptorMatch.displayName} (supports: ${descriptorMatch.supportedAbis.joinToString()})."
                    } else {
                        reasons += "${descriptorMatch.displayName} is currently unavailable: ${descriptorMatch.unavailabilityReason ?: "native library not loaded"}."
                    }
                }
                else -> {
                    reasons += "No runtime adapter supports format '.$normalizedFormat' for capability ${candidate.requiredCapability}."
                }
            }
        } else {
            val abiOk = deviceProfile.supportedAbis.isEmpty() ||
                matchedRuntime.descriptor.supportedAbis.isEmpty() ||
                matchedRuntime.descriptor.supportedAbis.any { it in deviceProfile.supportedAbis }
            if (!abiOk) {
                incompatible = true
                reasons += "Device ABIs (${deviceProfile.supportedAbis.joinToString()}) do not match runtime supported ABIs (${matchedRuntime.descriptor.supportedAbis.joinToString()})."
            } else {
                reasons += "Compatible runtime adapter found: ${matchedRuntime.descriptor.displayName}."
            }
        }

        if (requireStorageHeadroom && candidate.fileSizeBytes > 0L) {
            val requiredStorage = candidate.fileSizeBytes + (candidate.fileSizeBytes / 10L) + 128L * MemoryBudgetEstimator.MiB
            if (deviceProfile.freeStorageBytes in 1 until requiredStorage) {
                incompatible = true
                reasons += "Insufficient free storage: need ~${formatMiB(requiredStorage)}, available ${formatMiB(deviceProfile.freeStorageBytes)}."
            }
        }

        val recommendedConfig = recommendConfig(candidate, deviceProfile)

        val memSpec = ModelMemorySpec(
            modelFileSizeBytes = candidate.fileSizeBytes,
            nCtx = recommendedConfig.nCtx,
            nBatch = recommendedConfig.nBatch,
            nLayers = candidate.nLayers,
            nEmbd = candidate.nEmbd,
            headCount = candidate.headCount,
            headCountKv = candidate.headCountKv,
            parameterCountEstimate = candidate.parameterCountEstimate,
            useMmap = recommendedConfig.useMmap,
            measuredModelBytes = candidate.measuredModelBytes,
            isMetadataMeasured = candidate.isMetadataMeasured,
        )
        val breakdown = memoryEstimator.estimateWorkingSet(memSpec, deviceProfile)

        val peak = breakdown.peakWorkingSetBytes
        val budget = liveBudget.remainingBudgetBytes
        when {
            deviceProfile.systemLowMemory -> {
                incompatible = true
                reasons += "Android reports system low-memory state; loading a model now risks immediate LMK termination."
            }
            peak > budget -> {
                incompatible = true
                reasons += "Estimated peak working set (${formatMiB(peak)}) exceeds remaining live memory budget (${formatMiB(budget)})."
            }
            peak > (budget * 0.85).toLong() -> {
                conditional = true
                warnings += "Tight memory margin: peak ${formatMiB(peak)} uses >85% of live budget (${formatMiB(budget)}). Background tasks may pause."
            }
            else -> {
                reasons += "Memory fits within live budget (${formatMiB(peak)} / ${formatMiB(budget)})."
            }
        }

        if (deviceProfile.ramClass == RamClass.RAM_2GB && !incompatible) {
            conditional = true
            warnings += "2GB RAM tier: restricted to 1 heavyweight resident model with reduced context (${recommendedConfig.nCtx} tokens)."
        }

        when (deviceProfile.thermalState) {
            DeviceThermalState.SEVERE, DeviceThermalState.CRITICAL -> {
                conditional = true
                warnings += "Device thermal status is ${deviceProfile.thermalState}; expect throttling and reduced concurrency."
            }
            DeviceThermalState.MODERATE -> {
                warnings += "Device thermal status is MODERATE; thread count kept conservative."
            }
            else -> Unit
        }

        if (candidate.contextLength > recommendedConfig.nCtx) {
            warnings += "Context capped from ${candidate.contextLength} to ${recommendedConfig.nCtx} tokens for ${deviceProfile.ramClass} safety."
        }

        val status = when {
            incompatible -> CompatibilityStatus.INCOMPATIBLE
            conditional -> CompatibilityStatus.CONDITIONAL
            else -> CompatibilityStatus.COMPATIBLE
        }

        val confidence = if (
            breakdown.confidence == ConfidenceLabel.MEASURED &&
            matchedRuntime != null &&
            deviceProfile.confidence == ConfidenceLabel.MEASURED
        ) {
            ConfidenceLabel.MEASURED
        } else {
            ConfidenceLabel.ESTIMATE
        }

        return CompatibilityAssessment(
            modelKey = candidate.modelKey,
            status = status,
            runtimeId = matchedRuntime?.descriptor?.runtimeId,
            reasons = reasons,
            warnings = warnings,
            memoryBreakdown = breakdown,
            liveBudget = liveBudget,
            recommendedConfig = recommendedConfig,
            confidence = confidence,
        )
    }

    /**
     * Generates a safe default [RuntimeLoadConfig] scaled conservatively by [RamClass], CPU cores,
     * and thermal state. `useMlock` is always false on low/mid RAM tiers to avoid pinning OS pages.
     */
    fun recommendConfig(
        candidate: ModelCandidate,
        deviceProfile: DeviceProfile,
    ): RuntimeLoadConfig {
        val modelCtxCap = candidate.contextLength.takeIf { it > 0 } ?: 2048
        val tierCtxCap = when (deviceProfile.ramClass) {
            RamClass.RAM_2GB -> 512
            RamClass.RAM_4GB -> 1024
            RamClass.RAM_6GB -> 2048
            RamClass.RAM_8GB_PLUS -> 4096
        }
        val safeCtx = minOf(modelCtxCap, tierCtxCap).coerceAtLeast(256)

        val tierOutputCap = when (deviceProfile.ramClass) {
            RamClass.RAM_2GB -> 256
            RamClass.RAM_4GB -> 512
            RamClass.RAM_6GB -> 768
            RamClass.RAM_8GB_PLUS -> 1024
        }
        val safeOutput = minOf(tierOutputCap, safeCtx / 2).coerceAtLeast(128)

        val baseThreads = when {
            deviceProfile.cpuCores <= 2 -> 1
            deviceProfile.cpuCores <= 4 -> 2
            deviceProfile.cpuCores <= 6 -> 4
            else -> minOf(6, deviceProfile.cpuCores - 2)
        }
        val thermalAdjustedThreads = when (deviceProfile.thermalState) {
            DeviceThermalState.CRITICAL -> 1
            DeviceThermalState.SEVERE -> minOf(baseThreads, 2)
            DeviceThermalState.MODERATE -> (baseThreads - 1).coerceAtLeast(1)
            else -> baseThreads
        }

        val safeBatch = when (deviceProfile.ramClass) {
            RamClass.RAM_2GB -> minOf(64, safeCtx)
            RamClass.RAM_4GB -> minOf(128, safeCtx)
            RamClass.RAM_6GB -> minOf(256, safeCtx)
            RamClass.RAM_8GB_PLUS -> minOf(512, safeCtx)
        }

        // Never enable mlock by default on mobile devices (prevents OOM / LMK starvation).
        return RuntimeLoadConfig(
            nCtx = safeCtx,
            nThreads = thermalAdjustedThreads,
            nBatch = safeBatch,
            useMmap = true,
            useMlock = false,
            nGpuLayers = 0, // CPU-only baseline build
            maxOutputTokens = safeOutput,
        )
    }

    private fun formatMiB(bytes: Long): String {
        val mib = bytes / (1024.0 * 1024.0)
        return String.format("%.0f MiB", mib)
    }
}
