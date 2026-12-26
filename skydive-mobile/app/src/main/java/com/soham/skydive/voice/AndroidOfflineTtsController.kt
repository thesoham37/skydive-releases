package com.soham.skydive.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import com.soham.skydive.capture.CapabilityDescriptor
import com.soham.skydive.capture.CapabilityStatus
import com.soham.skydive.capture.VoiceOutputProvider
import java.util.Locale

/**
 * Privacy-first Android TTS controller preferring offline installed voices (`isNetworkConnectionRequired == false`).
 * Never uses remote cloud speech synthesis silently.
 */
class AndroidOfflineTtsController(
    context: Context,
) : VoiceOutputProvider {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    @Volatile
    private var isInitialized: Boolean = false
    @Volatile
    private var hasOfflineVoice: Boolean = false

    override val descriptor: CapabilityDescriptor
        get() = CapabilityDescriptor(
            id = "voice_output",
            displayName = "On-device voice output (TTS)",
            status = when {
                isInitialized && hasOfflineVoice -> CapabilityStatus.READY
                isInitialized && !hasOfflineVoice -> CapabilityStatus.UNAVAILABLE
                else -> CapabilityStatus.DISABLED
            },
            detail = if (hasOfflineVoice) {
                "Offline voice pack ready"
            } else {
                "Prefers offline voices only — no silent cloud TTS"
            },
        )

    fun initialize(onReady: ((Boolean) -> Unit)? = null) {
        if (tts != null) {
            onReady?.invoke(hasOfflineVoice)
            return
        }
        tts = TextToSpeech(appContext) { status ->
            isInitialized = status == TextToSpeech.SUCCESS
            if (isInitialized) {
                val voices = runCatching { tts?.voices }.getOrNull().orEmpty()
                val localVoice = voices.firstOrNull {
                    !it.isNetworkConnectionRequired && it.locale.language == Locale.getDefault().language
                } ?: voices.firstOrNull { !it.isNetworkConnectionRequired }
                if (localVoice != null) {
                    tts?.voice = localVoice
                    hasOfflineVoice = true
                }
            }
            onReady?.invoke(hasOfflineVoice)
        }
    }

    fun speakIfOfflineAvailable(text: String): Boolean {
        val clean = text.trim()
        if (!isInitialized || !hasOfflineVoice || clean.isEmpty()) return false
        val code = tts?.speak(clean.take(800), TextToSpeech.QUEUE_FLUSH, null, "skydive-tts-${System.currentTimeMillis()}")
        return code == TextToSpeech.SUCCESS
    }

    override suspend fun stopSpeaking() {
        stopSpeakingImmediate()
    }

    fun stopSpeakingImmediate() {
        runCatching { tts?.stop() }
    }

    fun release() {
        stopSpeakingImmediate()
        runCatching { tts?.shutdown() }
        tts = null
        isInitialized = false
        hasOfflineVoice = false
    }
}
