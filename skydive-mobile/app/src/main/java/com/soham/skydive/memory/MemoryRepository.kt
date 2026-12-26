package com.soham.skydive.memory

import com.soham.skydive.security.DiagnosticRedactor
import com.soham.skydive.storage.ConversationDao
import com.soham.skydive.storage.ConversationEntity
import com.soham.skydive.storage.MemoryDao
import com.soham.skydive.storage.MemoryItemEntity
import com.soham.skydive.storage.MemorySource
import com.soham.skydive.storage.MessageEntity
import com.soham.skydive.storage.MessageRole
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

data class ConversationSummary(
    val id: String,
    val title: String,
    val modelKey: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

data class MessageRecord(
    val id: String,
    val conversationId: String,
    val role: MessageRole,
    val content: String,
    val modelKey: String?,
    val estimatedTokens: Int,
    val ttftMs: Long?,
    val tokensPerSec: Double?,
    val isCancelled: Boolean,
    val createdAt: Long,
)

data class MemoryItemRecord(
    val memoryKey: String,
    val title: String,
    val content: String,
    val tags: String,
    val source: MemorySource,
    val sourceRefId: String?,
    val pinned: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class ExportedMessage(
    val id: String,
    val role: String,
    val content: String,
    val modelKey: String? = null,
    val createdAt: Long,
    val isCancelled: Boolean,
)

@Serializable
data class ExportedConversation(
    val id: String,
    val title: String,
    val modelKey: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<ExportedMessage>,
)

@Serializable
data class ConversationExportBundle(
    val schemaVersion: Int = 1,
    val exportedAt: Long,
    val redacted: Boolean,
    val conversations: List<ExportedConversation>,
)

interface MemoryRepository {
    fun observeConversations(): Flow<List<ConversationSummary>>
    fun observeMessages(conversationId: String): Flow<List<MessageRecord>>
    fun observeMemoryItems(): Flow<List<MemoryItemRecord>>

    suspend fun createConversation(title: String, modelKey: String? = null): ConversationSummary
    suspend fun getConversation(conversationId: String): ConversationSummary?
    suspend fun renameConversation(conversationId: String, newTitle: String)
    suspend fun deleteConversation(conversationId: String)

    suspend fun appendMessage(
        conversationId: String,
        role: MessageRole,
        content: String,
        modelKey: String? = null,
        ttftMs: Long? = null,
        tokensPerSec: Double? = null,
        isCancelled: Boolean = false,
    ): MessageRecord

    suspend fun getMessages(conversationId: String): List<MessageRecord>
    suspend fun getRecentMessages(conversationId: String, limit: Int): List<MessageRecord>

    suspend fun saveMemoryItem(
        title: String,
        content: String,
        source: MemorySource = MemorySource.USER_EXPLICIT,
        tags: String = "",
        sourceRefId: String? = null,
        pinned: Boolean = false,
        memoryKey: String = UUID.randomUUID().toString(),
    ): MemoryItemRecord

    suspend fun searchMemory(query: String, limit: Int = 8): List<MemoryItemRecord>
    suspend fun deleteMemoryItem(memoryKey: String)

    suspend fun clearConversationHistory()
    suspend fun clearMemory()
    suspend fun clearCacheDirectory(cacheDir: File): Boolean
    suspend fun exportConversationsJson(redacted: Boolean = true): String
}

class RoomMemoryRepository(
    private val conversationDao: ConversationDao,
    private val memoryDao: MemoryDao,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : MemoryRepository {

    private val exportJson = Json { prettyPrint = true }

    override fun observeConversations(): Flow<List<ConversationSummary>> =
        conversationDao.observeActive().map { list -> list.map { it.toSummary() } }

    override fun observeMessages(conversationId: String): Flow<List<MessageRecord>> =
        conversationDao.observeMessages(conversationId).map { list -> list.map { it.toRecord() } }

    override fun observeMemoryItems(): Flow<List<MemoryItemRecord>> =
        memoryDao.observeAll().map { list -> list.map { it.toRecord() } }

    override suspend fun createConversation(title: String, modelKey: String?): ConversationSummary {
        val now = clockMs()
        val entity = ConversationEntity(
            id = UUID.randomUUID().toString(),
            title = title.trim().ifEmpty { "New conversation" },
            modelKey = modelKey,
            createdAt = now,
            updatedAt = now,
        )
        conversationDao.upsertConversation(entity)
        return entity.toSummary()
    }

    override suspend fun getConversation(conversationId: String): ConversationSummary? =
        conversationDao.getById(conversationId)?.toSummary()

    override suspend fun renameConversation(conversationId: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isNotEmpty()) {
            conversationDao.updateTitle(conversationId, clean, clockMs())
        }
    }

    override suspend fun deleteConversation(conversationId: String) {
        conversationDao.deleteConversation(conversationId)
    }

    override suspend fun appendMessage(
        conversationId: String,
        role: MessageRole,
        content: String,
        modelKey: String?,
        ttftMs: Long?,
        tokensPerSec: Double?,
        isCancelled: Boolean,
    ): MessageRecord {
        val now = clockMs()
        val estimated = TokenEstimator.estimateTokens(content)
        val entity = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            role = role,
            content = content,
            modelKey = modelKey,
            estimatedTokens = estimated,
            ttftMs = ttftMs,
            tokensPerSec = tokensPerSec,
            isCancelled = isCancelled,
            createdAt = now,
        )
        conversationDao.insertMessage(entity)
        conversationDao.touch(conversationId, now)
        return entity.toRecord()
    }

    override suspend fun getMessages(conversationId: String): List<MessageRecord> =
        conversationDao.getMessages(conversationId).map { it.toRecord() }

    override suspend fun getRecentMessages(conversationId: String, limit: Int): List<MessageRecord> =
        conversationDao.getRecentMessagesDesc(conversationId, limit.coerceAtLeast(1))
            .reversed()
            .map { it.toRecord() }

    override suspend fun saveMemoryItem(
        title: String,
        content: String,
        source: MemorySource,
        tags: String,
        sourceRefId: String?,
        pinned: Boolean,
        memoryKey: String,
    ): MemoryItemRecord {
        val now = clockMs()
        val existing = memoryDao.getByKey(memoryKey)
        val entity = MemoryItemEntity(
            id = existing?.id ?: 0L,
            memoryKey = memoryKey,
            title = title.trim(),
            content = content.trim(),
            tags = tags.trim(),
            source = source,
            sourceRefId = sourceRefId,
            pinned = pinned,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        memoryDao.upsert(entity)
        return entity.toRecord()
    }

    override suspend fun searchMemory(query: String, limit: Int): List<MemoryItemRecord> {
        val safeLimit = limit.coerceIn(1, 50)
        val sanitized = sanitizeFtsQuery(query)
        val hits = if (sanitized.isNotEmpty()) {
            runCatching { memoryDao.searchFts(sanitized, safeLimit) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        if (hits.size >= safeLimit) return hits.map { it.toRecord() }

        val pinned = memoryDao.getPinned(safeLimit)
        val merged = LinkedHashMap<String, MemoryItemEntity>()
        hits.forEach { merged[it.memoryKey] = it }
        pinned.forEach { if (merged.size < safeLimit) merged.putIfAbsent(it.memoryKey, it) }
        return merged.values.map { it.toRecord() }
    }

    override suspend fun deleteMemoryItem(memoryKey: String) {
        memoryDao.deleteByKey(memoryKey)
    }

    override suspend fun clearConversationHistory() {
        conversationDao.clearAllConversations()
    }

    override suspend fun clearMemory() {
        memoryDao.clearAll()
    }

    override suspend fun clearCacheDirectory(cacheDir: File): Boolean {
        if (!cacheDir.exists()) return true
        val children = cacheDir.listFiles() ?: return true
        return children.all { it.deleteRecursively() }
    }

    override suspend fun exportConversationsJson(redacted: Boolean): String {
        val conversations = conversationDao.getAll().map { convo ->
            val messages = conversationDao.getMessages(convo.id).map { msg ->
                ExportedMessage(
                    id = msg.id,
                    role = msg.role.name,
                    content = if (redacted) DiagnosticRedactor.redactPromptText(msg.content) else msg.content,
                    modelKey = msg.modelKey,
                    createdAt = msg.createdAt,
                    isCancelled = msg.isCancelled,
                )
            }
            ExportedConversation(
                id = convo.id,
                title = if (redacted) DiagnosticRedactor.redact(convo.title) else convo.title,
                modelKey = convo.modelKey,
                createdAt = convo.createdAt,
                updatedAt = convo.updatedAt,
                messages = messages,
            )
        }
        return exportJson.encodeToString(
            ConversationExportBundle(
                exportedAt = clockMs(),
                redacted = redacted,
                conversations = conversations,
            ),
        )
    }

    companion object {
        /**
         * Strips FTS4 syntax operators to prevent malformed MATCH queries from user input.
         */
        fun sanitizeFtsQuery(raw: String): String {
            val tokens = raw
                .lowercase()
                .split(Regex("[^a-z0-9]+"))
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinct()
                .take(8)
            return tokens.joinToString(" OR ") { "$it*" }
        }
    }

    private fun ConversationEntity.toSummary(): ConversationSummary = ConversationSummary(
        id = id,
        title = title,
        modelKey = modelKey,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private fun MessageEntity.toRecord(): MessageRecord = MessageRecord(
        id = id,
        conversationId = conversationId,
        role = role,
        content = content,
        modelKey = modelKey,
        estimatedTokens = estimatedTokens,
        ttftMs = ttftMs,
        tokensPerSec = tokensPerSec,
        isCancelled = isCancelled,
        createdAt = createdAt,
    )

    private fun MemoryItemEntity.toRecord(): MemoryItemRecord = MemoryItemRecord(
        memoryKey = memoryKey,
        title = title,
        content = content,
        tags = tags,
        source = source,
        sourceRefId = sourceRefId,
        pinned = pinned,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}
