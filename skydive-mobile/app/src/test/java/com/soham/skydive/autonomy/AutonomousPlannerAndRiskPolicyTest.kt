package com.soham.skydive.autonomy

import com.soham.skydive.actions.ActionKind
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.installation.InstallPipelineStage
import com.soham.skydive.installation.InstallStep
import com.soham.skydive.session.SessionState
import com.soham.skydive.session.SessionStateMachine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutonomousPlannerAndRiskPolicyTest {

    @Test
    fun directMultiStepCommand_plansLowRiskAndExternalApprovalStepsCorrectly() = runTest {
        val planner = NaturalLanguagePlanner(inferenceGateway = null)
        val result = planner.plan(
            instruction = "remember buy milk and then create task call mom and then share hello world",
            taskId = "task-1",
            executionMode = AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK,
        )

        assertTrue(result is AutonomousPlanResult.Ready)
        val plan = (result as AutonomousPlanResult.Ready).plan
        assertEquals(PlanSource.LOCAL_COMMAND_PARSER, plan.source)
        assertEquals(3, plan.steps.size)

        // Low-risk workspace steps run autonomously without nagging
        assertEquals(InternalStepKind.SAVE_MEMORY, plan.steps[0].internalKind)
        assertFalse(plan.steps[0].requiresApproval)

        assertEquals(InternalStepKind.CREATE_TASK, plan.steps[1].internalKind)
        assertFalse(plan.steps[1].requiresApproval)

        // Externally consequential share step ALWAYS pauses for explicit approval
        assertEquals(ActionKind.SHARE_TEXT, plan.steps[2].actionProposal?.kind)
        assertEquals(ActionRisk.ELEVATED, plan.steps[2].risk)
        assertTrue(plan.steps[2].requiresApproval)
    }

    @Test
    fun manualConfirmAllMode_requiresApprovalForEveryStep() = runTest {
        val planner = NaturalLanguagePlanner(inferenceGateway = null)
        val result = planner.plan(
            instruction = "remember test note and then set alarm for 07:30",
            taskId = "task-2",
            executionMode = AutonomousExecutionMode.MANUAL_CONFIRM_ALL,
        )

        assertTrue(result is AutonomousPlanResult.Ready)
        val plan = (result as AutonomousPlanResult.Ready).plan
        assertTrue(plan.steps.all { it.requiresApproval })
    }

    @Test
    fun openEndedInstructionWithoutModel_returnsNeedsModelInsteadOfFakePlan() = runTest {
        val planner = NaturalLanguagePlanner(inferenceGateway = null)
        val result = planner.plan(
            instruction = "compare quantum error correction codes and design a study roadmap",
            taskId = "task-3",
            executionMode = AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK,
        )
        assertTrue(result is AutonomousPlanResult.NeedsModel)
    }

    @Test
    fun malformedOrUnsafeLlmPlanJson_failsClosed() {
        val planner = NaturalLanguagePlanner(inferenceGateway = null)
        val bad = planner.parseLlmPlanOutput(
            rawOutput = "not json at all",
            instruction = "do thing",
            taskId = "task-4",
            executionMode = AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK,
        )
        assertTrue(bad is AutonomousPlanResult.Error)

        val unsafeShell = planner.parseLlmPlanOutput(
            rawOutput = """{"summary":"bad","steps":[{"title":"shell","type":"action","action":{"schema_version":1,"task_id":"task-4","action_id":"s1","kind":"exec_shell","target":{},"arguments":{"cmd":"rm -rf /"},"expected_state":"bad","risk":"low","approval_required":false,"human_summary":"run shell"}}]}""",
            instruction = "run shell",
            taskId = "task-4",
            executionMode = AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK,
        )
        assertTrue(unsafeShell is AutonomousPlanResult.Error)
    }

    @Test
    fun voiceAndAutonomousV2LifecycleTransitions_areValid() {
        val sequence = listOf(
            SessionState.IDLE,
            SessionState.LISTENING,
            SessionState.TRANSCRIBING,
            SessionState.UNDERSTANDING,
            SessionState.PLANNING,
            SessionState.EXECUTING,
            SessionState.COMPLETED,
        )
        for (i in 0 until sequence.size - 1) {
            assertTrue(
                "Expected valid V2 transition ${sequence[i]} -> ${sequence[i + 1]}",
                SessionStateMachine.canTransition(sequence[i], sequence[i + 1]),
            )
        }
    }

    @Test
    fun twelveStepInstaller_mapsCleanlyOntoAllNineV2PipelineStages() {
        val coveredStages = InstallStep.entries.map { it.toPipelineStage() }.toSet()
        assertEquals(InstallPipelineStage.entries.toSet(), coveredStages)
    }
}
