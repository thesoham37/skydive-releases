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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soham.skydive.storage.InstallJobState
import com.soham.skydive.storage.VerificationMethod
import com.soham.skydive.ui.components.EmptyStateCard
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.components.formatBytes
import com.soham.skydive.ui.components.formatDurationSeconds
import com.soham.skydive.ui.theme.SkydiveThemeTokens

/**
 * AMO Screen 4: Install Review.
 * Enforces download size check, storage check, Wi-Fi-only / Allow mobile data gate,
 * explicit license acceptance gate, and user-initiated Install confirmation.
 */
@Composable
fun InstallReviewScreen(
    review: InstallReviewUi?,
    isOfflineFlavor: Boolean,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    if (review == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(16.dp),
        ) {
            EmptyStateCard(
                icon = Icons.Rounded.Download,
                title = "No model queued for install review",
                message = "Choose a model in Discover or Details to review storage, license, and network constraints before installing.",
                primaryActionLabel = "Go to Discover",
                onPrimaryAction = { actions.onNavigate(ModelHubRoute.DISCOVER) },
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "review_summary") {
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
                    Text(
                        text = "Install Review: ${review.model.displayName}",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "rev ${review.model.pinnedRevision}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = semantic.sky,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    MetaRow("Download / import size", formatBytes(review.downloadSizeBytes), mono = true)
                    MetaRow("Required free storage", formatBytes(review.requiredFreeStorageBytes), mono = true)
                    MetaRow("Available storage", formatBytes(review.availableStorageBytes), mono = true)
                    Spacer(modifier = Modifier.height(4.dp))
                    StatusPill(
                        text = if (review.storageCheckPassed) "STORAGE CHECK PASSED" else "INSUFFICIENT STORAGE",
                        contentColor = if (review.storageCheckPassed) semantic.emerald else semantic.coral,
                        containerColor = if (review.storageCheckPassed) semantic.emeraldContainer else semantic.coralContainer,
                    )
                }
            }
        }

        item(key = "network_policy") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, semantic.subtleBorder),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (review.allowMobileData) "Allow mobile data" else "Wi-Fi only",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (isOfflineFlavor) {
                                "Offline flavor imports locally via SAF with zero network usage."
                            } else {
                                "Default is Wi-Fi only to avoid unexpected metered charges."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = review.allowMobileData,
                        onCheckedChange = actions::onToggleAllowMobileData,
                        enabled = !isOfflineFlavor,
                    )
                }
            }
        }

        item(key = "license_gate") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(
                    1.dp,
                    if (review.licenseAccepted) semantic.emerald.copy(alpha = 0.5f) else semantic.amber.copy(alpha = 0.5f),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = review.licenseAccepted,
                        onCheckedChange = actions::onToggleLicenseAccepted,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Accept model license (${review.model.licenseId ?: "Unspecified"})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Installation stays blocked until you explicitly accept the license terms.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (review.notes.isNotEmpty()) {
            item(key = "review_notes") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = semantic.amberContainer,
                    border = BorderStroke(1.dp, semantic.amber.copy(alpha = 0.45f)),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        review.notes.forEach { note ->
                            Text(
                                text = "• $note",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }

        item(key = "confirm_install") {
            Button(
                onClick = { actions.onConfirmInstall(review.model.modelKey) },
                enabled = review.canStartInstall,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (review.canStartInstall) "Start Explicit Install" else "Complete gates above to install",
                )
            }
        }
    }
}

/**
 * AMO Screen 5: Installation Progress.
 * Features the 12-step visual pipeline tracker, pause/resume/cancel/retry controls,
 * and SHA-256 verification badge distinguishing Publisher SHA-256 vs Local Computed SHA-256.
 */
