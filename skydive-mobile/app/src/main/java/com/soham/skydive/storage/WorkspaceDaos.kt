package com.soham.skydive.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.soham.skydive.task.TaskState
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations WHERE archived = 0 ORDER BY updatedAt DESC")
    fun observeActive(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    suspend fun getAll(): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(entity: ConversationEntity)

    @Query("UPDATE conversations SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateTitle(id: String, title: String, updatedAt: Long)

    @Query("UPDATE conversations SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touch(id: String, updatedAt: Long)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("DELETE FROM conversations")
    suspend fun clearAllConversations()

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    suspend fun getMessages(conversationId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentMessagesDesc(conversationId: String, limit: Int): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId")
    suspend fun countMessages(conversationId: String): Int
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_items ORDER BY pinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<MemoryItemEntity>>

    @Query("SELECT * FROM memory_items ORDER BY pinned DESC, updatedAt DESC")
    suspend fun getAll(): List<MemoryItemEntity>

    @Query("SELECT * FROM memory_items WHERE memoryKey = :memoryKey LIMIT 1")
    suspend fun getByKey(memoryKey: String): MemoryItemEntity?

    @Query(
        "SELECT memory_items.* FROM memory_items " +
            "JOIN memory_items_fts ON memory_items.rowid = memory_items_fts.rowid " +
            "WHERE memory_items_fts MATCH :ftsQuery " +
            "ORDER BY memory_items.pinned DESC, memory_items.updatedAt DESC " +
            "LIMIT :limit",
    )
    suspend fun searchFts(ftsQuery: String, limit: Int): List<MemoryItemEntity>

    @Query("SELECT * FROM memory_items WHERE pinned = 1 ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun getPinned(limit: Int): List<MemoryItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MemoryItemEntity): Long

    @Query("DELETE FROM memory_items WHERE memoryKey = :memoryKey")
    suspend fun deleteByKey(memoryKey: String)

    @Query("DELETE FROM memory_items")
    suspend fun clearAll()
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY priority ASC, updatedAt DESC")
    fun observeAll(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE id = :taskId LIMIT 1")
    fun observeById(taskId: String): Flow<TaskEntity?>

    @Query("SELECT * FROM tasks WHERE id = :taskId LIMIT 1")
    suspend fun getById(taskId: String): TaskEntity?

    @Query("SELECT * FROM tasks WHERE state IN (:states) ORDER BY priority ASC, updatedAt DESC")
    suspend fun getByStates(states: List<TaskState>): List<TaskEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTask(task: TaskEntity)

    @Query(
        "UPDATE tasks SET state = :newState, currentStep = :currentStep, " +
            "outcomeSummary = :outcomeSummary, errorCode = :errorCode, " +
            "revision = revision + 1, updatedAt = :updatedAt, completedAt = :completedAt " +
            "WHERE id = :taskId AND revision = :expectedRevision",
    )
    suspend fun updateStateIfRevisionMatches(
        taskId: String,
        expectedRevision: Long,
        newState: TaskState,
        currentStep: String?,
        outcomeSummary: String?,
        errorCode: String?,
        updatedAt: Long,
        completedAt: Long?,
    ): Int

    @Query("DELETE FROM tasks WHERE id = :taskId")
    suspend fun deleteById(taskId: String): Int

    @Query("DELETE FROM tasks")
    suspend fun clearAll()

    @Insert
    suspend fun insertEvent(event: TaskEventEntity): Long

    @Query("SELECT * FROM task_events WHERE taskId = :taskId ORDER BY timestamp ASC, id ASC")
    fun observeEvents(taskId: String): Flow<List<TaskEventEntity>>

    @Query("SELECT * FROM task_events WHERE taskId = :taskId ORDER BY timestamp ASC, id ASC")
    suspend fun getEvents(taskId: String): List<TaskEventEntity>

    @Transaction
    suspend fun createTaskWithEvent(task: TaskEntity, event: TaskEventEntity) {
        insertTask(task)
        insertEvent(event)
    }

    @Transaction
    suspend fun transitionTaskWithEvent(
        taskId: String,
        expectedRevision: Long,
        newState: TaskState,
        currentStep: String?,
        outcomeSummary: String?,
        errorCode: String?,
        updatedAt: Long,
        completedAt: Long?,
        eventType: String,
        fromState: TaskState,
        detail: String,
    ): Boolean {
        val updatedRows = updateStateIfRevisionMatches(
            taskId = taskId,
            expectedRevision = expectedRevision,
            newState = newState,
            currentStep = currentStep,
            outcomeSummary = outcomeSummary,
            errorCode = errorCode,
            updatedAt = updatedAt,
            completedAt = completedAt,
        )
        if (updatedRows != 1) return false
        insertEvent(
            TaskEventEntity(
                taskId = taskId,
                revision = expectedRevision + 1L,
                eventType = eventType,
                fromState = fromState,
                toState = newState,
                detail = detail,
                timestamp = updatedAt,
            ),
        )
        return true
    }
}

@Dao
interface ActionDao {
    @Query("SELECT * FROM action_proposals ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<ActionProposalEntity>>

    @Query("SELECT * FROM action_proposals WHERE taskId = :taskId ORDER BY createdAt ASC")
    fun observeForTask(taskId: String): Flow<List<ActionProposalEntity>>

    @Query("SELECT * FROM action_proposals WHERE actionId = :actionId LIMIT 1")
    suspend fun getById(actionId: String): ActionProposalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProposal(proposal: ActionProposalEntity)

    @Query("UPDATE action_proposals SET status = :status, approvedAt = :approvedAt WHERE actionId = :actionId")
    suspend fun updateProposalStatus(actionId: String, status: ActionExecutionStatus, approvedAt: Long?)

    @Insert
    suspend fun insertResult(result: ActionResultEntity): Long

    @Query("SELECT * FROM action_results WHERE actionId = :actionId ORDER BY executedAt DESC")
    suspend fun getResultsForAction(actionId: String): List<ActionResultEntity>

    @Query("DELETE FROM action_proposals WHERE taskId = :taskId")
    suspend fun deleteForTask(taskId: String)

    @Query("DELETE FROM action_proposals")
    suspend fun clearAll()
}
