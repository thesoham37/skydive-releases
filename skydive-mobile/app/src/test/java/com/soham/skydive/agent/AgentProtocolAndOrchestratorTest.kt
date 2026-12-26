package com.soham.skydive.agent

import com.soham.skydive.actions.ActionBroker
import com.soham.skydive.actions.ActionExecutionOutcome
import com.soham.skydive.actions.ActionPlatformAdapter
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.autonomy.AutonomousExecutionMode
import com.soham.skydive.memory.MemoryItemRecord
import com.soham.skydive.memory.MemoryRepository
import com.soham.skydive.memory.MessageRecord
import com.soham.skydive.session.InferenceChunk
import com.soham.skydive.session.InferenceGateway
import com.soham.skydive.session.InferenceRequest
import com.soham.skydive.storage.ConversationEntity
import com.soham.skydive.storage.MemorySource
import com.soham.skydive.task.TaskEventRecord
import com.soham.skydive.task.TaskManager
import com.soham.skydive.task.TaskRecord
import com.soham.skydive.task.TaskRepository
import com.soham.skydive.task.TaskResult
import com.soham.skydive.task.TaskState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentProtocolAndOrchestratorTest {

    @Test
    fun parse_acceptsValidActionPlanAndMarksSensitiveToolsForConfirmation() {
        val raw = """
            {"schema_version":"1","type":"action_plan","goal":"Save note and share","steps":[
              {"id":"step_1","tool":"save_memory","arguments":{"title":"Idea","content":"Ship v0.4.0"}},
              {"id":"step_2","tool":"share_text","arguments":{"text":"Ship v0.4.0"}}
            ],"requires_confirmation":false}
        """.trimIndent()
        val res = AgentProtocolParser.parse(raw)
        assertTrue(res is AgentPlanParseResult.Valid)
        val plan = (res as AgentPlanParseResult.Valid).plan
        assertEquals(2, plan.steps.size)
        assertFalse(plan.steps[0].requiresConfirmation)
        assertEquals(ActionRisk.LOW, plan.steps[0].risk)
        assertTrue(plan.steps[1].requiresConfirmation)
        assertEquals(ActionRisk.SENSITIVE, plan.steps[1].risk)
        assertTrue(plan.requiresConfirmation)
    }

    @Test
    fun parse_rejectsUnknownToolsShellInjectionAndLoops() {
        val unknownTool = """{"schema_version":"1","type":"action_plan","goal":"x","steps":[{"id":"s1","tool":"exec_shell","arguments":{}}]}"""
        assertEquals("UNKNOWN_TOOL", (AgentProtocolParser.parse(unknownTool) as AgentPlanParseResult.Invalid).errorCode)

        val shellInject = """{"schema_version":"1","type":"action_plan","goal":"x","steps":[{"id":"s1","tool":"copy_text","arguments":{"text":"hi; rm -rf /"}}]}"""
        assertEquals("UNSAFE_ARGUMENT", (AgentProtocolParser.parse(shellInject) as AgentPlanParseResult.Invalid).errorCode)

        val loopPlan = """
            {"schema_version":"1","type":"action_plan","goal":"loop","steps":[
              {"id":"s1","tool":"list_tasks","arguments":{}},
              {"id":"s2","tool":"list_tasks","arguments":{}}
            ]}
        """.trimIndent()
        assertEquals("LOOP_DETECTED", (AgentProtocolParser.parse(loopPlan) as AgentPlanParseResult.Invalid).errorCode)

        val httpUrl = """{"schema_version":"1","type":"action_plan","goal":"x","steps":[{"id":"s1","tool":"open_url","arguments":{"url":"http://insecure.example"}}]}"""
        assertEquals("UNSAFE_URL", (AgentProtocolParser.parse(httpUrl) as AgentPlanParseResult.Invalid).errorCode)

        val badAlarm = """{"schema_version":"1","type":"action_plan","goal":"x","steps":[{"id":"s1","tool":"set_alarm","arguments":{"hour":"29","minute":"00"}}]}"""
        assertEquals("BAD_TIME", (AgentProtocolParser.parse(badAlarm) as AgentPlanParseResult.Invalid).errorCode)
    }

    @Test
    fun planWithRepair_retriesOnceAndRecoversFromMalformedJson() = runTest {
        val gw = ScriptedGateway(
            listOf(
                "Sure! Here you go: not valid json at all",
                """{"schema_version":"1","type":"action_plan","goal":"Create task","steps":[{"id":"step_1","tool":"create_task","arguments":{"title":"Buy milk"}}],"requires_confirmation":false}""",
            ),
        )
        val orch = AgentOrchestrator(gw, ActionBroker(FakePlatformAdapter()), TaskManager(FakeTaskRepo()), FakeMemoryRepo())
        val res = orch.planWithRepair("create task buy milk")
        assertTrue(res is AgentPlanParseResult.Valid)
        assertEquals(2, gw.callCount)
        assertEquals("create_task", (res as AgentPlanParseResult.Valid).plan.steps.single().tool)
    }

    @Test
    fun executePlan_verifiesLowRiskAndPausesOnSensitiveConfirmation() = runTest {
        val memRepo = FakeMemoryRepo()
        val taskRepo = FakeTaskRepo()
        val orch = AgentOrchestrator(ScriptedGateway(emptyList()), ActionBroker(FakePlatformAdapter()), TaskManager(taskRepo), memRepo)

        val lowRiskPlan = (AgentProtocolParser.parse(
            """{"schema_version":"1","type":"action_plan","goal":"Organize note","steps":[
                {"id":"s1","tool":"save_memory","arguments":{"title":"Trip","content":"Pack charger"}},
                {"id":"s2","tool":"create_task","arguments":{"title":"Book cab"}}
            ],"requires_confirmation":false}""",
        ) as AgentPlanParseResult.Valid).plan

        val done = orch.executePlan(lowRiskPlan, executionMode = AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK)
        assertTrue(done is AgentRunOutcome.Completed)
        assertTrue((done as AgentRunOutcome.Completed).observations.all { it.succeeded && it.verified })
        assertTrue(memRepo.items.any { it.content.contains("Pack charger") })

        val sensitivePlan = (AgentProtocolParser.parse(
            """{"schema_version":"1","type":"action_plan","goal":"Share note","steps":[
                {"id":"s1","tool":"share_text","arguments":{"text":"Hello world"}}
            ],"requires_confirmation":true}""",
        ) as AgentPlanParseResult.Valid).plan

        val blocked = orch.executePlan(sensitivePlan, executionMode = AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK, confirmSensitiveSteps = false)
        assertTrue(blocked is AgentRunOutcome.NeedsConfirmation)
    }

    @Test
    fun executePlan_respectsCancellationAndIntentClassifier() = runTest {
        val orch = AgentOrchestrator(ScriptedGateway(emptyList()), ActionBroker(FakePlatformAdapter()), TaskManager(FakeTaskRepo()), FakeMemoryRepo())
        val plan = (AgentProtocolParser.parse(
            """{"schema_version":"1","type":"action_plan","goal":"Note","steps":[{"id":"s1","tool":"save_memory","arguments":{"content":"abc"}}]}""",
        ) as AgentPlanParseResult.Valid).plan

        val cancelled = orch.executePlan(plan, isCancelled = { true })
        assertTrue(cancelled is AgentRunOutcome.Cancelled)

        assertTrue(AgentProtocolParser.looksLikeActionRequest("Open settings and create a task"))
        assertTrue(AgentProtocolParser.looksLikeActionRequest("Remind me to call mom"))
        assertFalse(AgentProtocolParser.looksLikeActionRequest("What is quantum entanglement?"))
    }

    private class ScriptedGateway(private val replies: List<String>) : InferenceGateway {
        var callCount = 0
        override val activeModelKey: String? = "fake-model"
        override fun hasLoadedModel(): Boolean = true
        override fun generate(request: InferenceRequest): Flow<InferenceChunk> {
            val reply = replies.getOrNull(callCount++).orEmpty()
            return flowOf(InferenceChunk.Token(reply, 0), InferenceChunk.Done)
        }
        override fun requestCancel(requestId: String) = Unit
    }

    private class FakePlatformAdapter : ActionPlatformAdapter {
        override fun canLaunchApp(packageName: String): Boolean = true
        override fun launchApp(packageName: String): Boolean = true
        override fun canResolveUrl(url: String): Boolean = true
        override fun openUrl(url: String): Boolean = true
        override fun shareText(text: String, title: String?): Boolean = true
        override fun draftEmail(to: String?, subject: String?, body: String?): Boolean = true
        override fun hasSetAlarmPermission(): Boolean = true
        override fun setAlarm(hour: Int, minute: Int, label: String?): Boolean = true
        override fun copyText(label: String, text: String): Boolean = true
    }

    private class FakeMemoryRepo : MemoryRepository {
        val items = mutableListOf<MemoryItemRecord>()
        override fun observeConversations(): Flow<List<com.soham.skydive.memory.ConversationSummary>> = flowOf(emptyList())
        override fun observeMessages(conversationId: String): Flow<List<MessageRecord>> = flowOf(emptyList())
        override fun observeMemoryItems(): Flow<List<MemoryItemRecord>> = flowOf(items.toList())
        override suspend fun createConversation(title: String, modelKey: String?): com.soham.skydive.memory.ConversationSummary =
            com.soham.skydive.memory.ConversationSummary("c1", title, modelKey, 0L, 0L)
        override suspend fun getConversation(conversationId: String): com.soham.skydive.memory.ConversationSummary? = null
        override suspend fun renameConversation(conversationId: String, newTitle: String) = Unit
        override suspend fun deleteConversation(conversationId: String) = Unit
        override suspend fun appendMessage(
            conversationId: String,
            role: com.soham.skydive.storage.MessageRole,
            content: String,
            modelKey: String?,
            ttftMs: Long?,
            tokensPerSec: Double?,
            isCancelled: Boolean,
        ): MessageRecord = MessageRecord("m1", conversationId, role, content, modelKey, content.length / 4, ttftMs, tokensPerSec, isCancelled, 0L)
        override suspend fun getMessages(conversationId: String): List<MessageRecord> = emptyList()
        override suspend fun getRecentMessages(conversationId: String, limit: Int): List<MessageRecord> = emptyList()
        override suspend fun saveMemoryItem(
            title: String,
            content: String,
            source: MemorySource,
            tags: String,
            sourceRefId: String?,
            pinned: Boolean,
            memoryKey: String,
        ): MemoryItemRecord {
            val rec = MemoryItemRecord(memoryKey, title, content, tags, source, sourceRefId, pinned, 0L, 0L)
            items += rec
            return rec
        }
        override suspend fun searchMemory(query: String, limit: Int): List<MemoryItemRecord> =
            items.filter { it.content.contains(query, ignoreCase = true) || it.title.contains(query, ignoreCase = true) }.take(limit)
        override suspend fun deleteMemoryItem(memoryKey: String) { items.removeAll { it.memoryKey == memoryKey } }
        override suspend fun clearConversationHistory() = Unit
        override suspend fun clearMemory() { items.clear() }
        override suspend fun clearCacheDirectory(cacheDir: java.io.File): Boolean = true
        override suspend fun exportConversationsJson(redacted: Boolean): String = "{}"
    }

    private class FakeTaskRepo : TaskRepository {
        private val flow = MutableStateFlow<List<TaskRecord>>(emptyList())
        override fun observeAll(): Flow<List<TaskRecord>> = flow
        override fun observeById(taskId: String): Flow<TaskRecord?> = flow.map { list -> list.firstOrNull { it.id == taskId } }
        override fun observeEvents(taskId: String): Flow<List<TaskEventRecord>> = flowOf(emptyList())
        override suspend fun inspect(taskId: String): TaskRecord? = flow.value.firstOrNull { it.id == taskId }
        override suspend fun getEvents(taskId: String): List<TaskEventRecord> = emptyList()
        override suspend fun create(
            title: String,
            description: String,
            modelKey: String?,
            conversationId: String?,
            priority: Int,
            startQueued: Boolean,
        ): TaskResult<TaskRecord> {
            val rec = TaskRecord(
                id = "t-${flow.value.size + 1}",
                title = title,
                description = description,
                state = if (startQueued) TaskState.QUEUED else TaskState.DRAFT,
                modelKey = modelKey,
                conversationId = conversationId,
                currentStep = null,
                outcomeSummary = null,
                errorCode = null,
                priority = priority,
                revision = 1L,
                createdAt = 0L,
                updatedAt = 0L,
                completedAt = null,
            )
            flow.value = flow.value + rec
            return TaskResult.Success(rec)
        }
        override suspend fun transition(
            taskId: String,
            expectedRevision: Long,
            toState: TaskState,
            eventType: String,
            detail: String,
            currentStep: String?,
            outcomeSummary: String?,
            errorCode: String?,
        ): TaskResult<TaskRecord> {
            val existing = inspect(taskId) ?: return TaskResult.NotFound(taskId)
            val updated = existing.copy(
                state = toState,
                revision = existing.revision + 1L,
                currentStep = currentStep ?: existing.currentStep,
                outcomeSummary = outcomeSummary ?: existing.outcomeSummary,
                errorCode = errorCode ?: existing.errorCode,
            )
            flow.value = flow.value.map { if (it.id == taskId) updated else it }
            return TaskResult.Success(updated)
        }
        override suspend fun delete(taskId: String): Boolean {
            val before = flow.value.size
            flow.value = flow.value.filterNot { it.id == taskId }
            return flow.value.size < before
        }
    }
}
