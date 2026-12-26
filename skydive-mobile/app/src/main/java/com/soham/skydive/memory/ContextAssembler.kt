package com.soham.skydive.memory

import com.soham.skydive.storage.MessageRole
import kotlin.math.ceil

/**
 * Conservative character-to-token estimator used before native tokenization is invoked.
 * Over-estimates slightly (~3.2 chars/token + per-message framing) so assembled prompts
 * stay safely inside the model's real context window.
 */
object TokenEstimator {
    private const val CHARS_PER_TOKEN = 3.2
    const val MESSAGE_FRAMING_TOKENS = 6

    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        return ceil(text.length / CHARS_PER_TOKEN).toInt().coerceAtLeast(1)
    }

    fun estimateMessageTokens(role: MessageRole, content: String): Int {
        return MESSAGE_FRAMING_TOKENS + estimateTokens(role.name) + estimateTokens(content)
    }
}

data class ContextBudget(
    val contextLimitTokens: Int,
    val reservedOutputTokens: Int,
    val maxMemoryShareFraction: Float = 0.25f,
) {
    init {
        require(contextLimitTokens > 0) { "contextLimitTokens must be positive" }
        require(reservedOutputTokens >= 0) { "reservedOutputTokens must be non-negative" }
    }

    val availableInputTokens: Int
        get() = (contextLimitTokens - reservedOutputTokens).coerceAtLeast(0)
}

data class AssembledContext(
    val promptText: String,
    val systemPromptIncluded: String,
    val includedMemory: List<MemoryItemRecord>,
    val includedMessages: List<MessageRecord>,
    val droppedMessageCount: Int,
    val droppedMemoryCount: Int,
    val estimatedPromptTokens: Int,
    val availableInputTokens: Int,
    val reservedOutputTokens: Int,
    val contextLimitTokens: Int,
) {
    val fitsWithinBudget: Boolean
        get() = estimatedPromptTokens + reservedOutputTokens <= contextLimitTokens
}

/**
 * Assembles model prompt context strictly within the model's actual [ContextBudget].
 * Prioritizes:
 * 1. System prompt (trimmed safely only if larger than total input budget)
 * 2. Explicit/FTS-retrieved relevant memory items (bounded to maxMemoryShareFraction)
 * 3. Most recent conversation messages, trimming oldest messages first.
 */
class ContextAssembler {

