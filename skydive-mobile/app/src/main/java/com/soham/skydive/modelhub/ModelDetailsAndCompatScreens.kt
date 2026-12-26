package com.soham.skydive.modelhub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import com.soham.skydive.ui.components.EmptyStateCard
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.components.formatBytes
import com.soham.skydive.ui.theme.SkydiveThemeTokens

/**
 * AMO Screen 2: Model Details.
 * Displays publisher, exact pinned revision, sanitized plain-text model card, capabilities,
 * format, size, license, storage requirement, estimated RAM, and provenance/confidence badge.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelDetailsScreen(
    model: CatalogModelUi?,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    if (model == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(16.dp),
        ) {
            EmptyStateCard(
                icon = Icons.Rounded.Info,
                title = "No model selected",
                message = "Choose a model from Discover or import a local .gguf file to inspect its metadata and provenance.",
                primaryActionLabel = "Go to Discover",
                onPrimaryAction = { actions.onNavigate(ModelHubRoute.DISCOVER) },
            )
        }
        return
    }

    val (compatColor, compatBg) = when (model.compatibilityVerdict) {
        CompatibilityVerdict.COMPATIBLE -> semantic.emerald to semantic.emeraldContainer
        CompatibilityVerdict.CONDITIONAL -> semantic.amber to semantic.amberContainer
        CompatibilityVerdict.INCOMPATIBLE -> semantic.coral to semantic.coralContainer
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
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
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = model.displayName,
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Publisher: ${model.publisher}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        StatusPill(
                            text = model.compatibilityVerdict.label,
                            contentColor = compatColor,
                            containerColor = compatBg,
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusPill(
                            text = model.confidenceLabel.uppercase(),
                            contentColor = if (model.confidenceLabel.equals("Measured", ignoreCase = true)) {
                                semantic.emerald
                            } else {
                                semantic.amber
                            },
                            containerColor = if (model.confidenceLabel.equals("Measured", ignoreCase = true)) {
                                semantic.emeraldContainer
                            } else {
                                semantic.amberContainer
                            },
                        )
                        StatusPill(
                            text = model.adapterType.name,
                            contentColor = semantic.sky,
                            containerColor = semantic.skyContainer,
                        )
                        StatusPill(
                            text = model.format,
                            contentColor = semantic.indigo,
                            containerColor = semantic.indigoContainer,
                        )
                    }
                }
            }
        }

        item(key = "model_card_plain_text") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, semantic.subtleBorder),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Model Card (sanitized plain text)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = model.summaryPlainText.ifBlank { "No model card description provided." },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item(key = "specs") {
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
                        text = "Technical Specification & Provenance",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    MetaRow("Pinned revision", model.pinnedRevision, mono = true)
                    MetaRow("Architecture", model.architecture)
                    MetaRow("Parameters", model.parameterCount ?: "Unknown")
                    MetaRow("Format / Quant", "${model.format} • ${model.quantization ?: "Unspecified"}")
                    MetaRow("Download / File size", formatBytes(model.totalSizeBytes), mono = true)
                    MetaRow("Storage required", formatBytes(model.requiredStorageBytes), mono = true)
                    MetaRow("Estimated RAM", formatBytes(model.estimatedRamBytes), mono = true)
                    MetaRow("License", model.licenseId ?: "Unspecified — inspect manually")
                    MetaRow("Provenance", model.provenanceNote)
                }
            }
        }

        if (model.capabilities.isNotEmpty()) {
            item(key = "capabilities") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Declared Capabilities",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            model.capabilities.forEach { cap ->
                                StatusPill(
                                    text = cap,
                                    contentColor = semantic.sky,
                                    containerColor = semantic.skyContainer,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (model.isLoadingDetails || model.availableFiles.isNotEmpty()) {
            item(key = "file_picker") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (model.isLoadingDetails) {
                                "Loading exact GGUF file sizes & SHA-256…"
                            } else {
                                "Select GGUF Variant (${model.availableFiles.size} available)"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Storage owner: ${model.storageOwnerLabel}. Selecting one quantization avoids downloading the entire repository.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (model.availableFiles.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                model.availableFiles.take(12).forEach { file ->
                                    val selected = model.selectedFilePath == file.relativePath
                                    androidx.compose.material3.FilterChip(
                                        selected = selected,
                                        onClick = { actions.onSelectModelFile(model.modelKey, file.relativePath) },
                                        label = {
                                            val sizeLabel = if (file.sizeBytes > 0L) formatBytes(file.sizeBytes) else "size TBD"
                                            val quant = file.quantization ?: file.displayName.take(18)
                                            Text("$quant • $sizeLabel${if (file.hasPublisherSha256) " ✓" else ""}")
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "actions") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { actions.onOpenCompatibility(model.modelKey) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Compatibility", maxLines = 1)
                    }
                    Button(
                        onClick = { actions.onOneClickInstall(model.modelKey) },
                        enabled = !model.isInstalled && model.canOneClickInstall,
                        modifier = Modifier
                            .weight(1.3f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(
                            text = when {
                                model.isInstalled -> "Installed"
                                model.canOneClickInstall -> "Download & Install"
                                else -> model.universalStatus.label
                            },
                            maxLines = 1,
                        )
                    }
                }
                if (model.adapterType == com.soham.skydive.storage.AdapterType.HUGGING_FACE) {
                    OutlinedButton(
                        onClick = { actions.onOpenInPocketPal(model.modelKey) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Open in PocketPal AI Hub (Primary Engine)", maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * AMO Screen 3: Compatibility Assessment.
 * Explicitly displays COMPATIBLE / CONDITIONAL / INCOMPATIBLE with reasons and formula breakdown.
 */
