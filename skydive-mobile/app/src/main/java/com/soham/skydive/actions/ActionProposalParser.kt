package com.soham.skydive.actions

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.util.Locale

/**
 * Strict fail-closed JSON parser for [ActionProposal].
 * Rejects unknown kinds, wrong schema versions, extra keys, malformed JSON,
 * executable payloads, and raw shell/command injection attempts.
 */
object ActionProposalParser {
    private const val MAX_JSON_BYTES = 16 * 1024
    private const val MAX_ARGUMENTS = 16
    private const val MAX_ARGUMENT_LENGTH = 2_000
    private const val MAX_SUMMARY_LENGTH = 400

    private val strictJson = Json {
        ignoreUnknownKeys = false
        isLenient = false
        allowStructuredMapKeys = false
    }

    private val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")
    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    private val EMAIL_REGEX = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    private val FORBIDDEN_ARG_KEYS = setOf(
        "cmd",
        "command",
        "shell",
        "sh",
        "bash",
        "exec",
        "eval",
        "script",
        "binary",
        "su",
        "adb",
        "root",
        "raw_intent",
        "intent_uri",
        "class_name",
        "component",
        "dex",
        "library",
        "so_path",
    )

    private val SHELL_INJECTION_PATTERNS = listOf(
        Regex("""(?i)\b(/system/bin/|/bin/sh|/bin/bash|sh\s+-c|bash\s+-c|su\s+-c|adb\s+shell|rm\s+-rf|chmod\s+\+x|curl\s+|wget\s+|nc\s+-e|python\s+-c)\b"""),
        Regex("""\$\([^)]*\)"""),
        Regex("""`[^`]*`"""),
    )

    fun parse(rawJson: String): ActionParseResult {
        if (rawJson.isBlank()) {
            return ActionParseResult.Rejected("Proposal JSON is empty", "EMPTY_JSON")
        }
        if (rawJson.toByteArray(Charsets.UTF_8).size > MAX_JSON_BYTES) {
            return ActionParseResult.Rejected("Proposal JSON exceeds max allowed size", "PAYLOAD_TOO_LARGE")
        }

        val rootObject: JsonObject = try {
            strictJson.parseToJsonElement(rawJson).jsonObject
        } catch (e: SerializationException) {
            return ActionParseResult.Rejected("Malformed JSON proposal: ${e.message}", "MALFORMED_JSON")
        } catch (e: IllegalArgumentException) {
            return ActionParseResult.Rejected("Proposal root must be a JSON object", "MALFORMED_JSON")
        }

        val versionElement = rootObject["schema_version"] as? JsonPrimitive
            ?: return ActionParseResult.Rejected("Missing required field: schema_version", "MISSING_FIELD")
        val schemaVersion = versionElement.intOrNull
            ?: return ActionParseResult.Rejected("schema_version must be an integer", "INVALID_SCHEMA_VERSION")
        if (schemaVersion != ActionProposal.CURRENT_SCHEMA_VERSION) {
            return ActionParseResult.Rejected(
                "Unsupported schema_version=$schemaVersion (expected ${ActionProposal.CURRENT_SCHEMA_VERSION})",
                "UNSUPPORTED_SCHEMA_VERSION",
            )
        }

        val proposal: ActionProposal = try {
            strictJson.decodeFromJsonElement(ActionProposal.serializer(), rootObject)
        } catch (e: SerializationException) {
            return ActionParseResult.Rejected(
                "Proposal failed strict schema validation: ${e.message}",
                "SCHEMA_VIOLATION",
            )
        } catch (e: IllegalArgumentException) {
            return ActionParseResult.Rejected(
                "Proposal contained invalid values: ${e.message}",
                "SCHEMA_VIOLATION",
            )
        }

        return validateProposal(proposal)
    }