@Composable
fun InstallProgressScreen(
    progress: InstallProgressUi?,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    if (progress == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(16.dp),
        ) {
            EmptyStateCard(
                icon = Icons.Rounded.HourglassEmpty,
                title = "No active installation job",
                message = "Start an explicit model install or SAF .gguf import to track all 12 verification steps live.",
                primaryActionLabel = "Open Library",
                onPrimaryAction = { actions.onNavigate(ModelHubRoute.LIBRARY) },
                secondaryActionLabel = "Discover",
                onSecondaryAction = { actions.onNavigate(ModelHubRoute.DISCOVER) },
            )
        }
        return
    }

    val (stateColor, stateBg) = when (progress.jobState) {
        InstallJobState.SUCCEEDED -> semantic.emerald to semantic.emeraldContainer
        InstallJobState.PAUSED -> semantic.amber to semantic.amberContainer
        InstallJobState.FAILED, InstallJobState.CANCELLED, InstallJobState.ROLLED_BACK ->
            semantic.coral to semantic.coralContainer
        else -> semantic.sky to semantic.skyContainer
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header + overall bar + controls
        item(key = "progress_header") {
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = progress.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "job ${progress.jobId} • rev ${progress.pinnedRevision.take(12)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        StatusPill(
                            text = progress.jobState.name,
                            contentColor = stateColor,
                            containerColor = stateBg,
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { progress.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp),
                        color = stateColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${formatBytes(progress.bytesDownloaded)} / ${formatBytes(progress.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = buildString {
                                if (progress.speedBytesPerSec > 0L) {
                                    append("${formatBytes(progress.speedBytesPerSec)}/s")
                                }
                                if (progress.etaSeconds != null) {
                                    if (isNotEmpty()) append(" • ")
                                    append("ETA ${formatDurationSeconds(progress.etaSeconds)}")
                                }
                                if (isEmpty()) {
                                    append("${(progress.progressFraction * 100).toInt()}%")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = semantic.sky,
                        )
                    }

                    if (!progress.errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "${progress.errorCode ?: "ERROR"}: ${progress.errorMessage}",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.coral,
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (progress.jobState) {
                            InstallJobState.DOWNLOADING, InstallJobState.PREFLIGHT -> {
                                OutlinedButton(
                                    onClick = { actions.onPauseInstall(progress.jobId) },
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
                                    onClick = { actions.onCancelInstall(progress.jobId) },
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

                            InstallJobState.PAUSED -> {
                                Button(
                                    onClick = { actions.onResumeInstall(progress.jobId) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Resume")
                                }
                                OutlinedButton(
                                    onClick = { actions.onCancelInstall(progress.jobId) },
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

                            InstallJobState.FAILED, InstallJobState.CANCELLED, InstallJobState.ROLLED_BACK -> {
                                Button(
                                    onClick = { actions.onRetryInstall(progress.jobId) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Retry (attempt ${progress.retryCount + 1})")
                                }
                            }

                            InstallJobState.SUCCEEDED -> {
                                Button(
                                    onClick = { actions.onNavigate(ModelHubRoute.LIBRARY) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Open Installed Library")
                                }
                            }

                            else -> {
                                OutlinedButton(
                                    onClick = { actions.onCancelInstall(progress.jobId) },
                                    modifier = Modifier
                                        .fillMaxWidth()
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
        }

        // Integrity verification badge (explicitly distinguishing Publisher SHA-256 vs Local SHA-256)
        item(key = "integrity_verification") {
            val v = progress.verification
            val (vLabel, vColor, vBg) = when (v.method) {
                VerificationMethod.PUBLISHER_SHA256 ->
                    Triple("PUBLISHER SHA-256 VERIFIED", semantic.emerald, semantic.emeraldContainer)
                VerificationMethod.LOCAL_COMPUTED_SHA256 ->
                    Triple("LOCAL SHA-256 COMPUTED", semantic.sky, semantic.skyContainer)
                VerificationMethod.MISMATCH ->
                    Triple("SHA-256 MISMATCH — QUARANTINED", semantic.coral, semantic.coralContainer)
                VerificationMethod.UNVERIFIED ->
                    Triple("UNVERIFIED", semantic.amber, semantic.amberContainer)
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, vColor.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = vColor, modifier = Modifier.size(20.dp))
                        StatusPill(text = vLabel, contentColor = vColor, containerColor = vBg)
                    }
                    MetaRow(
                        label = "Publisher SHA-256",
                        value = v.publisherSha256?.take(20)?.let { "$it…" } ?: "Not provided by source",
                        mono = true,
                    )
                    MetaRow(
                        label = "Local SHA-256",
                        value = v.localComputedSha256?.take(20)?.let { "$it…" } ?: "Pending hash pass",
                        mono = true,
                    )
                }
            }
        }

        // 12-Step Visual Progress Tracker
        item(key = "steps_title") {
            Text(
                text = "12-Step Installation Pipeline",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
            )
        }

        items(progress.steps, key = { it.stepNumber }) { step ->
            val (stepColor, stepIcon) = when (step.status) {
                InstallStepStatus.SUCCEEDED -> semantic.emerald to Icons.Rounded.CheckCircle
                InstallStepStatus.ACTIVE -> semantic.sky to Icons.Rounded.PlayArrow
                InstallStepStatus.FAILED -> semantic.coral to Icons.Rounded.ErrorOutline
                InstallStepStatus.SKIPPED -> semantic.amber to Icons.Rounded.Warning
                InstallStepStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant to Icons.Rounded.RadioButtonUnchecked
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                color = if (step.status == InstallStepStatus.ACTIVE) {
                    semantic.skyContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                border = BorderStroke(
                    1.dp,
                    if (step.status == InstallStepStatus.ACTIVE) semantic.sky.copy(alpha = 0.5f) else semantic.subtleBorder,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = stepIcon,
                        contentDescription = step.status.name,
                        tint = stepColor,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${step.stepNumber}. ${step.title}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = step.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = step.status.name,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = stepColor,
                    )
                }
            }
        }
    }
}
