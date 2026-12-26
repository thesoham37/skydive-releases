package com.soham.skydive

import com.soham.skydive.benchmark.LatencyStage
import com.soham.skydive.benchmark.LatencyTracker
import com.soham.skydive.session.LatencyTrace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LatencyTrackerTest {

    @Test
    fun computesP50AndP95AcrossFullT0ToT11Stages() {
        val tracker = LatencyTracker()
        val ttfts = (1..20).map { it * 10L } // 10, 20, ..., 200

        ttfts.forEach { ttft ->
            val trace = LatencyTrace(
                t0UserSubmitMs = 1_000L,
                t1InputReceivedMs = 1_005L,
                t2CaptureRequestMs = 1_010L,
                t3FrameReadyMs = 1_025L,
                t4PerceptionDoneMs = 1_045L,
                t5ModelFirstTokenMs = 1_000L + ttft,
                t6PlanValidatedMs = 1_000L + ttft + 50L,
                t7UserApprovedMs = 1_000L + ttft + 150L,
                t8ActionStartedMs = 1_000L + ttft + 160L,
                t9ActionFinishedMs = 1_000L + ttft + 210L,
                t10VerificationFrameReadyMs = 1_000L + ttft + 240L,
                t11TaskCompletedMs = 1_000L + ttft + 250L,
            )
            tracker.record("model-x", "RAM_4GB_arm64-v8a", trace)
        }

        val summary = tracker.summarize("model-x", "RAM_4GB_arm64-v8a")
        assertEquals(20, tracker.sampleCount("model-x", "RAM_4GB_arm64-v8a"))

        val ttftSummary = summary.getValue(LatencyStage.SUBMIT_TO_FIRST_TOKEN)
        assertEquals(20, ttftSummary.sampleCount)
        assertEquals(100.0, ttftSummary.p50Ms, 0.001)
        assertEquals(190.0, ttftSummary.p95Ms, 0.001)
        assertEquals(10L, ttftSummary.minMs)
        assertEquals(200L, ttftSummary.maxMs)

        val actionSummary = summary.getValue(LatencyStage.ACTION_EXECUTION)
        assertEquals(50.0, actionSummary.p50Ms, 0.001)
        assertEquals(50.0, actionSummary.p95Ms, 0.001)

        val totalSummary = summary.getValue(LatencyStage.TOTAL_END_TO_END)
        assertEquals(350.0, totalSummary.p50Ms, 0.001)
        assertEquals(440.0, totalSummary.p95Ms, 0.001)
    }

    @Test
    fun omitsStagesWhoseTimestampsWereNotReached() {
        val tracker = LatencyTracker()
        tracker.record(
            modelKey = "model-y",
            deviceProfileKey = "RAM_2GB_arm64-v8a",
            trace = LatencyTrace(
                t0UserSubmitMs = 100L,
                t5ModelFirstTokenMs = 180L,
                t11TaskCompletedMs = 300L,
            ),
        )

        val summary = tracker.summarize("model-y", "RAM_2GB_arm64-v8a")
        assertEquals(80.0, summary.getValue(LatencyStage.SUBMIT_TO_FIRST_TOKEN).p50Ms, 0.001)
        assertEquals(200.0, summary.getValue(LatencyStage.TOTAL_END_TO_END).p50Ms, 0.001)
        assertNull(summary[LatencyStage.CAPTURE_REQ_TO_FRAME_READY])
        assertNull(summary[LatencyStage.ACTION_EXECUTION])
    }

    @Test
    fun boundsBufferSizePerBucket() {
        val tracker = LatencyTracker(maxSamplesPerBucket = 3)
        repeat(10) { i ->
            tracker.record(
                modelKey = "m",
                deviceProfileKey = "p",
                trace = LatencyTrace(t0UserSubmitMs = 0L, t5ModelFirstTokenMs = (i + 1) * 10L),
            )
        }
        assertEquals(3, tracker.sampleCount("m", "p"))
        val ttft = tracker.summarize("m", "p").getValue(LatencyStage.SUBMIT_TO_FIRST_TOKEN)
        assertEquals(80L, ttft.minMs)
        assertEquals(100L, ttft.maxMs)
    }
}
