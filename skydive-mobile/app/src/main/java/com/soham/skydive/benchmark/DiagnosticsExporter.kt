package com.soham.skydive.benchmark

import com.soham.skydive.compatibility.DeviceProfile
import com.soham.skydive.orchestration.ResourceBudgetSnapshot
import com.soham.skydive.orchestration.ScheduledSession
import com.soham.skydive.runtime.RuntimeAvailability
import com.soham.skydive.security.DiagnosticRedactor
import com.soham.skydive.storage.BenchmarkEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class RedactedBenchmarkRecord(
    val modelKey: String?,
    val runtimeId: String,
    val ttftMs: Double?,
    val tokensPerSec: Double?,
    val peakMemoryBytes: Long?,
    val coldLoadMs: Long?,
    val warmLoadMs: Long?,
    val passed: Boolean,
    val failureReason: String?,
    val isMeasured: Boolean,
    val recordedAt: Long,
)

@Serializable
data class DiagnosticsBundle(
    val schemaVersion: Int = 1,
    val generatedAtMs: Long,
    val deviceProfile: DeviceProfile,
    val runtimeAvailability: RuntimeAvailability,
    val loadedModels: List<String>,
    val schedulerBudget: ResourceBudgetSnapshot?,
    val activeSessions: List<ScheduledSession>,
    val benchmarks: List<RedactedBenchmarkRecord>,
    val latencySummaries: Map<String, Map<String, StagePercentileSummary>>,
    val recentErrors: List<String>,
)

/**
 * Exports a strictly redacted diagnostics & support bundle.
 * All paths, tokens, API keys, private filenames, prompt bodies, and memory text
 * are scrubbed through [DiagnosticRedactor].
 */
class DiagnosticsExporter(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun buildBundle(
        deviceProfile: DeviceProfile,
        runtimeAvailability: RuntimeAvailability,
        loadedModelKeys: List<String>,
        schedulerBudget: ResourceBudgetSnapshot? = null,
        activeSessions: List<ScheduledSession> = emptyList(),
        benchmarks: List<BenchmarkEntity> = emptyList(),
        latencyTracker: LatencyTracker? = null,
        recentErrors: List<String> = emptyList(),
    ): DiagnosticsBundle {
        val redactedRuntime = runtimeAvailability.copy(
            detail = DiagnosticRedactor.redact(runtimeAvailability.detail),
        )
        val redactedBenchmarks = benchmarks.map { b ->
            RedactedBenchmarkRecord(
                modelKey = b.modelKey?.let { DiagnosticRedactor.redact(it) },
                runtimeId = b.runtimeId,
                ttftMs = b.ttftMs,
                tokensPerSec = b.tokensPerSec,
                peakMemoryBytes = b.peakMemoryBytes,
                coldLoadMs = b.coldLoadMs,
                warmLoadMs = b.warmLoadMs,
                passed = b.passed,
                failureReason = b.failureReason?.let { DiagnosticRedactor.redact(it) },
                isMeasured = b.isMeasured,
                recordedAt = b.recordedAt,
            )
        }
        val redactedLatency = latencyTracker?.summarizeAll()
            ?.mapKeys { (k, _) -> DiagnosticRedactor.redact(k) }
            ?.mapValues { (_, stages) ->
                stages.entries.associate { (stage, summary) -> stage.name to summary }
            }
            .orEmpty()
        val redactedErrors = recentErrors.map { DiagnosticRedactor.redact(it) }

        return DiagnosticsBundle(
            generatedAtMs = clockMs(),
            deviceProfile = deviceProfile,
            runtimeAvailability = redactedRuntime,
            loadedModels = loadedModelKeys.map { DiagnosticRedactor.redact(it) },
            schedulerBudget = schedulerBudget,
            activeSessions = activeSessions,
            benchmarks = redactedBenchmarks,
            latencySummaries = redactedLatency,
            recentErrors = redactedErrors,
        )
    }

    fun exportJson(
        deviceProfile: DeviceProfile,
        runtimeAvailability: RuntimeAvailability,
        loadedModelKeys: List<String>,
        schedulerBudget: ResourceBudgetSnapshot? = null,
        activeSessions: List<ScheduledSession> = emptyList(),
        benchmarks: List<BenchmarkEntity> = emptyList(),
        latencyTracker: LatencyTracker? = null,
        recentErrors: List<String> = emptyList(),
    ): String {
        val bundle = buildBundle(
            deviceProfile = deviceProfile,
            runtimeAvailability = runtimeAvailability,
            loadedModelKeys = loadedModelKeys,
            schedulerBudget = schedulerBudget,
            activeSessions = activeSessions,
            benchmarks = benchmarks,
            latencyTracker = latencyTracker,
            recentErrors = recentErrors,
        )
        // Final belt-and-suspenders pass over the serialized JSON output.
        return DiagnosticRedactor.redact(json.encodeToString(bundle))
    }
}
