package com.soham.skydive.multimodal

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.soham.skydive.provider.ProviderChatMessage
import com.soham.skydive.provider.ProviderInferenceRequest
import com.soham.skydive.provider.ProviderRouter
import com.soham.skydive.provider.ProviderSelection
import com.soham.skydive.provider.ProviderStreamEvent
import com.soham.skydive.provider.RequiredModality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

sealed interface MultimodalInput {
    data class Text(val text: String) : MultimodalInput
    data class Image(
        val uri: Uri?,
        val widthPx: Int = 0,
        val heightPx: Int = 0,
        val mimeType: String = "image/*",
        val captionOrOcrText: String? = null,
        val userPrompt: String = "Explain this image.",
    ) : MultimodalInput

    data class ScreenContent(
        val widthPx: Int,
        val heightPx: Int,
        val capturedAtMs: Long,
        val changeScore: Float,
        val extractedTextOrSummary: String? = null,
        val userPrompt: String = "Explain what is on my screen.",
    ) : MultimodalInput

    data class VoiceTranscript(
        val transcript: String,
        val isOnDevice: Boolean = true,
    ) : MultimodalInput

    data class Video(
        val uri: Uri,
        val durationMs: Long = 0L,
        val sampledFrameCount: Int = 0,
        val widthPx: Int = 0,
        val heightPx: Int = 0,
        val userPrompt: String = "Summarize this video.",
    ) : MultimodalInput
}

data class MediaInspectionSummary(
    val description: String,
    val widthPx: Int,
    val heightPx: Int,
    val durationMs: Long = 0L,
    val mimeType: String = "",
)

sealed interface MultimodalRouteResult {
    data class Streaming(
        val selection: ProviderSelection.Selected,
        val stream: Flow<ProviderStreamEvent>,
        val routedNotice: String? = null,
    ) : MultimodalRouteResult

    data class UnsupportedModality(
        val modality: RequiredModality,
        val message: String,
        val hint: String,
    ) : MultimodalRouteResult
}

/**
 * Unified multimodal gateway enforcing strict capability checks.
 *
 * Security & honesty invariants:
 * - NEVER sends raw image, audio, or video bytes to a text-only API (such as PocketPal's
 *   current Local API Server v1.25.1, which explicitly rejects non-text parts with HTTP 400).
 * - Routes TEXT and on-device transcribed VOICE cleanly through [ProviderRouter].
 * - For IMAGE / SCREEN / VIDEO: checks `IMAGE_VISION` capability; if no vision provider is
 *   loaded, explains the limitation transparently and offers text/OCR context or provider switch.
 */
