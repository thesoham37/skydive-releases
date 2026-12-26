package com.soham.skydive.orchestration

import com.soham.skydive.compatibility.DeviceThermalState
import com.soham.skydive.compatibility.RamClass
import com.soham.skydive.storage.AccelerationChoice
import com.soham.skydive.storage.ModelProfileEntity
import com.soham.skydive.storage.ModelSessionState
import kotlinx.serialization.Serializable

/**
 * Scheduling priority order (lowest rank = highest priority):
 * `INTERACTIVE` > `USER_TASK` > `BACKGROUND`.
 */
enum class TaskPriority(val rank: Int) {
    INTERACTIVE(0),
    USER_TASK(1),
    BACKGROUND(2),
}

enum class MemoryPressureLevel {
    NORMAL,
    MODERATE,
    CRITICAL,
}

enum class ModelWeightClass {
    HEAVYWEIGHT,
    AUXILIARY_TINY,
}

@Serializable
data class ResourceBudgetSnapshot(
    val ramClass: RamClass,
    val totalRamBytes: Long,
    val liveAvailableRamBytes: Long,
    val usableForModelsBytes: Long,
    val reservedBytes: Long,
    val remainingBudgetBytes: Long,
    val maxHeavyweightModels: Int,
    val activeHeavyweightCount: Int,
    val activeAuxiliaryCount: Int,
    val queuedRequestCount: Int,
    val pressureLevel: MemoryPressureLevel,
    val thermalState: DeviceThermalState,
    val capturedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ScheduledSession(
    val sessionId: String,
    val modelKey: String,
    val runtimeId: String,
    val weightClass: ModelWeightClass,
    val priority: TaskPriority,
    val state: ModelSessionState,
    val reservationBytes: Long,
    val measuredPeakMemoryBytes: Long = 0L,
    val threadCap: Int = 1,
    val contextLimitTokens: Int,
    val lastUsedAtMs: Long,
    val createdAtMs: Long,
)

@Serializable
data class LoadRequest(
    val requestId: String,
    val modelKey: String,
    val weightClass: ModelWeightClass = ModelWeightClass.HEAVYWEIGHT,
    val priority: TaskPriority = TaskPriority.INTERACTIVE,
    val estimatedWorkingSetBytes: Long,
    val requestedThreads: Int,
    val requestedContextTokens: Int,
    val requestedAtMs: Long = System.currentTimeMillis(),
)

sealed interface ScheduleDecision {
    data class Granted(
        val sessionId: String,
        val evictedModelKeys: List<String> = emptyList(),
        val pausedModelKeys: List<String> = emptyList(),
        val reason: String,
    ) : ScheduleDecision

    data class Queued(
        val requestId: String,
        val queuePosition: Int,
        val reason: String,
    ) : ScheduleDecision

    data class Rejected(
        val requestId: String,
        val errorCode: String,
        val reason: String,
    ) : ScheduleDecision
}

sealed interface SchedulerEvent {
    val timestampMs: Long

    data class SessionGranted(
        val session: ScheduledSession,
        val evictedModelKeys: List<String>,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SchedulerEvent

    data class RequestQueued(
        val requestId: String,
        val modelKey: String,
        val priority: TaskPriority,
        val queuePosition: Int,
        val reason: String,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SchedulerEvent

    data class RequestRejected(
        val requestId: String,
        val modelKey: String,
        val errorCode: String,
        val reason: String,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SchedulerEvent

    data class SessionEvicted(
        val sessionId: String,
        val modelKey: String,
        val reason: String,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SchedulerEvent

    data class BackgroundJobPaused(
        val sessionId: String,
        val modelKey: String,
        val reason: String,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SchedulerEvent

    data class MemoryPressureChanged(
        val previous: MemoryPressureLevel,
        val current: MemoryPressureLevel,
        val unloadedModelKeys: List<String>,
        val pausedModelKeys: List<String>,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SchedulerEvent
}

/**
 * Policy guarding automatic profile recommendations against silently overwriting user overrides.
 *
 * Automatic tuning explains its choices and ONLY updates non-overridden profiles.
 */
object ManualOverridePolicy {
    fun resolveProfile(
        existing: ModelProfileEntity?,
        recommended: ModelProfileEntity,
    ): ModelProfileEntity {
        if (existing != null && existing.isUserOverridden) {
            return existing
        }
        return recommended
    }

    fun canAutoUpdate(existing: ModelProfileEntity?): Boolean =
        existing == null || !existing.isUserOverridden

    fun applyUserOverride(
        existing: ModelProfileEntity,
        contextLimitTokens: Int = existing.contextLimitTokens,
        outputLimitTokens: Int = existing.outputLimitTokens,
        threadCount: Int = existing.threadCount,
        memoryBudgetBytes: Long = existing.memoryBudgetBytes,
        accelerationChoice: AccelerationChoice = existing.accelerationChoice,
        updatedAtMs: Long = System.currentTimeMillis(),
    ): ModelProfileEntity = existing.copy(
        contextLimitTokens = contextLimitTokens,
        outputLimitTokens = outputLimitTokens,
        threadCount = threadCount,
        memoryBudgetBytes = memoryBudgetBytes,
        accelerationChoice = accelerationChoice,
        isUserOverridden = true,
        recommendationReason = "User manual override (preserved from automatic re-tuning)",
        revision = existing.revision + 1L,
        updatedAt = updatedAtMs,
    )

    fun resetToRecommended(
        recommended: ModelProfileEntity,
        previousRevision: Long,
        updatedAtMs: Long = System.currentTimeMillis(),
    ): ModelProfileEntity = recommended.copy(
        isUserOverridden = false,
        revision = previousRevision + 1L,
        updatedAt = updatedAtMs,
    )
}
