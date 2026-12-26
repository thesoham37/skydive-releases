package com.soham.skydive.actions

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ActionKind {
    @SerialName("open_app")
    OPEN_APP,

    @SerialName("open_url")
    OPEN_URL,

    @SerialName("share_text")
    SHARE_TEXT,

    @SerialName("draft_email")
    DRAFT_EMAIL,

    @SerialName("set_alarm")
    SET_ALARM,

    @SerialName("copy_text")
    COPY_TEXT,

    @SerialName("wait")
    WAIT,

    @SerialName("manual_handoff")
    MANUAL_HANDOFF,
}

@Serializable
enum class ActionRisk {
    @SerialName("low")
    LOW,

    @SerialName("elevated")
    ELEVATED,

    @SerialName("sensitive")
    SENSITIVE,
}

@Serializable
data class ActionTarget(
    @SerialName("package_name")
    val packageName: String? = null,
    val url: String? = null,
    val label: String? = null,
)

/**
 * Versioned declarative action proposal emitted by local reasoning.
 * Proposals never grant execution authority on their own.
 */
@Serializable
data class ActionProposal(
    @SerialName("schema_version")
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    @SerialName("task_id")
    val taskId: String,
    @SerialName("action_id")
    val actionId: String,
    val kind: ActionKind,
    val target: ActionTarget = ActionTarget(),
    val arguments: Map<String, String> = emptyMap(),
    @SerialName("expected_state")
    val expectedState: String,
    val risk: ActionRisk,
    @SerialName("approval_required")
    val approvalRequired: Boolean,
    @SerialName("human_summary")
    val humanSummary: String,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

sealed interface ActionParseResult {
    data class Valid(val proposal: ActionProposal) : ActionParseResult
    data class Rejected(val reason: String, val errorCode: String) : ActionParseResult
}

sealed interface ActionExecutionOutcome {
    data class Executed(val actionId: String, val detail: String) : ActionExecutionOutcome
    data class ManualHandoff(val actionId: String, val reason: String, val userInstruction: String) : ActionExecutionOutcome
    data class ApprovalRequired(val actionId: String, val risk: ActionRisk, val summary: String) : ActionExecutionOutcome
    data class PermissionMissing(val actionId: String, val permission: String, val reason: String) : ActionExecutionOutcome
    data class Rejected(val actionId: String?, val reason: String, val errorCode: String) : ActionExecutionOutcome
    data class Unsupported(val actionId: String, val reason: String) : ActionExecutionOutcome
    data class Failed(val actionId: String, val reason: String, val cause: Throwable? = null) : ActionExecutionOutcome
}