class SkydiveMultimodalGateway(
    private val context: Context,
    private val providerRouter: ProviderRouter,
) {
    private val appContext = context.applicationContext

    suspend fun inspectImage(uri: Uri): MediaInspectionSummary = withContext(Dispatchers.IO) {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
        val mime = appContext.contentResolver.getType(uri) ?: "image/*"
        val w = opts.outWidth.coerceAtLeast(0)
        val h = opts.outHeight.coerceAtLeast(0)
        MediaInspectionSummary(
            description = if (w > 0 && h > 0) "Image ${w}x${h} ($mime)" else "Image ($mime)",
            widthPx = w,
            heightPx = h,
            mimeType = mime,
        )
    }

    suspend fun inspectVideo(uri: Uri): MediaInspectionSummary = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(appContext, uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: "video/*"
            MediaInspectionSummary(
                description = "Video ${w}x${h}, ${duration / 1000L}s ($mime)",
                widthPx = w,
                heightPx = h,
                durationMs = duration,
                mimeType = mime,
            )
        } catch (_: Throwable) {
            MediaInspectionSummary(description = "Video (metadata unavailable)", widthPx = 0, heightPx = 0)
        } finally {
            runCatching { retriever.release() }
        }
    }

    suspend fun route(
        input: MultimodalInput,
        history: List<ProviderChatMessage>,
        systemInstruction: String,
        maxTokens: Int = 512,
        enableThinking: Boolean = false,
        jsonResponseFormat: Boolean = false,
    ): MultimodalRouteResult {
        return when (input) {
            is MultimodalInput.Text -> routeText(
                userText = input.text,
                history = history,
                systemInstruction = systemInstruction,
                maxTokens = maxTokens,
                enableThinking = enableThinking,
                jsonResponseFormat = jsonResponseFormat,
            )

            is MultimodalInput.VoiceTranscript -> routeText(
                userText = input.transcript,
                history = history,
                systemInstruction = systemInstruction,
                maxTokens = maxTokens,
                enableThinking = enableThinking,
                jsonResponseFormat = jsonResponseFormat,
            )

            is MultimodalInput.Image -> {
                val visionSelection = providerRouter.selectProvider(RequiredModality.IMAGE_VISION)
                if (visionSelection is ProviderSelection.Selected) {
                    val req = ProviderInferenceRequest(
                        messages = buildMessages(systemInstruction, history, input.userPrompt),
                        maxTokens = maxTokens,
                        enableThinking = enableThinking,
                        requiredModality = RequiredModality.IMAGE_VISION,
                    )
                    return MultimodalRouteResult.Streaming(visionSelection, visionSelection.provider.stream(req))
                }
                // If user/OCR provided extracted text, route text safely with explicit notice.
                val extracted = input.captionOrOcrText?.trim()
                if (!extracted.isNullOrEmpty()) {
                    return routeText(
                        userText = "Image context (${input.widthPx}x${input.heightPx}):\n$extracted\n\nQuestion: ${input.userPrompt}",
                        history = history,
                        systemInstruction = systemInstruction,
                        maxTokens = maxTokens,
                        enableThinking = enableThinking,
                        jsonResponseFormat = jsonResponseFormat,
                        notice = "Image sent as extracted text context because the active Local API Server is text-only.",
                    )
                }
                MultimodalRouteResult.UnsupportedModality(
                    modality = RequiredModality.IMAGE_VISION,
                    message = "Image (${input.widthPx}x${input.heightPx}) was NOT sent to a text-only API. PocketPal's current Local API Server (v1.25.1) rejects image content parts (HTTP 400).",
                    hint = "Use a vision-capable provider/adapter when available, or open PocketPal directly for multimodal image chat with a VL model (e.g. LFM2-VL, Gemma-3/4, Qwen-VL).",
                )
            }

            is MultimodalInput.ScreenContent -> {
                val extracted = input.extractedTextOrSummary?.trim()
                val visionSelection = providerRouter.selectProvider(RequiredModality.IMAGE_VISION)
                if (visionSelection is ProviderSelection.Selected) {
                    val req = ProviderInferenceRequest(
                        messages = buildMessages(systemInstruction, history, input.userPrompt),
                        maxTokens = maxTokens,
                        enableThinking = enableThinking,
                        requiredModality = RequiredModality.IMAGE_VISION,
                    )
                    return MultimodalRouteResult.Streaming(visionSelection, visionSelection.provider.stream(req))
                }
                if (!extracted.isNullOrEmpty()) {
                    return routeText(
                        userText = "Screen context (${input.widthPx}x${input.heightPx}, change=${"%.2f".format(input.changeScore)}):\n$extracted\n\nRequest: ${input.userPrompt}",
                        history = history,
                        systemInstruction = systemInstruction,
                        maxTokens = maxTokens,
                        enableThinking = enableThinking,
                        jsonResponseFormat = jsonResponseFormat,
                        notice = "Screen analyzed via extracted context — PocketPal's Local API Server is currently text-only.",
                    )
                }
                MultimodalRouteResult.UnsupportedModality(
                    modality = RequiredModality.IMAGE_VISION,
                    message = "Screen frame (${input.widthPx}x${input.heightPx}) captured safely in volatile memory, but cannot be sent as raw pixels to PocketPal's text-only Local API Server (HTTP 400).",
                    hint = "Add a local vision/OCR adapter to analyze raw pixels, or ask a text question while a vision model is opened directly in PocketPal.",
                )
            }

            is MultimodalInput.Video -> {
                val visionSelection = providerRouter.selectProvider(RequiredModality.IMAGE_VISION)
                if (visionSelection is ProviderSelection.Selected) {
                    val req = ProviderInferenceRequest(
                        messages = buildMessages(systemInstruction, history, input.userPrompt),
                        maxTokens = maxTokens,
                        enableThinking = enableThinking,
                        requiredModality = RequiredModality.IMAGE_VISION,
                    )
                    return MultimodalRouteResult.Streaming(visionSelection, visionSelection.provider.stream(req))
                }
                MultimodalRouteResult.UnsupportedModality(
                    modality = RequiredModality.IMAGE_VISION,
                    message = "Video (${input.widthPx}x${input.heightPx}, ${input.durationMs / 1000L}s) cannot be sent to a text-only API. No raw video bytes were transmitted.",
                    hint = "Frame analysis requires a vision-language runtime adapter. Audio analysis requires a dedicated audio-capable runtime.",
                )
            }
        }
    }

    private suspend fun routeText(
        userText: String,
        history: List<ProviderChatMessage>,
        systemInstruction: String,
        maxTokens: Int,
        enableThinking: Boolean,
        jsonResponseFormat: Boolean,
        notice: String? = null,
    ): MultimodalRouteResult {
        return when (val sel = providerRouter.selectProvider(RequiredModality.TEXT)) {
            is ProviderSelection.Selected -> {
                val req = ProviderInferenceRequest(
                    messages = buildMessages(systemInstruction, history, userText),
                    maxTokens = maxTokens,
                    enableThinking = enableThinking,
                    jsonResponseFormat = jsonResponseFormat,
                    requiredModality = RequiredModality.TEXT,
                )
                MultimodalRouteResult.Streaming(
                    selection = sel,
                    stream = sel.provider.stream(req),
                    routedNotice = notice ?: sel.reason,
                )
            }

            is ProviderSelection.Unavailable -> MultimodalRouteResult.Streaming(
                selection = ProviderSelection.Selected(
                    provider = providerRouter.primaryProvider,
                    isFallback = false,
                    reason = sel.message,
                ),
                stream = flowOf(
                    ProviderStreamEvent.Failed(
                        providerId = providerRouter.primaryProvider.providerId,
                        code = "no_ready_provider",
                        message = sel.message,
                        hint = sel.hint,
                    ),
                ),
                routedNotice = sel.message,
            )
        }
    }

    private fun buildMessages(
        systemInstruction: String,
        history: List<ProviderChatMessage>,
        latestUserText: String,
    ): List<ProviderChatMessage> = buildList {
        if (systemInstruction.isNotBlank()) {
            add(ProviderChatMessage("system", systemInstruction))
        }
        addAll(history)
        add(ProviderChatMessage("user", latestUserText))
    }

    /**
     * Convenience wrapper exposing plain flow failure if needed by callers.
     */
    fun unsupportedFlow(modality: RequiredModality, message: String, hint: String): Flow<ProviderStreamEvent> = flow {
        emit(ProviderStreamEvent.Failed(providerRouter.primaryProvider.providerId, "unsupported_modality", message, hint))
    }
}
