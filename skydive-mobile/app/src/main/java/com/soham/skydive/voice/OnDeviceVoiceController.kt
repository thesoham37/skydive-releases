package com.soham.skydive.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.soham.skydive.capture.CapabilityDescriptor
import com.soham.skydive.capture.CapabilityStatus
import com.soham.skydive.capture.VoiceInputProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class VoiceStatus {
    IDLE,
    LISTENING,
    TRANSCRIBING,
    READY,
    PERMISSION_REQUIRED,
    UNAVAILABLE,
    CANCELLED,
    ERROR,
}

data class VoiceSnapshot(
    val status: VoiceStatus = VoiceStatus.IDLE,
    val partialTranscript: String = "",
    val finalTranscript: String = "",
    val rmsNormalized: Float = 0f,
    val detail: String = "",
    val isOnDeviceEngine: Boolean = false,
)

/**
 * Privacy-first on-device voice controller (V2).
 *
 * Security & policy guarantees:
 * - Strictly requires user-granted `RECORD_AUDIO` permission before touching the microphone.
 * - Uses [SpeechRecognizer.createOnDeviceSpeechRecognizer] (API 31+) with `EXTRA_PREFER_OFFLINE=true`.
 * - NEVER silently falls back to cloud speech upload if on-device recognition is unavailable.
 * - Supports immediate interruption/cancellation (`stopListening` / `cancel`).
 */
