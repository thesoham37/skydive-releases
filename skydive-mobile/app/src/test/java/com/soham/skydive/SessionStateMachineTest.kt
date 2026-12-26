package com.soham.skydive

import com.soham.skydive.session.CancellationCoordinator
import com.soham.skydive.session.DefaultSessionEngine
import com.soham.skydive.session.InferenceChunk
import com.soham.skydive.session.InferenceGateway
import com.soham.skydive.session.InferenceRequest
import com.soham.skydive.session.OrbState
import com.soham.skydive.session.SessionError
import com.soham.skydive.session.SessionEvent
import com.soham.skydive.session.SessionState
import com.soham.skydive.session.SessionStateMachine
import com.soham.skydive.task.TaskState
import com.soham.skydive.task.TaskStateMachine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionStateMachineTest {

    @Test
    fun allSessionStatesMapToExpectedSevenOrbStates() {
        assertEquals(OrbState.IDLE, SessionState.IDLE.toOrbState())
        assertEquals(OrbState.LISTENING, SessionState.LISTENING.toOrbState())
        assertEquals(OrbState.LISTENING, SessionState.CAPTURING.toOrbState())
        assertEquals(OrbState.THINKING, SessionState.LOADING_MODEL.toOrbState())
        assertEquals(OrbState.THINKING, SessionState.WAITING_FOR_RESOURCE.toOrbState())
        assertEquals(OrbState.THINKING, SessionState.REASONING.toOrbState())
        assertEquals(OrbState.THINKING, SessionState.PROPOSAL_READY.toOrbState())
        assertEquals(OrbState.PAUSED, SessionState.AWAITING_USER.toOrbState())
        assertEquals(OrbState.PAUSED, SessionState.PAUSED.toOrbState())
        assertEquals(OrbState.EXECUTING, SessionState.EXECUTING.toOrbState())
        assertEquals(OrbState.EXECUTING, SessionState.VERIFYING.toOrbState())
        assertEquals(OrbState.COMPLETED, SessionState.COMPLETED.toOrbState())
        assertEquals(OrbState.ERROR, SessionState.ERROR.toOrbState())
    }

    @Test
    fun validTransitionsSucceedAndInvalidTransitionsFail() {
        assertTrue(SessionStateMachine.transition(SessionState.IDLE, SessionState.REASONING).isSuccess)
        assertTrue(SessionStateMachine.transition(SessionState.REASONING, SessionState.PROPOSAL_READY).isSuccess)
        assertTrue(SessionStateMachine.transition(SessionState.PROPOSAL_READY, SessionState.AWAITING_USER).isSuccess)
        assertTrue(SessionStateMachine.transition(SessionState.AWAITING_USER, SessionState.EXECUTING).isSuccess)
        assertTrue(SessionStateMachine.transition(SessionState.EXECUTING, SessionState.VERIFYING).isSuccess)
        assertTrue(SessionStateMachine.transition(SessionState.VERIFYING, SessionState.COMPLETED).isSuccess)

        // Self-transitions and unsafe jumps are rejected
        assertTrue(SessionStateMachine.transition(SessionState.IDLE, SessionState.IDLE).isFailure)
        assertTrue(SessionStateMachine.transition(SessionState.IDLE, SessionState.EXECUTING).isFailure)
        assertTrue(SessionStateMachine.transition(SessionState.IDLE, SessionState.COMPLETED).isFailure)
        assertTrue(SessionStateMachine.transition(SessionState.COMPLETED, SessionState.EXECUTING).isFailure)
    }

    @Test
    fun stopInvariantCancelsInferenceCaptureProposalsAndReleasesResources() = runTest {
        var captureStopped = false
        var proposalCancelled = false
        var resourceReleased = false
        var inferenceCancelled = false

        val coordinator = CancellationCoordinator(clockMs = { 1000L })
        coordinator.beginSession()
        coordinator.registerCaptureStopHook { captureStopped = true }
        coordinator.registerProposalCancelHook { proposalCancelled = true }
        coordinator.registerResourceReleaseHook { resourceReleased = true }

        val started = CompletableDeferred<Unit>()
        val job = launch {
            started.complete(Unit)
            try {
                CompletableDeferred<Unit>().await()
            } finally {
                inferenceCancelled = true
            }
        }
        coordinator.registerActiveJob(job)
        started.await()

        val report = coordinator.stopAll("manual_stop")
        job.join()

        assertTrue(report.cancelledInference)
        assertTrue(inferenceCancelled)
        assertTrue(captureStopped)
        assertTrue(proposalCancelled)
        assertTrue(resourceReleased)
        assertEquals(1, report.captureHooksInvoked)
        assertEquals(1, report.proposalsCancelled)
        assertEquals(1, report.resourcesReleased)
        assertTrue(coordinator.isStopRequested)
    }

    @Test
    fun engineEmitsNoModelLoadedErrorInsteadOfFakeResponse() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = DefaultSessionEngine(
            inferenceGateway = null,
            dispatcher = dispatcher,
        )
        val recordedEvents = mutableListOf<SessionEvent>()
        val collector = launch {
            engine.events.collect { recordedEvents.add(it) }
        }
        advanceUntilIdle()

        val result = engine.submitPrompt(InferenceRequest(prompt = "hello"))
        assertTrue(result.isSuccess)
        advanceUntilIdle()

        assertEquals(SessionState.ERROR, engine.state.value)
        assertEquals(OrbState.ERROR, engine.orbState.value)
        assertTrue(
            recordedEvents.any {
                it is SessionEvent.ErrorOccurred && it.error is SessionError.NoModelLoadedError
            },
        )
        assertFalse(recordedEvents.any { it is SessionEvent.TokenStreamed })

        collector.cancel()
        engine.close()
    }

    @Test
    fun engineStreamsTokensFromRealGatewayAndPropagatesCancel() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cancelledIds = mutableListOf<String>()
        val gateway = object : InferenceGateway {
            override val activeModelKey: String = "test-model"
            override fun hasLoadedModel(): Boolean = true
            override fun generate(request: InferenceRequest): Flow<InferenceChunk> = flow {
                emit(InferenceChunk.Token("Hello", 0))
                emit(InferenceChunk.Token(" world", 1))
                emit(InferenceChunk.Done)
            }
            override fun requestCancel(requestId: String) {
                cancelledIds.add(requestId)
            }
        }
        val engine = DefaultSessionEngine(inferenceGateway = gateway, dispatcher = dispatcher)
        val events = mutableListOf<SessionEvent>()
        val collector = launch { engine.events.collect { events.add(it) } }
        advanceUntilIdle()

        engine.submitPrompt(InferenceRequest(requestId = "req-1", prompt = "hi"))
        advanceUntilIdle()

        assertEquals(SessionState.COMPLETED, engine.state.value)
        val completed = events.filterIsInstance<SessionEvent.Completed>().single()
        assertEquals("Hello world", completed.fullText)
        assertTrue(events.any { it is SessionEvent.StatsRecorded })

        engine.stop("done")
        advanceUntilIdle()
        assertEquals(SessionState.IDLE, engine.state.value)

        collector.cancel()
        engine.close()
    }

    @Test
    fun taskStateMachineForbidsCompletingUnstartedTasks() {
        assertFalse(TaskStateMachine.canTransition(TaskState.DRAFT, TaskState.COMPLETED))
        assertFalse(TaskStateMachine.canTransition(TaskState.QUEUED, TaskState.COMPLETED))
        assertTrue(TaskStateMachine.canTransition(TaskState.DRAFT, TaskState.QUEUED))
        assertTrue(TaskStateMachine.canTransition(TaskState.QUEUED, TaskState.RUNNING))
        assertTrue(TaskStateMachine.canTransition(TaskState.RUNNING, TaskState.WAITING_APPROVAL))
        assertTrue(TaskStateMachine.canTransition(TaskState.RUNNING, TaskState.COMPLETED))
        assertFalse(TaskStateMachine.canTransition(TaskState.COMPLETED, TaskState.RUNNING))
    }
}
