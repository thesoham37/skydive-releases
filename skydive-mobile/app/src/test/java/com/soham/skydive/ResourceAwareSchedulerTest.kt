package com.soham.skydive

import com.soham.skydive.compatibility.DeviceProfile
import com.soham.skydive.compatibility.DeviceProfiler
import com.soham.skydive.compatibility.DeviceThermalState
import com.soham.skydive.compatibility.MemoryBudgetEstimator
import com.soham.skydive.orchestration.LoadRequest
import com.soham.skydive.orchestration.ManualOverridePolicy
import com.soham.skydive.orchestration.MemoryPressureLevel
import com.soham.skydive.orchestration.ModelWeightClass
import com.soham.skydive.orchestration.ResourceAwareScheduler
import com.soham.skydive.orchestration.ScheduleDecision
import com.soham.skydive.orchestration.TaskPriority
import com.soham.skydive.storage.AccelerationChoice
import com.soham.skydive.storage.ModelProfileEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceAwareSchedulerTest {

    private val mib = MemoryBudgetEstimator.MiB
    private val gib = MemoryBudgetEstimator.GiB

    private fun makeProfile(
        totalRamBytes: Long,
        availRamBytes: Long,
        lowMemory: Boolean = false,
        thermal: DeviceThermalState = DeviceThermalState.NORMAL,
    ) = DeviceProfile(
        manufacturer = "Test",
        model = "Device",
        sdkInt = 35,
        supportedAbis = listOf("arm64-v8a"),
        cpuCores = 8,
        totalRamBytes = totalRamBytes,
        availableRamBytes = availRamBytes,
        systemLowMemory = lowMemory,
        systemLowMemoryThresholdBytes = 128L * mib,
        freeStorageBytes = 32L * gib,
        totalStorageBytes = 128L * gib,
        ramClass = DeviceProfiler.classifyRam(totalRamBytes),
        thermalState = thermal,
    )

    @Test
    fun enforcesSingleHeavyweightResidentModelOn2GbTier() {
        var now = 1_000L
        val scheduler = ResourceAwareScheduler(
            deviceProfileProvider = { makeProfile(totalRamBytes = 2L * gib, availRamBytes = 1_500L * mib) },
            clockMs = { ++now },
        )

        val d1 = scheduler.requestSession(
            LoadRequest("r1", "model-a", ModelWeightClass.HEAVYWEIGHT, TaskPriority.INTERACTIVE, 400L * mib, 2, 512),
        )
        assertTrue(d1 is ScheduleDecision.Granted)
        scheduler.markSessionLoaded((d1 as ScheduleDecision.Granted).sessionId, active = true)

        val d2 = scheduler.requestSession(
            LoadRequest("r2", "model-b", ModelWeightClass.HEAVYWEIGHT, TaskPriority.USER_TASK, 350L * mib, 2, 512),
        )
        assertTrue(d2 is ScheduleDecision.Queued)
        assertEquals(1, scheduler.snapshot.value.activeHeavyweightCount)
        assertEquals(1, scheduler.snapshot.value.queuedRequestCount)
    }

    @Test
    fun priorityQueueOrdersInteractiveBeforeUserTaskBeforeBackground() {
        var now = 100L
        val scheduler = ResourceAwareScheduler(
            deviceProfileProvider = { makeProfile(totalRamBytes = 2L * gib, availRamBytes = 1_500L * mib) },
            clockMs = { ++now },
        )

        val active = scheduler.requestSession(
            LoadRequest("active", "model-active", ModelWeightClass.HEAVYWEIGHT, TaskPriority.INTERACTIVE, 400L * mib, 2, 512),
        ) as ScheduleDecision.Granted
        scheduler.markSessionLoaded(active.sessionId, active = true)

        scheduler.requestSession(LoadRequest("bg", "model-bg", ModelWeightClass.HEAVYWEIGHT, TaskPriority.BACKGROUND, 300L * mib, 1, 512))
        scheduler.requestSession(LoadRequest("ut", "model-ut", ModelWeightClass.HEAVYWEIGHT, TaskPriority.USER_TASK, 300L * mib, 2, 512))
        scheduler.requestSession(LoadRequest("in", "model-in", ModelWeightClass.HEAVYWEIGHT, TaskPriority.INTERACTIVE, 300L * mib, 2, 512))

        val order = scheduler.getQueuedRequests().map { it.requestId }
        assertEquals(listOf("in", "ut", "bg"), order)
    }

    @Test
    fun memoryPressureUnloadsIdleAndPausesBackgroundAndRejectsCriticalLoads() {
        val unloaded = mutableListOf<String>()
        val paused = mutableListOf<String>()
        val scheduler = ResourceAwareScheduler(
            deviceProfileProvider = { makeProfile(totalRamBytes = 8L * gib, availRamBytes = 6L * gib) },
            onUnloadCallback = { key, _ -> unloaded += key },
            onPauseCallback = { key, _ -> paused += key },
        )

        val idle = scheduler.requestSession(
            LoadRequest("r1", "idle-model", ModelWeightClass.HEAVYWEIGHT, TaskPriority.USER_TASK, 600L * mib, 2, 1024),
        ) as ScheduleDecision.Granted
        scheduler.markSessionLoaded(idle.sessionId, active = false)

        val bg = scheduler.requestSession(
            LoadRequest("r2", "bg-model", ModelWeightClass.HEAVYWEIGHT, TaskPriority.BACKGROUND, 600L * mib, 2, 1024),
        ) as ScheduleDecision.Granted
        scheduler.markSessionLoaded(bg.sessionId, active = true)

        scheduler.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(MemoryPressureLevel.NORMAL, scheduler.currentPressureLevel())

        scheduler.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(MemoryPressureLevel.MODERATE, scheduler.currentPressureLevel())

        scheduler.onMemoryPressure(MemoryPressureLevel.MODERATE, "test_moderate")
        assertTrue("idle-model" in unloaded)
        assertTrue("bg-model" in paused)

        scheduler.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(MemoryPressureLevel.CRITICAL, scheduler.currentPressureLevel())
        val rejected = scheduler.requestSession(
            LoadRequest("r3", "new-model", ModelWeightClass.HEAVYWEIGHT, TaskPriority.INTERACTIVE, 300L * mib, 2, 512),
        )
        assertTrue(rejected is ScheduleDecision.Rejected)
        assertEquals(ResourceAwareScheduler.ERR_MEMORY_PRESSURE, (rejected as ScheduleDecision.Rejected).errorCode)
    }

    @Test
    fun neverOvercommitsLiveMemoryBudget() {
        val scheduler = ResourceAwareScheduler(
            deviceProfileProvider = { makeProfile(totalRamBytes = 6L * gib, availRamBytes = 2_000L * mib) },
        )
        val first = scheduler.requestSession(
            LoadRequest("r1", "model-1", ModelWeightClass.HEAVYWEIGHT, TaskPriority.USER_TASK, 900L * mib, 2, 1024),
        ) as ScheduleDecision.Granted
        scheduler.markSessionLoaded(first.sessionId, active = true)

        val second = scheduler.requestSession(
            LoadRequest("r2", "model-2", ModelWeightClass.HEAVYWEIGHT, TaskPriority.USER_TASK, 900L * mib, 2, 1024),
        )
        assertTrue(second is ScheduleDecision.Queued)
        assertTrue(scheduler.snapshot.value.reservedBytes <= scheduler.snapshot.value.usableForModelsBytes)
    }

    @Test
    fun manualOverridePolicyNeverSilentlyReversesUserSettings() {
        val existingOverride = ModelProfileEntity(
            modelKey = "m1",
            contextLimitTokens = 1024,
            outputLimitTokens = 256,
            threadCount = 3,
            memoryBudgetBytes = 800L * mib,
            accelerationChoice = AccelerationChoice.CPU,
            isUserOverridden = true,
            recommendationReason = "User set manually",
            revision = 4L,
            updatedAt = 100L,
        )
        val autoRecommended = ModelProfileEntity(
            modelKey = "m1",
            contextLimitTokens = 4096,
            outputLimitTokens = 1024,
            threadCount = 6,
            memoryBudgetBytes = 1_500L * mib,
            accelerationChoice = AccelerationChoice.AUTO,
            isUserOverridden = false,
            recommendationReason = "Auto tuned",
            revision = 5L,
            updatedAt = 200L,
        )

        assertFalse(ManualOverridePolicy.canAutoUpdate(existingOverride))
        val resolved = ManualOverridePolicy.resolveProfile(existingOverride, autoRecommended)
        assertEquals(existingOverride, resolved)
        assertEquals(1024, resolved.contextLimitTokens)
        assertTrue(resolved.isUserOverridden)

        val reset = ManualOverridePolicy.resetToRecommended(autoRecommended, existingOverride.revision, updatedAtMs = 300L)
        assertFalse(reset.isUserOverridden)
        assertEquals(4096, reset.contextLimitTokens)
        assertEquals(5L, reset.revision)
    }
}
