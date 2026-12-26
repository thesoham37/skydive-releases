package com.soham.skydive.session

import com.soham.skydive.actions.ActionExecutionOutcome
import com.soham.skydive.actions.ActionProposal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class InferenceRequest(
    val requestId: String = UUID.randomUUID().toString(),
    val prompt: String,
    val maxTokens: Int = 512,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f,
    val stopSequences: List<String> = emptyList(),
    val contextLimitTokens: Int = 2048,
    val estimatedPromptTokens: Int = 0,
    val submittedAtMs: Long = System.currentTimeMillis(),
)

sealed interface InferenceChunk {
    data class Token(val text: String, val index: Int) : InferenceChunk
    data class Loading(val modelKey: String, val progressFraction: Float?, val stage: String) : InferenceChunk
    data class Stats(
        val modelKey: String?,
        val promptTokens: Int,
        val generatedTokens: Int,
        val ttftMs: Long?,
        val tokensPerSec: Double?,
        val totalMs: Long,
    ) : InferenceChunk
    data class Proposal(val proposal: ActionProposal, val requiresApproval: Boolean) : InferenceChunk
    data class Failed(val error: SessionError) : InferenceChunk
    data object Done : InferenceChunk
}

/**
 * Pluggable real on-device inference gateway.
 * Runtime adapters (e.g. llama.cpp JNI) implement this interface.
 * Never return fake/echoed AI text from implementations.
 */
interface InferenceGateway {
    val activeModelKey: String?
    fun hasLoadedModel(): Boolean
    fun generate(request: InferenceRequest): Flow<InferenceChunk>
    fun requestCancel(requestId: String)
}

interface SessionEngine {
    val sessionId: String
    val state: StateFlow<SessionState>
    val orbState: StateFlow<OrbState>
    val events: SharedFlow<SessionEvent>
    val cancellationCoordinator: CancellationCoordinator

    suspend fun submitPrompt(request: InferenceRequest): Result<String>
    suspend fun pause(): Result<Unit>
    suspend fun resume(): Result<Unit>
    suspend fun reportActionOutcome(outcome: ActionExecutionOutcome)
    fun stop(reason: String = "user_stop"): CancellationReport
    fun close()
}

/**
 * Bounded-queue coroutine implementation of [SessionEngine].
 * Applies strict backpressure (never unbounded buffering/OOM on bursts), validates all
 * state transitions through [SessionStateMachine], and refuses fake responses when no model is loaded.
 */
