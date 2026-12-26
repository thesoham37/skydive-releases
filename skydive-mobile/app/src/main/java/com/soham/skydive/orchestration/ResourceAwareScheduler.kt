package com.soham.skydive.orchestration

import android.content.ComponentCallbacks2
import com.soham.skydive.compatibility.DeviceProfile
import com.soham.skydive.compatibility.DeviceThermalState
import com.soham.skydive.compatibility.MemoryBudgetEstimator
import com.soham.skydive.compatibility.RamClass
import com.soham.skydive.storage.ModelSessionState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.PriorityQueue
import java.util.UUID

/**
 * Bounded priority-aware resource scheduler for multi-model execution on mobile devices.
 *
 * Enforces:
 * - Installed models != loaded/active models
 * - Strict live memory reservation checks before granting loads (never overcommits!)
 * - **2GB RAM tier default = 1 heavyweight resident model** (other work queues or evicts idle)
 * - 4GB/6GB/8GB+ tiers scale concurrency ONLY when live budget + thermal state permit
 * - Priority ordering: `INTERACTIVE` > `USER_TASK` > `BACKGROUND`
 * - Under memory pressure (`onMemoryPressure` / `onTrimMemory`): pauses/cancels `BACKGROUND`
 *   jobs, unloads idle sessions, and safely rejects new loads with typed errors.
 */
