package com.soham.skydive.session

/**
 * The 7 user-visible orb states required by Master Prompt §3 & §6.2.
 */
enum class OrbState(val accessibilityLabel: String) {
    IDLE("Skydive idle"),
    LISTENING("Skydive listening"),
    THINKING("Skydive thinking"),
    EXECUTING("Skydive executing"),
    PAUSED("Skydive paused"),
    COMPLETED("Skydive completed"),
    ERROR("Skydive error"),
}

/**
 * Unified lifecycle state covering V1 Blueprint/Master Prompt states plus V2 voice & autonomous loop:
 * `IDLE → LISTENING → TRANSCRIBING → UNDERSTANDING → PLANNING → EXECUTING → COMPLETED`
 */
enum class SessionState {
    IDLE,
    LISTENING,
    TRANSCRIBING,
    UNDERSTANDING,
    PLANNING,
    CAPTURING,
    LOADING_MODEL,
    WAITING_FOR_RESOURCE,
    REASONING,
    PROPOSAL_READY,
    AWAITING_USER,
    EXECUTING,
    VERIFYING,
    PAUSED,
    COMPLETED,
    ERROR,
    ;

    fun toOrbState(): OrbState = when (this) {
        IDLE -> OrbState.IDLE
        LISTENING, CAPTURING -> OrbState.LISTENING
        TRANSCRIBING, UNDERSTANDING, PLANNING,
        LOADING_MODEL, WAITING_FOR_RESOURCE, REASONING, PROPOSAL_READY -> OrbState.THINKING
        AWAITING_USER, PAUSED -> OrbState.PAUSED
        EXECUTING, VERIFYING -> OrbState.EXECUTING
        COMPLETED -> OrbState.COMPLETED
        ERROR -> OrbState.ERROR
    }

    val isTerminal: Boolean
        get() = this == COMPLETED || this == ERROR

    val isActive: Boolean
        get() = this != IDLE && !isTerminal
}

/**
 * Pure-Kotlin transition validator for [SessionState].
 * Invalid transitions fail explicitly rather than corrupting session state.
 */
object SessionStateMachine {
    private val transitions: Map<SessionState, Set<SessionState>> = mapOf(
        SessionState.IDLE to setOf(
            SessionState.LISTENING,
            SessionState.TRANSCRIBING,
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.CAPTURING,
            SessionState.LOADING_MODEL,
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.REASONING,
            SessionState.ERROR,
        ),
        SessionState.LISTENING to setOf(
            SessionState.TRANSCRIBING,
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.CAPTURING,
            SessionState.LOADING_MODEL,
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.REASONING,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.TRANSCRIBING to setOf(
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.REASONING,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.UNDERSTANDING to setOf(
            SessionState.PLANNING,
            SessionState.LOADING_MODEL,
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.REASONING,
            SessionState.PROPOSAL_READY,
            SessionState.AWAITING_USER,
            SessionState.EXECUTING,
            SessionState.COMPLETED,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.PLANNING to setOf(
            SessionState.LOADING_MODEL,
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.REASONING,
            SessionState.PROPOSAL_READY,
            SessionState.AWAITING_USER,
            SessionState.EXECUTING,
            SessionState.COMPLETED,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.CAPTURING to setOf(
            SessionState.LOADING_MODEL,
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.REASONING,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.LOADING_MODEL to setOf(
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.REASONING,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.WAITING_FOR_RESOURCE to setOf(
            SessionState.LOADING_MODEL,
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.REASONING,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.REASONING to setOf(
            SessionState.PLANNING,
            SessionState.PROPOSAL_READY,
            SessionState.AWAITING_USER,
            SessionState.EXECUTING,
            SessionState.COMPLETED,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.PROPOSAL_READY to setOf(
            SessionState.AWAITING_USER,
            SessionState.EXECUTING,
            SessionState.COMPLETED,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.AWAITING_USER to setOf(
            SessionState.EXECUTING,
            SessionState.PLANNING,
            SessionState.REASONING,
            SessionState.PAUSED,
            SessionState.COMPLETED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.EXECUTING to setOf(
            SessionState.VERIFYING,
            SessionState.AWAITING_USER,
            SessionState.PLANNING,
            SessionState.COMPLETED,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.VERIFYING to setOf(
            SessionState.REASONING,
            SessionState.PLANNING,
            SessionState.EXECUTING,
            SessionState.COMPLETED,
            SessionState.PAUSED,
            SessionState.IDLE,
            SessionState.ERROR,
        ),
        SessionState.PAUSED to setOf(
            SessionState.IDLE,
            SessionState.LISTENING,
            SessionState.TRANSCRIBING,
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.CAPTURING,
            SessionState.LOADING_MODEL,
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.REASONING,
            SessionState.AWAITING_USER,
            SessionState.EXECUTING,
            SessionState.ERROR,
        ),
        SessionState.COMPLETED to setOf(
            SessionState.IDLE,
            SessionState.LISTENING,
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.LOADING_MODEL,
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.REASONING,
        ),
        SessionState.ERROR to setOf(
            SessionState.IDLE,
            SessionState.LISTENING,
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.LOADING_MODEL,
            SessionState.WAITING_FOR_RESOURCE,
            SessionState.REASONING,
        ),
    )

    fun canTransition(from: SessionState, to: SessionState): Boolean {
        if (from == to) return false
        return to in (transitions[from] ?: emptySet())
    }

    fun transition(from: SessionState, to: SessionState): Result<SessionState> {
        return if (canTransition(from, to)) {
            Result.success(to)
        } else {
            Result.failure(
                IllegalStateException("Invalid session state transition: $from -> $to"),
            )
        }
    }

    fun allowedNextStates(from: SessionState): Set<SessionState> = transitions[from] ?: emptySet()
}
