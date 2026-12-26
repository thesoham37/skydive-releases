package com.soham.skydive.autonomy

import com.soham.skydive.actions.ActionKind
import com.soham.skydive.actions.ActionParseResult
import com.soham.skydive.actions.ActionProposal
import com.soham.skydive.actions.ActionProposalParser
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.actions.ActionTarget
import com.soham.skydive.session.InferenceGateway
import com.soham.skydive.session.InferenceRequest
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID

/**
 * Converts natural-language instructions into validated multi-step [AutonomousPlan]s.
 *
 * Strategy (transparent and honest — zero fake AI):
 * 1. Explicit local command parser handles unambiguous direct device/workspace intents
 *    (multi-step chained via "and then" / "then" / ";") and labels the plan as
 *    [PlanSource.LOCAL_COMMAND_PARSER].
 * 2. When a real local `.gguf` model is loaded via [InferenceGateway], uses the model
 *    with strict JSON planning instructions and validates every action proposal through
 *    [ActionProposalParser] (fail-closed) before execution, labeling it [PlanSource.LOCAL_LLM].
 * 3. For open-ended instructions without a loaded model, returns [AutonomousPlanResult.NeedsModel].
 */
class NaturalLanguagePlanner(
    private val inferenceGateway: InferenceGateway? = null,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = false },
) {

    @Serializable
    private data class LlmPlanPayload(
        val summary: String = "",
        val steps: List<LlmStepPayload> = emptyList(),
    )

    @Serializable
    private data class LlmStepPayload(
        val title: String,
        val detail: String = "",
        val type: String = "action",
        @SerialName("memory_content")
        val memoryContent: String? = null,
        @SerialName("task_title")
        val taskTitle: String? = null,
        val action: ActionProposal? = null,
    )

    suspend fun plan(
        instruction: String,
        taskId: String,
        executionMode: AutonomousExecutionMode,
        contextHint: String = "",
        maxSteps: Int = 8,
    ): AutonomousPlanResult {
        val clean = instruction.trim()
        if (clean.isEmpty()) {
            return AutonomousPlanResult.Error("Instruction cannot be empty.")
        }

        // Fast deterministic parser for unambiguous direct commands (explicitly labeled LOCAL_COMMAND_PARSER).
        val parsedSteps = parseDirectMultiStepCommand(clean, taskId, executionMode, maxSteps)
        if (parsedSteps.isNotEmpty()) {
            val summary = if (parsedSteps.size == 1) {
                "Planned 1 direct step: ${parsedSteps.first().title}"
            } else {
                "Planned ${parsedSteps.size} sequential steps from your instruction"
            }
            return AutonomousPlanResult.Ready(
                AutonomousPlan(
                    planId = "plan-${UUID.randomUUID().toString().take(8)}",
                    taskId = taskId,
                    userInstruction = clean,
                    summary = summary,
                    source = PlanSource.LOCAL_COMMAND_PARSER,
                    steps = parsedSteps,
                ),
            )
        }

        // Open-ended instruction: requires a real loaded local model.
        val gateway = inferenceGateway
        if (gateway == null || !gateway.hasLoadedModel()) {
            return AutonomousPlanResult.NeedsModel(
                instruction = clean,
                reason = "This instruction needs a loaded local .gguf model to plan. Import or download a compatible model in Model Hub, or use a direct command (e.g. \"open settings\", \"set alarm for 07:30\", \"remember ...\", \"create task ...\").",
            )
        }

        val prompt = buildPlannerPrompt(clean, taskId, contextHint)
        val requestId = "plan-req-${UUID.randomUUID().toString().take(8)}"
        return try {
            val chunks = gateway.generate(
                InferenceRequest(
                    requestId = requestId,
                    prompt = prompt,
                    maxTokens = 512,
                    stopSequences = listOf("```\n\n"),
                ),
            ).toList()
            val rawOutput = chunks
                .filterIsInstance<com.soham.skydive.session.InferenceChunk.Token>()
                .joinToString(separator = "") { it.text }
                .trim()
            parseLlmPlanOutput(rawOutput, clean, taskId, executionMode, maxSteps)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AutonomousPlanResult.Error("Local model planning failed: ${t.message ?: t::class.simpleName}")
        }
    }

    internal fun parseLlmPlanOutput(
        rawOutput: String,
        instruction: String,
        taskId: String,
        executionMode: AutonomousExecutionMode,
        maxSteps: Int = 8,
    ): AutonomousPlanResult {
        val jsonBlock = extractJsonObject(rawOutput)
            ?: return AutonomousPlanResult.Error(
                "Local model did not return a valid structured plan JSON.",
            )

        val payload = try {
            json.decodeFromString<LlmPlanPayload>(jsonBlock)
        } catch (e: Exception) {
            return AutonomousPlanResult.Error(
                "Rejected malformed plan JSON: ${e.message ?: "parse error"}",
            )
        }

        if (payload.steps.isEmpty()) {
            return AutonomousPlanResult.Error("Local model returned an empty plan.")
        }

        val validatedSteps = mutableListOf<AutonomousStep>()
        for ((idx, rawStep) in payload.steps.take(maxSteps).withIndex()) {
            val stepId = "step-${idx + 1}"
            val type = rawStep.type.trim().lowercase(Locale.ROOT)
            when (type) {
                "memory", "save_memory" -> {
                    val content = rawStep.memoryContent?.trim().orEmpty()
                    if (content.isBlank()) continue
                    validatedSteps += AutonomousStep(
                        stepId = stepId,
                        index = validatedSteps.size,
                        title = rawStep.title.trim().ifEmpty { "Save note to memory" },
                        detail = rawStep.detail.trim().ifEmpty { content },
                        internalKind = InternalStepKind.SAVE_MEMORY,
                        memoryContent = content,
                        risk = ActionRisk.LOW,
                        requiresApproval = ActionRiskPolicy.requiresUserApproval(
                            executionMode,
                            InternalStepKind.SAVE_MEMORY,
                            null,
                        ),
                    )
                }

                "task", "create_task" -> {
                    val tTitle = rawStep.taskTitle?.trim().orEmpty()
                    if (tTitle.isBlank()) continue
                    validatedSteps += AutonomousStep(
                        stepId = stepId,
                        index = validatedSteps.size,
                        title = rawStep.title.trim().ifEmpty { "Create task: $tTitle" },
                        detail = rawStep.detail.trim().ifEmpty { tTitle },
                        internalKind = InternalStepKind.CREATE_TASK,
                        taskTitle = tTitle,
                        risk = ActionRisk.LOW,
                        requiresApproval = ActionRiskPolicy.requiresUserApproval(
                            executionMode,
                            InternalStepKind.CREATE_TASK,
                            null,
                        ),
                    )
                }

                else -> {
                    val rawAction = rawStep.action ?: continue
                    val reEncoded = json.encodeToString(ActionProposal.serializer(), rawAction)
                    val checked = ActionProposalParser.parse(reEncoded)
                    if (checked !is ActionParseResult.Valid) continue
                    val effRisk = ActionRiskPolicy.effectiveRisk(checked.proposal.kind, checked.proposal.risk)
                    val normalized = checked.proposal.copy(
                        taskId = taskId,
                        actionId = stepId,
                        risk = effRisk,
                        approvalRequired = ActionRiskPolicy.requiresUserApproval(
                            executionMode,
                            InternalStepKind.RUN_ACTION,
                            checked.proposal.copy(risk = effRisk),
                        ),
                    )
                    validatedSteps += AutonomousStep(
                        stepId = stepId,
                        index = validatedSteps.size,
                        title = rawStep.title.trim().ifEmpty { normalized.humanSummary },
                        detail = rawStep.detail.trim().ifEmpty { normalized.humanSummary },
                        internalKind = InternalStepKind.RUN_ACTION,
                        actionProposal = normalized,
                        risk = effRisk,
                        requiresApproval = normalized.approvalRequired,
                    )
                }
            }
        }

        if (validatedSteps.isEmpty()) {
            return AutonomousPlanResult.Error(
                "Plan was rejected because no steps passed safety schema validation.",
            )
        }

        return AutonomousPlanResult.Ready(
            AutonomousPlan(
                planId = "plan-${UUID.randomUUID().toString().take(8)}",
                taskId = taskId,
                userInstruction = instruction,
                summary = payload.summary.trim().ifEmpty {
                    "Planned ${validatedSteps.size} steps from local model"
                },
                source = PlanSource.LOCAL_LLM,
                steps = validatedSteps,
            ),
        )
    }

    internal fun parseDirectMultiStepCommand(
        instruction: String,
        taskId: String,
        executionMode: AutonomousExecutionMode,
        maxSteps: Int = 8,
    ): List<AutonomousStep> {
        val clauses = instruction
            .split(CLAUSE_SPLIT_REGEX)
            .map { it.trim().trimEnd('.', '!') }
            .filter { it.isNotEmpty() }
            .take(maxSteps)

        val steps = mutableListOf<AutonomousStep>()
        for (clause in clauses) {
            val step = parseSingleClause(clause, taskId, steps.size, executionMode) ?: return emptyList()
            steps += step
        }
        return steps
    }

    private fun parseSingleClause(
        clause: String,
        taskId: String,
        index: Int,
        executionMode: AutonomousExecutionMode,
    ): AutonomousStep? {
        val stepId = "step-${index + 1}"
        val lower = clause.lowercase(Locale.ROOT)

        // 1. Save memory: "remember (that) <text>" / "note (that) <text>"
        REMEMBER_REGEX.find(clause)?.let { match ->
            val content = match.groupValues[1].trim()
            if (content.isNotEmpty()) {
                return AutonomousStep(
                    stepId = stepId,
                    index = index,
                    title = "Save to memory",
                    detail = content,
                    internalKind = InternalStepKind.SAVE_MEMORY,
                    memoryContent = content,
                    risk = ActionRisk.LOW,
                    requiresApproval = ActionRiskPolicy.requiresUserApproval(
                        executionMode,
                        InternalStepKind.SAVE_MEMORY,
                        null,
                    ),
                )
            }
        }

        // 2. Create task: "create task <title>" / "add task <title>" / "remind me to <title>"
        TASK_REGEX.find(clause)?.let { match ->
            val title = match.groupValues[1].trim()
            if (title.isNotEmpty()) {
                return AutonomousStep(
                    stepId = stepId,
                    index = index,
                    title = "Create task: $title",
                    detail = "Add \"$title\" to local task list",
                    internalKind = InternalStepKind.CREATE_TASK,
                    taskTitle = title,
                    risk = ActionRisk.LOW,
                    requiresApproval = ActionRiskPolicy.requiresUserApproval(
                        executionMode,
                        InternalStepKind.CREATE_TASK,
                        null,
                    ),
                )
            }
        }

        // 3. Copy text: "copy <text> (to clipboard)"
        COPY_REGEX.find(clause)?.let { match ->
            val text = match.groupValues[1].trim().removeSurrounding("\"").removeSurrounding("'")
            if (text.isNotEmpty()) {
                return buildActionStep(
                    stepId = stepId,
                    index = index,
                    title = "Copy text to clipboard",
                    proposal = ActionProposal(
                        taskId = taskId,
                        actionId = stepId,
                        kind = ActionKind.COPY_TEXT,
                        arguments = mapOf("text" to text),
                        expectedState = "Text copied to device clipboard",
                        risk = ActionRisk.LOW,
                        approvalRequired = false,
                        humanSummary = "Copy \"$text\" to clipboard",
                    ),
                    executionMode = executionMode,
                )
            }
        }

        // 4. Set alarm: "set (an) alarm (for) HH:MM (am/pm) ..."
        ALARM_REGEX.find(clause)?.let { match ->
            var hour = match.groupValues[1].toIntOrNull() ?: return null
            val minute = match.groupValues[2].toIntOrNull() ?: 0
            val meridiem = match.groupValues[3].lowercase(Locale.ROOT)
            if (meridiem == "pm" && hour in 1..11) hour += 12
            if (meridiem == "am" && hour == 12) hour = 0
            if (hour !in 0..23 || minute !in 0..59) return null
            val label = match.groupValues[4].trim().ifEmpty { "Skydive alarm" }
            val formatted = String.format(Locale.US, "%02d:%02d", hour, minute)
            return buildActionStep(
                stepId = stepId,
                index = index,
                title = "Set alarm for $formatted",
                proposal = ActionProposal(
                    taskId = taskId,
                    actionId = stepId,
                    kind = ActionKind.SET_ALARM,
                    arguments = mapOf(
                        "hour" to hour.toString(),
                        "minute" to minute.toString(),
                        "message" to label,
                    ),
                    expectedState = "Alarm scheduled for $formatted",
                    risk = ActionRisk.LOW,
                    approvalRequired = false,
                    humanSummary = "Set alarm \"$label\" for $formatted",
                ),
                executionMode = executionMode,
            )
        }

        // 5. Open URL (elevated — always requires user approval!)
        URL_REGEX.find(clause)?.let { match ->
            val rawUrl = match.groupValues[1].trim()
            val normalizedUrl = if (rawUrl.startsWith("https://", ignoreCase = true)) {
                rawUrl
            } else {
                "https://$rawUrl"
            }
            return buildActionStep(
                stepId = stepId,
                index = index,
                title = "Open link",
                proposal = ActionProposal(
                    taskId = taskId,
                    actionId = stepId,
                    kind = ActionKind.OPEN_URL,
                    target = ActionTarget(url = normalizedUrl, label = normalizedUrl),
                    expectedState = "External browser opens $normalizedUrl",
                    risk = ActionRisk.ELEVATED,
                    approvalRequired = true,
                    humanSummary = "Open external link: $normalizedUrl",
                ),
                executionMode = executionMode,
            )
        }

        // 6. Share text (elevated — always requires user approval!)
        SHARE_REGEX.find(clause)?.let { match ->
            val text = match.groupValues[1].trim().removeSurrounding("\"")
            if (text.isNotEmpty()) {
                return buildActionStep(
                    stepId = stepId,
                    index = index,
                    title = "Share text",
                    proposal = ActionProposal(
                        taskId = taskId,
                        actionId = stepId,
                        kind = ActionKind.SHARE_TEXT,
                        arguments = mapOf("text" to text),
                        expectedState = "Android share sheet opened",
                        risk = ActionRisk.ELEVATED,
                        approvalRequired = true,
                        humanSummary = "Open share sheet with: \"$text\"",
                    ),
                    executionMode = executionMode,
                )
            }
        }

        // 7. Draft email (sensitive — always requires user approval!)
        EMAIL_REGEX.find(clause)?.let { match ->
            val to = match.groupValues[1].trim()
            val subject = match.groupValues[2].trim().ifEmpty { "Draft from Skydive" }
            return buildActionStep(
                stepId = stepId,
                index = index,
                title = "Draft email to $to",
                proposal = ActionProposal(
                    taskId = taskId,
                    actionId = stepId,
                    kind = ActionKind.DRAFT_EMAIL,
                    arguments = mapOf("to" to to, "subject" to subject, "body" to ""),
                    expectedState = "Email composer opened with draft",
                    risk = ActionRisk.SENSITIVE,
                    approvalRequired = true,
                    humanSummary = "Draft email to $to (subject: \"$subject\")",
                ),
                executionMode = executionMode,
            )
        }

        // 8. Open known app package
        if (lower.startsWith("open ") || lower.startsWith("launch ")) {
            val targetName = clause.substringAfter(' ').trim().lowercase(Locale.ROOT)
            val pkg = KNOWN_APP_PACKAGES[targetName]
            if (pkg != null) {
                return buildActionStep(
                    stepId = stepId,
                    index = index,
                    title = "Open ${targetName.replaceFirstChar { it.titlecase(Locale.ROOT) }}",
                    proposal = ActionProposal(
                        taskId = taskId,
                        actionId = stepId,
                        kind = ActionKind.OPEN_APP,
                        target = ActionTarget(packageName = pkg, label = targetName),
                        expectedState = "$targetName opened",
                        risk = ActionRisk.LOW,
                        approvalRequired = false,
                        humanSummary = "Launch $targetName ($pkg)",
                    ),
                    executionMode = executionMode,
                )
            }
        }

        // 9. Wait step: "wait <N> seconds"
        WAIT_REGEX.find(clause)?.let { match ->
            val sec = match.groupValues[1].toIntOrNull()?.coerceIn(1, 30) ?: return null
            return buildActionStep(
                stepId = stepId,
                index = index,
                title = "Wait ${sec}s",
                proposal = ActionProposal(
                    taskId = taskId,
                    actionId = stepId,
                    kind = ActionKind.WAIT,
                    arguments = mapOf("seconds" to sec.toString()),
                    expectedState = "Paused briefly for $sec seconds",
                    risk = ActionRisk.LOW,
                    approvalRequired = false,
                    humanSummary = "Wait $sec seconds before next step",
                ),
                executionMode = executionMode,
            )
        }

        return null
    }

    private fun buildActionStep(
        stepId: String,
        index: Int,
        title: String,
        proposal: ActionProposal,
        executionMode: AutonomousExecutionMode,
    ): AutonomousStep {
        val effRisk = ActionRiskPolicy.effectiveRisk(proposal.kind, proposal.risk)
        val requiresApproval = ActionRiskPolicy.requiresUserApproval(
            executionMode,
            InternalStepKind.RUN_ACTION,
            proposal.copy(risk = effRisk),
        )
        return AutonomousStep(
            stepId = stepId,
            index = index,
            title = title,
            detail = proposal.humanSummary,
            internalKind = InternalStepKind.RUN_ACTION,
            actionProposal = proposal.copy(risk = effRisk, approvalRequired = requiresApproval),
            risk = effRisk,
            requiresApproval = requiresApproval,
        )
    }

    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return raw.substring(start, end + 1)
    }

    private fun buildPlannerPrompt(instruction: String, taskId: String, contextHint: String): String =
        buildString {
            appendLine("You are SKYDIVE MOBILE's safe local task planner.")
            appendLine("Respond with JSON ONLY matching:")
            appendLine("""{"summary":"short summary","steps":[{"title":"...","detail":"...","type":"save_memory|create_task|action","memory_content":null,"task_title":null,"action":{"schema_version":1,"task_id":"$taskId","action_id":"step-1","kind":"open_app|open_url|share_text|draft_email|set_alarm|copy_text|wait|manual_handoff","target":{},"arguments":{},"expected_state":"...","risk":"low|elevated|sensitive","approval_required":true,"human_summary":"..."}}]}""")
            appendLine("Never emit shell commands or executable code. Mark outbound/external actions elevated or sensitive.")
            if (contextHint.isNotBlank()) {
                appendLine("Context: ${contextHint.take(400)}")
            }
            appendLine("User instruction: $instruction")
        }

    companion object {
        private val CLAUSE_SPLIT_REGEX = Regex("""\s+(?:and\s+then|then)\s+|\s*;\s*""", RegexOption.IGNORE_CASE)
        private val REMEMBER_REGEX = Regex("""^(?:please\s+)?(?:remember(?:\s+that)?|save\s+(?:note|memory)(?:\s+that)?|note(?:\s+that)?)\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val TASK_REGEX = Regex("""^(?:please\s+)?(?:create\s+(?:a\s+)?task|add\s+(?:a\s+)?task|remind\s+me\s+to)\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val COPY_REGEX = Regex("""^(?:please\s+)?copy\s+(.+?)(?:\s+to\s+(?:the\s+)?clipboard)?$""", RegexOption.IGNORE_CASE)
        private val ALARM_REGEX = Regex("""^(?:please\s+)?set\s+(?:an\s+)?alarm\s+(?:for\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?:\s+(?:called|labeled|named)\s+(.+))?$""", RegexOption.IGNORE_CASE)
        private val URL_REGEX = Regex("""^(?:please\s+)?(?:open|visit|go\s+to)\s+((?:https://)?[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}(?:/[^\s]*)?)$""", RegexOption.IGNORE_CASE)
        private val SHARE_REGEX = Regex("""^(?:please\s+)?share\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val EMAIL_REGEX = Regex("""^(?:please\s+)?(?:draft\s+(?:an\s+)?email|email)\s+(?:to\s+)?([^\s@]+@[^\s@]+\.[^\s@]+)(?:\s+(?:subject|about)\s+(.+))?$""", RegexOption.IGNORE_CASE)
        private val WAIT_REGEX = Regex("""^(?:please\s+)?wait\s+(\d{1,2})\s*(?:s|sec|secs|second|seconds)$""", RegexOption.IGNORE_CASE)

        val KNOWN_APP_PACKAGES: Map<String, String> = mapOf(
            "settings" to "com.android.settings",
            "camera" to "com.android.camera",
            "clock" to "com.google.android.deskclock",
            "calculator" to "com.google.android.calculator",
            "calendar" to "com.google.android.calendar",
            "contacts" to "com.google.android.contacts",
            "messages" to "com.google.android.apps.messaging",
            "browser" to "com.android.chrome",
            "chrome" to "com.android.chrome",
            "files" to "com.google.android.apps.nbu.files",
            "maps" to "com.google.android.apps.maps",
            "youtube" to "com.google.android.youtube",
        )
    }
}