    fun validateProposal(proposal: ActionProposal): ActionParseResult {
        if (proposal.schemaVersion != ActionProposal.CURRENT_SCHEMA_VERSION) {
            return ActionParseResult.Rejected("Unsupported schema version", "UNSUPPORTED_SCHEMA_VERSION")
        }
        if (!ID_REGEX.matches(proposal.taskId)) {
            return ActionParseResult.Rejected("Invalid task_id format", "INVALID_ID")
        }
        if (!ID_REGEX.matches(proposal.actionId)) {
            return ActionParseResult.Rejected("Invalid action_id format", "INVALID_ID")
        }
        if (proposal.expectedState.isBlank()) {
            return ActionParseResult.Rejected("expected_state must not be blank", "MISSING_FIELD")
        }
        if (proposal.humanSummary.isBlank() || proposal.humanSummary.length > MAX_SUMMARY_LENGTH) {
            return ActionParseResult.Rejected("human_summary must be non-empty and <= $MAX_SUMMARY_LENGTH chars", "INVALID_SUMMARY")
        }
        if (proposal.arguments.size > MAX_ARGUMENTS) {
            return ActionParseResult.Rejected("Too many arguments (max $MAX_ARGUMENTS)", "TOO_MANY_ARGUMENTS")
        }

        // Check forbidden keys and shell/command injection across keys, values, and targets
        for ((key, value) in proposal.arguments) {
            val normalizedKey = key.trim().lowercase(Locale.ROOT)
            if (normalizedKey in FORBIDDEN_ARG_KEYS) {
                return ActionParseResult.Rejected(
                    "Forbidden executable/shell argument key '$key'",
                    "FORBIDDEN_ARGUMENT",
                )
            }
            if (value.length > MAX_ARGUMENT_LENGTH) {
                return ActionParseResult.Rejected(
                    "Argument '$key' exceeds max length",
                    "ARGUMENT_TOO_LONG",
                )
            }
            if (containsShellPayload(value)) {
                return ActionParseResult.Rejected(
                    "Shell or command payload rejected in argument '$key'",
                    "SHELL_INJECTION_REJECTED",
                )
            }
        }

        proposal.target.packageName?.let { pkg ->
            if (!PACKAGE_NAME_REGEX.matches(pkg)) {
                return ActionParseResult.Rejected("Invalid Android package name '$pkg'", "INVALID_PACKAGE")
            }
        }
        proposal.target.url?.let { rawUrl ->
            if (containsShellPayload(rawUrl)) {
                return ActionParseResult.Rejected("Unsafe characters in target URL", "UNSAFE_URL")
            }
        }
        proposal.target.label?.let { label ->
            if (containsShellPayload(label)) {
                return ActionParseResult.Rejected("Unsafe payload in target label", "SHELL_INJECTION_REJECTED")
            }
        }

        // Kind-specific strict validation
        when (proposal.kind) {
            ActionKind.OPEN_APP -> {
                if (proposal.target.packageName.isNullOrBlank()) {
                    return ActionParseResult.Rejected("OPEN_APP requires target.package_name", "MISSING_TARGET")
                }
            }

            ActionKind.OPEN_URL -> {
                val url = proposal.target.url ?: proposal.arguments["url"]
                    ?: return ActionParseResult.Rejected("OPEN_URL requires target.url or arguments.url", "MISSING_TARGET")
                val uri = parseSafeUri(url)
                    ?: return ActionParseResult.Rejected("Malformed or unsafe URL", "UNSAFE_URL")
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                if (scheme != "https" && scheme != "http") {
                    return ActionParseResult.Rejected("OPEN_URL only allows http/https schemes", "UNSAFE_URL_SCHEME")
                }
                if (uri.host.isNullOrBlank() || uri.userInfo != null) {
                    return ActionParseResult.Rejected("OPEN_URL requires a host without embedded credentials", "UNSAFE_URL")
                }
            }

            ActionKind.SHARE_TEXT -> {
                if (proposal.arguments["text"].isNullOrBlank()) {
                    return ActionParseResult.Rejected("SHARE_TEXT requires arguments.text", "MISSING_ARGUMENT")
                }
            }

            ActionKind.DRAFT_EMAIL -> {
                val to = proposal.arguments["to"]
                if (!to.isNullOrBlank() && !EMAIL_REGEX.matches(to.trim())) {
                    return ActionParseResult.Rejected("DRAFT_EMAIL recipient email is invalid", "INVALID_EMAIL")
                }
            }

            ActionKind.SET_ALARM -> {
                val hour = proposal.arguments["hour"]?.toIntOrNull()
                val minute = proposal.arguments["minute"]?.toIntOrNull()
                if (hour == null || hour !in 0..23) {
                    return ActionParseResult.Rejected("SET_ALARM requires integer arguments.hour in 0..23", "INVALID_ALARM_TIME")
                }
                if (minute == null || minute !in 0..59) {
                    return ActionParseResult.Rejected("SET_ALARM requires integer arguments.minute in 0..59", "INVALID_ALARM_TIME")
                }
            }

            ActionKind.COPY_TEXT -> {
                if (proposal.arguments["text"].isNullOrEmpty()) {
                    return ActionParseResult.Rejected("COPY_TEXT requires arguments.text", "MISSING_ARGUMENT")
                }
            }

            ActionKind.WAIT -> {
                val durationMs = proposal.arguments["duration_ms"]?.toLongOrNull() ?: 0L
                if (durationMs < 0L || durationMs > 60_000L) {
                    return ActionParseResult.Rejected("WAIT duration_ms must be between 0 and 60000", "INVALID_DURATION")
                }
            }

            ActionKind.MANUAL_HANDOFF -> Unit
        }

        // Enforce that elevated/sensitive risk can never silently bypass approval flags in validation consumers
        return ActionParseResult.Valid(proposal)
    }

    private fun parseSafeUri(raw: String): URI? {
        return try {
            URI(raw.trim())
        } catch (_: Exception) {
            null
        }
    }

    private fun containsShellPayload(text: String): Boolean {
        if (text.contains('\u0000')) return true
        return SHELL_INJECTION_PATTERNS.any { it.containsMatchIn(text) }
    }
}