@Composable
fun CompatibilityAssessmentScreen(
    assessment: CompatibilityAssessmentUi?,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    if (assessment == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(16.dp),
        ) {
            EmptyStateCard(
                icon = Icons.Rounded.Assessment,
                title = "No compatibility report yet",
                message = "Select a model from Discover or Details to compute device RAM, storage, ABI, and runtime compatibility.",
                primaryActionLabel = "Browse Models",
                onPrimaryAction = { actions.onNavigate(ModelHubRoute.DISCOVER) },
            )
        }
        return
    }

    val (verdictColor, verdictBg, verdictIcon) = when (assessment.verdict) {
        CompatibilityVerdict.COMPATIBLE -> Triple(semantic.emerald, semantic.emeraldContainer, Icons.Rounded.CheckCircle)
        CompatibilityVerdict.CONDITIONAL -> Triple(semantic.amber, semantic.amberContainer, Icons.Rounded.Warning)
        CompatibilityVerdict.INCOMPATIBLE -> Triple(semantic.coral, semantic.coralContainer, Icons.Rounded.ErrorOutline)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "verdict_banner") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = verdictBg,
                border = BorderStroke(1.dp, verdictColor.copy(alpha = 0.55f)),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = verdictIcon,
                        contentDescription = null,
                        tint = verdictColor,
                        modifier = Modifier.size(32.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = assessment.verdict.label,
                            style = MaterialTheme.typography.titleLarge,
                            color = verdictColor,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = assessment.modelName,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        StatusPill(
                            text = if (assessment.isMeasured) "MEASURED ON DEVICE" else "ESTIMATED FORMULA",
                            contentColor = if (assessment.isMeasured) semantic.emerald else semantic.amber,
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                        )
                    }
                }
            }
        }

        item(key = "memory_formula") {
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
                        text = "RAM & Storage Budget Breakdown",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Total Est. RAM = weights + KV cache + runtime overhead",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = semantic.sky,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    MetaRow("Model weights", formatBytes(assessment.estimatedWeightsBytes), mono = true)
                    MetaRow("KV cache estimate", formatBytes(assessment.estimatedKvCacheBytes), mono = true)
                    MetaRow("Runtime overhead", formatBytes(assessment.estimatedRuntimeOverheadBytes), mono = true)
                    HorizontalDivider(color = semantic.subtleBorder)
                    MetaRow("Total estimated RAM", formatBytes(assessment.estimatedTotalRamBytes), mono = true)
                    MetaRow("Available device RAM", formatBytes(assessment.availableRamBytes), mono = true)
                    MetaRow("Required free storage", formatBytes(assessment.requiredStorageBytes), mono = true)
                    MetaRow("Available storage", formatBytes(assessment.availableStorageBytes), mono = true)
                }
            }
        }

        if (assessment.reasons.isNotEmpty()) {
            item(key = "reasons") {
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
                            text = "Explicit Reasons",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        assessment.reasons.forEach { reason ->
                            Text(
                                text = "• $reason",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        items(assessment.breakdown, key = { it.label }) { row ->
            val (rc, rbg) = when (row.verdict) {
                CompatibilityVerdict.COMPATIBLE -> semantic.emerald to semantic.emeraldContainer
                CompatibilityVerdict.CONDITIONAL -> semantic.amber to semantic.amberContainer
                CompatibilityVerdict.INCOMPATIBLE -> semantic.coral to semantic.coralContainer
            }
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
                            text = row.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = row.formulaNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = row.value,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        StatusPill(text = row.verdict.label, contentColor = rc, containerColor = rbg)
                    }
                }
            }
        }

        if (assessment.recommendations.isNotEmpty()) {
            item(key = "recommendations") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = semantic.skyContainer,
                    border = BorderStroke(1.dp, semantic.sky.copy(alpha = 0.4f)),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Recommendations",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        assessment.recommendations.forEach { rec ->
                            Text(
                                text = "• $rec",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        item(key = "cta") {
            Button(
                onClick = { actions.onOpenInstallReview(assessment.modelKey) },
                enabled = assessment.verdict != CompatibilityVerdict.INCOMPATIBLE,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(
                    if (assessment.verdict == CompatibilityVerdict.INCOMPATIBLE) {
                        "Blocked — incompatible with device"
                    } else {
                        "Proceed to Install Review"
                    },
                )
            }
        }
    }
}

@Composable
internal fun MetaRow(
    label: String,
    value: String,
    mono: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.SansSerif,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
