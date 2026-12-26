package com.soham.skydive.task

import kotlinx.coroutines.flow.Flow

/**
 * High-level task coordinator wrapping [TaskRepository].
 * Enforces explicit state machine rules so unstarted/queued tasks are never reported as completed.
 */
class TaskManager(
    private val repository: TaskRepository,
) {
    fun observeTasks(): Flow<List<TaskRecord>> = repository.observeAll()

    fun observeTask(taskId: String): Flow<TaskRecord?> = repository.observeById(taskId)

    fun observeTaskEvents(taskId: String): Flow<List<TaskEventRecord>> = repository.observeEvents(taskId)

    suspend fun create(
        title: String,
        description: String = "",
        modelKey: String? = null,
        conversationId: String? = null,
        priority: Int = 10,
        queueImmediately: Boolean = false,
    ): TaskResult<TaskRecord> = repository.create(
        title = title,
        description = description,
        modelKey = modelKey,
        conversationId = conversationId,
        priority = priority,
        startQueued = queueImmediately,
    )

    suspend fun inspect(taskId: String): TaskRecord? = repository.inspect(taskId)

    suspend fun queue(taskId: String, expectedRevision: Long? = null, detail: String = "Queued for execution"): TaskResult<TaskRecord> =
        transitionResolved(taskId, expectedRevision, TaskState.QUEUED, "QUEUED", detail)

    suspend fun start(
        taskId: String,
        expectedRevision: Long? = null,
        step: String = "Starting task",
    ): TaskResult<TaskRecord> =
        transitionResolved(taskId, expectedRevision, TaskState.RUNNING, "STARTED", step, currentStep = step)

    suspend fun pause(taskId: String, expectedRevision: Long? = null, reason: String = "Paused by user"): TaskResult<TaskRecord> =
        transitionResolved(taskId, expectedRevision, TaskState.PAUSED, "PAUSED", reason)

    suspend fun resume(taskId: String, expectedRevision: Long? = null, detail: String = "Resumed by user"): TaskResult<TaskRecord> =
        transitionResolved(taskId, expectedRevision, TaskState.RUNNING, "RESUMED", detail)

    suspend fun waitForApproval(
        taskId: String,
        expectedRevision: Long? = null,
        detail: String = "Awaiting user approval for action proposal",
    ): TaskResult<TaskRecord> =
        transitionResolved(taskId, expectedRevision, TaskState.WAITING_APPROVAL, "WAITING_APPROVAL", detail)

    suspend fun cancel(taskId: String, expectedRevision: Long? = null, reason: String = "Cancelled by user"): TaskResult<TaskRecord> =
        transitionResolved(taskId, expectedRevision, TaskState.CANCELLED, "CANCELLED", reason, outcomeSummary = reason)

    suspend fun complete(
        taskId: String,
        outcomeSummary: String,
        expectedRevision: Long? = null,
    ): TaskResult<TaskRecord> {
        val current = repository.inspect(taskId) ?: return TaskResult.NotFound(taskId)
        if (current.state == TaskState.DRAFT || current.state == TaskState.QUEUED) {
            return TaskResult.InvalidTransition(taskId, current.state, TaskState.COMPLETED)
        }
        return transitionResolved(
            taskId = taskId,
            expectedRevision = expectedRevision ?: current.revision,
            toState = TaskState.COMPLETED,
            eventType = "COMPLETED",
            detail = outcomeSummary,
            outcomeSummary = outcomeSummary,
        )
    }

    suspend fun fail(
        taskId: String,
        errorCode: String,
        detail: String,
        expectedRevision: Long? = null,
    ): TaskResult<TaskRecord> =
        transitionResolved(
            taskId = taskId,
            expectedRevision = expectedRevision,
            toState = TaskState.FAILED,
            eventType = "FAILED",
            detail = detail,
            outcomeSummary = detail,
            errorCode = errorCode,
        )

    suspend fun delete(taskId: String): Boolean = repository.delete(taskId)

    private suspend fun transitionResolved(
        taskId: String,
        expectedRevision: Long?,
        toState: TaskState,
        eventType: String,
        detail: String,
        currentStep: String? = null,
        outcomeSummary: String? = null,
        errorCode: String? = null,
    ): TaskResult<TaskRecord> {
        val rev = expectedRevision ?: repository.inspect(taskId)?.revision
            ?: return TaskResult.NotFound(taskId)
        return repository.transition(
            taskId = taskId,
            expectedRevision = rev,
            toState = toState,
            eventType = eventType,
            detail = detail,
            currentStep = currentStep,
            outcomeSummary = outcomeSummary,
            errorCode = errorCode,
        )
    }
}