class ResourceAwareScheduler(
    private val memoryEstimator: MemoryBudgetEstimator = MemoryBudgetEstimator(),
    private val deviceProfileProvider: () -> DeviceProfile,
    private val maxQueueSize: Int = DEFAULT_MAX_QUEUE_SIZE,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onUnloadCallback: (modelKey: String, reason: String) -> Unit = { _, _ -> },
    private val onPauseCallback: (modelKey: String, reason: String) -> Unit = { _, _ -> },
) {
    private val lock = Any()

    private val sessions = LinkedHashMap<String, ScheduledSession>()
    private val queueComparator = Comparator<LoadRequest> { a, b ->
        val pCmp = a.priority.rank.compareTo(b.priority.rank)
        if (pCmp != 0) pCmp else a.requestedAtMs.compareTo(b.requestedAtMs)
    }
    private val pendingQueue = PriorityQueue(queueComparator)

    private var currentPressure: MemoryPressureLevel = MemoryPressureLevel.NORMAL

    private val _snapshot = MutableStateFlow(computeSnapshotLocked(deviceProfileProvider()))
    val snapshot: StateFlow<ResourceBudgetSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<SchedulerEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<SchedulerEvent> = _events.asSharedFlow()

    fun requestSession(
        request: LoadRequest,
        runtimeId: String = "llama-cpp-gguf",
    ): ScheduleDecision {
        val profile = deviceProfileProvider()
        synchronized(lock) {
            // If same model is already resident, promote priority and reuse without double-reserving.
            val existing = sessions.values.firstOrNull {
                it.modelKey == request.modelKey &&
                    it.state != ModelSessionState.UNLOADED &&
                    it.state != ModelSessionState.FAILED
            }
            if (existing != null) {
                val updated = existing.copy(
                    priority = if (request.priority.rank < existing.priority.rank) request.priority else existing.priority,
                    state = ModelSessionState.ACTIVE,
                    lastUsedAtMs = clockMs(),
                )
                sessions[existing.sessionId] = updated
                refreshSnapshotLocked(profile)
                return ScheduleDecision.Granted(
                    sessionId = updated.sessionId,
                    reason = "Reusing already resident model '${request.modelKey}'",
                )
            }

            if (profile.systemLowMemory || currentPressure == MemoryPressureLevel.CRITICAL) {
                val reason = "System is under CRITICAL memory pressure; rejecting new model load to prevent OOM."
                emit(SchedulerEvent.RequestRejected(request.requestId, request.modelKey, ERR_MEMORY_PRESSURE, reason, clockMs()))
                refreshSnapshotLocked(profile)
                return ScheduleDecision.Rejected(request.requestId, ERR_MEMORY_PRESSURE, reason)
            }

            if (currentPressure == MemoryPressureLevel.MODERATE && request.priority == TaskPriority.BACKGROUND) {
                val reason = "MODERATE memory pressure: BACKGROUND load deferred."
                return enqueueLocked(request, profile, reason)
            }

            val baseBudget = memoryEstimator.calculateLiveBudget(profile, currentlyReservedBytes = 0L)
            if (request.estimatedWorkingSetBytes > baseBudget.usableForModelsBytes) {
                val reason = "Model working set (${formatMiB(request.estimatedWorkingSetBytes)}) exceeds total usable live budget (${formatMiB(baseBudget.usableForModelsBytes)})."
                emit(SchedulerEvent.RequestRejected(request.requestId, request.modelKey, ERR_OVER_BUDGET, reason, clockMs()))
                refreshSnapshotLocked(profile)
                return ScheduleDecision.Rejected(request.requestId, ERR_OVER_BUDGET, reason)
            }

            val maxHeavyweight = maxHeavyweightModelsFor(profile, currentPressure)
            val evicted = mutableListOf<String>()
            val paused = mutableListOf<String>()

            // Evict idle sessions (lowest priority, LRU first) if needed to satisfy heavyweight limit or memory budget.
            while (needsEvictionLocked(request, maxHeavyweight, baseBudget.usableForModelsBytes)) {
                val evictCandidate = findIdleEvictionCandidateLocked(request.priority)
                if (evictCandidate != null) {
                    evictSessionLocked(evictCandidate, "Evicted idle session for '${request.modelKey}' (${request.priority})", evicted)
                    continue
                }
                // Higher-priority interactive work may preempt active BACKGROUND jobs.
                if (request.priority == TaskPriority.INTERACTIVE) {
                    val bgCandidate = sessions.values
                        .filter { it.state == ModelSessionState.ACTIVE && it.priority == TaskPriority.BACKGROUND }
                        .minByOrNull { it.lastUsedAtMs }
                    if (bgCandidate != null) {
                        pauseSessionLocked(bgCandidate, "Preempted by INTERACTIVE request '${request.modelKey}'", paused)
                        evictSessionLocked(bgCandidate, "Unloaded preempted BACKGROUND model for INTERACTIVE load", evicted)
                        continue
                    }
                }
                break
            }

            val reservedAfter = totalReservedLocked()
            val remainingAfter = (baseBudget.usableForModelsBytes - reservedAfter).coerceAtLeast(0L)
            val activeHeavyAfter = activeHeavyweightCountLocked()

            val heavyBlocked = request.weightClass == ModelWeightClass.HEAVYWEIGHT &&
                activeHeavyAfter >= maxHeavyweight
            val memBlocked = request.estimatedWorkingSetBytes > remainingAfter

            if (heavyBlocked || memBlocked) {
                val reason = when {
                    heavyBlocked && profile.ramClass == RamClass.RAM_2GB ->
                        "2GB RAM tier allows 1 heavyweight resident model at a time; queued behind active session."
                    heavyBlocked ->
                        "Heavyweight concurrency cap ($maxHeavyweight) reached for ${profile.ramClass}/${profile.thermalState}; queued."
                    else ->
                        "Insufficient remaining live memory budget (${formatMiB(remainingAfter)} free, need ${formatMiB(request.estimatedWorkingSetBytes)}); queued."
                }
                return enqueueLocked(request, profile, reason)
            }

            val now = clockMs()
            val sessionId = UUID.randomUUID().toString()
            val session = ScheduledSession(
                sessionId = sessionId,
                modelKey = request.modelKey,
                runtimeId = runtimeId,
                weightClass = request.weightClass,
                priority = request.priority,
                state = ModelSessionState.LOADING,
                reservationBytes = request.estimatedWorkingSetBytes,
                threadCap = request.requestedThreads.coerceAtLeast(1),
                contextLimitTokens = request.requestedContextTokens.coerceAtLeast(128),
                lastUsedAtMs = now,
                createdAtMs = now,
            )
            sessions[sessionId] = session
            refreshSnapshotLocked(profile)
            emit(SchedulerEvent.SessionGranted(session, evicted.toList(), now))

            return ScheduleDecision.Granted(
                sessionId = sessionId,
                evictedModelKeys = evicted,
                pausedModelKeys = paused,
                reason = "Granted within live budget (${formatMiB(remainingAfter - request.estimatedWorkingSetBytes)} remaining after reservation).",
            )
        }
    }

    fun markSessionLoaded(
        sessionId: String,
        measuredPeakBytes: Long? = null,
        active: Boolean = true,
    ) {
        val profile = deviceProfileProvider()
        synchronized(lock) {
            val s = sessions[sessionId] ?: return
            sessions[sessionId] = s.copy(
                state = if (active) ModelSessionState.ACTIVE else ModelSessionState.IDLE_RESIDENT,
                measuredPeakMemoryBytes = measuredPeakBytes?.takeIf { it > 0L } ?: s.measuredPeakMemoryBytes,
                reservationBytes = if (measuredPeakBytes != null && measuredPeakBytes > s.reservationBytes) {
                    measuredPeakBytes
                } else {
                    s.reservationBytes
                },
                lastUsedAtMs = clockMs(),
            )
            refreshSnapshotLocked(profile)
        }
    }

    fun markModelActive(modelKey: String) {
        val profile = deviceProfileProvider()
        synchronized(lock) {
            val s = sessions.values.firstOrNull { it.modelKey == modelKey && it.state != ModelSessionState.UNLOADED }
                ?: return
            sessions[s.sessionId] = s.copy(
                state = ModelSessionState.ACTIVE,
                lastUsedAtMs = clockMs(),
            )
            refreshSnapshotLocked(profile)
        }
    }

    fun markModelIdle(modelKey: String) {
        val profile = deviceProfileProvider()
        synchronized(lock) {
            val s = sessions.values.firstOrNull { it.modelKey == modelKey && it.state == ModelSessionState.ACTIVE }
                ?: return
            sessions[s.sessionId] = s.copy(
                state = ModelSessionState.IDLE_RESIDENT,
                lastUsedAtMs = clockMs(),
            )
            refreshSnapshotLocked(profile)
        }
    }

    fun releaseSession(modelKey: String, reason: String = "explicit_unload"): Boolean {
        val profile = deviceProfileProvider()
        val unloaded = mutableListOf<String>()
        synchronized(lock) {
            val matches = sessions.values.filter { it.modelKey == modelKey }
            if (matches.isEmpty()) return false
            matches.forEach { evictSessionLocked(it, reason, unloaded) }
            refreshSnapshotLocked(profile)
            return true
        }
    }

    fun releaseSessionById(sessionId: String, reason: String = "explicit_unload"): Boolean {
        val profile = deviceProfileProvider()
        val unloaded = mutableListOf<String>()
        synchronized(lock) {
            val s = sessions[sessionId] ?: return false
            evictSessionLocked(s, reason, unloaded)
            refreshSnapshotLocked(profile)
            return true
        }
    }

    /**
     * Pops the highest-priority queued request (`INTERACTIVE` > `USER_TASK` > `BACKGROUND`).
     */
    fun peekNextQueued(): LoadRequest? = synchronized(lock) { pendingQueue.peek() }

    fun dequeueNext(): LoadRequest? {
        val profile = deviceProfileProvider()
        synchronized(lock) {
            val next = pendingQueue.poll()
            refreshSnapshotLocked(profile)
            return next
        }
    }

    fun getQueuedRequests(): List<LoadRequest> = synchronized(lock) {
        pendingQueue.sortedWith(queueComparator)
    }

    fun getActiveSessions(): List<ScheduledSession> = synchronized(lock) {
        sessions.values.toList()
    }

    fun currentPressureLevel(): MemoryPressureLevel = synchronized(lock) { currentPressure }

    fun onTrimMemory(level: Int) {
        val pressure = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            -> MemoryPressureLevel.CRITICAL

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            -> MemoryPressureLevel.MODERATE

            else -> MemoryPressureLevel.NORMAL
        }
        onMemoryPressure(pressure, "android_trim_memory_$level")
    }

    fun onMemoryPressure(level: MemoryPressureLevel, reason: String = "memory_pressure") {
        val profile = deviceProfileProvider()
        val unloaded = mutableListOf<String>()
        val paused = mutableListOf<String>()
        val toNotifyUnload = mutableListOf<Pair<String, String>>()
        val toNotifyPause = mutableListOf<Pair<String, String>>()

        synchronized(lock) {
            val prev = currentPressure
            currentPressure = level

            when (level) {
                MemoryPressureLevel.NORMAL -> Unit

                MemoryPressureLevel.MODERATE -> {
                    // Cancel queued background requests, pause active background jobs, unload idle sessions.
                    pendingQueue.removeAll { it.priority == TaskPriority.BACKGROUND }
                    sessions.values
                        .filter { it.state == ModelSessionState.ACTIVE && it.priority == TaskPriority.BACKGROUND }
                        .forEach {
                            pauseSessionLocked(it, "Paused under MODERATE memory pressure ($reason)", paused)
                            toNotifyPause += it.modelKey to reason
                        }
                    sessions.values
                        .filter { it.state == ModelSessionState.IDLE_RESIDENT || it.state == ModelSessionState.PAUSED }
                        .sortedBy { it.lastUsedAtMs }
                        .toList()
                        .forEach {
                            evictSessionLocked(it, "Unloaded idle session under MODERATE pressure ($reason)", unloaded)
                            toNotifyUnload += it.modelKey to reason
                        }
                }

                MemoryPressureLevel.CRITICAL -> {
                    // Drop queued non-interactive work, pause all background & user-task jobs, unload all idle/paused/background.
                    pendingQueue.removeAll { it.priority != TaskPriority.INTERACTIVE }
                    sessions.values
                        .filter { it.priority == TaskPriority.BACKGROUND || it.state == ModelSessionState.IDLE_RESIDENT || it.state == ModelSessionState.PAUSED }
                        .toList()
                        .forEach {
                            if (it.state == ModelSessionState.ACTIVE) {
                                pauseSessionLocked(it, "Paused under CRITICAL memory pressure ($reason)", paused)
                                toNotifyPause += it.modelKey to reason
                            }
                            evictSessionLocked(it, "Unloaded under CRITICAL memory pressure ($reason)", unloaded)
                            toNotifyUnload += it.modelKey to reason
                        }
                }
            }

            refreshSnapshotLocked(profile)
            emit(
                SchedulerEvent.MemoryPressureChanged(
                    previous = prev,
                    current = level,
                    unloadedModelKeys = unloaded,
                    pausedModelKeys = paused,
                    timestampMs = clockMs(),
                ),
            )
        }

        // Fire callbacks outside the scheduler lock to avoid deadlocks with runtime mutexes.
        toNotifyPause.forEach { (key, r) -> runCatching { onPauseCallback(key, r) } }
        toNotifyUnload.forEach { (key, r) -> runCatching { onUnloadCallback(key, r) } }
    }

    fun refreshSnapshot(): ResourceBudgetSnapshot {
        val profile = deviceProfileProvider()
        synchronized(lock) {
            return refreshSnapshotLocked(profile)
        }
    }

    private fun maxHeavyweightModelsFor(
        profile: DeviceProfile,
        pressure: MemoryPressureLevel,
    ): Int {
        if (pressure == MemoryPressureLevel.CRITICAL || profile.systemLowMemory) return 0
        if (pressure == MemoryPressureLevel.MODERATE) return 1
        if (profile.thermalState == DeviceThermalState.SEVERE || profile.thermalState == DeviceThermalState.CRITICAL) {
            return 1
        }
        return when (profile.ramClass) {
            RamClass.RAM_2GB -> 1
            RamClass.RAM_4GB -> 2
            RamClass.RAM_6GB -> 2
            RamClass.RAM_8GB_PLUS -> 3
        }
    }

    private fun needsEvictionLocked(
        request: LoadRequest,
        maxHeavyweight: Int,
        usableBudget: Long,
    ): Boolean {
        val heavyFull = request.weightClass == ModelWeightClass.HEAVYWEIGHT &&
            activeHeavyweightCountLocked() >= maxHeavyweight
        val overBudget = totalReservedLocked() + request.estimatedWorkingSetBytes > usableBudget
        return heavyFull || overBudget
    }

    private fun findIdleEvictionCandidateLocked(incomingPriority: TaskPriority): ScheduledSession? {
        return sessions.values
            .filter {
                it.state == ModelSessionState.IDLE_RESIDENT ||
                    it.state == ModelSessionState.PAUSED
            }
            .sortedWith(
                compareByDescending<ScheduledSession> { it.priority.rank }
                    .thenBy { it.lastUsedAtMs },
            )
            .firstOrNull { incomingPriority.rank <= it.priority.rank || it.state == ModelSessionState.IDLE_RESIDENT }
    }

    private fun pauseSessionLocked(
        session: ScheduledSession,
        reason: String,
        pausedOut: MutableList<String>,
    ) {
        sessions[session.sessionId] = session.copy(
            state = ModelSessionState.PAUSED,
            lastUsedAtMs = clockMs(),
        )
        pausedOut += session.modelKey
        emit(SchedulerEvent.BackgroundJobPaused(session.sessionId, session.modelKey, reason, clockMs()))
    }

    private fun evictSessionLocked(
        session: ScheduledSession,
        reason: String,
        evictedOut: MutableList<String>,
    ) {
        sessions.remove(session.sessionId)
        evictedOut += session.modelKey
        emit(SchedulerEvent.SessionEvicted(session.sessionId, session.modelKey, reason, clockMs()))
    }

    private fun enqueueLocked(
        request: LoadRequest,
        profile: DeviceProfile,
        reason: String,
    ): ScheduleDecision {
        if (pendingQueue.size >= maxQueueSize) {
            val fullReason = "Scheduler queue full (capacity=$maxQueueSize); try again after active work completes."
            emit(SchedulerEvent.RequestRejected(request.requestId, request.modelKey, ERR_QUEUE_FULL, fullReason, clockMs()))
            refreshSnapshotLocked(profile)
            return ScheduleDecision.Rejected(request.requestId, ERR_QUEUE_FULL, fullReason)
        }
        pendingQueue.add(request)
        val sorted = pendingQueue.sortedWith(queueComparator)
        val position = sorted.indexOfFirst { it.requestId == request.requestId } + 1
        refreshSnapshotLocked(profile)
        emit(SchedulerEvent.RequestQueued(request.requestId, request.modelKey, request.priority, position, reason, clockMs()))
        return ScheduleDecision.Queued(request.requestId, position, reason)
    }

    private fun totalReservedLocked(): Long =
        sessions.values
            .filter {
                it.state == ModelSessionState.LOADING ||
                    it.state == ModelSessionState.ACTIVE ||
                    it.state == ModelSessionState.IDLE_RESIDENT ||
                    it.state == ModelSessionState.PAUSED
            }
            .sumOf { it.reservationBytes }

    private fun activeHeavyweightCountLocked(): Int =
        sessions.values.count {
            it.weightClass == ModelWeightClass.HEAVYWEIGHT &&
                it.state != ModelSessionState.UNLOADED &&
                it.state != ModelSessionState.FAILED
        }

    private fun computeSnapshotLocked(profile: DeviceProfile): ResourceBudgetSnapshot {
        val reserved = totalReservedLocked()
        val live = memoryEstimator.calculateLiveBudget(profile, currentlyReservedBytes = reserved)
        return ResourceBudgetSnapshot(
            ramClass = profile.ramClass,
            totalRamBytes = profile.totalRamBytes,
            liveAvailableRamBytes = profile.availableRamBytes,
            usableForModelsBytes = live.usableForModelsBytes,
            reservedBytes = reserved,
            remainingBudgetBytes = live.remainingBudgetBytes,
            maxHeavyweightModels = maxHeavyweightModelsFor(profile, currentPressure),
            activeHeavyweightCount = activeHeavyweightCountLocked(),
            activeAuxiliaryCount = sessions.values.count { it.weightClass == ModelWeightClass.AUXILIARY_TINY },
            queuedRequestCount = pendingQueue.size,
            pressureLevel = currentPressure,
            thermalState = profile.thermalState,
            capturedAtMs = clockMs(),
        )
    }

    private fun refreshSnapshotLocked(profile: DeviceProfile): ResourceBudgetSnapshot {
        val next = computeSnapshotLocked(profile)
        _snapshot.value = next
        return next
    }

    private fun emit(event: SchedulerEvent) {
        _events.tryEmit(event)
    }

    private fun formatMiB(bytes: Long): String = String.format("%.0f MiB", bytes / (1024.0 * 1024.0))

    companion object {
        const val DEFAULT_MAX_QUEUE_SIZE = 16
        const val ERR_MEMORY_PRESSURE = "MEMORY_PRESSURE_CRITICAL"
        const val ERR_OVER_BUDGET = "WORKING_SET_OVER_BUDGET"
        const val ERR_QUEUE_FULL = "SCHEDULER_QUEUE_FULL"
    }
}
