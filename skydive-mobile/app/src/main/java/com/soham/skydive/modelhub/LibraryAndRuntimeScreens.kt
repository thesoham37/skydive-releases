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
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.soham.skydive.storage.ModelState
import com.soham.skydive.storage.VerificationMethod
import com.soham.skydive.ui.components.ConfirmDestructiveDialog
import com.soham.skydive.ui.components.EmptyStateCard
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.components.formatBytes
import com.soham.skydive.ui.theme.SkydiveThemeTokens
import kotlin.math.roundToInt

/**
 * AMO Screen 6: Installed Model Library.
 * Displays all lifecycle states (`ready`, `unloaded`, `loading`, `loaded`, `active`,
 * `updating`, `failed`, `quarantined`) with Load/Unload/Activate/Configure/Delete-with-confirmation.
 */
@Composable
fun InstalledLibraryScreen(
    models: List<InstalledModelUi>,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    var pendingDelete by remember { mutableStateOf<InstalledModelUi?>(null) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (models.isEmpty()) {
            item(key = "empty_library") {
                EmptyStateCard(
                    icon = Icons.Rounded.Inventory2,
                    title = "Your local library is empty",
                    message = "Import a verified .gguf file via Storage Access Framework or install a model from Discover.",
                    primaryActionLabel = "Import GGUF",
                    onPrimaryAction = actions::onImportGgufSaf,
                    secondaryActionLabel = "Discover",
                    onSecondaryAction = { actions.onNavigate(ModelHubRoute.DISCOVER) },
                )
            }
        } else {
            items(models, key = { it.modelKey }) { model ->
                InstalledModelCard(
                    model = model,
                    onLoad = { actions.onLoadModel(model.modelKey) },
                    onUnload = { actions.onUnloadModel(model.modelKey) },
                    onActivate = { actions.onActivateModel(model.modelKey) },
                    onConfigure = { actions.onConfigureModel(model.modelKey) },
                    onDelete = { pendingDelete = model },
                )
            }
        }
    }

    pendingDelete?.let { model ->
        ConfirmDestructiveDialog(
            title = "Delete \"${model.displayName}\"?",
            message = "Removes ${formatBytes(model.sizeBytes)} of model files and its runtime profile from private storage. Conversations stay intact.",
            confirmLabel = "Delete Model",
            onConfirm = {
                actions.onDeleteInstalledModel(model.modelKey)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledModelCard(
    model: InstalledModelUi,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onActivate: () -> Unit,
    onConfigure: () -> Unit,
    onDelete: () -> Unit,
) {
    val semantic = SkydiveThemeTokens.colors
    val (stateColor, stateBg) = when (model.state) {
        ModelState.READY -> semantic.emerald to semantic.emeraldContainer
        ModelState.ACTIVE -> semantic.sky to semantic.skyContainer
        ModelState.LOADED -> semantic.emerald to semantic.emeraldContainer
        ModelState.LOADING, ModelState.UPDATING -> semantic.indigo to semantic.indigoContainer
        ModelState.UNLOADED -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerHigh
        ModelState.FAILED, ModelState.QUARANTINED -> semantic.coral to semantic.coralContainer
        ModelState.NOT_INSTALLED -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerHigh
    }

    val verifyLabel = when (model.verificationMethod) {
        VerificationMethod.PUBLISHER_SHA256 -> "Publisher SHA-256"
        VerificationMethod.LOCAL_COMPUTED_SHA256 -> "Local SHA-256"
        VerificationMethod.MISMATCH -> "Hash mismatch"
        VerificationMethod.UNVERIFIED -> "Unverified"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (model.isActive || model.state == ModelState.ACTIVE) semantic.sky else semantic.subtleBorder,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${model.publisher} • ${model.architecture} • ${model.format}${model.quantization?.let { " $it" } ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = model.state.name.lowercase().replace('_', ' '),
                    contentColor = stateColor,
                    containerColor = stateBg,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill(
                    text = formatBytes(model.sizeBytes),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
                StatusPill(
                    text = verifyLabel,
                    contentColor = when (model.verificationMethod) {
                        VerificationMethod.PUBLISHER_SHA256 -> semantic.emerald
                        VerificationMethod.LOCAL_COMPUTED_SHA256 -> semantic.sky
                        VerificationMethod.MISMATCH -> semantic.coral
                        VerificationMethod.UNVERIFIED -> semantic.amber
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
                StatusPill(
                    text = if (model.isMeasured) "Measured" else "Estimated",
                    contentColor = if (model.isMeasured) semantic.emerald else semantic.amber,
                    containerColor = if (model.isMeasured) semantic.emeraldContainer else semantic.amberContainer,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "rev ${model.pinnedRevision.take(12)}" + (model.sha256Preview?.let { " • sha256 $it" } ?: ""),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val canLoad = model.state == ModelState.READY || model.state == ModelState.UNLOADED || model.state == ModelState.FAILED
                val isLoaded = model.state == ModelState.LOADED || model.state == ModelState.ACTIVE
                val isQuarantined = model.state == ModelState.QUARANTINED

                if (canLoad) {
                    Button(
                        onClick = onLoad,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Load")
                    }
                }
                if (isLoaded) {
                    if (!model.isActive && model.state != ModelState.ACTIVE) {
                        Button(
                            onClick = onActivate,
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = semantic.emerald,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("Activate")
                        }
                    }
                    OutlinedButton(
                        onClick = onUnload,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Unload")
                    }
                }
                if (!isQuarantined) {
                    OutlinedButton(
                        onClick = onConfigure,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Configure")
                    }
                }
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = semantic.coral, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Delete", color = semantic.coral)
                }
            }
        }
    }
}

/**
 * AMO Screen 7: Runtime Controls.
 * Exposes context/output limits, thread count, memory cap, acceleration selector,
 * manual override indicator, and Reset to Recommended button.
 */
@Composable
fun RuntimeControlsScreen(
    profile: RuntimeProfileUi?,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    if (profile == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(16.dp),
        ) {
            EmptyStateCard(
                icon = Icons.Rounded.Tune,
                title = "No runtime profile selected",
                message = "Open the Installed Library and tap Configure on any model to tune context window, threads, memory cap, and acceleration.",
                primaryActionLabel = "Open Library",
                onPrimaryAction = { actions.onNavigate(ModelHubRoute.LIBRARY) },
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "runtime_header") {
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
                                text = profile.modelName,
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = profile.recommendationReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        StatusPill(
                            text = if (profile.isUserOverridden) "MANUAL OVERRIDE" else "RECOMMENDED",
                            contentColor = if (profile.isUserOverridden) semantic.amber else semantic.emerald,
                            containerColor = if (profile.isUserOverridden) semantic.amberContainer else semantic.emeraldContainer,
                        )
                    }
                }
            }
        }

        item(key = "sliders") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, semantic.subtleBorder),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SliderControlBlock(
                        title = "Context limit",
                        valueLabel = "${profile.contextLimitTokens} tokens",
                        helper = "Recommended: ${profile.recommendedContextTokens} tokens",
                        value = profile.contextLimitTokens.toFloat(),
                        valueRange = 512f..profile.maxContextTokens.coerceAtLeast(512).toFloat(),
                        onValueChange = { raw ->
                            val snapped = ((raw / 256f).roundToInt() * 256).coerceIn(512, profile.maxContextTokens.coerceAtLeast(512))
                            actions.onUpdateRuntimeProfile(
                                profile.copy(contextLimitTokens = snapped, isUserOverridden = true),
                            )
                        },
                    )
                    SliderControlBlock(
                        title = "Max output tokens",
                        valueLabel = "${profile.outputLimitTokens} tokens",
                        helper = "Recommended: ${profile.recommendedOutputTokens} tokens",
                        value = profile.outputLimitTokens.toFloat(),
                        valueRange = 128f..profile.maxOutputTokens.coerceAtLeast(128).toFloat(),
                        onValueChange = { raw ->
                            val snapped = ((raw / 64f).roundToInt() * 64).coerceIn(128, profile.maxOutputTokens.coerceAtLeast(128))
                            actions.onUpdateRuntimeProfile(
                                profile.copy(outputLimitTokens = snapped, isUserOverridden = true),
                            )
                        },
                    )
                    SliderControlBlock(
                        title = "CPU threads",
                        valueLabel = "${profile.threadCount} threads",
                        helper = "Recommended: ${profile.recommendedThreads} threads",
                        value = profile.threadCount.toFloat(),
                        valueRange = 1f..profile.maxThreads.coerceAtLeast(1).toFloat(),
                        onValueChange = { raw ->
                            val snapped = raw.roundToInt().coerceIn(1, profile.maxThreads.coerceAtLeast(1))
                            actions.onUpdateRuntimeProfile(
                                profile.copy(threadCount = snapped, isUserOverridden = true),
                            )
                        },
                    )
                    val minCapMb = (profile.minMemoryBudgetBytes / (1024L * 1024L)).coerceAtLeast(256L).toFloat()
                    val maxCapMb = (profile.maxMemoryBudgetBytes / (1024L * 1024L)).coerceAtLeast(minCapMb.toLong() + 256L).toFloat()
                    val currentCapMb = (profile.memoryBudgetBytes / (1024L * 1024L)).toFloat().coerceIn(minCapMb, maxCapMb)
                    SliderControlBlock(
                        title = "Memory cap",
                        valueLabel = formatBytes(profile.memoryBudgetBytes),
                        helper = "Recommended: ${formatBytes(profile.recommendedMemoryBudgetBytes)}",
                        value = currentCapMb,
                        valueRange = minCapMb..maxCapMb,
                        onValueChange = { rawMb ->
                            val snappedBytes = ((rawMb / 128f).roundToInt() * 128L) * 1024L * 1024L
                            actions.onUpdateRuntimeProfile(
                                profile.copy(
                                    memoryBudgetBytes = snappedBytes.coerceIn(
                                        profile.minMemoryBudgetBytes,
                                        profile.maxMemoryBudgetBytes.coerceAtLeast(profile.minMemoryBudgetBytes),
                                    ),
                                    isUserOverridden = true,
                                ),
                            )
                        },
                    )
                }
            }
        }

        item(key = "accel_selector") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, semantic.subtleBorder),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Acceleration backend",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        profile.availableAccelerations.forEach { accel ->
                            FilterChip(
                                selected = profile.accelerationChoice == accel,
                                onClick = {
                                    actions.onUpdateRuntimeProfile(
                                        profile.copy(accelerationChoice = accel, isUserOverridden = true),
                                    )
                                },
                                label = { Text(accel.name) },
                            )
                        }
                    }
                }
            }
        }

        item(key = "reset_btn") {
            OutlinedButton(
                onClick = { actions.onResetRuntimeToRecommended(profile.modelKey) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Reset to Recommended")
            }
        }
    }
}

@Composable
private fun SliderControlBlock(
    title: String,
    valueLabel: String,
    helper: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelLarge,
                fontFamily = FontFamily.Monospace,
                color = SkydiveThemeTokens.colors.sky,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
        )
        Text(
            text = helper,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
