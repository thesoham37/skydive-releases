package com.soham.skydive.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class CancellationReport(
    val reason: String,
    val cancelledInference: Boolean,
    val captureHooksInvoked: Int,
    val proposalsCancelled: Int,
    val resourcesReleased: Int,
    val stopToQuiescentMs: Long,
)

/**
 * Enforces Blueprint's single Stop cancellation invariant:
 * one Stop call cancels active inference, stops capture/audio hooks (if attached),
 * cancels pending action proposals, and invokes deterministic resource release callbacks.
 */
class CancellationCoordinator(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val stopRequested = AtomicBoolean(false)
    private val activeJob = AtomicReference<Job?>(null)
    private val lastStopToQuiescentMs = AtomicLong(0L)

    private val captureStopHooks = CopyOnWriteArrayList<() -> Unit>()
    private val proposalCancelHooks = CopyOnWriteArrayList<() -> Unit>()
    private val resourceReleaseHooks = CopyOnWriteArrayList<() -> Unit>()

    val isStopRequested: Boolean
        get() = stopRequested.get()

    val lastQuiescentMs: Long
        get() = lastStopToQuiescentMs.get()

    fun beginSession() {
        stopRequested.set(false)
    }

    fun registerActiveJob(job: Job) {
        activeJob.set(job)
        if (stopRequested.get()) {
            job.cancel(CancellationException("Stop was already requested"))
        }
    }

    fun clearActiveJob(job: Job) {
        activeJob.compareAndSet(job, null)
    }

    fun registerCaptureStopHook(hook: () -> Unit): () -> Unit {
        captureStopHooks.add(hook)
        return { captureStopHooks.remove(hook) }
    }

    fun registerProposalCancelHook(hook: () -> Unit): () -> Unit {
        proposalCancelHooks.add(hook)
        return { proposalCancelHooks.remove(hook) }
    }

    fun registerResourceReleaseHook(hook: () -> Unit): () -> Unit {
        resourceReleaseHooks.add(hook)
        return { resourceReleaseHooks.remove(hook) }
    }

    /**
     * Atomically propagates Stop across inference, capture, pending proposals, and resources.
     */
    fun stopAll(reason: String = "user_stop"): CancellationReport {
        val startedAt = clockMs()
        stopRequested.set(true)

        var cancelledInference = false
        val job = activeJob.getAndSet(null)
        if (job != null && job.isActive) {
            job.cancel(CancellationException(reason))
            cancelledInference = true
        }

        val captureCount = invokeAndClear(captureStopHooks)
        val proposalCount = invokeAndClear(proposalCancelHooks)
        val releaseCount = invokeAndClear(resourceReleaseHooks)

        val elapsed = (clockMs() - startedAt).coerceAtLeast(0L)
        lastStopToQuiescentMs.set(elapsed)

        return CancellationReport(
            reason = reason,
            cancelledInference = cancelledInference,
            captureHooksInvoked = captureCount,
            proposalsCancelled = proposalCount,
            resourcesReleased = releaseCount,
            stopToQuiescentMs = elapsed,
        )
    }

    private fun invokeAndClear(hooks: CopyOnWriteArrayList<() -> Unit>): Int {
        val snapshot = hooks.toList()
        hooks.clear()
        var invoked = 0
        for (hook in snapshot) {
            invoked++
            runCatching { hook() }
        }
        return invoked
    }
}
