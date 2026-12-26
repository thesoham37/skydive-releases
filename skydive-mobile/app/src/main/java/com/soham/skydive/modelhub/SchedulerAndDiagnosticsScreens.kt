package com.soham.skydive.modelhub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.soham.skydive.security.DiagnosticRedactor
import com.soham.skydive.storage.ModelSessionState
import com.soham.skydive.ui.components.EmptyStateCard
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.components.formatBytes
import com.soham.skydive.ui.theme.SkydiveThemeTokens
import java.util.Locale

/**
 * AMO Screen 8: Scheduler View.
 * Shows live memory budget bar, reservations, active sessions, queued tasks, priority badges,
 * and explicit pause/cancel controls.
 */
@Composable
fun SchedulerScreen(
    scheduler: SchedulerUiState,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    val budget = scheduler.totalBudgetBytes.coerceAtLeast(1L)
    val usedFraction = (scheduler.activeUsedBytes.toFloat() / budget.toFloat()).coerceIn(0f, 1f)
    val reservedFraction = (scheduler.reservedBytes.toFloat() / budget.toFloat()).coerceIn(0f, 1f)
    val barColor = when {
        usedFraction > 0.90f -> semantic.coral
        usedFraction > 0.72f -> semantic.amber
        else -> semantic.sky
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Memory budget bar
        item(key = "budget_bar") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, semantic.subtleBorder),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Memory Budget",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        StatusPill(
                            text = "Thermal: ${scheduler.thermalNote}",
                            contentColor = if (scheduler.thermalNote.equals("Nominal", ignoreCase = true)) {
                                semantic.emerald
                            } else {
                                semantic.amber
                            },
                            containerColor = if (scheduler.thermalNote.equals("Nominal", ignoreCase = true)) {
                                semantic.emeraldContainer
                            } else {
                                semantic.amberContainer
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { reservedFraction.coerceAtLeast(usedFraction) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp),
                        color = barColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    MetaRow("Active used", formatBytes(scheduler.activeUsedBytes), mono = true)
                    MetaRow("Reserved", formatBytes(scheduler.reservedBytes), mono = true)
                    MetaRow("Total budget", formatBytes(scheduler.totalBudgetBytes), mono = true)
                    MetaRow("Max concurrent models", "${scheduler.maxConcurrentModels}", mono = true)
                }
            }
        }

        item(key = "sessions_title") {
            Text(
                text = "Active Sessions (${scheduler.activeSessions.size})",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        if (scheduler.activeSessions.isEmpty()) {
            item(key = "empty_sessions") {
                EmptyStateCard(
                    icon = Icons.Rounded.Memory,
                    title = "No model sessions loaded",
                    message = "When a local model is loaded or active, its memory reservation, thread cap, and controls appear here.",
                )
            }
        } else {
            items(scheduler.activeSessions, key = { it.sessionId }) { session ->
                val (sc, sbg) = when (session.state) {
                    ModelSessionState.ACTIVE -> semantic.emerald to semantic.emeraldContainer
                    ModelSessionState.LOADING -> semantic.sky to semantic.skyContainer
                    ModelSessionState.PAUSED -> semantic.amber to semantic.amberContainer
                    ModelSessionState.FAILED -> semantic.coral to semantic.coralContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerHigh
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = session.modelName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "P${session.priority} • ctx ${session.contextLimitTokens} • ${session.threadCap} threads",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            StatusPill(text = session.state.name, contentColor = sc, containerColor = sbg)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        MetaRow("Reservation", formatBytes(session.reservationBytes), mono = true)
                        MetaRow("Peak measured", formatBytes(session.measuredPeakMemoryBytes), mono = true)
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { actions.onPauseSession(session.sessionId) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Pause")
                            }
                            OutlinedButton(
                                onClick = { actions.onCancelSession(session.sessionId) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Cancel")
                            }
                        }
                    }
                }
            }
        }

        item(key = "queued_title") {
            Text(
                text = "Queued Tasks (${scheduler.queuedTasks.size})",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        if (scheduler.queuedTasks.isEmpty()) {
            item(key = "empty_queued") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Text(
                        text = "No queued tasks waiting on memory reservations.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        } else {
            items(scheduler.queuedTasks, key = { it.taskId }) { task ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = task.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "P${task.priority} • est ${formatBytes(task.estimatedMemoryBytes)} • ${task.reason}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { actions.onCancelQueuedTask(task.taskId) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }
    }
}

/**
 * AMO Screen 9: Diagnostics.
 * Shows pinned `llama.cpp` tag/commit, ABI, errors, benchmark table strictly distinguishing
 * **Measured** vs **Estimated**, and a redacted export button backed by [DiagnosticRedactor].
 */
@Composable
fun DiagnosticsScreen(
    diagnostics: DiagnosticsUiState,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Runtime provenance card
        item(key = "runtime_info") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, semantic.subtleBorder),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = diagnostics.runtimeName,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        StatusPill(
                            text = if (diagnostics.nativeLibraryLoaded) "NATIVE LOADED" else "UNAVAILABLE",
                            contentColor = if (diagnostics.nativeLibraryLoaded) semantic.emerald else semantic.amber,
                            containerColor = if (diagnostics.nativeLibraryLoaded) semantic.emeraldContainer else semantic.amberContainer,
                        )
                    }
                    MetaRow("Pinned llama.cpp tag", diagnostics.pinnedLlamaTag, mono = true)
                    MetaRow("Pinned commit", diagnostics.pinnedLlamaCommit.take(16), mono = true)
                    MetaRow("Device ABI", diagnostics.deviceAbi, mono = true)
                    MetaRow("Supported ABIs", diagnostics.supportedAbis.joinToString(", ").ifBlank { "unknown" }, mono = true)
                    MetaRow("Flavor", "${diagnostics.flavorName} (network=${diagnostics.isNetworkAllowed})", mono = true)
                    if (!diagnostics.nativeLoadError.isNullOrBlank()) {
                        Text(
                            text = "Load status: ${DiagnosticRedactor.redact(diagnostics.nativeLoadError)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.amber,
                        )
                    }
                }
            }
        }

        // Actions: benchmark & redacted export
        item(key = "diag_actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { actions.onRunBenchmark(null) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Run Bench", maxLines = 1)
                }
                Button(
                    onClick = {
                        val rawPayload = buildDiagnosticsReport(diagnostics)
                        val redacted = DiagnosticRedactor.redact(rawPayload)
                        actions.onExportRedactedDiagnostics(redacted)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export Redacted", maxLines = 1)
                }
            }
        }

        // Benchmarks table (Measured vs Estimated clearly distinguished!)
        item(key = "bench_title") {
            Text(
                text = "Benchmarks (Measured vs Estimated)",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (diagnostics.benchmarks.isEmpty()) {
            item(key = "empty_bench") {
                EmptyStateCard(
                    icon = Icons.Rounded.Speed,
                    title = "No benchmark runs recorded",
                    message = "Synthetic or estimated compatibility numbers are never shown as measured hardware benchmarks. Run a local benchmark after loading a model.",
                    primaryActionLabel = "Run Benchmark",
                    onPrimaryAction = { actions.onRunBenchmark(null) },
                )
            }
        } else {
            items(diagnostics.benchmarks, key = { it.id }) { row ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = row.modelName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            StatusPill(
                                text = if (row.isMeasured) "MEASURED" else "ESTIMATED",
                                contentColor = if (row.isMeasured) semantic.emerald else semantic.amber,
                                containerColor = if (row.isMeasured) semantic.emeraldContainer else semantic.amberContainer,
                            )
                        }
                        Text(
                            text = "${row.runtimeLabel} • ${row.recordedAtLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HorizontalDivider(color = semantic.subtleBorder)
                        MetaRow(
                            label = "TTFT",
                            value = row.ttftMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "—",
                            mono = true,
                        )
                        MetaRow(
                            label = "Throughput",
                            value = row.tokensPerSec?.let { String.format(Locale.US, "%.2f tok/s", it) } ?: "—",
                            mono = true,
                        )
                        MetaRow(
                            label = "Peak RAM",
                            value = row.peakMemoryBytes?.let { formatBytes(it) } ?: "—",
                            mono = true,
                        )
                        MetaRow(
                            label = "Cold / Warm load",
                            value = "${row.coldLoadMs?.let { "${it}ms" } ?: "—"} / ${row.warmLoadMs?.let { "${it}ms" } ?: "—"}",
                            mono = true,
                        )
                        if (!row.passed && !row.failureReason.isNullOrBlank()) {
                            Text(
                                text = "Failed: ${DiagnosticRedactor.redact(row.failureReason)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.coral,
                            )
                        }
                    }
                }
            }
        }

        // Redacted errors
        item(key = "errors_title") {
            Text(
                text = "Recent Errors (${diagnostics.recentErrors.size})",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        if (diagnostics.recentErrors.isEmpty()) {
            item(key = "no_errors") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.BugReport, contentDescription = null, tint = semantic.emerald, modifier = Modifier.size(18.dp))
                        Text(
                            text = "No runtime or installer errors recorded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(diagnostics.recentErrors) { err ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = semantic.coralContainer,
                    border = BorderStroke(1.dp, semantic.coral.copy(alpha = 0.45f)),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "${err.timestampLabel} • ${err.component} • ${err.code}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = semantic.coral,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = DiagnosticRedactor.redact(err.message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        if (!diagnostics.lastExportPreview.isNullOrBlank()) {
            item(key = "export_preview") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Last redacted export preview",
                            style = MaterialTheme.typography.labelMedium,
                            color = semantic.sky,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = diagnostics.lastExportPreview,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun buildDiagnosticsReport(diagnostics: DiagnosticsUiState): String = buildString {
    appendLine("SKYDIVE MOBILE Redacted Diagnostics")
    appendLine("runtime=${diagnostics.runtimeName}")
    appendLine("llama_tag=${diagnostics.pinnedLlamaTag}")
    appendLine("llama_commit=${diagnostics.pinnedLlamaCommit}")
    appendLine("native_loaded=${diagnostics.nativeLibraryLoaded}")
    appendLine("device_abi=${diagnostics.deviceAbi}")
    appendLine("supported_abis=${diagnostics.supportedAbis.joinToString(",")}")
    appendLine("flavor=${diagnostics.flavorName} network_allowed=${diagnostics.isNetworkAllowed}")
    diagnostics.nativeLoadError?.let { appendLine("native_load_error=$it") }
    appendLine("benchmarks=${diagnostics.benchmarks.size}")
    diagnostics.benchmarks.forEach { b ->
        val kind = if (b.isMeasured) "MEASURED" else "ESTIMATED"
        appendLine("bench[$kind] model=${b.modelName} ttft_ms=${b.ttftMs} tok_s=${b.tokensPerSec} peak_bytes=${b.peakMemoryBytes} passed=${b.passed}")
    }
    appendLine("errors=${diagnostics.recentErrors.size}")
    diagnostics.recentErrors.forEach { e ->
        appendLine("err[${e.component}] ${e.code}: ${e.message}")
    }
}
