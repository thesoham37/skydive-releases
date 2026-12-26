package com.soham.skydive.pocketpal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Persistent pooled OkHttp transport for PocketPal AI's OpenAI-compatible Local API Server (`full` flavor ONLY).
 *
 * Wire guarantees verified against `a-ghorbani/pocketpal-ai` (`v1.25.1`, `docs/local-api-server.md`):
 * - Uses a single persistent [OkHttpClient] with HTTP/1.1 keep-alive connection pooling.
 * - Never sends an `Origin` header (prevents HTTP 403 `web_apps_off`).
 * - Never sends `tools` or image/audio parts (rejected with HTTP 400 by PocketPal).
 * - Clamps `max_tokens` to `1..2048`.
 * - Sends `Authorization: Bearer <key>` only when configured.
 * - Supports SSE streaming (`stream: true`, `include_usage: true`) and separates `reasoning_content`.
 */
class FullPocketPalTransport(
    private val sharedClient: OkHttpClient = defaultPooledClient(),
) : PocketPalTransport {

    override val isHttpSupported: Boolean = true

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    private val activeCalls = ConcurrentHashMap<String, Call>()

    override suspend fun fetchModels(
        config: PocketPalConfig,
        apiKey: String?,
    ): PocketPalDiscoveryResult = withContext(Dispatchers.IO) {
        val valid = config.validate()
        if (valid.isFailure) {
            return@withContext PocketPalDiscoveryResult(
                models = emptyList(),
                latencyMs = 0L,
                error = PocketPalError.InvalidConfig(valid.exceptionOrNull()?.message ?: "Invalid PocketPal config"),
            )
        }

        val startNs = System.nanoTime()
        val requestBuilder = Request.Builder()
            .url("${config.baseUrl}${PocketPalConstants.MODELS_PATH}")
            .get()
            .header("Accept", "application/json")
        applyAuth(requestBuilder, apiKey)

        val call = healthClient(config).newCall(requestBuilder.build())
        try {
            call.execute().use { response ->
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                val bodyText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext PocketPalDiscoveryResult(
                        models = emptyList(),
                        latencyMs = latencyMs,
                        error = mapHttpError(response.code, bodyText),
                    )
                }
                val models = parseModelsResponse(bodyText)
                PocketPalDiscoveryResult(models = models, latencyMs = latencyMs, error = null)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            PocketPalDiscoveryResult(
                models = emptyList(),
                latencyMs = latencyMs,
                error = PocketPalError.Unreachable(e.message ?: "Connection refused"),
            )
        }
    }

    override fun streamChatCompletion(
        config: PocketPalConfig,
        apiKey: String?,
        request: PocketPalChatRequest,
    ): Flow<PocketPalStreamEvent> = callbackFlow {
        val valid = config.validate()
        if (valid.isFailure) {
            trySend(
                PocketPalStreamEvent.Failed(
                    PocketPalError.InvalidConfig(valid.exceptionOrNull()?.message ?: "Invalid PocketPal config"),
                ),
            )
            close()
            return@callbackFlow
        }

        val payloadJson = buildChatPayload(request).toString()
        val httpReqBuilder = Request.Builder()
            .url("${config.baseUrl}${PocketPalConstants.CHAT_COMPLETIONS_PATH}")
            .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", if (request.stream) "text/event-stream" else "application/json")
            .header("Content-Type", "application/json")
        applyAuth(httpReqBuilder, apiKey)

        val startNs = System.nanoTime()
        var ttftMs: Long? = null
        val call = streamClient(config).newCall(httpReqBuilder.build())
        activeCalls[request.requestId] = call

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                activeCalls.remove(request.requestId)
                if (!call.isCanceled()) {
                    trySend(PocketPalStreamEvent.Failed(PocketPalError.Unreachable(e.message ?: "I/O error")))
                }
                close()
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        val errText = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                        trySend(PocketPalStreamEvent.Failed(mapHttpError(resp.code, errText)))
                        return@use
                    }

                    val body = resp.body ?: run {
                        trySend(PocketPalStreamEvent.Failed(PocketPalError.StreamError("Empty response body")))
                        return@use
                    }

                    if (!request.stream) {
                        val raw = body.string()
                        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                        parseNonStreamingBody(raw, elapsedMs) { ev -> trySend(ev) }
                        return@use
                    }

                    var finishReason: String? = null
                    val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))
                    try {
                        while (!call.isCanceled()) {
                            val line = reader.readLine() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data.isEmpty()) continue
                            if (data == "[DONE]") break

                            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                            val errObj = obj["error"] as? JsonObject
                            if (errObj != null) {
                                val msg = (errObj["message"] as? JsonPrimitive)?.contentOrNull ?: "Unknown server error"
                                trySend(PocketPalStreamEvent.Failed(PocketPalError.StreamError(msg)))
                                return@use
                            }

                            val choices = obj["choices"] as? JsonArray
                            val firstChoice = choices?.firstOrNull() as? JsonObject
                            val delta = firstChoice?.get("delta") as? JsonObject
                            if (delta != null) {
                                val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
                                if (!reasoning.isNullOrEmpty()) {
                                    if (ttftMs == null) ttftMs = (System.nanoTime() - startNs) / 1_000_000L
                                    trySend(PocketPalStreamEvent.ReasoningDelta(reasoning))
                                }
                                val content = (delta["content"] as? JsonPrimitive)?.contentOrNull
                                if (!content.isNullOrEmpty()) {
                                    if (ttftMs == null) ttftMs = (System.nanoTime() - startNs) / 1_000_000L
                                    trySend(PocketPalStreamEvent.ContentDelta(content))
                                }
                            }
                            val fr = (firstChoice?.get("finish_reason") as? JsonPrimitive)?.contentOrNull
                            if (!fr.isNullOrBlank()) {
                                finishReason = fr
                            }

                            val usage = obj["usage"] as? JsonObject
                            if (usage != null) {
                                trySend(
                                    PocketPalStreamEvent.Usage(
                                        promptTokens = (usage["prompt_tokens"] as? JsonPrimitive)?.intOrNull ?: 0,
                                        completionTokens = (usage["completion_tokens"] as? JsonPrimitive)?.intOrNull ?: 0,
                                        totalTokens = (usage["total_tokens"] as? JsonPrimitive)?.intOrNull ?: 0,
                                    ),
                                )
                            }
                        }
                        val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                        trySend(PocketPalStreamEvent.Done(finishReason, ttftMs, totalMs))
                    } catch (e: IOException) {
                        if (!call.isCanceled()) {
                            trySend(PocketPalStreamEvent.Failed(PocketPalError.StreamError(e.message ?: "Stream read failed")))
                        }
                    } finally {
                        runCatching { reader.close() }
                    }
                }
                activeCalls.remove(request.requestId)
                close()
            }
        })

        awaitClose {
            activeCalls.remove(request.requestId)?.cancel()
        }
    }.flowOn(Dispatchers.IO)

    override fun cancelRequest(requestId: String) {
        activeCalls.remove(requestId)?.cancel()
    }

    override fun shutdown() {
        activeCalls.values.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
        runCatching { sharedClient.connectionPool.evictAll() }
    }

    private fun buildChatPayload(request: PocketPalChatRequest): JsonObject = buildJsonObject {
        put(
            "messages",
            buildJsonArray {
                request.messages.forEach { msg ->
                    add(
                        buildJsonObject {
                            put("role", msg.role)
                            put("content", msg.content)
                        },
                    )
                }
            },
        )
        put("max_tokens", request.effectiveMaxTokens)
        put("stream", request.stream)
        if (request.stream) {
            put(
                "stream_options",
                buildJsonObject { put("include_usage", true) },
            )
        }
        request.temperature?.let { put("temperature", it) }
        request.topP?.let { put("top_p", it) }
        request.topK?.let { put("top_k", it) }
        request.repeatPenalty?.let { put("repeat_penalty", it) }
        if (request.stopSequences.isNotEmpty()) {
            put(
                "stop",
                buildJsonArray { request.stopSequences.forEach { add(JsonPrimitive(it)) } },
            )
        }
        request.enableThinking?.let { think ->
            put(
                "chat_template_kwargs",
                buildJsonObject { put("enable_thinking", think) },
            )
        }
        if (request.jsonResponseFormat) {
            put(
                "response_format",
                buildJsonObject { put("type", "json_object") },
            )
        }
    }

    private fun parseModelsResponse(raw: String): List<PocketPalModelInfo> {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
        val data = root["data"]?.jsonArray ?: return emptyList()
        return data.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty()) return@mapNotNull null
            PocketPalModelInfo(
                id = id,
                ownedBy = (obj["owned_by"] as? JsonPrimitive)?.contentOrNull ?: "pocketpal",
                createdEpochSec = (obj["created"] as? JsonPrimitive)?.longOrNull,
                isLoaded = true,
            )
        }
    }

    private fun parseNonStreamingBody(raw: String, elapsedMs: Long, emit: (PocketPalStreamEvent) -> Unit) {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        if (root == null) {
            emit(PocketPalStreamEvent.Failed(PocketPalError.StreamError("Invalid JSON response")))
            return
        }
        val firstChoice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val msg = firstChoice?.get("message") as? JsonObject
        val reasoning = (msg?.get("reasoning_content") as? JsonPrimitive)?.contentOrNull
        if (!reasoning.isNullOrEmpty()) emit(PocketPalStreamEvent.ReasoningDelta(reasoning))
        val content = (msg?.get("content") as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (content.isNotEmpty()) emit(PocketPalStreamEvent.ContentDelta(content))
        val usage = root["usage"] as? JsonObject
        if (usage != null) {
            emit(
                PocketPalStreamEvent.Usage(
                    promptTokens = (usage["prompt_tokens"] as? JsonPrimitive)?.intOrNull ?: 0,
                    completionTokens = (usage["completion_tokens"] as? JsonPrimitive)?.intOrNull ?: 0,
                    totalTokens = (usage["total_tokens"] as? JsonPrimitive)?.intOrNull ?: 0,
                ),
            )
        }
        val fr = (firstChoice?.get("finish_reason") as? JsonPrimitive)?.contentOrNull
        emit(PocketPalStreamEvent.Done(fr, elapsedMs, elapsedMs))
    }

    private fun mapHttpError(code: Int, rawBody: String): PocketPalError {
        val parsedCode = runCatching {
            val err = json.parseToJsonElement(rawBody).jsonObject["error"] as? JsonObject
            (err?.get("code") as? JsonPrimitive)?.contentOrNull
        }.getOrNull()
        val parsedMessage = runCatching {
            val err = json.parseToJsonElement(rawBody).jsonObject["error"] as? JsonObject
            (err?.get("message") as? JsonPrimitive)?.contentOrNull
        }.getOrNull().orEmpty().ifBlank { rawBody.take(180) }

        return when {
            code == 401 -> PocketPalError.Unauthorized
            code == 503 && parsedCode == "no_model" -> PocketPalError.NoModelLoaded
            code == 503 && parsedCode == "server_busy" -> PocketPalError.ServerBusy
            code == 400 -> PocketPalError.BadRequest(parsedMessage)
            else -> PocketPalError.HttpError(code, parsedMessage)
        }
    }

    private fun applyAuth(builder: Request.Builder, apiKey: String?) {
        val clean = apiKey?.trim()
        if (!clean.isNullOrEmpty()) {
            builder.header("Authorization", "Bearer $clean")
        }
    }

    private fun healthClient(config: PocketPalConfig): OkHttpClient = sharedClient.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    private fun streamClient(config: PocketPalConfig): OkHttpClient = sharedClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(config.requestTimeoutSec.coerceIn(15, 300).toLong(), TimeUnit.SECONDS)
        .build()

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultPooledClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .followRedirects(false)
            .build()
    }
}

object PlatformPocketPalTransportProvider : FlavorPocketPalTransportProvider {
    override fun createTransport(): PocketPalTransport = FullPocketPalTransport()
}
