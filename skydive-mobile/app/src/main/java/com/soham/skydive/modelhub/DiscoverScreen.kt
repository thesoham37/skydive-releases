package com.soham.skydive.modelhub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soham.skydive.ui.components.EmptyStateCard
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.components.formatBytes
import com.soham.skydive.ui.theme.SkydiveThemeTokens

/**
 * AMO Screen 1: Discover / Search.
 * Features task/format/size/quant/license/compatibility filters, honest offline flavor notice,
 * and a prominent SAF local `.gguf` import CTA.
 */
@Composable
fun DiscoverScreen(
    state: ModelHubUiState,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    var showAllFilters by remember { mutableStateOf(false) }
    val filter = state.filterState

    // V2: Automatically browse public ungated GGUF models when opening Model Hub in `full` flavor.
    androidx.compose.runtime.LaunchedEffect(state.isOfflineFlavor) {
        if (!state.isOfflineFlavor && state.catalogModels.isEmpty() && !state.isSearching && state.noticeBanner == null) {
            actions.onSearchSubmit("gguf")
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Honest offline flavor banner
        if (state.isOfflineFlavor) {
            item(key = "offline_banner") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = semantic.emeraldContainer,
                    border = BorderStroke(1.dp, semantic.emerald.copy(alpha = 0.45f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CloudOff,
                            contentDescription = null,
                            tint = semantic.emerald,
                            modifier = Modifier.size(22.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Offline distribution — zero network discovery",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Remote Hugging Face search and downloads are excluded from this build. Import verified local .gguf files via Storage Access Framework.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // PocketPal AI — Primary Model Engine Banner
        item(key = "pocketpal_primary_banner") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, semantic.sky.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "PocketPal AI — Primary Model Engine",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Download & load any compatible model in PocketPal (disable Auto Offload/Load & enable Local API server on port 8080). SKYDIVE connects automatically; Native llama.cpp stays ready as backup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Prominent SAF Import GGUF CTA
        item(key = "saf_import_cta") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = semantic.skyContainer,
                border = BorderStroke(1.dp, semantic.sky.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Import local .gguf model",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "SHA-256 hashed locally & verified before promotion to READY.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Button(
                        onClick = actions::onImportGgufSaf,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import")
                    }
                }
            }
        }

        // Search input + filter toggle
        item(key = "search_bar") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = filter.query,
                    onValueChange = { actions.onUpdateFilter(filter.copy(query = it)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search Hugging Face GGUF models…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (filter.query.isNotEmpty()) {
                                IconButton(onClick = { actions.onUpdateFilter(filter.copy(query = "")) }) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                                }
                            }
                            if (!state.isOfflineFlavor) {
                                TextButton(onClick = { actions.onSearchSubmit(filter.query.ifBlank { "gguf" }) }) {
                                    Text("Search")
                                }
                            }
                            IconButton(onClick = { showAllFilters = !showAllFilters }) {
                                Icon(Icons.Rounded.FilterList, contentDescription = "Toggle filters")
                            }
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                )

                // Universal Model Marketplace — 15 Hugging Face categories
                if (!state.isOfflineFlavor) {
                    Text(
                        text = state.runtimeSummaryLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        com.soham.skydive.marketplace.ModelCategory.entries.forEach { category ->
                            FilterChip(
                                selected = state.selectedCategory == category,
                                onClick = { actions.onSelectCategory(category) },
                                label = { Text(category.label) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("SmolLM2", "Qwen2.5", "Gemma", "Llama-3.2", "Phi-3", "TinyLlama").forEach { family ->
                            FilterChip(
                                selected = filter.query.equals(family, ignoreCase = true),
                                onClick = {
                                    actions.onUpdateFilter(filter.copy(query = family))
                                    actions.onSearchSubmit(family)
                                },
                                label = { Text(family) },
                            )
                        }
                    }
                }

                // Compact row for task + compatibility always visible
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompatibilityVerdict.entries.forEach { verdict ->
                        FilterChip(
                            selected = filter.selectedCompatibility == verdict,
                            onClick = {
                                val next = if (filter.selectedCompatibility == verdict) null else verdict
                                actions.onUpdateFilter(filter.copy(selectedCompatibility = next))
                            },
                            label = { Text(verdict.label) },
                        )
                    }
                    state.availableTasks.forEach { task ->
                        FilterChip(
                            selected = filter.selectedTask == task,
                            onClick = {
                                val next = if (filter.selectedTask == task) null else task
                                actions.onUpdateFilter(filter.copy(selectedTask = next))
                            },
                            label = { Text(task) },
                        )
                    }
                }

                if (showAllFilters) {
                    FilterChipRow(
                        label = "Format",
                        options = state.availableFormats,
                        selected = filter.selectedFormat,
                        onSelect = { actions.onUpdateFilter(filter.copy(selectedFormat = it)) },
                    )
                    FilterChipRow(
                        label = "Size",
                        options = state.availableSizeBands,
                        selected = filter.selectedSizeBand,
                        onSelect = { actions.onUpdateFilter(filter.copy(selectedSizeBand = it)) },
                    )
                    FilterChipRow(
                        label = "Quant",
                        options = state.availableQuants,
                        selected = filter.selectedQuant,
                        onSelect = { actions.onUpdateFilter(filter.copy(selectedQuant = it)) },
                    )
                    FilterChipRow(
                        label = "License",
                        options = state.availableLicenses,
                        selected = filter.selectedLicense,
                        onSelect = { actions.onUpdateFilter(filter.copy(selectedLicense = it)) },
                    )
                    if (filter.activeFilterCount > 0) {
                        TextButton(
                            onClick = { actions.onUpdateFilter(DiscoverFilterState(query = filter.query)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Clear all filters (${filter.activeFilterCount})")
                        }
                    }
                }
            }
        }

        // Catalog results
        if (state.catalogModels.isEmpty()) {
            item(key = "empty_catalog") {
                EmptyStateCard(
                    icon = Icons.Rounded.Search,
                    title = if (state.isOfflineFlavor) "No local catalog entries found" else "No models match your filters",
                    message = if (state.isOfflineFlavor) {
                        "Tap Import above to select a .gguf file from device storage, or check your Installed Library."
                    } else {
                        "Try broadening your search query or clearing active compatibility/quant filters."
                    },
                    primaryActionLabel = "Import GGUF",
                    onPrimaryAction = actions::onImportGgufSaf,
                    secondaryActionLabel = "Open Library",
                    onSecondaryAction = { actions.onNavigate(ModelHubRoute.LIBRARY) },
                )
            }
        } else {
            items(state.catalogModels, key = { it.modelKey }) { model ->
                CatalogModelCard(
                    model = model,
                    onOpenDetails = { actions.onSelectCatalogModel(model.modelKey) },
                    onOpenCompatibility = { actions.onOpenCompatibility(model.modelKey) },
                    onOneClickInstall = { actions.onOneClickInstall(model.modelKey) },
                )
            }
        }
    }
}

@Composable
private fun FilterChipRow(
    label: String,
    options: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { option ->
                FilterChip(
                    selected = selected == option,
                    onClick = { onSelect(if (selected == option) null else option) },
                    label = { Text(option) },
                )
            }
        }
    }
}

@Composable
private fun CatalogModelCard(
    model: CatalogModelUi,
    onOpenDetails: () -> Unit,
    onOpenCompatibility: () -> Unit,
    onOneClickInstall: () -> Unit,
) {
    val semantic = SkydiveThemeTokens.colors
    val (compatColor, compatBg) = when (model.universalStatus) {
        com.soham.skydive.marketplace.UniversalCompatibilityStatus.READY_TO_INSTALL ->
            semantic.emerald to semantic.emeraldContainer
        com.soham.skydive.marketplace.UniversalCompatibilityStatus.INSTALLABLE_WITH_RUNTIME,
        com.soham.skydive.marketplace.UniversalCompatibilityStatus.REQUIRES_CONVERSION,
        com.soham.skydive.marketplace.UniversalCompatibilityStatus.GATED_OR_PRIVATE,
        -> semantic.amber to semantic.amberContainer
        else -> semantic.coral to semantic.coralContainer
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, semantic.subtleBorder),
        onClick = onOpenDetails,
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
                        text = "${model.publisher} • ${model.architecture}${model.parameterCount?.let { " • $it" } ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = model.universalStatus.label,
                    contentColor = compatColor,
                    containerColor = compatBg,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = model.universalExplanation.ifBlank { model.summaryPlainText },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill(
                    text = model.format,
                    contentColor = semantic.sky,
                    containerColor = semantic.skyContainer,
                )
                model.quantization?.let { quant ->
                    StatusPill(
                        text = quant,
                        contentColor = semantic.indigo,
                        containerColor = semantic.indigoContainer,
                    )
                }
                if (model.totalSizeBytes > 0L) {
                    StatusPill(
                        text = formatBytes(model.totalSizeBytes),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }
                if (model.estimatedRamBytes > 0L) {
                    StatusPill(
                        text = "RAM ~${formatBytes(model.estimatedRamBytes)}",
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "${model.targetRuntimeLabel} • ${model.licenseId ?: "License unspecified"} • ${model.confidenceLabel}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenCompatibility,
                    modifier = Modifier
                        .weight(0.9f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Check Fit", maxLines = 1)
                }
                Button(
                    onClick = onOneClickInstall,
                    enabled = !model.isInstalled && model.canOneClickInstall,
                    modifier = Modifier
                        .weight(1.3f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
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
        }
    }
}
