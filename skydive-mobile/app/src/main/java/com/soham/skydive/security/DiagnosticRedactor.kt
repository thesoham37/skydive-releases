package com.soham.skydive.security

/**
 * Redacts local filesystem paths, auth tokens, API keys, private filenames,
 * prompt bodies, and memory text before diagnostics leave memory or are exported.
 */
object DiagnosticRedactor {
    const val REDACTED_PATH = "[REDACTED_PATH]"
    const val REDACTED_TOKEN = "[REDACTED_TOKEN]"
    const val REDACTED_API_KEY = "[REDACTED_API_KEY]"
    const val REDACTED_FILENAME = "[REDACTED_FILE]"
    const val REDACTED_PROMPT = "[REDACTED_PROMPT]"
    const val REDACTED_MEMORY = "[REDACTED_MEMORY]"

    private val BEARER_PATTERN = Regex(
        pattern = """(?i)\b(authorization\s*[:=]\s*bearer\s+|bearer\s+)[A-Za-z0-9\-._~+/]+=*""",
    )

    private val SECRET_KV_PATTERN = Regex(
        pattern = """(?i)\b(api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|id[_-]?token|token|secret|password|client[_-]?secret)(\s*[:=]\s*)(["']?)([^"'\s,;}\]]+)\3""",
    )

    private val KNOWN_KEY_PREFIX_PATTERN = Regex(
        pattern = """\b(hf_[A-Za-z0-9]{12,}|sk-[A-Za-z0-9_\-]{12,}|AIza[0-9A-Za-z_\-]{20,}|ghp_[A-Za-z0-9]{20,}|gho_[A-Za-z0-9]{20,})\b""",
    )

    private val PROMPT_KV_PATTERN = Regex(
        pattern = """(?is)\b(prompt|system_prompt|user_prompt|message_body|raw_output)(\s*[:=]\s*)(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\n\r]+)""",
    )

    private val MEMORY_KV_PATTERN = Regex(
        pattern = """(?is)\b(memory|memory_text|memory_content|note_body)(\s*[:=]\s*)(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\n\r]+)""",
    )

    private val ABSOLUTE_PATH_PATTERN = Regex(
        pattern = """(?:[A-Za-z]:\\(?:[^\\/:*?"<>|\r\n\s]+\\?)+|/(?:data|storage|sdcard|mnt|home|Users|var|tmp|proc|sys|opt|etc)/[^\s"'`,;)\]}]+)""",
    )

    private val PRIVATE_FILE_PATTERN = Regex(
        pattern = """\b[^\s/\\"'`,;()\[\]]+\.(?:gguf|safetensors|litertlm|pem|key|jks|keystore|db|sqlite|sqlite3|env)\b""",
        option = RegexOption.IGNORE_CASE,
    )

    private val SENSITIVE_FIELD_KEYS = setOf(
        "prompt",
        "system_prompt",
        "user_prompt",
        "message",
        "message_body",
        "conversation",
        "memory",
        "memory_text",
        "memory_content",
        "note",
        "note_body",
    )

    private val SECRET_FIELD_KEYS = setOf(
        "token",
        "access_token",
        "refresh_token",
        "auth_token",
        "authorization",
        "api_key",
        "apikey",
        "secret",
        "password",
        "credential",
    )

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var out = input
        out = PROMPT_KV_PATTERN.replace(out) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}$REDACTED_PROMPT"
        }
        out = MEMORY_KV_PATTERN.replace(out) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}$REDACTED_MEMORY"
        }
        out = BEARER_PATTERN.replace(out) { m ->
            "${m.groupValues[1]}$REDACTED_TOKEN"
        }
        out = SECRET_KV_PATTERN.replace(out) { m ->
            val quote = m.groupValues[3]
            "${m.groupValues[1]}${m.groupValues[2]}$quote$REDACTED_TOKEN$quote"
        }
        out = KNOWN_KEY_PREFIX_PATTERN.replace(out, REDACTED_API_KEY)
        out = ABSOLUTE_PATH_PATTERN.replace(out, REDACTED_PATH)
        out = PRIVATE_FILE_PATTERN.replace(out, REDACTED_FILENAME)
        return out
    }

    fun redactFields(fields: Map<String, String>): Map<String, String> {
        return fields.mapValues { (key, value) ->
            val normalized = key.trim().lowercase()
            when {
                normalized in SECRET_FIELD_KEYS -> REDACTED_TOKEN
                normalized in SENSITIVE_FIELD_KEYS -> {
                    if (normalized.contains("memory") || normalized.contains("note")) REDACTED_MEMORY
                    else REDACTED_PROMPT
                }
                normalized.contains("path") || normalized.contains("dir") -> REDACTED_PATH
                normalized.contains("file") -> REDACTED_FILENAME
                else -> redact(value)
            }
        }
    }

    fun redactPromptText(prompt: String): String =
        if (prompt.isEmpty()) "" else "$REDACTED_PROMPT(len=${prompt.length})"

    fun redactMemoryText(memory: String): String =
        if (memory.isEmpty()) "" else "$REDACTED_MEMORY(len=${memory.length})"
}