class DefaultSessionEngine(
    override val sessionId: String = UUID.randomUUID().toString(),
    private var inferenceGateway: InferenceGateway? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val queueCapacity: Int = DEFAULT_QUEUE_CAPACITY,
    eventBufferCapacity: Int = DEFAULT_EVENT_BUFFER_CAPACITY,
    override val cancellationCoordinator: CancellationCoordinator = CancellationCoordinator(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : SessionEngine {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val stateMutex = Mutex()

    private val _state = MutableStateFlow(SessionState.IDLE)
    override val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _orbState = MutableStateFlow(OrbState.IDLE)
    override val orbState: StateFlow<OrbState> = _orbState.asStateFlow()

    private val _events = MutableSharedFlow<SessionEvent>(
        replay = 0,
        extraBufferCapacity = eventBufferCapacity,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    private val workQueue = Channel<InferenceRequest>(capacity = queueCapacity)

    @Volatile
    private var activeRequestId: String? = null

    init {
        scope.launch {
            for (request in workQueue) {
                executeRequest(request)
            }
        }
    }

    fun attachInferenceGateway(gateway: InferenceGateway?) {
        inferenceGateway = gateway
    }

    override suspend fun submitPrompt(request: InferenceRequest): Result<String> {
        val sendResult = workQueue.trySend(request)
        if (!sendResult.isSuccess) {
            val error = SessionError.QueueFullError(queueCapacity)
            emitEvent(SessionEvent.ErrorOccurred(sessionId, error, clockMs()))
            return Result.failure(IllegalStateException(error.message))
        }
        if (activeRequestId != null) {
            emitEvent(
                SessionEvent.WaitingForResource(
                    sessionId = sessionId,
                    reason = "Queued behind active inference request",
                    timestampMs = clockMs(),
                ),
            )
        }
        return Result.success(request.requestId)
    }

    private suspend fun executeRequest(request: InferenceRequest) {
        val receivedAt = clockMs()
        val gateway = inferenceGateway
        if (gateway == null || !gateway.hasLoadedModel()) {
            val error = SessionError.NoModelLoadedError()
            transitionSafely(SessionState.ERROR)
            emitEvent(SessionEvent.ErrorOccurred(sessionId, error, clockMs()))
            return
        }

        if (request.estimatedPromptTokens > request.contextLimitTokens && request.contextLimitTokens > 0) {
            val error = SessionError.ContextOverflowError(
                requiredTokens = request.estimatedPromptTokens,
                limitTokens = request.contextLimitTokens,
            )
            transitionSafely(SessionState.ERROR)
            emitEvent(SessionEvent.ErrorOccurred(sessionId, error, clockMs()))
            return
        }

        cancellationCoordinator.beginSession()
        activeRequestId = request.requestId
        transitionSafely(SessionState.REASONING)

        val responseBuilder = StringBuilder()
        var firstTokenAt: Long? = null
        var planValidatedAt: Long? = null
        var promptTokens = request.estimatedPromptTokens
        var generatedTokens = 0
        var lastTps: Double? = null
        var hadError = false

        val cancelHook = cancellationCoordinator.registerResourceReleaseHook {
            gateway.requestCancel(request.requestId)
        }

        val job = scope.launch {
            try {
                gateway.generate(request).collect { chunk ->
                    if (cancellationCoordinator.isStopRequested) {
                        throw CancellationException("Stop requested during token stream")
                    }
                    when (chunk) {
                        is InferenceChunk.Loading -> {
                            transitionSafely(SessionState.LOADING_MODEL)
                            emitEvent(
                                SessionEvent.ModelLoadingProgress(
                                    sessionId = sessionId,
                                    modelKey = chunk.modelKey,
                                    progressFraction = chunk.progressFraction,
                                    stage = chunk.stage,
                                    timestampMs = clockMs(),
                                ),
                            )
                        }

                        is InferenceChunk.Token -> {
                            if (_state.value == SessionState.LOADING_MODEL ||
                                _state.value == SessionState.WAITING_FOR_RESOURCE
                            ) {
                                transitionSafely(SessionState.REASONING)
                            }
                            if (firstTokenAt == null) {
                                firstTokenAt = clockMs()
                            }
                            generatedTokens = maxOf(generatedTokens, chunk.index + 1)
                            responseBuilder.append(chunk.text)
                            emitEvent(
                                SessionEvent.TokenStreamed(
                                    sessionId = sessionId,
                                    requestId = request.requestId,
                                    token = chunk.text,
                                    tokenIndex = chunk.index,
                                    timestampMs = clockMs(),
                                ),
                            )
                        }

                        is InferenceChunk.Proposal -> {
                            val now = clockMs()
                            planValidatedAt = now
                            transitionSafely(SessionState.PROPOSAL_READY)
                            emitEvent(
                                SessionEvent.ProposalReady(
                                    sessionId = sessionId,
                                    proposal = chunk.proposal,
                                    requiresApproval = chunk.requiresApproval,
                                    timestampMs = now,
                                ),
                            )
                            if (chunk.requiresApproval) {
                                transitionSafely(SessionState.AWAITING_USER)
                            }
                        }

                        is InferenceChunk.Stats -> {
                            promptTokens = chunk.promptTokens
                            generatedTokens = chunk.generatedTokens
                            lastTps = chunk.tokensPerSec
                            if (firstTokenAt == null && chunk.ttftMs != null) {
                                firstTokenAt = request.submittedAtMs + chunk.ttftMs
                            }
                        }

                        is InferenceChunk.Failed -> {
                            hadError = true
                            transitionSafely(SessionState.ERROR)
                            emitEvent(SessionEvent.ErrorOccurred(sessionId, chunk.error, clockMs()))
                        }

                        is InferenceChunk.Done -> Unit
                    }
                }

                if (!hadError && !cancellationCoordinator.isStopRequested) {
                    val completedAt = clockMs()
                    val trace = LatencyTrace(
                        t0UserSubmitMs = request.submittedAtMs,
                        t1InputReceivedMs = receivedAt,
                        t5ModelFirstTokenMs = firstTokenAt,
                        t6PlanValidatedMs = planValidatedAt,
                        t11TaskCompletedMs = completedAt,
                    )
                    emitEvent(
                        SessionEvent.StatsRecorded(
                            sessionId = sessionId,
                            stats = SessionStats(
                                sessionId = sessionId,
                                modelKey = gateway.activeModelKey,
                                promptTokens = promptTokens,
                                generatedTokens = generatedTokens,
                                ttftMs = trace.ttftMs,
                                tokensPerSec = lastTps,
                                totalDurationMs = (completedAt - request.submittedAtMs).coerceAtLeast(0L),
                                latencyTrace = trace,
                            ),
                            timestampMs = completedAt,
                        ),
                    )
                    if (_state.value != SessionState.AWAITING_USER) {
                        transitionSafely(SessionState.COMPLETED)
                        emitEvent(
                            SessionEvent.Completed(
                                sessionId = sessionId,
                                requestId = request.requestId,
                                fullText = responseBuilder.toString(),
                                timestampMs = completedAt,
                            ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                transitionSafely(SessionState.IDLE)
                emitEvent(
                    SessionEvent.Cancelled(
                        sessionId = sessionId,
                        reason = e.message ?: "cancelled",
                        stopToQuiescentMs = cancellationCoordinator.lastQuiescentMs,
                        timestampMs = clockMs(),
                    ),
                )
            } catch (e: Exception) {
                transitionSafely(SessionState.ERROR)
                emitEvent(
                    SessionEvent.ErrorOccurred(
                        sessionId = sessionId,
                        error = SessionError.InferenceError(message = e.message ?: e.javaClass.simpleName),
                        timestampMs = clockMs(),
                    ),
                )
            } finally {
                cancelHook()
                activeRequestId = null
            }
        }

        cancellationCoordinator.registerActiveJob(job)
        job.join()
        cancellationCoordinator.clearActiveJob(job)
    }

    override suspend fun pause(): Result<Unit> = transitionExplicit(SessionState.PAUSED)

    override suspend fun resume(): Result<Unit> = transitionExplicit(SessionState.REASONING)

    override suspend fun reportActionOutcome(outcome: ActionExecutionOutcome) {
        emitEvent(SessionEvent.ActionCompleted(sessionId, outcome, clockMs()))
        when (outcome) {
            is ActionExecutionOutcome.Executed -> transitionSafely(SessionState.COMPLETED)
            is ActionExecutionOutcome.Failed -> transitionSafely(SessionState.ERROR)
            is ActionExecutionOutcome.Rejected -> transitionSafely(SessionState.PAUSED)
            is ActionExecutionOutcome.ManualHandoff,
            is ActionExecutionOutcome.ApprovalRequired,
            is ActionExecutionOutcome.PermissionMissing,
            is ActionExecutionOutcome.Unsupported,
            -> transitionSafely(SessionState.AWAITING_USER)
        }
    }

    override fun stop(reason: String): CancellationReport {
        val reqId = activeRequestId
        if (reqId != null) {
            inferenceGateway?.requestCancel(reqId)
        }
        val report = cancellationCoordinator.stopAll(reason)
        // Drain queued unstarted requests so manual Stop never continues automatically
        while (workQueue.tryReceive().isSuccess) {
            // discarded by explicit Stop invariant
        }
        scope.launch {
            transitionSafely(SessionState.IDLE)
            emitEvent(
                SessionEvent.Cancelled(
                    sessionId = sessionId,
                    reason = report.reason,
                    stopToQuiescentMs = report.stopToQuiescentMs,
                    timestampMs = clockMs(),
                ),
            )
        }
        return report
    }

    override fun close() {
        cancellationCoordinator.stopAll("engine_closed")
        workQueue.close()
        scope.cancel()
    }

    private suspend fun transitionExplicit(target: SessionState): Result<Unit> = stateMutex.withLock {
        val from = _state.value
        val result = SessionStateMachine.transition(from, target)
        if (result.isSuccess) {
            _state.value = target
            _orbState.value = target.toOrbState()
            emitEvent(SessionEvent.StateChanged(sessionId, from, target, target.toOrbState(), clockMs()))
            Result.success(Unit)
        } else {
            val err = SessionError.InvalidTransitionError(from, target)
            emitEvent(SessionEvent.ErrorOccurred(sessionId, err, clockMs()))
            Result.failure(result.exceptionOrNull() ?: IllegalStateException(err.message))
        }
    }

    private suspend fun transitionSafely(target: SessionState) = stateMutex.withLock {
        val from = _state.value
        if (from == target) return@withLock
        if (SessionStateMachine.canTransition(from, target) || target == SessionState.IDLE || target == SessionState.ERROR) {
            _state.value = target
            _orbState.value = target.toOrbState()
            emitEvent(SessionEvent.StateChanged(sessionId, from, target, target.toOrbState(), clockMs()))
        }
    }

    private fun emitEvent(event: SessionEvent) {
        _events.tryEmit(event)
    }

    companion object {
        const val DEFAULT_QUEUE_CAPACITY = 8
        const val DEFAULT_EVENT_BUFFER_CAPACITY = 128
    }
}
