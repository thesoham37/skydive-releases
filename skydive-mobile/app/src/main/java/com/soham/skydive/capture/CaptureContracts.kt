package com.soham.skydive.capture

/**
 * Future capability status per Master Prompt §6.6.
 * Deferred features must stay honestly marked inactive until backed by real, consented implementations.
 */
enum class CapabilityStatus {
    NOT_IMPLEMENTED_IN_LOCAL_CORE,
    REQUIRES_PERMISSION,
    DISABLED,
    READY,
    ACTIVE,
    UNAVAILABLE,
}

data class CapabilityDescriptor(
    val id: String,
    val displayName: String,
    val status: CapabilityStatus,
    val detail: String,
)

interface ScreenCaptureProvider {
    val descriptor: CapabilityDescriptor
    suspend fun stop()
}

interface VoiceInputProvider {
    val descriptor: CapabilityDescriptor
    suspend fun stopListening()
}

interface VoiceOutputProvider {
    val descriptor: CapabilityDescriptor
    suspend fun stopSpeaking()
}

/**
 * Inactive placeholder used in Local Core. Never requests MediaProjection or creates virtual displays.
 */
class InactiveScreenCaptureProvider : ScreenCaptureProvider {
    override val descriptor: CapabilityDescriptor = CapabilityDescriptor(
        id = "screen_capture",
        displayName = "Screen understanding (MediaProjection)",
        status = CapabilityStatus.NOT_IMPLEMENTED_IN_LOCAL_CORE,
        detail = "Deferred beyond Local Core. Requires per-session OS consent when implemented.",
    )

    override suspend fun stop() = Unit
}

/**
 * Inactive placeholder used in Local Core. Never opens microphone or invokes cloud ASR.
 */
class InactiveVoiceInputProvider : VoiceInputProvider {
    override val descriptor: CapabilityDescriptor = CapabilityDescriptor(
        id = "voice_input",
        displayName = "On-device voice input",
        status = CapabilityStatus.NOT_IMPLEMENTED_IN_LOCAL_CORE,
        detail = "Deferred beyond Local Core. Microphone is never accessed in this build.",
    )

    override suspend fun stopListening() = Unit
}

/**
 * Inactive placeholder used in Local Core. Never invokes remote TTS.
 */
class InactiveVoiceOutputProvider : VoiceOutputProvider {
    override val descriptor: CapabilityDescriptor = CapabilityDescriptor(
        id = "voice_output",
        displayName = "On-device voice output",
        status = CapabilityStatus.NOT_IMPLEMENTED_IN_LOCAL_CORE,
        detail = "Deferred beyond Local Core. No speech synthesis engine active.",
    )

    override suspend fun stopSpeaking() = Unit
}
