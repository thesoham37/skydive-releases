package com.soham.skydive

import com.soham.skydive.security.DiagnosticRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticRedactorTest {

    @Test
    fun redactsPathsBearerTokensApiKeysAndPrivateFilenames() {
        val raw = """
            Failed reading /data/user/0/com.soham.skydive/files/models/private-model.gguf
            Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.abc.def
            api_key=hf_1234567890abcdefghijklmnop
            prompt="My secret private prompt text"
            memory="Remember user address 123 Main St"
        """.trimIndent()

        val redacted = DiagnosticRedactor.redact(raw)

        assertFalse(redacted.contains("/data/user/0"))
        assertFalse(redacted.contains("private-model.gguf"))
        assertFalse(redacted.contains("eyJhbGci"))
        assertFalse(redacted.contains("hf_1234567890"))
        assertFalse(redacted.contains("My secret private prompt text"))
        assertFalse(redacted.contains("123 Main St"))

        assertTrue(redacted.contains(DiagnosticRedactor.REDACTED_PATH))
        assertTrue(redacted.contains(DiagnosticRedactor.REDACTED_TOKEN))
        assertTrue(redacted.contains(DiagnosticRedactor.REDACTED_PROMPT))
        assertTrue(redacted.contains(DiagnosticRedactor.REDACTED_MEMORY))
    }

    @Test
    fun redactsStructuredFieldsByKeyName() {
        val fields = mapOf(
            "model_path" to "/storage/emulated/0/Download/foo.gguf",
            "auth_token" to "secret-value",
            "user_prompt" to "Confidential message",
            "memory_content" to "Personal preference",
            "status" to "OK",
        )
        val redacted = DiagnosticRedactor.redactFields(fields)

        assertEquals(DiagnosticRedactor.REDACTED_PATH, redacted["model_path"])
        assertEquals(DiagnosticRedactor.REDACTED_TOKEN, redacted["auth_token"])
        assertEquals(DiagnosticRedactor.REDACTED_PROMPT, redacted["user_prompt"])
        assertEquals(DiagnosticRedactor.REDACTED_MEMORY, redacted["memory_content"])
        assertEquals("OK", redacted["status"])
    }
}
