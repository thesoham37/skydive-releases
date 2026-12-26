package com.soham.skydive.task

enum class TaskState {
    DRAFT,
    QUEUED,
    RUNNING,
    PAUSED,
    WAITING_APPROVAL,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED
}

/**
 * Explicit task lifecycle state machine.
 * Enforces that unstarted tasks (DRAFT, QUEUED) cannot jump directly to COMPLETED.
 */
object TaskStateMachine {
    private val transitions: Map<TaskState, Set<TaskState>> = mapOf(
        TaskState.DRAFT to setOf(
            TaskState.QUEUED,
            TaskState.RUNNING,
            TaskState.CANCELLED,
            TaskState.FAILED,
        ),
        TaskState.QUEUED to setOf(
            TaskState.RUNNING,
            TaskState.PAUSED,
            TaskState.CANCELLED,
            TaskState.FAILED,
        ),
        TaskState.RUNNING to setOf(
            TaskState.PAUSED,
            TaskState.WAITING_APPROVAL,
            TaskState.COMPLETED,
            TaskState.FAILED,
            TaskState.CANCELLED,
        ),
        TaskState.PAUSED to setOf(
            TaskState.QUEUED,
            TaskState.RUNNING,
            TaskState.CANCELLED,
            TaskState.FAILED,
        ),
        TaskState.WAITING_APPROVAL to setOf(
            TaskState.RUNNING,
            TaskState.PAUSED,
            TaskState.CANCELLED,
            TaskState.FAILED,
        ),
        TaskState.COMPLETED to emptySet(),
        TaskState.FAILED to setOf(TaskState.QUEUED),
        TaskState.CANCELLED to setOf(TaskState.QUEUED),
    )

    fun canTransition(from: TaskState, to: TaskState): Boolean {
        return to in (transitions[from] ?: emptySet())
    }

    fun requireTransition(from: TaskState, to: TaskState) {
        require(canTransition(from, to)) {
            "Illegal task state transition from $from to $to"
        }
    }

    fun allowedNextStates(from: TaskState): Set<TaskState> = transitions[from] ?: emptySet()
}

data class TaskRecord(
    val id: String,
    val title: String,
    val description: String,
    val state: TaskState,
    val modelKey: String?,
    val conversationId: String?,
    val currentStep: String?,
    val outcomeSummary: String?,
    val errorCode: String?,
    val priority: Int,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long?,
)

data class TaskEventRecord(
    val id: Long,
    val taskId: String,
    val revision: Long,
    val eventType: String,
    val fromState: TaskState?,
    val toState: TaskState?,
    val detail: String,
    val timestamp: Long,
)

sealed interface TaskResult<out T> {
    data class Success<T>(val value: T) : TaskResult<T>
    data class NotFound(val taskId: String) : TaskResult<Nothing>
    data class StaleRevision(val taskId: String, val expectedRevision: Long, val actualRevision: Long?) : TaskResult<Nothing>
    data class InvalidTransition(val taskId: String, val from: TaskState, val to: TaskState) : TaskResult<Nothing>
    data class ValidationError(val message: String) : TaskResult<Nothing>
}
