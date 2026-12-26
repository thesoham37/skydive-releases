package com.soham.skydive.agent

import com.soham.skydive.actions.ActionBroker
import com.soham.skydive.actions.ActionExecutionOutcome
import com.soham.skydive.actions.ActionKind
import com.soham.skydive.actions.ActionProposal
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.actions.ActionTarget
import com.soham.skydive.autonomy.AutonomousExecutionMode
import com.soham.skydive.memory.MemoryRepository
import com.soham.skydive.session.InferenceChunk
import com.soham.skydive.session.InferenceGateway
import com.soham.skydive.session.InferenceRequest
import com.soham.skydive.storage.MemorySource
import com.soham.skydive.task.TaskManager
import com.soham.skydive.task.TaskResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import java.util.UUID

sealed interface AgentRunOutcome {
    data class Completed(
        val goal: String,
        val summary: String,
        val observations: List<AgentObservation>,
        val taskId: String?,
    ) : AgentRunOutcome

    data class Partial(
        val goal: String,
        val summary: String,
        val observations: List<AgentObservation>,
        val taskId: String?,
    ) : AgentRunOutcome

    data class NeedsConfirmation(
        val plan: AgentActionPlan,
        val pendingStep: AgentPlanStep,
        val summary: String,
        val taskId: String?,
    ) : AgentRunOutcome

    data class Failed(
        val errorCode: String,
        val message: String,
        val observations: List<AgentObservation> = emptyList(),
        val taskId: String? = null,
    ) : AgentRunOutcome

    data class Cancelled(
        val message: String = "Agent run cancelled.",
        val observations: List<AgentObservation> = emptyList(),
    ) : AgentRunOutcome
}

data class AgentObservation(
    val stepId: String,
    val tool: String,
    val succeeded: Boolean,
    val verified: Boolean,
    val detail: String,
)

/**
 * Provider-independent Autonomous Agent Orchestrator.
 * Executes the full loop:
 * INTENT → MEMORY/CONTEXT → PLAN (with 1 controlled JSON repair retry)
 * → STRICT SCHEMA VALIDATION → RISK/CONFIRMATION POLICY
 * → TOOL EXECUTION → RESULT VERIFICATION → MEMORY UPDATE → SUMMARY.
 */
