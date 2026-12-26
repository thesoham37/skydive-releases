package com.soham.skydive.session

import com.soham.skydive.actions.ActionExecutionOutcome
import com.soham.skydive.actions.ActionProposal

/**
 * Full latency trace covering Blueprint §12.3 timestamps t0 through t11.
 * Values are monotonic or wall-clock epoch milliseconds (null if stage not reached).
 */
data class LatencyTrace(
    val t0UserSubmitMs: Long? = null,
    val t1InputReceivedMs: Long? = null,
    val t2CaptureRequestMs: Long? = null,
    val t3FrameReadyMs: Long? = null,
    val t4PerceptionDoneMs: Long? = null,
    val t5ModelFirstTokenMs: Long? = null,
    val t6PlanValidatedMs: Long? = null,
    val t7UserApprovedMs: Long? = null,
    val t8ActionStartedMs: Long? = null,
    val t9ActionFinishedMs: Long? = null,
    val t10VerificationFrameReadyMs: Long? = null,
    val t11TaskCompletedMs: Long? = null,
) {
    val ttftMs: Long?
        get() = if (t5ModelFirstTokenMs != null && t0UserSubmitMs != null) {
            (t5ModelFirstTokenMs - t0UserSubmitMs).coerceAtLeast(0L)
        } else {
            null
        }

    val totalMs: Long?
        get() = if (t11TaskCompletedMs != null && t0UserSubmitMs != null) {
            (t11TaskCompletedMs - t0UserSubmitMs).coerceAtLeast(0L)
        } else {
            null
        }
}

sealed class SessionError(val code: String, open val message: String) {
    data class NoModelLoadedError(
        override val message: String = "No local model is loaded. Install or load a model in Model Hub before chatting.",
    ) : SessionError("NO_MODEL_LOADED", message)

    data class ModelLoadError(
        val modelKey: String?,
        override val message: String,
    ) : SessionError("MODEL_LOAD_FAILED", message)

    data class InferenceError(
        val statusCode: Int? = null,
        override val message: String,
    ) : SessionError("INFERENCE_FAILED", message)

    data class ContextOverflowError(
        val requiredTokens: Int,
        val limitTokens: Int,
        override val message: String = "Prompt exceeds model context limit ($requiredTokens > $limitTokens)",
    ) : SessionError("CONTEXT_OVERFLOW", message)

    data class QueueFullError(
        val queueCapacity: Int,
        override val message: String = "Session work queue is full (capacity=$queueCapacity); retry shortly.",
    ) : SessionError("QUEUE_FULL", message)

    data class ResourceUnavailableError(
        override val message: String,
    ) : SessionError("RESOURCE_UNAVAILABLE", message)

    data class InvalidTransitionError(
        val from: SessionState,
        val to: SessionState,
        override val message: String = "Invalid session transition: $from -> $to",
    ) : SessionError("INVALID_TRANSITION", message)

    data class CancelledError(
        val reason: String,
        val stopToQuiescentMs: Long = 0L,
        override val message: String = "Session cancelled: $reason",
    ) : SessionError("CANCELLED", message)
}

data class SessionStats(
    val sessionId: String,
    val modelKey: String?,
    val promptTokens: Int,
    val generatedTokens: Int,
    val ttftMs: Long?,
    val tokensPerSec: Double?,
    val totalDurationMs: Long,
    val latencyTrace: LatencyTrace,
)

sealed interface SessionEvent {
    val sessionId: String
    val timestampMs: Long

    data class StateChanged(
        override val sessionId: String,
        val from: SessionState,
        val to: SessionState,
        val orbState: OrbState = to.toOrbState(),
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class TokenStreamed(
        override val sessionId: String,
        val requestId: String,
        val token: String,
        val tokenIndex: Int,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class WaitingForResource(
        override val sessionId: String,
        val reason: String,
        val queuePosition: Int? = null,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class ModelLoadingProgress(
        override val sessionId: String,
        val modelKey: String,
        val progressFraction: Float?,
        val stage: String,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class ProposalReady(
        override val sessionId: String,
        val proposal: ActionProposal,
        val requiresApproval: Boolean,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class ActionCompleted(
        override val sessionId: String,
        val outcome: ActionExecutionOutcome,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class ErrorOccurred(
        override val sessionId: String,
        val error: SessionError,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class Cancelled(
        override val sessionId: String,
        val reason: String,
        val stopToQuiescentMs: Long,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class StatsRecorded(
        override val sessionId: String,
        val stats: SessionStats,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent

    data class Completed(
        override val sessionId: String,
        val requestId: String,
        val fullText: String,
        override val timestampMs: Long = System.currentTimeMillis(),
    ) : SessionEvent
}