class AndroidOnDeviceVoiceProvider(
    private val context: Context,
    private val onFinalTranscript: ((String) -> Unit)? = null,
    private val onRmsChanged: ((Float) -> Unit)? = null,
    private val onVoiceStatus: ((VoiceStatus, String) -> Unit)? = null,
) : VoiceInputProvider {

    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null

    private val _snapshot = MutableStateFlow(VoiceSnapshot())
    val snapshot: StateFlow<VoiceSnapshot> = _snapshot.asStateFlow()

    override val descriptor: CapabilityDescriptor
        get() = evaluateDescriptor(appContext)

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

    fun isOnDeviceRecognitionAvailable(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }
                .getOrDefault(false)
        } else {
            false
        }
    }

    /**
     * Starts an explicit user-initiated on-device listening session.
     * Must be invoked on the main thread.
     */
    fun startListening(languageTag: String = Locale.getDefault().toLanguageTag()): Boolean {
        if (!hasMicPermission()) {
            emit(
                VoiceStatus.PERMISSION_REQUIRED,
                detail = "Microphone permission is required for voice commands.",
            )
            return false
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !isOnDeviceRecognitionAvailable()) {
            emit(
                VoiceStatus.UNAVAILABLE,
                detail = "On-device speech recognition is unavailable on this device/OS. SKYDIVE never uploads audio silently to cloud ASR.",
                isOnDevice = false,
            )
            return false
        }

        destroyRecognizer()

        val created = runCatching {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        }.getOrNull()

        if (created == null) {
            emit(
                VoiceStatus.UNAVAILABLE,
                detail = "Could not initialize Android on-device SpeechRecognizer.",
                isOnDevice = false,
            )
            return false
        }

        recognizer = created
        created.setRecognitionListener(listener)

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }

        return runCatching {
            emit(
                VoiceStatus.LISTENING,
                partial = "",
                final = "",
                detail = "Listening on device…",
                isOnDevice = true,
            )
            created.startListening(intent)
            true
        }.getOrElse { err ->
            destroyRecognizer()
            emit(
                VoiceStatus.ERROR,
                detail = "Failed to start voice input: ${err.message ?: err::class.simpleName}",
                isOnDevice = true,
            )
            false
        }
    }

    override suspend fun stopListening() {
        stopListeningImmediate()
    }

    fun stopListeningImmediate() {
        runCatching { recognizer?.stopListening() }
        if (_snapshot.value.status == VoiceStatus.LISTENING) {
            emit(
                VoiceStatus.TRANSCRIBING,
                partial = _snapshot.value.partialTranscript,
                detail = "Transcribing on device…",
                isOnDevice = true,
            )
        }
    }

    fun cancel() {
        runCatching { recognizer?.cancel() }
        destroyRecognizer()
        onRmsChanged?.invoke(0f)
        emit(
            VoiceStatus.CANCELLED,
            rms = 0f,
            detail = "Voice command cancelled",
            isOnDevice = _snapshot.value.isOnDeviceEngine,
        )
    }

    fun resetToIdle() {
        destroyRecognizer()
        onRmsChanged?.invoke(0f)
        _snapshot.value = VoiceSnapshot(status = VoiceStatus.IDLE)
    }

    fun release() {
        destroyRecognizer()
        onRmsChanged?.invoke(0f)
    }

    private fun destroyRecognizer() {
        recognizer?.let { rec ->
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
        }
        recognizer = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            emit(VoiceStatus.LISTENING, detail = "Speak your command…", isOnDevice = true)
        }

        override fun onBeginningOfSpeech() {
            emit(VoiceStatus.LISTENING, detail = "Listening…", isOnDevice = true)
        }

        override fun onRmsChanged(rmsdB: Float) {
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _snapshot.value = _snapshot.value.copy(rmsNormalized = normalized)
            onRmsChanged?.invoke(normalized)
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            onRmsChanged?.invoke(0f)
            emit(
                VoiceStatus.TRANSCRIBING,
                partial = _snapshot.value.partialTranscript,
                rms = 0f,
                detail = "Transcribing on device…",
                isOnDevice = true,
            )
        }

        override fun onError(error: Int) {
            onRmsChanged?.invoke(0f)
            destroyRecognizer()
            val message = speechErrorMessage(error)
            val status = if (error == SpeechRecognizer.ERROR_CLIENT) {
                VoiceStatus.CANCELLED
            } else {
                VoiceStatus.ERROR
            }
            emit(status, rms = 0f, detail = message, isOnDevice = true)
        }

        override fun onResults(results: Bundle?) {
            onRmsChanged?.invoke(0f)
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            destroyRecognizer()
            if (text.isBlank()) {
                emit(VoiceStatus.ERROR, rms = 0f, detail = "No speech detected. Try again.", isOnDevice = true)
                return
            }
            emit(
                VoiceStatus.READY,
                partial = text,
                final = text,
                rms = 0f,
                detail = "Heard: $text",
                isOnDevice = true,
            )
            onFinalTranscript?.invoke(text)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isNotEmpty()) {
                emit(
                    VoiceStatus.TRANSCRIBING,
                    partial = text,
                    detail = text,
                    isOnDevice = true,
                )
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun emit(
        status: VoiceStatus,
        partial: String = _snapshot.value.partialTranscript,
        final: String = _snapshot.value.finalTranscript,
        rms: Float = _snapshot.value.rmsNormalized,
        detail: String,
        isOnDevice: Boolean = _snapshot.value.isOnDeviceEngine,
    ) {
        _snapshot.value = VoiceSnapshot(
            status = status,
            partialTranscript = partial,
            finalTranscript = final,
            rmsNormalized = rms,
            detail = detail,
            isOnDeviceEngine = isOnDevice,
        )
        onVoiceStatus?.invoke(status, detail)
    }

    companion object {
        fun evaluateDescriptor(context: Context): CapabilityDescriptor {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            val onDeviceAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

            return when {
                !onDeviceAvailable -> CapabilityDescriptor(
                    id = "voice_input",
                    displayName = "On-device voice input",
                    status = CapabilityStatus.UNAVAILABLE,
                    detail = "Requires Android 12+ with an installed on-device speech recognition pack. Never uploads audio silently.",
                )

                !hasMic -> CapabilityDescriptor(
                    id = "voice_input",
                    displayName = "On-device voice input",
                    status = CapabilityStatus.REQUIRES_PERMISSION,
                    detail = "On-device SpeechRecognizer available. Grant microphone permission to use voice commands or orb double-tap.",
                )

                else -> CapabilityDescriptor(
                    id = "voice_input",
                    displayName = "On-device voice input",
                    status = CapabilityStatus.READY,
                    detail = "Ready — uses Android on-device SpeechRecognizer with zero silent audio upload.",
                )
            }
        }

        private fun speechErrorMessage(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
            SpeechRecognizer.ERROR_CLIENT -> "Voice cancelled"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "On-device speech pack unavailable (offline mode never uploads audio)"
            SpeechRecognizer.ERROR_NO_MATCH -> "Could not recognize speech. Please try again."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy. Try again shortly."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard before timeout."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                "Selected language is not available on-device."
            else -> "Voice recognition failed (code $code)"
        }
    }
}
