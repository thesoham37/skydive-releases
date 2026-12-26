package com.soham.skydive.storage

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import com.soham.skydive.actions.ActionKind
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.task.TaskState

@Entity(
    tableName = "repositories",
    indices = [
        Index(value = ["adapterType"]),
        Index(value = ["enabled"]),
    ],
)
data class RepositoryEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val baseEndpoint: String,
    val adapterType: AdapterType,
    val enabled: Boolean,
    val authReference: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "models",
    foreignKeys = [
        ForeignKey(
            entity = RepositoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["repositoryId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["repositoryId"]),
        Index(value = ["state"]),
        Index(value = ["format"]),
        Index(value = ["architecture"]),
    ],
)
data class ModelEntity(
    @PrimaryKey val modelKey: String,
    val repositoryId: String? = null,
    val publisher: String,
    val displayName: String,
    val pinnedRevision: String,
    val architecture: String,
    val parameterCount: String? = null,
    val format: String,
    val quantization: String? = null,
    val capabilitiesJson: String,
    val licenseId: String? = null,
    val licenseAcceptedAt: Long? = null,
    val sourceUrl: String? = null,
    val state: ModelState,
    val installedRelativePath: String? = null,
    val totalSizeBytes: Long = 0L,
    val provenanceNote: String? = null,
    val isCompatibilityMeasured: Boolean = false,
    val revision: Long = 1L,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "model_files",
    foreignKeys = [
        ForeignKey(
            entity = ModelEntity::class,
            parentColumns = ["modelKey"],
            childColumns = ["modelKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["modelKey"]),
        Index(value = ["modelKey", "relativePath"], unique = true),
        Index(value = ["verificationMethod"]),
    ],
)
data class ModelFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val modelKey: String,
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String? = null,
    val verificationMethod: VerificationMethod,
    val verifiedAt: Long? = null,
)

@Entity(
    tableName = "model_profiles",
    foreignKeys = [
        ForeignKey(
            entity = ModelEntity::class,
            parentColumns = ["modelKey"],
            childColumns = ["modelKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["modelKey"], unique = true),
    ],
)
data class ModelProfileEntity(
    @PrimaryKey val modelKey: String,
    val contextLimitTokens: Int,
    val outputLimitTokens: Int,
    val threadCount: Int,
    val memoryBudgetBytes: Long,
    val accelerationChoice: AccelerationChoice,
    val isUserOverridden: Boolean = false,
    val recommendationReason: String? = null,
    val revision: Long = 1L,
    val updatedAt: Long,
)

@Entity(
    tableName = "installation_jobs",
    indices = [
        Index(value = ["modelKey"]),
        Index(value = ["state"]),
        Index(value = ["repositoryId"]),
        Index(value = ["updatedAt"]),
    ],
)
data class InstallationJobEntity(
    @PrimaryKey val jobId: String,
    val modelKey: String,
    val repositoryId: String? = null,
    val pinnedRevision: String,
    val state: InstallJobState,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val retryCount: Int = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val stagingRelativeDir: String? = null,
    val allowMobileData: Boolean = false,
    val licenseAccepted: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val finishedAt: Long? = null,
)

@Entity(
    tableName = "runtimes",
    indices = [
        Index(value = ["isAvailable"]),
    ],
)
data class RuntimeEntity(
    @PrimaryKey val runtimeId: String,
    val displayName: String,
    val version: String,
    val pinnedCommit: String? = null,
    val supportedFormatsJson: String,
    val supportedArchitecturesJson: String,
    val supportedAbisJson: String,
    val licenseNotice: String,
    val provenanceNote: String,
    val isAvailable: Boolean,
    val updatedAt: Long,
)

@Entity(
    tableName = "model_sessions",
    foreignKeys = [
        ForeignKey(
            entity = ModelEntity::class,
            parentColumns = ["modelKey"],
            childColumns = ["modelKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["modelKey"]),
        Index(value = ["state"]),
        Index(value = ["priority"]),
        Index(value = ["lastUsedAt"]),
    ],
)
data class ModelSessionEntity(
    @PrimaryKey val sessionId: String,
    val modelKey: String,
    val state: ModelSessionState,
    val reservationBytes: Long,
    val measuredPeakMemoryBytes: Long = 0L,
    val threadCap: Int = 1,
    val contextLimitTokens: Int,
    val priority: Int,
    val lastUsedAt: Long,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "benchmarks",
    foreignKeys = [
        ForeignKey(
            entity = ModelEntity::class,
            parentColumns = ["modelKey"],
            childColumns = ["modelKey"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["modelKey"]),
        Index(value = ["runtimeId"]),
        Index(value = ["isMeasured"]),
        Index(value = ["recordedAt"]),
    ],
)
data class BenchmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val modelKey: String? = null,
    val runtimeId: String,
    val deviceInfoJson: String,
    val ttftMs: Double? = null,
    val tokensPerSec: Double? = null,
    val peakMemoryBytes: Long? = null,
    val coldLoadMs: Long? = null,
    val warmLoadMs: Long? = null,
    val testConfigJson: String,
    val passed: Boolean,
    val failureReason: String? = null,
    val isMeasured: Boolean,
    val recordedAt: Long,
)

@Entity(
    tableName = "conversations",
    indices = [
        Index(value = ["updatedAt"]),
        Index(value = ["archived"]),
    ],
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val modelKey: String? = null,
    val archived: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["conversationId", "createdAt"]),
    ],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: MessageRole,
    val content: String,
    val modelKey: String? = null,
    val estimatedTokens: Int = 0,
    val ttftMs: Long? = null,
    val tokensPerSec: Double? = null,
    val isCancelled: Boolean = false,
    val createdAt: Long,
)

@Entity(
    tableName = "memory_items",
    indices = [
        Index(value = ["memoryKey"], unique = true),
        Index(value = ["source"]),
        Index(value = ["updatedAt"]),
    ],
)
data class MemoryItemEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "rowid")
    val id: Long = 0L,
    val memoryKey: String,
    val title: String,
    val content: String,
    val tags: String = "",
    val source: MemorySource,
    val sourceRefId: String? = null,
    val pinned: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

@Fts4(contentEntity = MemoryItemEntity::class)
@Entity(tableName = "memory_items_fts")
data class MemoryFtsEntity(
    val title: String,
    val content: String,
    val tags: String,
)

@Entity(
    tableName = "tasks",
    indices = [
        Index(value = ["state"]),
        Index(value = ["priority"]),
        Index(value = ["conversationId"]),
        Index(value = ["updatedAt"]),
    ],
)
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val description: String = "",
    val state: TaskState,
    val modelKey: String? = null,
    val conversationId: String? = null,
    val currentStep: String? = null,
    val outcomeSummary: String? = null,
    val errorCode: String? = null,
    val priority: Int = 10,
    val revision: Long = 1L,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long? = null,
)

@Entity(
    tableName = "task_events",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["taskId", "timestamp"]),
    ],
)
data class TaskEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val taskId: String,
    val revision: Long,
    val eventType: String,
    val fromState: TaskState? = null,
    val toState: TaskState? = null,
    val detail: String,
    val timestamp: Long,
)

@Entity(
    tableName = "action_proposals",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["taskId"]),
        Index(value = ["status"]),
        Index(value = ["createdAt"]),
    ],
)
data class ActionProposalEntity(
    @PrimaryKey val actionId: String,
    val taskId: String? = null,
    val schemaVersion: Int = 1,
    val kind: ActionKind,
    val targetJson: String,
    val argumentsJson: String,
    val expectedState: String,
    val risk: ActionRisk,
    val approvalRequired: Boolean,
    val humanSummary: String,
    val status: ActionExecutionStatus,
    val approvedAt: Long? = null,
    val createdAt: Long,
)

@Entity(
    tableName = "action_results",
    foreignKeys = [
        ForeignKey(
            entity = ActionProposalEntity::class,
            parentColumns = ["actionId"],
            childColumns = ["actionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["actionId"]),
        Index(value = ["executedAt"]),
    ],
)
data class ActionResultEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val actionId: String,
    val outcome: ActionExecutionStatus,
    val detail: String,
    val errorCode: String? = null,
    val executedAt: Long,
)