    fun assemble(
        systemPrompt: String,
        recentMessages: List<MessageRecord>,
        relevantMemory: List<MemoryItemRecord>,
        budget: ContextBudget,
        currentUserMessage: MessageRecord? = null,
    ): AssembledContext {
        val available = budget.availableInputTokens
        if (available == 0) {
            return AssembledContext(
                promptText = "",
                systemPromptIncluded = "",
                includedMemory = emptyList(),
                includedMessages = emptyList(),
                droppedMessageCount = recentMessages.size + if (currentUserMessage != null) 1 else 0,
                droppedMemoryCount = relevantMemory.size,
                estimatedPromptTokens = 0,
                availableInputTokens = 0,
                reservedOutputTokens = budget.reservedOutputTokens,
                contextLimitTokens = budget.contextLimitTokens,
            )
        }

        // 1. System prompt (reserve minimum room if possible)
        val systemText = systemPrompt.trim()
        val systemHeaderTokens = if (systemText.isNotEmpty()) {
            TokenEstimator.MESSAGE_FRAMING_TOKENS + TokenEstimator.estimateTokens(systemText)
        } else {
            0
        }

        val effectiveSystem = if (systemHeaderTokens <= available) {
            systemText
        } else {
            val allowedChars = ((available - TokenEstimator.MESSAGE_FRAMING_TOKENS).coerceAtLeast(0) * 3)
            systemText.take(allowedChars)
        }
        var usedTokens = if (effectiveSystem.isNotEmpty()) {
            TokenEstimator.MESSAGE_FRAMING_TOKENS + TokenEstimator.estimateTokens(effectiveSystem)
        } else {
            0
        }.coerceAtMost(available)

        // 2. Always attempt to reserve space for the newest user message before optional memory
        val allMessages = buildList {
            addAll(recentMessages.sortedBy { it.createdAt })
            if (currentUserMessage != null) add(currentUserMessage)
        }
        val latestMessage = allMessages.lastOrNull()
        val latestMessageCost = latestMessage?.let {
            TokenEstimator.estimateMessageTokens(it.role, it.content)
        } ?: 0

        val remainingAfterSystem = (available - usedTokens).coerceAtLeast(0)
        val reserveForLatest = latestMessageCost.coerceAtMost(remainingAfterSystem)

        // 3. Select relevant memory items within memory share cap
        val memoryBudgetCap = (
            ((remainingAfterSystem - reserveForLatest).coerceAtLeast(0)) *
                budget.maxMemoryShareFraction.coerceIn(0f, 0.5f)
            ).toInt()
        val memoryHeaderTokens = if (relevantMemory.isNotEmpty()) 6 else 0
        var memoryUsed = 0
        val selectedMemory = mutableListOf<MemoryItemRecord>()

        if (memoryBudgetCap > memoryHeaderTokens) {
            for (item in relevantMemory) {
                val itemLine = "- ${item.title}: ${item.content}"
                val itemCost = TokenEstimator.estimateTokens(itemLine) + 2
                val projected = memoryUsed + (if (selectedMemory.isEmpty()) memoryHeaderTokens else 0) + itemCost
                if (projected <= memoryBudgetCap) {
                    if (selectedMemory.isEmpty()) memoryUsed += memoryHeaderTokens
                    memoryUsed += itemCost
                    selectedMemory.add(item)
                }
            }
        }
        usedTokens += memoryUsed

        // 4. Fill remaining budget with messages from newest to oldest
        val remainingForMessages = (available - usedTokens).coerceAtLeast(0)
        var messageTokensUsed = 0
        val selectedReversed = mutableListOf<MessageRecord>()

        for (i in allMessages.indices.reversed()) {
            val msg = allMessages[i]
            val msgCost = TokenEstimator.estimateMessageTokens(msg.role, msg.content)
            if (messageTokensUsed + msgCost <= remainingForMessages) {
                messageTokensUsed += msgCost
                selectedReversed.add(msg)
            } else {
                // Stop at first oldest-overflowing message to preserve contiguous recent history
                break
            }
        }

        val selectedMessages = selectedReversed.asReversed()
        usedTokens += messageTokensUsed

        val promptText = buildPromptText(effectiveSystem, selectedMemory, selectedMessages)

        return AssembledContext(
            promptText = promptText,
            systemPromptIncluded = effectiveSystem,
            includedMemory = selectedMemory,
            includedMessages = selectedMessages,
            droppedMessageCount = (allMessages.size - selectedMessages.size).coerceAtLeast(0),
            droppedMemoryCount = (relevantMemory.size - selectedMemory.size).coerceAtLeast(0),
            estimatedPromptTokens = usedTokens.coerceAtMost(available),
            availableInputTokens = available,
            reservedOutputTokens = budget.reservedOutputTokens,
            contextLimitTokens = budget.contextLimitTokens,
        )
    }

    private fun buildPromptText(
        systemPrompt: String,
        memoryItems: List<MemoryItemRecord>,
        messages: List<MessageRecord>,
    ): String {
        val sb = StringBuilder()
        if (systemPrompt.isNotEmpty()) {
            sb.append("<|system|>\n").append(systemPrompt).append("\n</|system|>\n\n")
        }
        if (memoryItems.isNotEmpty()) {
            sb.append("<|memory|>\n")
            for (item in memoryItems) {
                sb.append("- ").append(item.title).append(": ").append(item.content).append('\n')
            }
            sb.append("</|memory|>\n\n")
        }
        for (msg in messages) {
            val tag = msg.role.name.lowercase()
            sb.append("<|").append(tag).append("|>\n")
                .append(msg.content)
                .append("\n</|").append(tag).append("|>\n")
        }
        sb.append("<|assistant|>\n")
        return sb.toString()
    }
}
