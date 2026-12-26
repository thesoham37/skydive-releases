package com.soham.skydive.autonomy

import com.soham.skydive.actions.ActionBroker
import com.soham.skydive.actions.ActionExecutionOutcome
import com.soham.skydive.memory.MemoryRepository
import com.soham.skydive.session.SessionState
import com.soham.skydive.task.TaskManager
import com.soham.skydive.task.TaskResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Hybrid autonomous multi-step executor integrating:
 * - [NaturalLanguagePlanner] (planning)
 * - [ActionBroker] (fail-closed intent execution & approval enforcement)
 * - [TaskManager] (durable task lifecycle & event trail)
 * - [MemoryRepository] (context-preserving memory writes)
 *
 * Guarantees:
 * - Executes ordinary low-risk steps automatically in [AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK].
 * - Always pauses before sensitive/elevated/irreversible/external actions for explicit approval.
 * - Supports live progress, pause, resume, interruption, and cancellation.
 * - Reports `COMPLETED`, `PARTIAL`, `FAILED`, and `CANCELLED` accurately (never fakes success).
 */
class AutonomousExecutor(
    private val planner: NaturalLanguagePlanner,
    private val actionBroker: ActionBroker,
    private val taskManager: TaskManager,
    private val memoryRepository: MemoryRepository,
    private val scope: CoroutineScope,
    private val onStateTransition: ((SessionState, String?) -> Unit)? = null,
) {
    private val _progress = MutableStateFlow(AutonomousProgressSnapshot())
    val progress: StateFlow<AutonomousProgressSnapshot> = _progress.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var pauseGate: CompletableDeferred<Unit>? = null

    @Volatile
    private var approvalGate: CompletableDeferred<Boolean>? = null

    @Volatile
    private var activeTaskId: String? = null

    @Volatile
    private var cancelRequested: Boolean = false

    fun submit(
        instruction: String,
        executionMode: AutonomousExecutionMode = AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK,
        contextHint: String = "",
        fromVoice: Boolean = false,
        onPlanNeedsModel: ((String) -> Unit)? = null,
    ) {
        cancel()
        cancelRequested = false
        pauseGate = null
        approvalGate = null

        activeJob = scope.launch {
            runPlanAndExecute(instruction, executionMode, contextHint, fromVoice, onPlanNeedsModel)
        }
    }

    private suspend fun runPlanAndExecute(
        instruction: String,
        executionMode: AutonomousExecutionMode,
        contextHint: String,
        fromVoice: Boolean,
        onPlanNeedsModel: ((String) -> Unit)?,
    ) {
        emitSessionState(SessionState.UNDERSTANDING, "Understanding command…")
        val taskCreated = taskManager.create(
            title = instruction.trim().take(72),
            description = if (fromVoice) "Voice command: $instruction" else instruction,
        )
        val taskId = when (taskCreated) {
            is TaskResult.Success -> taskCreated.value.id
            else -> "local-${System.currentTimeMillis()}"
        }
        activeTaskId = taskId

        _progress.value = AutonomousProgressSnapshot(
            taskId = taskId,
            userInstruction = instruction,
            runStatus = AutonomousRunStatus.PLANNING,
            sessionState = SessionState.PLANNING,
            statusMessage = "Planning steps…",
        )
        emitSessionState(SessionState.PLANNING, "Planning steps…")

        val planResult = planner.plan(
            instruction = instruction,
            taskId = taskId,
            executionMode = executionMode,
            contextHint = contextHint,
        )

        when (planResult) {
            is AutonomousPlanResult.NeedsModel -> {
                if (taskCreated is TaskResult.Success) {
                    taskManager.fail(taskId, "MODEL_REQUIRED", "Awaiting loaded local model for open-ended planning")
                }
                _progress.update {
                    it.copy(
                        runStatus = AutonomousRunStatus.FAILED,
                        sessionState = SessionState.ERROR,
                        statusMessage = planResult.reason,
                    )
                }
                emitSessionState(SessionState.ERROR, "Model required")
                onPlanNeedsModel?.invoke(planResult.reason)
                return
            }

            is AutonomousPlanResult.Error -> {
                if (taskCreated is TaskResult.Success) {
                    taskManager.fail(taskId, "PLAN_ERROR", planResult.reason)
                }
                _progress.update {
                    it.copy(
                        runStatus = AutonomousRunStatus.FAILED,
                        sessionState = SessionState.ERROR,
                        statusMessage = planResult.reason,
                    )
                }
                emitSessionState(SessionState.ERROR, planResult.reason)
                return
            }

            is AutonomousPlanResult.Ready -> executePlan(planResult.plan, hasPersistedTask = taskCreated is TaskResult.Success)
        }
    }

    private suspend fun executePlan(plan: AutonomousPlan, hasPersistedTask: Boolean) {
        val steps = plan.steps.toMutableList()
        if (hasPersistedTask) {
            taskManager.start(plan.taskId, step = steps.firstOrNull()?.title ?: "Starting plan")
        }

        _progress.value = AutonomousProgressSnapshot(
            planId = plan.planId,
            taskId = plan.taskId,
            userInstruction = plan.userInstruction,
            planSummary = plan.summary,
            planSource = plan.source,
            runStatus = AutonomousRunStatus.RUNNING,
            sessionState = SessionState.EXECUTING,
            currentStepIndex = 0,
            steps = steps.toList(),
            statusMessage = plan.summary,
        )

        var completed = 0
        var failed = 0
        var skipped = 0
        val contextNotes = mutableListOf<String>()

        for (i in steps.indices) {
            if (cancelRequested) {
                markRemainingCancelled(steps, i)
                finalizeCancelled(plan.taskId, hasPersistedTask, steps, completed, failed, skipped)
                return
            }

            // Honor pause gate cleanly.
            val currentPause = pauseGate
            if (currentPause != null) {
                steps[i] = steps[i].copy(status = AutonomousStepStatus.PAUSED)
                updateProgressSnapshot(steps, i, AutonomousRunStatus.PAUSED, SessionState.PAUSED, "Paused at step ${i + 1}/${steps.size}", null, completed, failed, skipped)
                emitSessionState(SessionState.PAUSED, "Paused")
                currentPause.await()
                if (cancelRequested) {
                    markRemainingCancelled(steps, i)
                    finalizeCancelled(plan.taskId, hasPersistedTask, steps, completed, failed, skipped)
                    return
                }
            }

            var step = steps[i]
            var approved = !step.requiresApproval

            if (!approved) {
                val gate = CompletableDeferred<Boolean>()
                approvalGate = gate
                steps[i] = step.copy(status = AutonomousStepStatus.AWAITING_APPROVAL)
                updateProgressSnapshot(
                    steps,
                    i,
                    AutonomousRunStatus.AWAITING_APPROVAL,
                    SessionState.AWAITING_USER,
                    "Approval required: ${step.title}",
                    steps[i],
                    completed,
                    failed,
                    skipped,
                )
                if (hasPersistedTask) {
                    taskManager.waitForApproval(plan.taskId, detail = "Approval required: ${step.title}")
                }
                emitSessionState(SessionState.AWAITING_USER, "Approval required")
                approved = gate.await()
                approvalGate = null

                if (cancelRequested) {
                    markRemainingCancelled(steps, i)
                    finalizeCancelled(plan.taskId, hasPersistedTask, steps, completed, failed, skipped)
                    return
                }
                if (!approved) {
                    steps[i] = step.copy(
                        status = AutonomousStepStatus.SKIPPED,
                        outcomeDetail = "Declined by user",
                    )
                    if (hasPersistedTask) {
                        taskManager.resume(plan.taskId, detail = "Continuing after declined step")
                    }
                    skipped++
                    continue
                }
                if (hasPersistedTask) {
                    taskManager.resume(plan.taskId, detail = "Approved: ${step.title}")
                }
            }

            // Execute step.
            step = steps[i].copy(status = AutonomousStepStatus.RUNNING)
            steps[i] = step
            updateProgressSnapshot(
                steps,
                i,
                AutonomousRunStatus.RUNNING,
                SessionState.EXECUTING,
                "Running ${i + 1}/${steps.size}: ${step.title}",
                null,
                completed,
                failed,
                skipped,
            )
            emitSessionState(SessionState.EXECUTING, step.title)

            val (status, outcomeDetail) = executeSingleStep(step, approved, contextNotes)
            steps[i] = step.copy(status = status, outcomeDetail = outcomeDetail)
            when (status) {
                AutonomousStepStatus.COMPLETED -> {
                    completed++
                    contextNotes += "${step.title}: $outcomeDetail"
                }

                AutonomousStepStatus.FAILED -> failed++
                AutonomousStepStatus.SKIPPED -> skipped++
                AutonomousStepStatus.CANCELLED -> {
                    markRemainingCancelled(steps, i + 1)
                    finalizeCancelled(plan.taskId, hasPersistedTask, steps, completed, failed, skipped)
                    return
                }

                else -> Unit
            }
        }

        val finalStatus = when {
            completed == steps.size -> AutonomousRunStatus.COMPLETED
            completed > 0 && (failed > 0 || skipped > 0) -> AutonomousRunStatus.PARTIAL
            failed > 0 -> AutonomousRunStatus.FAILED
            else -> AutonomousRunStatus.CANCELLED
        }
        val finalSession = when (finalStatus) {
            AutonomousRunStatus.COMPLETED, AutonomousRunStatus.PARTIAL -> SessionState.COMPLETED
            AutonomousRunStatus.FAILED -> SessionState.ERROR
            else -> SessionState.IDLE
        }
        val summaryMsg = when (finalStatus) {
            AutonomousRunStatus.COMPLETED -> "Completed all $completed/${steps.size} steps."
            AutonomousRunStatus.PARTIAL -> "Partially completed: $completed done, $failed failed, $skipped skipped."
            AutonomousRunStatus.FAILED -> "Failed: $failed/${steps.size} step(s) could not complete."
            else -> "Cancelled."
        }

        if (hasPersistedTask) {
            when (finalStatus) {
                AutonomousRunStatus.COMPLETED, AutonomousRunStatus.PARTIAL ->
                    taskManager.complete(plan.taskId, summaryMsg)
                AutonomousRunStatus.FAILED ->
                    taskManager.fail(plan.taskId, "EXECUTION_FAILED", summaryMsg)
                else ->
                    taskManager.cancel(plan.taskId, reason = summaryMsg)
            }
        }

        updateProgressSnapshot(steps, -1, finalStatus, finalSession, summaryMsg, null, completed, failed, skipped)
        emitSessionState(finalSession, summaryMsg)
    }

    private suspend fun executeSingleStep(
        step: AutonomousStep,
        userApproved: Boolean,
        contextNotes: List<String>,
    ): Pair<AutonomousStepStatus, String> {
        return try {
            when (step.internalKind) {
                InternalStepKind.SAVE_MEMORY -> {
                    val content = step.memoryContent ?: step.detail
                    memoryRepository.saveMemoryItem(
                        title = step.title.take(64),
                        content = content,
                        source = com.soham.skydive.storage.MemorySource.USER_EXPLICIT,
                        tags = "autonomous",
                    )
                    AutonomousStepStatus.COMPLETED to "Saved to local memory"
                }

                InternalStepKind.CREATE_TASK -> {
                    val title = step.taskTitle ?: step.title
                    val description = if (contextNotes.isNotEmpty()) {
                        "Context: ${contextNotes.takeLast(2).joinToString(" | ")}"
                    } else {
                        step.detail
                    }
                    when (val res = taskManager.create(title = title, description = description)) {
                        is TaskResult.Success -> AutonomousStepStatus.COMPLETED to "Task created (${res.value.id.take(8)})"
                        is TaskResult.ValidationError -> AutonomousStepStatus.FAILED to res.message
                        is TaskResult.StaleRevision -> AutonomousStepStatus.FAILED to "Task revision conflict"
                        is TaskResult.InvalidTransition -> AutonomousStepStatus.FAILED to "Invalid transition ${res.from} -> ${res.to}"
                        is TaskResult.NotFound -> AutonomousStepStatus.FAILED to "Task store unavailable"
                    }
                }

                InternalStepKind.SUMMARIZE_CONTEXT -> {
                    val summary = if (contextNotes.isEmpty()) "No prior step outputs." else contextNotes.joinToString("; ")
                    AutonomousStepStatus.COMPLETED to summary
                }

                InternalStepKind.RUN_ACTION -> {
                    val proposal = step.actionProposal
                        ?: return AutonomousStepStatus.FAILED to "Missing action proposal"
                    if (proposal.kind == com.soham.skydive.actions.ActionKind.WAIT) {
                        val sec = proposal.arguments["seconds"]?.toLongOrNull()?.coerceIn(1L, 30L) ?: 1L
                        delay(sec * 1000L)
                        return AutonomousStepStatus.COMPLETED to "Waited ${sec}s"
                    }
                    when (val outcome = actionBroker.execute(proposal, userApproved = userApproved)) {
                        is ActionExecutionOutcome.Executed ->
                            AutonomousStepStatus.COMPLETED to outcome.detail
                        is ActionExecutionOutcome.ManualHandoff ->
                            AutonomousStepStatus.SKIPPED to "${outcome.reason} — ${outcome.userInstruction}"
                        is ActionExecutionOutcome.ApprovalRequired ->
                            AutonomousStepStatus.SKIPPED to "Approval required: ${outcome.summary}"
                        is ActionExecutionOutcome.PermissionMissing ->
                            AutonomousStepStatus.FAILED to "Missing permission: ${outcome.permission}"
                        is ActionExecutionOutcome.Rejected ->
                            AutonomousStepStatus.FAILED to outcome.reason
                        is ActionExecutionOutcome.Unsupported ->
                            AutonomousStepStatus.FAILED to outcome.reason
                        is ActionExecutionOutcome.Failed ->
                            AutonomousStepStatus.FAILED to outcome.reason
                    }
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            AutonomousStepStatus.CANCELLED to "Cancelled"
        } catch (t: Throwable) {
            AutonomousStepStatus.FAILED to (t.message ?: t::class.simpleName ?: "Unknown error")
        }
    }

    fun pause() {
        if (!_progress.value.isActive) return
        if (pauseGate == null) {
            pauseGate = CompletableDeferred()
            _progress.update {
                it.copy(
                    runStatus = AutonomousRunStatus.PAUSED,
                    sessionState = SessionState.PAUSED,
                    statusMessage = "Paused by user",
                )
            }
            activeTaskId?.let { id -> scope.launch { taskManager.pause(id, reason = "Paused by user") } }
            emitSessionState(SessionState.PAUSED, "Paused")
        }
    }

    fun resume() {
        val gate = pauseGate
        if (gate != null) {
            pauseGate = null
            gate.complete(Unit)
            activeTaskId?.let { id -> scope.launch { taskManager.resume(id, detail = "Resumed by user") } }
            _progress.update {
                it.copy(
                    runStatus = AutonomousRunStatus.RUNNING,
                    sessionState = SessionState.EXECUTING,
                    statusMessage = "Resumed",
                )
            }
            emitSessionState(SessionState.EXECUTING, "Resumed")
        }
    }

    fun approveCurrentStep() {
        approvalGate?.complete(true)
    }

    fun rejectCurrentStep() {
        approvalGate?.complete(false)
    }

    fun cancel() {
        cancelRequested = true
        pauseGate?.complete(Unit)
        pauseGate = null
        approvalGate?.complete(false)
        approvalGate = null
        activeJob?.cancel()
        activeJob = null
        if (_progress.value.isActive) {
            _progress.update {
                it.copy(
                    runStatus = AutonomousRunStatus.CANCELLED,
                    sessionState = SessionState.IDLE,
                    pendingApprovalStep = null,
                    statusMessage = "Cancelled by user",
                )
            }
            emitSessionState(SessionState.IDLE, "Cancelled")
        }
    }

    private fun markRemainingCancelled(steps: MutableList<AutonomousStep>, fromIndex: Int) {
        for (j in fromIndex until steps.size) {
            if (steps[j].status == AutonomousStepStatus.PENDING ||
                steps[j].status == AutonomousStepStatus.RUNNING ||
                steps[j].status == AutonomousStepStatus.PAUSED ||
                steps[j].status == AutonomousStepStatus.AWAITING_APPROVAL
            ) {
                steps[j] = steps[j].copy(status = AutonomousStepStatus.CANCELLED, outcomeDetail = "Cancelled")
            }
        }
    }

    private suspend fun finalizeCancelled(
        taskId: String,
        hasPersistedTask: Boolean,
        steps: List<AutonomousStep>,
        completed: Int,
        failed: Int,
        skipped: Int,
    ) {
        if (hasPersistedTask) {
            taskManager.cancel(taskId, reason = "Cancelled ($completed/${steps.size} done before stop)")
        }
        updateProgressSnapshot(
            steps,
            -1,
            AutonomousRunStatus.CANCELLED,
            SessionState.IDLE,
            "Cancelled ($completed completed before interruption)",
            null,
            completed,
            failed,
            skipped,
        )
        emitSessionState(SessionState.IDLE, "Cancelled")
    }

    private fun updateProgressSnapshot(
        steps: List<AutonomousStep>,
        currentIndex: Int,
        runStatus: AutonomousRunStatus,
        sessionState: SessionState,
        message: String,
        pendingApproval: AutonomousStep?,
        completed: Int,
        failed: Int,
        skipped: Int,
    ) {
        _progress.value = _progress.value.copy(
            runStatus = runStatus,
            sessionState = sessionState,
            currentStepIndex = currentIndex,
            steps = steps.toList(),
            pendingApprovalStep = pendingApproval,
            statusMessage = message,
            completedCount = completed,
            failedCount = failed,
            skippedCount = skipped,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    private fun emitSessionState(state: SessionState, detail: String?) {
        onStateTransition?.invoke(state, detail)
    }
}
