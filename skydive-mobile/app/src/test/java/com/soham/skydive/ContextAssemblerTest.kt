package com.soham.skydive

import com.soham.skydive.memory.ContextAssembler
import com.soham.skydive.memory.ContextBudget
import com.soham.skydive.memory.MemoryItemRecord
import com.soham.skydive.memory.MessageRecord
import com.soham.skydive.storage.MemorySource
import com.soham.skydive.storage.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextAssemblerTest {

    private val assembler = ContextAssembler()

    @Test
    fun trimsOldestMessagesFirstAndStaysWithinContextBudget() {
        val messages = (1..12).map { i ->
            MessageRecord(
                id = "m-$i",
                conversationId = "c-1",
                role = if (i % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT,
                content = "Message number $i " + "detail ".repeat(15),
                modelKey = "m",
                estimatedTokens = 0,
                ttftMs = null,
                tokensPerSec = null,
                isCancelled = false,
                createdAt = i.toLong(),
            )
        }
        val memory = listOf(
            MemoryItemRecord(
                memoryKey = "mem-1",
                title = "Device",
                content = "Primary phone is Redmi 13 5G.",
                tags = "device",
                source = MemorySource.USER_EXPLICIT,
                sourceRefId = null,
                pinned = true,
                createdAt = 1L,
                updatedAt = 2L,
            ),
        )
        val budget = ContextBudget(contextLimitTokens = 260, reservedOutputTokens = 60, maxMemoryShareFraction = 0.25f)

        val assembled = assembler.assemble(
            systemPrompt = "You are a concise local assistant.",
            recentMessages = messages,
            relevantMemory = memory,
            budget = budget,
        )

        assertTrue(assembled.fitsWithinBudget)
        assertTrue(assembled.estimatedPromptTokens <= budget.availableInputTokens)
        assertTrue(assembled.droppedMessageCount > 0)
        // Newest message must be retained, oldest dropped
        assertEquals("m-12", assembled.includedMessages.last().id)
        assertFalse(assembled.includedMessages.any { it.id == "m-1" })
        // Relevant memory fits within its capped share
        assertEquals(1, assembled.includedMemory.size)
        assertTrue(assembled.promptText.contains("Redmi 13 5G"))
    }

    @Test
    fun capsMemorySoItDoesNotStarveLatestUserPrompt() {
        val hugeMemory = (1..10).map { i ->
            MemoryItemRecord(
                memoryKey = "mem-$i",
                title = "Note $i",
                content = "Long remembered fact ".repeat(20),
                tags = "note",
                source = MemorySource.CONVERSATION_DERIVED,
                sourceRefId = null,
                pinned = false,
                createdAt = i.toLong(),
                updatedAt = i.toLong(),
            )
        }
        val latest = MessageRecord(
            id = "latest",
            conversationId = "c-1",
            role = MessageRole.USER,
            content = "Summarize my schedule for tomorrow.",
            modelKey = null,
            estimatedTokens = 0,
            ttftMs = null,
            tokensPerSec = null,
            isCancelled = false,
            createdAt = 100L,
        )
        val budget = ContextBudget(contextLimitTokens = 180, reservedOutputTokens = 50, maxMemoryShareFraction = 0.25f)

        val assembled = assembler.assemble(
            systemPrompt = "Be helpful.",
            recentMessages = emptyList(),
            relevantMemory = hugeMemory,
            budget = budget,
            currentUserMessage = latest,
        )

        assertTrue(assembled.fitsWithinBudget)
        assertEquals(listOf("latest"), assembled.includedMessages.map { it.id })
        assertTrue(assembled.droppedMemoryCount > 0)
    }
}
