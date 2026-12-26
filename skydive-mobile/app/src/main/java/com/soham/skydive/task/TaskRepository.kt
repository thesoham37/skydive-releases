package com.soham.skydive.task

import com.soham.skydive.storage.TaskDao
import com.soham.skydive.storage.TaskEntity
import com.soham.skydive.storage.TaskEventEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

interface TaskRepository {
    fun observeAll(): Flow<List<TaskRecord>>
    fun observeById(taskId: String): Flow<TaskRecord?>
    fun observeEvents(taskId: String): Flow<List<TaskEventRecord>>

    suspend fun create(
        title: String,
        description: String = "",
        modelKey: String? = null,
        conversationId: String? = null,
        priority: Int = 10,
        startQueued: Boolean = false,
    ): TaskResult<TaskRecord>

    suspend fun inspect(taskId: String): TaskRecord?
    suspend fun getEvents(taskId: String): List<TaskEventRecord>

    suspend fun transition(
        taskId: String,
        expectedRevision: Long,
        toState: TaskState,
        eventType: String,
        detail: String,
        currentStep: String? = null,
        outcomeSummary: String? = null,
        errorCode: String? = null,
    ): TaskResult<TaskRecord>

    suspend fun delete(taskId: String): Boolean
}

class RoomTaskRepository(
    private val taskDao: TaskDao,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : TaskRepository {

    override fun observeAll(): Flow<List<TaskRecord>> =
        taskDao.observeAll().map { list -> list.map { it.toRecord() } }

    override fun observeById(taskId: String): Flow<TaskRecord?> =
        taskDao.observeById(taskId).map { it?.toRecord() }

    override fun observeEvents(taskId: String): Flow<List<TaskEventRecord>> =
        taskDao.observeEvents(taskId).map { list -> list.map { it.toRecord() } }

    override suspend fun create(
        title: String,
        description: String,
        modelKey: String?,
        conversationId: String?,
        priority: Int,
        startQueued: Boolean,
    ): TaskResult<TaskRecord> {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) {
            return TaskResult.ValidationError("Task title must not be empty")
        }
        val now = clockMs()
        val id = UUID.randomUUID().toString()
        val initialState = if (startQueued) TaskState.QUEUED else TaskState.DRAFT
        val entity = TaskEntity(
            id = id,
            title = trimmedTitle,
            description = description.trim(),
            state = initialState,
            modelKey = modelKey,
            conversationId = conversationId,
            priority = priority,
            revision = 1L,
            createdAt = now,
            updatedAt = now,
        )
        val event = TaskEventEntity(
            taskId = id,
            revision = 1L,
            eventType = "CREATED",
            fromState = null,
            toState = initialState,
            detail = "Task created in $initialState state",
            timestamp = now,
        )
        taskDao.createTaskWithEvent(entity, event)
        return TaskResult.Success(entity.toRecord())
    }

    override suspend fun inspect(taskId: String): TaskRecord? =
        taskDao.getById(taskId)?.toRecord()

    override suspend fun getEvents(taskId: String): List<TaskEventRecord> =
        taskDao.getEvents(taskId).map { it.toRecord() }

    override suspend fun transition(
        taskId: String,
        expectedRevision: Long,
        toState: TaskState,
        eventType: String,
        detail: String,
        currentStep: String?,
        outcomeSummary: String?,
        errorCode: String?,
    ): TaskResult<TaskRecord> {
        val current = taskDao.getById(taskId) ?: return TaskResult.NotFound(taskId)
        if (current.revision != expectedRevision) {
            return TaskResult.StaleRevision(taskId, expectedRevision, current.revision)
        }
        if (!TaskStateMachine.canTransition(current.state, toState)) {
            return TaskResult.InvalidTransition(taskId, current.state, toState)
        }

        val now = clockMs()
        val completedAt = if (toState == TaskState.COMPLETED) now else current.completedAt
        val committed = taskDao.transitionTaskWithEvent(
            taskId = taskId,
            expectedRevision = expectedRevision,
            newState = toState,
            currentStep = currentStep ?: current.currentStep,
            outcomeSummary = outcomeSummary ?: current.outcomeSummary,
            errorCode = errorCode,
            updatedAt = now,
            completedAt = completedAt,
            eventType = eventType,
            fromState = current.state,
            detail = detail,
        )
        if (!committed) {
            val latest = taskDao.getById(taskId)
            return TaskResult.StaleRevision(taskId, expectedRevision, latest?.revision)
        }
        return taskDao.getById(taskId)?.toRecord()
            ?.let { TaskResult.Success(it) }
            ?: TaskResult.NotFound(taskId)
    }

    override suspend fun delete(taskId: String): Boolean =
        taskDao.deleteById(taskId) > 0

    private fun TaskEntity.toRecord(): TaskRecord = TaskRecord(
        id = id,
        title = title,
        description = description,
        state = state,
        modelKey = modelKey,
        conversationId = conversationId,
        currentStep = currentStep,
        outcomeSummary = outcomeSummary,
        errorCode = errorCode,
        priority = priority,
        revision = revision,
        createdAt = createdAt,
        updatedAt = updatedAt,
        completedAt = completedAt,
    )

    private fun TaskEventEntity.toRecord(): TaskEventRecord = TaskEventRecord(
        id = id,
        taskId = taskId,
        revision = revision,
        eventType = eventType,
        fromState = fromState,
        toState = toState,
        detail = detail,
        timestamp = timestamp,
    )
}
