package com.soham.skydive.storage

import androidx.room.TypeConverter
import com.soham.skydive.actions.ActionKind
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.task.TaskState

enum class AdapterType {
    HUGGING_FACE,
    GENERIC_HTTP,
    LOCAL_SAF,
    OTHER,
}

enum class ModelState {
    NOT_INSTALLED,
    READY,
    UNLOADED,
    LOADING,
    LOADED,
    ACTIVE,
    UPDATING,
    FAILED,
    QUARANTINED,
}

enum class VerificationMethod {
    PUBLISHER_SHA256,
    LOCAL_COMPUTED_SHA256,
    UNVERIFIED,
    MISMATCH,
}

enum class AccelerationChoice {
    AUTO,
    CPU,
    GPU,
    NPU,
}

enum class InstallJobState {
    PENDING,
    PREFLIGHT,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    REGISTERING,
    BENCHMARKING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    ROLLED_BACK,
}

enum class ModelSessionState {
    CREATED,
    LOADING,
    ACTIVE,
    IDLE_RESIDENT,
    PAUSED,
    UNLOADING,
    UNLOADED,
    FAILED,
}

enum class MessageRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL_PROPOSAL,
    TOOL_RESULT,
}

enum class MemorySource {
    USER_EXPLICIT,
    CONVERSATION_DERIVED,
    TASK_OUTCOME,
    SYSTEM_PREFERENCE,
}

enum class ActionExecutionStatus {
    PROPOSED,
    AWAITING_APPROVAL,
    APPROVED,
    REJECTED,
    EXECUTED,
    MANUAL_HANDOFF,
    PERMISSION_MISSING,
    UNSUPPORTED,
    FAILED,
    CANCELLED,
}

enum class InstallMode {
    AUTOMATIC_CONTROL,
    MANUAL,
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

class SkydiveTypeConverters {
    @TypeConverter
    fun fromAdapterType(value: AdapterType): String = value.name

    @TypeConverter
    fun toAdapterType(value: String): AdapterType = AdapterType.valueOf(value)

    @TypeConverter
    fun fromModelState(value: ModelState): String = value.name

    @TypeConverter
    fun toModelState(value: String): ModelState = ModelState.valueOf(value)

    @TypeConverter
    fun fromVerificationMethod(value: VerificationMethod): String = value.name

    @TypeConverter
    fun toVerificationMethod(value: String): VerificationMethod = VerificationMethod.valueOf(value)

    @TypeConverter
    fun fromAccelerationChoice(value: AccelerationChoice): String = value.name

    @TypeConverter
    fun toAccelerationChoice(value: String): AccelerationChoice = AccelerationChoice.valueOf(value)

    @TypeConverter
    fun fromInstallJobState(value: InstallJobState): String = value.name

    @TypeConverter
    fun toInstallJobState(value: String): InstallJobState = InstallJobState.valueOf(value)

    @TypeConverter
    fun fromModelSessionState(value: ModelSessionState): String = value.name

    @TypeConverter
    fun toModelSessionState(value: String): ModelSessionState = ModelSessionState.valueOf(value)

    @TypeConverter
    fun fromMessageRole(value: MessageRole): String = value.name

    @TypeConverter
    fun toMessageRole(value: String): MessageRole = MessageRole.valueOf(value)

    @TypeConverter
    fun fromMemorySource(value: MemorySource): String = value.name

    @TypeConverter
    fun toMemorySource(value: String): MemorySource = MemorySource.valueOf(value)

    @TypeConverter
    fun fromTaskState(value: TaskState): String = value.name

    @TypeConverter
    fun toTaskState(value: String): TaskState = TaskState.valueOf(value)

    @TypeConverter
    fun fromActionKind(value: ActionKind): String = value.name

    @TypeConverter
    fun toActionKind(value: String): ActionKind = ActionKind.valueOf(value)

    @TypeConverter
    fun fromActionRisk(value: ActionRisk): String = value.name

    @TypeConverter
    fun toActionRisk(value: String): ActionRisk = ActionRisk.valueOf(value)

    @TypeConverter
    fun fromActionExecutionStatus(value: ActionExecutionStatus): String = value.name

    @TypeConverter
    fun toActionExecutionStatus(value: String): ActionExecutionStatus = ActionExecutionStatus.valueOf(value)
}
