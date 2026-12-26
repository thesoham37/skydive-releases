package com.soham.skydive.agent

import com.soham.skydive.actions.ActionRisk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Locale

/**
 * Registered tool descriptor in SKYDIVE's provider-independent Agent Protocol v1.
 * PocketPal's official Local API Server rejects OpenAI native `tools` payloads (`HTTP 400`),
 * so SKYDIVE uses a strict, schema-validated JSON action plan protocol that works identically
 * across PocketPal AI, native `llama.cpp`, and future providers.
 */
data class AgentToolSpec(
    val name: String,
    val description: String,
    val requiredArgs: Set<String> = emptySet(),
    val allowedArgs: Set<String> = emptySet(),
    val baseRisk: ActionRisk = ActionRisk.LOW,
    val requiresConfirmationByDefault: Boolean = false,
)

object AgentToolRegistry {
    val ALL: List<AgentToolSpec> = listOf(
        AgentToolSpec(
            name = "open_application",
            description = "Open an installed app (label or package name).",
            requiredArgs = emptySet(),
            allowedArgs = setOf("application", "package_name"),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
        AgentToolSpec(
            name = "open_url",
            description = "Open an HTTPS website URL in the browser.",
            requiredArgs = setOf("url"),
            allowedArgs = setOf("url"),
            baseRisk = ActionRisk.ELEVATED,
            requiresConfirmationByDefault = true,
        ),
        AgentToolSpec(
            name = "share_text",
            description = "Open Android share sheet for plain text (external sharing).",
            requiredArgs = setOf("text"),
            allowedArgs = setOf("text", "title"),
            baseRisk = ActionRisk.SENSITIVE,
            requiresConfirmationByDefault = true,
        ),
        AgentToolSpec(
            name = "draft_email",
            description = "Prepare an email draft in the user's email app.",
            requiredArgs = setOf("to"),
            allowedArgs = setOf("to", "subject", "body"),
            baseRisk = ActionRisk.SENSITIVE,
            requiresConfirmationByDefault = true,
        ),
        AgentToolSpec(
            name = "set_alarm",
            description = "Set a device alarm (hour 0-23, minute 0-59, optional label).",
            requiredArgs = setOf("hour", "minute"),
            allowedArgs = setOf("hour", "minute", "label"),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
        AgentToolSpec(
            name = "copy_text",
            description = "Copy plain text to the device clipboard.",
            requiredArgs = setOf("text"),
            allowedArgs = setOf("text"),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
        AgentToolSpec(
            name = "save_memory",
            description = "Save a concise note or fact to SKYDIVE local memory.",
            requiredArgs = setOf("content"),
            allowedArgs = setOf("title", "content", "tags"),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
        AgentToolSpec(
            name = "search_memory",
            description = "Search SKYDIVE local persistent memory for a query.",
            requiredArgs = setOf("query"),
            allowedArgs = setOf("query"),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
        AgentToolSpec(
            name = "create_task",
            description = "Create a local task inside SKYDIVE Tasks.",
            requiredArgs = setOf("title"),
            allowedArgs = setOf("title", "description"),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
        AgentToolSpec(
            name = "list_tasks",
            description = "Read current local tasks in SKYDIVE.",
            requiredArgs = emptySet(),
            allowedArgs = emptySet(),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
        AgentToolSpec(
            name = "wait",
            description = "Wait briefly (1-10 seconds) between steps.",
            requiredArgs = setOf("seconds"),
            allowedArgs = setOf("seconds"),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
        AgentToolSpec(
            name = "manual_handoff",
            description = "Guide the user to perform a restricted/unsupported action manually.",
            requiredArgs = setOf("instruction"),
            allowedArgs = setOf("instruction"),
            baseRisk = ActionRisk.LOW,
            requiresConfirmationByDefault = false,
        ),
    )

    private val byName: Map<String, AgentToolSpec> = ALL.associateBy { it.name }

    fun find(toolName: String): AgentToolSpec? = byName[toolName.trim().lowercase(Locale.ROOT)]

    fun formatForPrompt(): String = buildString {
        for (tool in ALL) {
            val args = if (tool.allowedArgs.isEmpty()) "none" else tool.allowedArgs.joinToString(", ")
            appendLine("- ${tool.name} (args: $args): ${tool.description}")
        }
    }
}

data class AgentPlanStep(
    val id: String,
    val tool: String,
    val arguments: Map<String, String>,
    val risk: ActionRisk,
    val requiresConfirmation: Boolean,
)

data class AgentActionPlan(
    val schemaVersion: String,
    val type: String,
    val goal: String,
    val steps: List<AgentPlanStep>,
    val requiresConfirmation: Boolean,
)

sealed interface AgentPlanParseResult {
    data class Valid(val plan: AgentActionPlan) : AgentPlanParseResult
    data class Invalid(val errorCode: String, val reason: String) : AgentPlanParseResult
}

/**
 * Strict, fail-closed validator for SKYDIVE Agent Protocol v1 JSON plans.
 * Rejects:
 * - Missing/wrong `schema_version` or `type`
 * - Unknown tool names
 * - Unexpected or missing required arguments
 * - Shell injection / script / code execution strings
 * - Duplicate `(tool, arguments)` steps (loop prevention)
 * - Unbounded plans (> [maxSteps])
 */
object AgentProtocolParser {
    const val SUPPORTED_SCHEMA_VERSION = "1"
    const val PLAN_TYPE = "action_plan"
    const val MAX_ARG_LENGTH = 800

    private val json = Json {
        ignoreUnknownKeys = false
        isLenient = false
    }

    private val SHELL_INJECTION_REGEX = Regex(
        pattern = """(\$\(|`[^`]*`|\brm\s+-rf\b|\bchmod\s+|\bcurl\s+|\bwget\s+|\bsh\s+-c\b|;\s*(rm|sh|bash|su)\b)""",
        option = RegexOption.IGNORE_CASE,
    )

    private val ALLOWED_ROOT_KEYS = setOf("schema_version", "type", "goal", "steps", "requires_confirmation")
    private val ALLOWED_STEP_KEYS = setOf("id", "tool", "arguments")

    fun parse(rawOutput: String, maxSteps: Int = 8): AgentPlanParseResult {
        val jsonText = extractFirstJsonObject(rawOutput)
            ?: return AgentPlanParseResult.Invalid(
                errorCode = "NO_JSON_OBJECT",
                reason = "Model did not return a JSON action_plan object.",
            )

        val root = try {
            json.parseToJsonElement(jsonText).jsonObject
        } catch (e: Exception) {
            return AgentPlanParseResult.Invalid(
                errorCode = "MALFORMED_JSON",
                reason = "Malformed JSON: ${e.message ?: "parse error"}",
            )
        }

        val unknownRoot = root.keys - ALLOWED_ROOT_KEYS
        if (unknownRoot.isNotEmpty()) {
            return AgentPlanParseResult.Invalid(
                errorCode = "UNKNOWN_KEYS",
                reason = "Unexpected root field(s): ${unknownRoot.joinToString(", ")}",
            )
        }

        val schemaVersion = (root["schema_version"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            return AgentPlanParseResult.Invalid(
                errorCode = "BAD_SCHEMA_VERSION",
                reason = "Expected schema_version \"$SUPPORTED_SCHEMA_VERSION\", got \"${schemaVersion ?: "missing"}\".",
            )
        }

        val type = (root["type"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (type != PLAN_TYPE) {
            return AgentPlanParseResult.Invalid(
                errorCode = "BAD_TYPE",
                reason = "Expected type \"$PLAN_TYPE\", got \"${type ?: "missing"}\".",
            )
        }

        val goal = (root["goal"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (goal.isEmpty()) {
            return AgentPlanParseResult.Invalid(
                errorCode = "MISSING_GOAL",
                reason = "Action plan is missing a non-empty goal.",
            )
        }

        val rawSteps = root["steps"] as? JsonArray
            ?: return AgentPlanParseResult.Invalid("MISSING_STEPS", "Plan must include a steps array.")
        if (rawSteps.isEmpty()) {
            return AgentPlanParseResult.Invalid("EMPTY_STEPS", "Plan contains zero executable steps.")
        }
        if (rawSteps.size > maxSteps) {
            return AgentPlanParseResult.Invalid(
                errorCode = "TOO_MANY_STEPS",
                reason = "Plan exceeded max step limit ($maxSteps).",
            )
        }

        val rootConfirm = (root["requires_confirmation"] as? JsonPrimitive)?.booleanOrNull ?: false
        val seenSignatures = mutableSetOf<String>()
        val validatedSteps = mutableListOf<AgentPlanStep>()

        for ((idx, el) in rawSteps.withIndex()) {
            val stepObj = el as? JsonObject
                ?: return AgentPlanParseResult.Invalid("BAD_STEP", "Step ${idx + 1} must be a JSON object.")

            val unknownStep = stepObj.keys - ALLOWED_STEP_KEYS
            if (unknownStep.isNotEmpty()) {
                return AgentPlanParseResult.Invalid(
                    errorCode = "UNKNOWN_STEP_KEYS",
                    reason = "Step ${idx + 1} has unknown field(s): ${unknownStep.joinToString(", ")}",
                )
            }

            val id = (stepObj["id"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "step_${idx + 1}"
            val toolName = (stepObj["tool"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
                ?: return AgentPlanParseResult.Invalid("MISSING_TOOL", "Step $id is missing tool name.")

            val spec = AgentToolRegistry.find(toolName)
                ?: return AgentPlanParseResult.Invalid(
                    errorCode = "UNKNOWN_TOOL",
                    reason = "Tool '$toolName' is not registered in SKYDIVE.",
                )

            val argsObj = stepObj["arguments"] as? JsonObject ?: JsonObject(emptyMap())
            val unknownArgs = argsObj.keys - spec.allowedArgs
            if (unknownArgs.isNotEmpty()) {
                return AgentPlanParseResult.Invalid(
                    errorCode = "UNKNOWN_ARGS",
                    reason = "Tool '${spec.name}' does not accept arg(s): ${unknownArgs.joinToString(", ")}",
                )
            }

            val argsMap = linkedMapOf<String, String>()
            for ((k, v) in argsObj) {
                val prim = v as? JsonPrimitive
                    ?: return AgentPlanParseResult.Invalid(
                        errorCode = "BAD_ARG_TYPE",
                        reason = "Argument '$k' for '${spec.name}' must be a scalar value.",
                    )
                val strVal = prim.contentOrNull?.trim().orEmpty()
                if (strVal.length > MAX_ARG_LENGTH) {
                    return AgentPlanParseResult.Invalid(
                        errorCode = "ARG_TOO_LONG",
                        reason = "Argument '$k' exceeded $MAX_ARG_LENGTH chars.",
                    )
                }
                if (SHELL_INJECTION_REGEX.containsMatchIn(strVal)) {
                    return AgentPlanParseResult.Invalid(
                        errorCode = "UNSAFE_ARGUMENT",
                        reason = "Rejected unsafe argument pattern in '$k'.",
                    )
                }
                argsMap[k] = strVal
            }

            val missingReq = spec.requiredArgs.filter { argsMap[it].isNullOrBlank() }
            if (missingReq.isNotEmpty()) {
                return AgentPlanParseResult.Invalid(
                    errorCode = "MISSING_REQUIRED_ARGS",
                    reason = "Tool '${spec.name}' missing required arg(s): ${missingReq.joinToString(", ")}",
                )
            }

            // Extra per-tool validation
            if (spec.name == "open_url") {
                val url = argsMap["url"].orEmpty()
                if (!url.startsWith("https://", ignoreCase = true)) {
                    return AgentPlanParseResult.Invalid(
                        errorCode = "UNSAFE_URL",
                        reason = "Only https:// URLs are allowed for open_url.",
                    )
                }
            }
            if (spec.name == "set_alarm") {
                val h = argsMap["hour"]?.toIntOrNull()
                val m = argsMap["minute"]?.toIntOrNull()
                if (h == null || h !in 0..23 || m == null || m !in 0..59) {
                    return AgentPlanParseResult.Invalid(
                        errorCode = "BAD_TIME",
                        reason = "set_alarm requires valid hour (0..23) and minute (0..59).",
                    )
                }
            }
            if (spec.name == "wait") {
                val s = argsMap["seconds"]?.toIntOrNull()
                if (s == null || s !in 1..10) {
                    return AgentPlanParseResult.Invalid(
                        errorCode = "BAD_WAIT",
                        reason = "wait requires seconds between 1 and 10.",
                    )
                }
            }

            // Loop detection: reject identical repeated (tool, arguments) calls inside one plan.
            val sig = "${spec.name}:${argsMap.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value.lowercase(Locale.ROOT)}" }}"
            if (!seenSignatures.add(sig)) {
                return AgentPlanParseResult.Invalid(
                    errorCode = "LOOP_DETECTED",
                    reason = "Plan repeats identical step '${spec.name}' with same arguments.",
                )
            }

            validatedSteps += AgentPlanStep(
                id = id,
                tool = spec.name,
                arguments = argsMap,
                risk = spec.baseRisk,
                requiresConfirmation = spec.requiresConfirmationByDefault || rootConfirm,
            )
        }

        val anyConfirm = rootConfirm || validatedSteps.any { it.requiresConfirmation }
        return AgentPlanParseResult.Valid(
            AgentActionPlan(
                schemaVersion = SUPPORTED_SCHEMA_VERSION,
                type = PLAN_TYPE,
                goal = goal,
                steps = validatedSteps,
                requiresConfirmation = anyConfirm,
            ),
        )
    }

    fun buildPlanningPrompt(userCommand: String, contextHint: String = ""): String = buildString {
        appendLine("You are SKYDIVE's strict Android task planner.")
        appendLine("Return ONLY a single JSON object matching this exact schema (no prose, no markdown):")
        appendLine("""{"schema_version":"1","type":"action_plan","goal":"<short goal>","steps":[{"id":"step_1","tool":"<tool_name>","arguments":{}}],"requires_confirmation":false}""")
        appendLine()
        appendLine("Allowed tools:")
        append(AgentToolRegistry.formatForPrompt())
        appendLine()
        appendLine("Rules:")
        appendLine("- Use only registered tool names and allowed argument keys.")
        appendLine("- Never output shell commands, scripts, or code.")
        appendLine("- Keep steps minimal (1 to 6 steps) and do not repeat identical steps.")
        appendLine("- Set requires_confirmation=true for sharing, emails, external URLs, or sensitive operations.")
        if (contextHint.isNotBlank()) {
            appendLine()
            appendLine("Relevant local context:")
            appendLine(contextHint.take(800))
        }
        appendLine()
        appendLine("User instruction: $userCommand")
    }

    fun buildRepairPrompt(originalCommand: String, invalidReason: String, previousOutput: String): String = buildString {
        appendLine("Your previous JSON action_plan was rejected: $invalidReason")
        appendLine("Previous output:")
        appendLine(previousOutput.take(600))
        appendLine()
        appendLine("Output ONLY a corrected valid JSON object matching schema_version=\"1\", type=\"action_plan\", goal, steps, requires_confirmation.")
        appendLine("Allowed tools:")
        append(AgentToolRegistry.formatForPrompt())
        appendLine("Original user instruction: $originalCommand")
    }

    /** Heuristic check for whether an open-ended utterance should enter the structured agent loop. */
    fun looksLikeActionRequest(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.endsWith("?") && !lower.contains("and ")) return false
        return ACTION_INTENT_REGEX.containsMatchIn(lower)
    }

    private val ACTION_INTENT_REGEX = Regex(
        """^(please\s+)?(open|launch|start|set\s+an?\s+alarm|alarm|remind\s+me|create\s+(a\s+)?task|add\s+(a\s+)?task|remember|save\s+(a\s+)?note|take\s+(a\s+)?note|note\s+that|copy|share|send|draft\s+(an?\s+)?email|email|list\s+(my\s+)?tasks|search\s+(my\s+)?memory|organize\s+my\s+(day|tasks)|plan\s+my\s+(day|morning|tasks))\b""",
    )

    internal fun extractFirstJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        val start = trimmed.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until trimmed.length) {
            val c = trimmed[i]
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && inString) {
                escape = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') depth++
                if (c == '}') {
                    depth--
                    if (depth == 0) return trimmed.substring(start, i + 1)
                }
            }
        }
        return null
    }
}
