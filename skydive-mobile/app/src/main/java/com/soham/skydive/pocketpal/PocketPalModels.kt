package com.soham.skydive.pocketpal

import kotlinx.serialization.Serializable

/**
 * Verified facts from official PocketPal AI (`a-ghorbani/pocketpal-ai`, v1.25.1):
 * - Android package name: `com.pocketpalai`
 * - Local API Server default port: `8080` (`127.0.0.1:8080`, range `1024..65535`)
 * - Supported endpoints: `GET /v1/models`, `POST /v1/chat/completions`
 * - Max completion tokens: default `1024`, capped at `2048`
 * - Deep link: `pocketpal://hub/run?repo_id=<org/name>&filename=<optional.gguf>&source=skydive`
 */
object PocketPalConstants {
    const val PACKAGE_NAME = "com.pocketpalai"
    const val E2E_PACKAGE_NAME = "com.pocketpalai.e2e"
    const val DEFAULT_HOST = "127.0.0.1"
    const val DEFAULT_PORT = 8080
    const val MIN_PORT = 1024
    const val MAX_PORT = 65535
    const val DEFAULT_MAX_TOKENS = 1024
    const val SERVER_MAX_TOKENS_CAP = 2048
    const val MODELS_PATH = "/v1/models"
    const val CHAT_COMPLETIONS_PATH = "/v1/chat/completions"
    const val DEEP_LINK_SCHEME = "pocketpal"
    const val DEEP_LINK_HOST = "hub"
    const val DEEP_LINK_PATH = "run"
}

@Serializable
data class PocketPalConfig(
    val host: String = PocketPalConstants.DEFAULT_HOST,
    val port: Int = PocketPalConstants.DEFAULT_PORT,
    val allowCustomLanHost: Boolean = false,
    val enableThinkingByDefault: Boolean = false,
    val requestTimeoutSec: Int = 90,
) {
    val baseUrl: String
        get() = "http://${host.trim()}:$port"

    fun isLoopbackHost(): Boolean {
        val h = host.trim().lowercase()
        return h == "127.0.0.1" || h == "localhost" || h == "::1"
    }

    fun validate(): Result<Unit> {
        val h = host.trim()
        if (h.isEmpty()) {
            return Result.failure(IllegalArgumentException("PocketPal host cannot be empty"))
        }
        if (port !in PocketPalConstants.MIN_PORT..PocketPalConstants.MAX_PORT) {
            return Result.failure(
                IllegalArgumentException(
                    "PocketPal port must be in ${PocketPalConstants.MIN_PORT}..${PocketPalConstants.MAX_PORT}",
                ),
            )
        }
        if (!isLoopbackHost() && !allowCustomLanHost) {
            return Result.failure(
                IllegalArgumentException(
                    "Security policy restricts PocketPal connections to localhost (127.0.0.1/localhost) by default.",
                ),
            )
        }
        if (h.contains("://") || h.contains('/') || h.contains(' ') || h.contains('@')) {
            return Result.failure(IllegalArgumentException("Invalid PocketPal host format"))
        }
        return Result.success(Unit)
    }
}

enum class PocketPalConnectionStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting…"),
    CONNECTED_READY("Connected • Model Loaded"),
    CONNECTED_NO_MODEL("Connected • No Model Loaded"),
    AUTH_REQUIRED("API Key Required"),
    WEB_APPS_BLOCKED("Rejected (Origin Header)"),
    OFFLINE_FLAVOR("Offline Build (No HTTP)"),
    ERROR("Connection Error"),
}

data class PocketPalModelInfo(
    val id: String,
    val ownedBy: String = "pocketpal",
    val createdEpochSec: Long? = null,
    val isLoaded: Boolean = true,
)

