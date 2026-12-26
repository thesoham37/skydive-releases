package com.soham.skydive.storage

import androidx.test.core.app.ApplicationProvider
import com.soham.skydive.memory.RoomMemoryRepository
import com.soham.skydive.task.TaskState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric in-memory Room integration test covering SKYDIVE MOBILE schema v1:
 * - Conversations & messages
 * - FTS4 memory search (including special-character query sanitization)
 * - TaskDao.transitionTaskWithEvent optimistic revision guard & event trail
 * - SkydiveDatabase.registerModelAtomically (model + files + profile)
 * - Benchmark insert & retrieval
 * - SkydiveMigrations registry check
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SkydiveDatabaseIntegrationTest {

    private lateinit var db: SkydiveDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = SkydiveDatabase.buildInMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun conversationsAndMessages_roundTripAndCascadeDelete() = runTest {
        val convoDao = db.conversationDao()
        val now = 1_700_000_000_000L
        convoDao.upsertConversation(
            ConversationEntity(
                id = "conv-1",
                title = "Offline Test Chat",
                modelKey = null,
                createdAt = now,
                updatedAt = now,
            ),
        )
        convoDao.insertMessage(
            MessageEntity(
                id = "msg-1",
                conversationId = "conv-1",
                role = MessageRole.USER,
                content = "Hello local engine",
                estimatedTokens = 5,
                createdAt = now + 10L,
            ),
        )
        convoDao.insertMessage(
            MessageEntity(
                id = "msg-2",
                conversationId = "conv-1",
                role = MessageRole.ASSISTANT,
                content = "Ready when model is loaded",
                estimatedTokens = 7,
                ttftMs = 120L,
                tokensPerSec = 14.5,
                createdAt = now + 20L,
            ),
        )

        assertEquals(2, convoDao.countMessages("conv-1"))
        val messages = convoDao.getMessages("conv-1")
        assertEquals("msg-1", messages.first().id)
        assertEquals(MessageRole.ASSISTANT, messages.last().role)
        assertEquals(120L, messages.last().ttftMs)

        convoDao.deleteConversation("conv-1")
        assertEquals(0, convoDao.countMessages("conv-1"))
    }

    @Test
    fun fts4MemorySearch_findsRelevantItemsSafely() = runTest {
        val repo = RoomMemoryRepository(db.conversationDao(), db.memoryDao())
        repo.saveMemoryItem(
            title = "Preferred Quantization",
            content = "Use Q4_K_M GGUF quantization for balanced speed and memory on Android",
            tags = "models,gguf,quant",
            pinned = false,
            memoryKey = "mem-quant",
        )
        repo.saveMemoryItem(
            title = "Grocery List",
            content = "Buy coffee beans and oat milk",
            tags = "personal",
            pinned = true,
            memoryKey = "mem-grocery",
        )

        val ftsHits = repo.searchMemory("quantization Q4_K_M!", limit = 5)
        assertTrue(ftsHits.any { it.memoryKey == "mem-quant" })
        assertEquals("mem-quant", ftsHits.first().memoryKey)

        // Malformed operator input must not throw
        val safeHits = repo.searchMemory("AND OR \"unclosed* (", limit = 5)
        assertNotNull(safeHits)
    }

    @Test
    fun taskDao_transitionTaskWithEvent_enforcesOptimisticRevisionGuard() = runTest {
        val taskDao = db.taskDao()
        val now = 1_700_000_000_000L
        taskDao.createTaskWithEvent(
            task = TaskEntity(
                id = "task-1",
                title = "Verify SHA-256",
                description = "Check model integrity",
                state = TaskState.DRAFT,
                priority = 5,
                revision = 1L,
                createdAt = now,
                updatedAt = now,
            ),
            event = TaskEventEntity(
                taskId = "task-1",
                revision = 1L,
                eventType = "CREATED",
                fromState = null,
                toState = TaskState.DRAFT,
                detail = "Initial draft",
                timestamp = now,
            ),
        )

        // Valid transition with matching revision=1 succeeds and bumps revision to 2
        val ok = taskDao.transitionTaskWithEvent(
            taskId = "task-1",
            expectedRevision = 1L,
            newState = TaskState.QUEUED,
            currentStep = "Waiting",
            outcomeSummary = null,
            errorCode = null,
            updatedAt = now + 100L,
            completedAt = null,
            eventType = "QUEUED",
            fromState = TaskState.DRAFT,
            detail = "Queued by test",
        )
        assertTrue(ok)

        // Stale revision=1 must be rejected
        val stale = taskDao.transitionTaskWithEvent(
            taskId = "task-1",
            expectedRevision = 1L,
            newState = TaskState.RUNNING,
            currentStep = "Should fail",
            outcomeSummary = null,
            errorCode = null,
            updatedAt = now + 200L,
            completedAt = null,
            eventType = "STARTED",
            fromState = TaskState.QUEUED,
            detail = "Stale write",
        )
        assertFalse(stale)

        val current = taskDao.getById("task-1")
        assertNotNull(current)
        assertEquals(2L, current!!.revision)
        assertEquals(TaskState.QUEUED, current.state)

        val events = taskDao.getEvents("task-1")
        assertEquals(2, events.size)
        assertEquals("CREATED", events[0].eventType)
        assertEquals("QUEUED", events[1].eventType)
        assertEquals(2L, events[1].revision)
    }

    @Test
    fun registerModelAtomically_andBenchmarkInsert_roundTrip() = runTest {
        val now = 1_700_000_000_000L
        val model = ModelEntity(
            modelKey = "test-tiny-gguf",
            repositoryId = null,
            publisher = "local",
            displayName = "Tiny Test Model",
            pinnedRevision = "local-abc123",
            architecture = "llama",
            parameterCount = "1B",
            format = "gguf",
            quantization = "Q4_K_M",
            capabilitiesJson = "[\"TEXT_GENERATION\"]",
            licenseId = "Apache-2.0",
            state = ModelState.READY,
            installedRelativePath = "installed/test-tiny-gguf",
            totalSizeBytes = 64_000_000L,
            isCompatibilityMeasured = true,
            revision = 1L,
            createdAt = now,
            updatedAt = now,
        )
        val files = listOf(
            ModelFileEntity(
                modelKey = "test-tiny-gguf",
                relativePath = "installed/test-tiny-gguf/tiny.gguf",
                sizeBytes = 64_000_000L,
                sha256 = "a".repeat(64),
                verificationMethod = VerificationMethod.LOCAL_COMPUTED_SHA256,
                verifiedAt = now,
            ),
        )
        val profile = ModelProfileEntity(
            modelKey = "test-tiny-gguf",
            contextLimitTokens = 2048,
            outputLimitTokens = 512,
            threadCount = 4,
            memoryBudgetBytes = 512L * 1024L * 1024L,
            accelerationChoice = AccelerationChoice.CPU,
            isUserOverridden = false,
            recommendationReason = "Test profile",
            revision = 1L,
            updatedAt = now,
        )

        db.registerModelAtomically(model, files, profile)

        val storedModel = db.modelDao().getByKey("test-tiny-gguf")
        assertNotNull(storedModel)
        assertEquals("Tiny Test Model", storedModel!!.displayName)
        assertEquals(1, db.modelFileDao().getForModel("test-tiny-gguf").size)
        assertEquals(2048, db.modelProfileDao().getByModelKey("test-tiny-gguf")?.contextLimitTokens)

        // Benchmark insert with FK to registered model
        val rowId = db.benchmarkDao().insert(
            BenchmarkEntity(
                modelKey = "test-tiny-gguf",
                runtimeId = "llama-cpp-gguf",
                deviceInfoJson = "{\"ramClass\":\"RAM_4GB\"}",
                ttftMs = 240.0,
                tokensPerSec = 11.2,
                peakMemoryBytes = 320_000_000L,
                coldLoadMs = 1500L,
                testConfigJson = "{\"nCtx\":2048}",
                passed = true,
                isMeasured = true,
                recordedAt = now + 500L,
            ),
        )
        assertTrue(rowId > 0L)
        val latest = db.benchmarkDao().getLatestMeasuredForModel("test-tiny-gguf")
        assertNotNull(latest)
        assertEquals(11.2, latest!!.tokensPerSec!!, 0.01)
    }

    @Test
    fun migrationsRegistry_isInitializedForSchemaVersion1() {
        assertEquals(1, SkydiveDatabase.SCHEMA_VERSION)
        assertNotNull(SkydiveMigrations.ALL)
    }
}
