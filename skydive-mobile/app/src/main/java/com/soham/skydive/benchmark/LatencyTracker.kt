package com.soham.skydive.benchmark

import com.soham.skydive.session.LatencyTrace
import kotlinx.serialization.Serializable
import kotlin.math.ceil

enum class LatencyStage(val label: String) {
    SUBMIT_TO_RECEIVED("t0→t1 submit→received"),
    RECEIVED_TO_CAPTURE_REQ("t1→t2 received→capture_req"),
    CAPTURE_REQ_TO_FRAME_READY("t2→t3 capture_req→frame_ready"),
    FRAME_TO_PERCEPTION("t3→t4 frame_ready→perception_done"),
    PERCEPTION_TO_FIRST_TOKEN("t4→t5 perception→first_token"),
    SUBMIT_TO_FIRST_TOKEN("t0→t5 TTFT"),
    FIRST_TOKEN_TO_PLAN("t5→t6 first_token→plan_validated"),
    PLAN_TO_APPROVAL("t6→t7 plan→user_approved"),
    APPROVAL_TO_ACTION_START("t7→t8 approval→action_start"),
    ACTION_EXECUTION("t8→t9 action_start→action_finish"),
    ACTION_TO_VERIFY_FRAME("t9→t10 action_finish→verify_frame"),
    VERIFY_TO_COMPLETE("t10→t11 verify_frame→task_completed"),
    TOTAL_END_TO_END("t0→t11 total"),
}

@Serializable
data class StagePercentileSummary(
    val stage: String,
    val sampleCount: Int,
    val p50Ms: Double,
    val p95Ms: Double,
    val minMs: Long,
    val maxMs: Long,
)

@Serializable
data class RecordedLatencySample(
    val profileKey: String,
    val modelKey: String,
    val trace: LatencyTraceSnapshot,
    val recordedAtMs: Long,
)

@Serializable
data class LatencyTraceSnapshot(
    val t0UserSubmitMs: Long? = null,
    val t1InputReceivedMs: Long? = null,
    val t2CaptureRequestMs: Long? = null,
    val t3FrameReadyMs: Long? = null,
    val t4PerceptionDoneMs: Long? = null,
    val t5ModelFirstTokenMs: Long? = null,
    val t6PlanValidatedMs: Long? = null,
    val t7UserApprovedMs: Long? = null,
    val t8ActionStartedMs: Long? = null,
    val t9ActionFinishedMs: Long? = null,
    val t10VerificationFrameReadyMs: Long? = null,
    val t11TaskCompletedMs: Long? = null,
) {
    fun deltaFor(stage: LatencyStage): Long? = when (stage) {
        LatencyStage.SUBMIT_TO_RECEIVED -> delta(t0UserSubmitMs, t1InputReceivedMs)
        LatencyStage.RECEIVED_TO_CAPTURE_REQ -> delta(t1InputReceivedMs, t2CaptureRequestMs)
        LatencyStage.CAPTURE_REQ_TO_FRAME_READY -> delta(t2CaptureRequestMs, t3FrameReadyMs)
        LatencyStage.FRAME_TO_PERCEPTION -> delta(t3FrameReadyMs, t4PerceptionDoneMs)
        LatencyStage.PERCEPTION_TO_FIRST_TOKEN -> delta(t4PerceptionDoneMs, t5ModelFirstTokenMs)
        LatencyStage.SUBMIT_TO_FIRST_TOKEN -> delta(t0UserSubmitMs, t5ModelFirstTokenMs)
        LatencyStage.FIRST_TOKEN_TO_PLAN -> delta(t5ModelFirstTokenMs, t6PlanValidatedMs)
        LatencyStage.PLAN_TO_APPROVAL -> delta(t6PlanValidatedMs, t7UserApprovedMs)
        LatencyStage.APPROVAL_TO_ACTION_START -> delta(t7UserApprovedMs, t8ActionStartedMs)
        LatencyStage.ACTION_EXECUTION -> delta(t8ActionStartedMs, t9ActionFinishedMs)
        LatencyStage.ACTION_TO_VERIFY_FRAME -> delta(t9ActionFinishedMs, t10VerificationFrameReadyMs)
        LatencyStage.VERIFY_TO_COMPLETE -> delta(t10VerificationFrameReadyMs, t11TaskCompletedMs)
        LatencyStage.TOTAL_END_TO_END -> delta(t0UserSubmitMs, t11TaskCompletedMs)
    }

    private fun delta(start: Long?, end: Long?): Long? {
        if (start == null || end == null) return null
        return (end - start).coerceAtLeast(0L)
    }

    companion object {
        fun from(trace: LatencyTrace): LatencyTraceSnapshot = LatencyTraceSnapshot(
            t0UserSubmitMs = trace.t0UserSubmitMs,
            t1InputReceivedMs = trace.t1InputReceivedMs,
            t2CaptureRequestMs = trace.t2CaptureRequestMs,
            t3FrameReadyMs = trace.t3FrameReadyMs,
            t4PerceptionDoneMs = trace.t4PerceptionDoneMs,
            t5ModelFirstTokenMs = trace.t5ModelFirstTokenMs,
            t6PlanValidatedMs = trace.t6PlanValidatedMs,
            t7UserApprovedMs = trace.t7UserApprovedMs,
            t8ActionStartedMs = trace.t8ActionStartedMs,
            t9ActionFinishedMs = trace.t9ActionFinishedMs,
            t10VerificationFrameReadyMs = trace.t10VerificationFrameReadyMs,
            t11TaskCompletedMs = trace.t11TaskCompletedMs,
        )
    }
}