data class PocketPalHealthSnapshot(
    val status: PocketPalConnectionStatus = PocketPalConnectionStatus.DISCONNECTED,
    val endpointUrl: String = PocketPalConfig().baseUrl,
    val isAppInstalled: Boolean = false,
    val loadedModel: PocketPalModelInfo? = null,
    val lastLatencyMs: Long? = null,
    val lastCheckedAtMs: Long = 0L,
    val detail: String = "Not checked yet",
    val troubleshootingHint: String? = null,
)

sealed class PocketPalError(val code: String, val message: String, val hint: String? = null) {
    data object OfflineFlavor : PocketPalError(
        code = "offline_flavor",
        message = "Offline build has zero INTERNET permission and cannot connect to localhost HTTP.",
        hint = "Use SKYDIVE Native (llama.cpp) or install the `full` build flavor to connect to PocketPal's Local API Server.",
    )

    data class InvalidConfig(val reason: String) : PocketPalError(
        code = "invalid_config",
        message = reason,
    )

    data class Unreachable(val reason: String) : PocketPalError(
        code = "unreachable",
        message = "PocketPal Local API Server is unreachable: $reason",
        hint = "Open PocketPal → Settings → Local API server and turn it ON (default port 8080).",
    )

    data object Unauthorized : PocketPalError(
        code = "invalid_api_key",
        message = "PocketPal rejected the API key (HTTP 401).",
        hint = "Enter the matching API key configured in PocketPal → Settings → Local API server.",
    )

    data object NoModelLoaded : PocketPalError(
        code = "no_model",
        message = "PocketPal is running, but no model is currently loaded (HTTP 503).",
        hint = "Load a model in PocketPal and disable 'Auto Offload/Load' so it stays resident while using SKYDIVE.",
    )

    data object ServerBusy : PocketPalError(
        code = "server_busy",
        message = "PocketPal server is busy handling another request (HTTP 503).",
        hint = "Wait for the current response to finish or press Stop.",
    )

    data class BadRequest(val detail: String) : PocketPalError(
        code = "invalid_request",
        message = "PocketPal rejected the request (HTTP 400): $detail",
    )

    data class HttpError(val httpCode: Int, val detail: String) : PocketPalError(
        code = "http_$httpCode",
        message = "PocketPal returned HTTP $httpCode: $detail",
    )

    data class StreamError(val detail: String) : PocketPalError(
        code = "stream_error",
        message = "PocketPal stream interrupted: $detail",
    )
}

data class PocketPalChatMessage(
    val role: String, // "system" | "user" | "assistant"
    val content: String,
)

data class PocketPalChatRequest(
    val requestId: String,
    val messages: List<PocketPalChatMessage>,
    val maxTokens: Int = PocketPalConstants.DEFAULT_MAX_TOKENS,
    val stream: Boolean = true,
    val temperature: Float? = null,
    val topP: Float? = null,
    val topK: Int? = null,
    val repeatPenalty: Float? = null,
    val stopSequences: List<String> = emptyList(),
    val enableThinking: Boolean? = false,
    val jsonResponseFormat: Boolean = false,
) {
    /** Clamps maxTokens to PocketPal's documented hard cap of 2048. */
    val effectiveMaxTokens: Int
        get() = maxTokens.coerceIn(1, PocketPalConstants.SERVER_MAX_TOKENS_CAP)
}

sealed interface PocketPalStreamEvent {
    data class ContentDelta(val text: String) : PocketPalStreamEvent
    data class ReasoningDelta(val text: String) : PocketPalStreamEvent
    data class Usage(
        val promptTokens: Int,
        val completionTokens: Int,
        val totalTokens: Int,
    ) : PocketPalStreamEvent
    data class Done(val finishReason: String?, val ttftMs: Long?, val totalMs: Long) : PocketPalStreamEvent
    data class Failed(val error: PocketPalError) : PocketPalStreamEvent
}

data class PocketPalDiscoveryResult(
    val models: List<PocketPalModelInfo>,
    val latencyMs: Long,
    val error: PocketPalError? = null,
)