class AgentOrchestrator(
    private val inferenceGateway: InferenceGateway,
    private val actionBroker: ActionBroker,
    private val taskManager: TaskManager,
    private val memoryRepository: MemoryRepository,
    private val maxSteps: Int = 8,
) {
    /**
     * Generates a validated [AgentActionPlan] using the active [InferenceGateway]
     * (PocketPal AI primary OR Native `llama.cpp` backup), retrying once with a
     * controlled repair prompt if the model returns malformed JSON or invalid schema.
     */
    suspend fun planWithRepair(
        userCommand: String,
        contextHint: String = "",
    ): AgentPlanParseResult {
        if (!inferenceGateway.hasLoadedModel()) {
            return AgentPlanParseResult.Invalid(
                errorCode = "NO_MODEL_LOADED",
                reason = "No active AI model is loaded (PocketPal or local GGUF).",
            )
        }

        val firstRaw = generateText(
            prompt = AgentProtocolParser.buildPlanningPrompt(userCommand, contextHint),
            maxTokens = 512,
        ) ?: return AgentPlanParseResult.Invalid(
            errorCode = "INFERENCE_FAILED",
            reason = "Active model failed to produce a planning response.",
        )

        val firstCheck = AgentProtocolParser.parse(firstRaw, maxSteps = maxSteps)
        if (firstCheck is AgentPlanParseResult.Valid) return firstCheck

        val firstError = firstCheck as AgentPlanParseResult.Invalid
        // One bounded controlled repair attempt for malformed/incomplete structured output.
        val repairRaw = generateText(
            prompt = AgentProtocolParser.buildRepairPrompt(userCommand, firstError.reason, firstRaw),
            maxTokens = 512,
        ) ?: return firstError

        return AgentProtocolParser.parse(repairRaw, maxSteps = maxSteps)
    }

    /**
     * Executes a validated [AgentActionPlan] end-to-end with policy enforcement,
     * post-step verification, and durable task/memory recording.
     */
    suspend fun executePlan(
        plan: AgentActionPlan,
        executionMode: AutonomousExecutionMode = AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK,
        confirmSensitiveSteps: Boolean = false,
        isCancelled: () -> Boolean = { false },
    ): AgentRunOutcome {
        val createdTask = taskManager.create(
            title = plan.goal.take(72),
            description = "Agent plan (${plan.steps.size} steps)",
        )
        val taskId = (createdTask as? TaskResult.Success)?.value?.id
        if (taskId != null) {
            taskManager.start(taskId, step = plan.steps.firstOrNull()?.tool ?: "start")
        }

        val observations = mutableListOf<AgentObservation>()

        for (step in plan.steps) {
            if (isCancelled()) {
                if (taskId != null) taskManager.cancel(taskId, reason = "Cancelled by user")
                return AgentRunOutcome.Cancelled(observations = observations)
            }

            val needsConfirm = when (executionMode) {
                AutonomousExecutionMode.MANUAL_CONFIRM_ALL -> true
                AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK ->
                    step.requiresConfirmation || step.risk != ActionRisk.LOW
            }
            if (needsConfirm && !confirmSensitiveSteps) {
                if (taskId != null) {
                    taskManager.waitForApproval(taskId, detail = "Confirmation required for ${step.tool}")
                }
                return AgentRunOutcome.NeedsConfirmation(
                    plan = plan,
                    pendingStep = step,
                    summary = "Confirmation required before running '${step.tool}'.",
                    taskId = taskId,
                )
            }

            val obs = try {
                executeAndVerifyStep(step, taskId ?: "agent-${UUID.randomUUID().toString().take(8)}", confirmSensitiveSteps || !needsConfirm)
            } catch (ce: CancellationException) {
                if (taskId != null) taskManager.cancel(taskId, reason = "Cancelled during ${step.tool}")
                throw ce
            } catch (t: Throwable) {
                AgentObservation(
                    stepId = step.id,
                    tool = step.tool,
                    succeeded = false,
                    verified = false,
                    detail = t.message ?: t::class.simpleName ?: "Unexpected error",
                )
            }
            observations += obs
        }

        val okCount = observations.count { it.succeeded && it.verified }
        val total = observations.size
        val summary = buildOutcomeSummary(plan.goal, observations)

        // Persist concise verified outcome summary to local memory so future turns retain context.
        if (okCount > 0) {
            runCatching {
                memoryRepository.saveMemoryItem(
                    title = "Agent: ${plan.goal.take(48)}",
                    content = summary,
                    source = MemorySource.TASK_OUTCOME,
                    tags = "agent,verified",
                )
            }
        }

        if (taskId != null) {
            when {
                okCount == total && total > 0 -> taskManager.complete(taskId, summary)
                okCount > 0 -> taskManager.complete(taskId, summary)
                else -> taskManager.fail(taskId, "AGENT_STEPS_FAILED", summary)
            }
        }

        return when {
            okCount == total && total > 0 -> AgentRunOutcome.Completed(plan.goal, summary, observations, taskId)
            okCount > 0 -> AgentRunOutcome.Partial(plan.goal, summary, observations, taskId)
            else -> AgentRunOutcome.Failed("AGENT_EXECUTION_FAILED", summary, observations, taskId)
        }
    }

    private suspend fun executeAndVerifyStep(
        step: AgentPlanStep,
        taskId: String,
        userApproved: Boolean,
    ): AgentObservation {
        return when (step.tool) {
            "save_memory" -> {
                val content = step.arguments["content"].orEmpty()
                val title = step.arguments["title"]?.takeIf { it.isNotBlank() } ?: "Agent note"
                val tags = step.arguments["tags"]?.takeIf { it.isNotBlank() } ?: "agent"
                val saved = memoryRepository.saveMemoryItem(
                    title = title.take(64),
                    content = content,
                    source = MemorySource.USER_EXPLICIT,
                    tags = tags,
                )
                val verified = memoryRepository.searchMemory(content.take(24), limit = 5).any {
                    it.memoryKey == saved.memoryKey || it.content.contains(content.take(24), ignoreCase = true)
                }
                AgentObservation(
                    stepId = step.id,
                    tool = step.tool,
                    succeeded = true,
                    verified = verified,
                    detail = if (verified) "Saved and verified in local memory." else "Saved to local memory.",
                )
            }

            "search_memory" -> {
                val query = step.arguments["query"].orEmpty()
                val hits = memoryRepository.searchMemory(query, limit = 5)
                val detail = if (hits.isEmpty()) {
                    "No matching local memories for '$query'."
                } else {
                    "Found ${hits.size} memory item(s): ${hits.joinToString("; ") { it.title }}"
                }
                AgentObservation(step.id, step.tool, succeeded = true, verified = true, detail = detail)
            }

            "create_task" -> {
                val title = step.arguments["title"].orEmpty()
                val desc = step.arguments["description"].orEmpty()
                when (val res = taskManager.create(title = title, description = desc)) {
                    is TaskResult.Success -> {
                        val verified = taskManager.inspect(res.value.id) != null
                        AgentObservation(step.id, step.tool, true, verified, "Created task '${res.value.title}'.")
                    }
                    is TaskResult.ValidationError -> AgentObservation(step.id, step.tool, false, false, res.message)
                    else -> AgentObservation(step.id, step.tool, false, false, "Failed to create task.")
                }
            }

            "list_tasks" -> {
                val all = taskManager.observeTasks().first()
                val detail = if (all.isEmpty()) {
                    "No local tasks found."
                } else {
                    "${all.size} task(s): ${all.take(5).joinToString("; ") { "${it.title} [${it.state.name}]" }}"
                }
                AgentObservation(step.id, step.tool, true, true, detail)
            }

            "wait" -> {
                val sec = step.arguments["seconds"]?.toLongOrNull()?.coerceIn(1L, 10L) ?: 1L
                delay(sec * 1000L)
                AgentObservation(step.id, step.tool, true, true, "Waited ${sec}s.")
            }

            "manual_handoff" -> {
                val msg = step.arguments["instruction"].orEmpty()
                AgentObservation(step.id, step.tool, false, false, "Manual step required: $msg")
            }

            else -> {
                val proposal = toActionProposal(step, taskId, userApproved)
                    ?: return AgentObservation(step.id, step.tool, false, false, "Unsupported tool '${step.tool}'.")
                when (val out = actionBroker.execute(proposal, userApproved = userApproved)) {
                    is ActionExecutionOutcome.Executed ->
                        AgentObservation(step.id, step.tool, true, true, out.detail)
                    is ActionExecutionOutcome.ManualHandoff ->
                        AgentObservation(step.id, step.tool, false, false, "${out.reason}: ${out.userInstruction}")
                    is ActionExecutionOutcome.ApprovalRequired ->
                        AgentObservation(step.id, step.tool, false, false, "Approval required: ${out.summary}")
                    is ActionExecutionOutcome.PermissionMissing ->
                        AgentObservation(step.id, step.tool, false, false, "Missing permission: ${out.permission}")
                    is ActionExecutionOutcome.Rejected ->
                        AgentObservation(step.id, step.tool, false, false, out.reason)
                    is ActionExecutionOutcome.Unsupported ->
                        AgentObservation(step.id, step.tool, false, false, out.reason)
                    is ActionExecutionOutcome.Failed ->
                        AgentObservation(step.id, step.tool, false, false, out.reason)
                }
            }
        }
    }

    private fun toActionProposal(step: AgentPlanStep, taskId: String, approved: Boolean): ActionProposal? {
        val kind = when (step.tool) {
            "open_application" -> ActionKind.OPEN_APP
            "open_url" -> ActionKind.OPEN_URL
            "share_text" -> ActionKind.SHARE_TEXT
            "draft_email" -> ActionKind.DRAFT_EMAIL
            "set_alarm" -> ActionKind.SET_ALARM
            "copy_text" -> ActionKind.COPY_TEXT
            else -> return null
        }
        val target = ActionTarget(
            packageName = step.arguments["package_name"],
            url = step.arguments["url"],
            label = step.arguments["application"] ?: step.arguments["label"],
        )
        return ActionProposal(
            taskId = taskId,
            actionId = step.id,
            kind = kind,
            target = target,
            arguments = step.arguments,
            expectedState = "Completed ${step.tool}",
            risk = step.risk,
            approvalRequired = !approved && step.requiresConfirmation,
            humanSummary = "${step.tool.replace('_', ' ')}: ${step.arguments.values.joinToString(" ").take(80)}",
        )
    }

    private suspend fun generateText(prompt: String, maxTokens: Int): String? {
        val req = InferenceRequest(
            requestId = "agent-${UUID.randomUUID().toString().take(8)}",
            prompt = prompt,
            maxTokens = maxTokens,
            temperature = 0.1f,
        )
        val chunks = inferenceGateway.generate(req).toList()
        if (chunks.any { it is InferenceChunk.Failed }) return null
        return chunks.filterIsInstance<InferenceChunk.Token>().joinToString("") { it.text }.trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun buildOutcomeSummary(goal: String, observations: List<AgentObservation>): String {
        val ok = observations.count { it.succeeded && it.verified }
        val details = observations.joinToString(" | ") { obs ->
            val tag = if (obs.succeeded && obs.verified) "OK" else "FAIL"
            "$tag ${obs.tool}: ${obs.detail}"
        }
        return "$goal ($ok/${observations.size} verified) — $details"
    }
}