/**
 * Thread-safe bounded ring-buffer collector for Blueprint's 12 latency timestamps (`t0`–`t11`).
 * Computes `p50` / `p95` stage deltas per `(modelKey, deviceProfileKey)`.
 */
class LatencyTracker(
    private val maxSamplesPerBucket: Int = DEFAULT_MAX_SAMPLES_PER_BUCKET,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val buckets = LinkedHashMap<String, ArrayDeque<RecordedLatencySample>>()

    fun record(
        modelKey: String,
        deviceProfileKey: String,
        trace: LatencyTrace,
    ) {
        record(modelKey, deviceProfileKey, LatencyTraceSnapshot.from(trace))
    }

    fun record(
        modelKey: String,
        deviceProfileKey: String,
        trace: LatencyTraceSnapshot,
    ) {
        val bucketKey = bucketKey(modelKey, deviceProfileKey)
        val sample = RecordedLatencySample(
            profileKey = deviceProfileKey,
            modelKey = modelKey,
            trace = trace,
            recordedAtMs = clockMs(),
        )
        synchronized(lock) {
            val deque = buckets.getOrPut(bucketKey) { ArrayDeque() }
            if (deque.size >= maxSamplesPerBucket) {
                deque.removeFirst()
            }
            deque.addLast(sample)
        }
    }

    fun summarize(
        modelKey: String,
        deviceProfileKey: String,
    ): Map<LatencyStage, StagePercentileSummary> {
        val bucketKey = bucketKey(modelKey, deviceProfileKey)
        val samples = synchronized(lock) { buckets[bucketKey]?.toList().orEmpty() }
        return computeSummaries(samples)
    }

    fun summarizeAll(): Map<String, Map<LatencyStage, StagePercentileSummary>> {
        val snapshot = synchronized(lock) {
            buckets.mapValues { (_, v) -> v.toList() }
        }
        return snapshot.mapValues { (_, samples) -> computeSummaries(samples) }
    }

    fun sampleCount(modelKey: String, deviceProfileKey: String): Int = synchronized(lock) {
        buckets[bucketKey(modelKey, deviceProfileKey)]?.size ?: 0
    }

    fun clear() = synchronized(lock) {
        buckets.clear()
    }

    private fun computeSummaries(
        samples: List<RecordedLatencySample>,
    ): Map<LatencyStage, StagePercentileSummary> {
        if (samples.isEmpty()) return emptyMap()
        val result = LinkedHashMap<LatencyStage, StagePercentileSummary>()
        for (stage in LatencyStage.entries) {
            val deltas = samples.mapNotNull { it.trace.deltaFor(stage) }.sorted()
            if (deltas.isNotEmpty()) {
                result[stage] = StagePercentileSummary(
                    stage = stage.name,
                    sampleCount = deltas.size,
                    p50Ms = percentile(deltas, 50.0),
                    p95Ms = percentile(deltas, 95.0),
                    minMs = deltas.first(),
                    maxMs = deltas.last(),
                )
            }
        }
        return result
    }

    private fun bucketKey(modelKey: String, deviceProfileKey: String): String =
        "$modelKey::$deviceProfileKey"

    companion object {
        const val DEFAULT_MAX_SAMPLES_PER_BUCKET = 256

        /**
         * Nearest-rank percentile over a non-empty sorted list of durations.
         */
        fun percentile(sortedValues: List<Long>, p: Double): Double {
            require(sortedValues.isNotEmpty()) { "sortedValues must not be empty" }
            require(p in 0.0..100.0) { "percentile must be in 0..100" }
            if (sortedValues.size == 1) return sortedValues[0].toDouble()
            val rank = ceil((p / 100.0) * sortedValues.size).toInt().coerceIn(1, sortedValues.size)
            return sortedValues[rank - 1].toDouble()
        }
    }
}
