package com.soham.skydive.autonomy

import com.soham.skydive.actions.ActionKind
import com.soham.skydive.actions.ActionProposal
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.session.SessionState

/**
 * Execution policy for the V2 hybrid autonomous assistant.
 *
 * - [HYBRID_AUTO_LOW_RISK] (V2 default): executes ordinary, reversible, low-risk steps
 *   automatically while always pausing for user approval on elevated, sensitive,
 *   irreversible, or externally consequential actions.
 * - [MANUAL_CONFIRM_ALL]: pauses before every action step for explicit user approval.
 */
enum class AutonomousExecutionMode(val label: String) {
    HYBRID_AUTO_LOW_RISK("Hybrid autonomous (auto low-risk)"),
    MANUAL_CONFIRM_ALL("Confirm every step"),
}

enum class PlanSource(val label: String) {
    LOCAL_LLM("Local model plan"),
    LOCAL_COMMAND_PARSER("Local command parser"),
}

enum class AutonomousStepStatus {
    PENDING,
    RUNNING,
    AWAITING_APPROVAL,
    PAUSED,
    COMPLETED,
    FAILED,
    SKIPPED,
    CANCELLED,
}

enum class AutonomousRunStatus {
    IDLE,
    PLANNING,
    RUNNING,
    AWAITING_APPROVAL,
    PAUSED,
    COMPLETED,
    PARTIAL,
    FAILED,
    CANCELLED,
}

/**
 * Types of internal workspace steps executed directly by Skydive without OS-external side effects.
 */
enum class InternalStepKind {
    SAVE_MEMORY,
    CREATE_TASK,
    SUMMARIZE_CONTEXT,
    RUN_ACTION,
}

data class AutonomousStep(
    val stepId: String,
    val index: Int,
    val title: String,
    val detail: String,
    val internalKind: InternalStepKind,
    val actionProposal: ActionProposal? = null,
    val memoryContent: String? = null,
    val taskTitle: String? = null,
    val risk: ActionRisk = actionProposal?.risk ?: ActionRisk.LOW,
    val requiresApproval: Boolean,
    val status: AutonomousStepStatus = AutonomousStepStatus.PENDING,
    val outcomeDetail: String? = null,
)

data class AutonomousPlan(
    val planId: String,
    val taskId: String,
    val userInstruction: String,
    val summary: String,
    val source: PlanSource,
    val steps: List<AutonomousStep>,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class AutonomousProgressSnapshot(
    val planId: String? = null,
    val taskId: String? = null,
    val userInstruction: String = "",
    val planSummary: String = "",
    val planSource: PlanSource? = null,
    val runStatus: AutonomousRunStatus = AutonomousRunStatus.IDLE,
    val sessionState: SessionState = SessionState.IDLE,
    val currentStepIndex: Int = -1,
    val steps: List<AutonomousStep> = emptyList(),
    val pendingApprovalStep: AutonomousStep? = null,
    val statusMessage: String = "",
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    val isActive: Boolean
        get() = runStatus in setOf(
            AutonomousRunStatus.PLANNING,
            AutonomousRunStatus.RUNNING,
            AutonomousRunStatus.AWAITING_APPROVAL,
            AutonomousRunStatus.PAUSED,
        )

    val progressFraction: Float
        get() {
            if (steps.isEmpty()) return 0f
            val settled = steps.count {
                it.status in setOf(
                    AutonomousStepStatus.COMPLETED,
                    AutonomousStepStatus.FAILED,
                    AutonomousStepStatus.SKIPPED,
                    AutonomousStepStatus.CANCELLED,
                )
            }
            return settled.toFloat() / steps.size.toFloat()
        }
}

sealed interface AutonomousPlanResult {
    data class Ready(val plan: AutonomousPlan) : AutonomousPlanResult
    data class NeedsModel(val instruction: String, val reason: String) : AutonomousPlanResult
    data class Error(val reason: String) : AutonomousPlanResult
}

/**
 * Risk classifier enforcing which actions may run automatically in [AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK]
 * and which always require explicit user approval.
 */
object ActionRiskPolicy {

    /**
     * Externally consequential or potentially irreversible actions always require confirmation.
     */
    fun requiresUserApproval(
        mode: AutonomousExecutionMode,
        internalKind: InternalStepKind,
        actionProposal: ActionProposal?,
    ): Boolean {
        if (mode == AutonomousExecutionMode.MANUAL_CONFIRM_ALL) return true
        return when (internalKind) {
            InternalStepKind.SAVE_MEMORY,
            InternalStepKind.CREATE_TASK,
            InternalStepKind.SUMMARIZE_CONTEXT,
            -> false

            InternalStepKind.RUN_ACTION -> {
                val proposal = actionProposal ?: return true
                if (proposal.approvalRequired) return true
                if (proposal.risk != ActionRisk.LOW) return true
                when (proposal.kind) {
                    // Low-risk reversible local intents can proceed autonomously.
                    ActionKind.COPY_TEXT,
                    ActionKind.WAIT,
                    ActionKind.SET_ALARM,
                    ActionKind.OPEN_APP,
                    -> false

                    // External sharing, outbound drafts, external URLs, and manual handoffs always pause for approval.
                    ActionKind.SHARE_TEXT,
                    ActionKind.DRAFT_EMAIL,
                    ActionKind.OPEN_URL,
                    ActionKind.MANUAL_HANDOFF,
                    -> true
                }
            }
        }
    }

    fun effectiveRisk(kind: ActionKind, declaredRisk: ActionRisk): ActionRisk {
        val floor = when (kind) {
            ActionKind.DRAFT_EMAIL -> ActionRisk.SENSITIVE
            ActionKind.SHARE_TEXT, ActionKind.OPEN_URL -> ActionRisk.ELEVATED
            ActionKind.COPY_TEXT, ActionKind.WAIT, ActionKind.SET_ALARM,
            ActionKind.OPEN_APP, ActionKind.MANUAL_HANDOFF,
            -> ActionRisk.LOW
        }
        return if (declaredRisk.ordinal >= floor.ordinal) declaredRisk else floor
    }
}
