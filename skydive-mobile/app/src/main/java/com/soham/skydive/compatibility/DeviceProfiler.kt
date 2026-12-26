package com.soham.skydive.compatibility

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Hardware RAM tier classification derived strictly from real physical [ActivityManager.MemoryInfo.totalMem].
 * NEVER relies on vendor marketing SKUs or virtual RAM / memory-extension features.
 */
enum class RamClass {
    RAM_2GB,
    RAM_4GB,
    RAM_6GB,
    RAM_8GB_PLUS,
}

enum class DeviceThermalState {
    NORMAL,
    LIGHT,
    MODERATE,
    SEVERE,
    CRITICAL,
    UNKNOWN,
}

enum class ConfidenceLabel {
    MEASURED,
    ESTIMATE,
}

@Serializable
data class DeviceProfile(
    val manufacturer: String,
    val model: String,
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val cpuCores: Int,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val systemLowMemory: Boolean,
    val systemLowMemoryThresholdBytes: Long,
    val freeStorageBytes: Long,
    val totalStorageBytes: Long,
    val ramClass: RamClass,
    val thermalState: DeviceThermalState,
    val confidence: ConfidenceLabel = ConfidenceLabel.MEASURED,
    val capturedAtMs: Long = System.currentTimeMillis(),
) {
    val isLowRamTier: Boolean
        get() = ramClass == RamClass.RAM_2GB

    val primaryAbi: String
        get() = supportedAbis.firstOrNull().orEmpty()
}

/**
 * Reads real runtime device specifications from Android OS APIs.
 * Contains zero hardcoded Redmi 13 5G (or any other phone) RAM/GPU/NPU SKU assumptions.
 */
class DeviceProfiler(
    private val context: Context? = null,
    private val storageDirProvider: () -> File? = { context?.filesDir },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    fun snapshot(): DeviceProfile {
        val am = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        val hasMemInfo = if (am != null) {
            runCatching { am.getMemoryInfo(memInfo); true }.getOrDefault(false)
        } else {
            false
        }

        val totalRam = if (hasMemInfo && memInfo.totalMem > 0L) {
            memInfo.totalMem
        } else {
            Runtime.getRuntime().maxMemory().coerceAtLeast(1L)
        }
        val availRam = if (hasMemInfo && memInfo.availMem >= 0L) {
            memInfo.availMem
        } else {
            (Runtime.getRuntime().maxMemory() - Runtime.getRuntime().totalMemory() + Runtime.getRuntime().freeMemory())
                .coerceAtLeast(0L)
        }
        val lowMem = hasMemInfo && memInfo.lowMemory
        val threshold = if (hasMemInfo) memInfo.threshold.coerceAtLeast(0L) else 0L

        val abis = runCatching { Build.SUPPORTED_ABIS?.toList().orEmpty() }.getOrDefault(emptyList())
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val storageDir = storageDirProvider()
        val (freeStorage, totalStorage) = readStorageStats(storageDir)

        val thermal = readThermalState()

        return DeviceProfile(
            manufacturer = runCatching { Build.MANUFACTURER.orEmpty() }.getOrDefault(""),
            model = runCatching { Build.MODEL.orEmpty() }.getOrDefault(""),
            sdkInt = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0),
            supportedAbis = abis,
            cpuCores = cpuCores,
            totalRamBytes = totalRam,
            availableRamBytes = availRam,
            systemLowMemory = lowMem,
            systemLowMemoryThresholdBytes = threshold,
            freeStorageBytes = freeStorage,
            totalStorageBytes = totalStorage,
            ramClass = classifyRam(totalRam),
            thermalState = thermal,
            confidence = if (hasMemInfo) ConfidenceLabel.MEASURED else ConfidenceLabel.ESTIMATE,
            capturedAtMs = clockMs(),
        )
    }

    private fun readStorageStats(dir: File?): Pair<Long, Long> {
        if (dir == null) return 0L to 0L
        return runCatching {
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes.coerceAtLeast(0L) to stat.totalBytes.coerceAtLeast(0L)
        }.getOrDefault(0L to 0L)
    }

    private fun readThermalState(): DeviceThermalState {
        val ctx = context ?: return DeviceThermalState.UNKNOWN
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return DeviceThermalState.UNKNOWN
        }
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return DeviceThermalState.UNKNOWN
        return runCatching {
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> DeviceThermalState.NORMAL
                PowerManager.THERMAL_STATUS_LIGHT -> DeviceThermalState.LIGHT
                PowerManager.THERMAL_STATUS_MODERATE -> DeviceThermalState.MODERATE
                PowerManager.THERMAL_STATUS_SEVERE -> DeviceThermalState.SEVERE
                PowerManager.THERMAL_STATUS_CRITICAL,
                PowerManager.THERMAL_STATUS_EMERGENCY,
                PowerManager.THERMAL_STATUS_SHUTDOWN,
                -> DeviceThermalState.CRITICAL
                else -> DeviceThermalState.UNKNOWN
            }
        }.getOrDefault(DeviceThermalState.UNKNOWN)
    }

    companion object {
        private const val GiB: Long = 1024L * 1024L * 1024L

        /**
         * Conservative physical RAM classification (accounts for kernel/firmware/GPU carveouts).
         * E.g., a real "4GB" Android phone typically reports ~3.4–3.8 GiB in `totalMem`,
         * a "6GB" phone reports ~5.3–5.8 GiB, and an "8GB" phone reports ~7.2–7.8 GiB.
         */
        fun classifyRam(totalRamBytes: Long): RamClass = when {
            totalRamBytes < (2.9 * GiB).toLong() -> RamClass.RAM_2GB
            totalRamBytes < (4.9 * GiB).toLong() -> RamClass.RAM_4GB
            totalRamBytes < (6.9 * GiB).toLong() -> RamClass.RAM_6GB
            else -> RamClass.RAM_8GB_PLUS
        }
    }
}
