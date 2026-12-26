package com.soham.skydive.modelhub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.soham.skydive.ui.theme.SkydiveThemeTokens

/**
 * Top-level Autonomous Model Orchestration (AMO) Hub hosting all 9 required screens/states:
 * 1. Discover / Search
 * 2. Model Details
 * 3. Compatibility Assessment
 * 4. Install Review
 * 5. Installation Progress (12-step tracker + Publisher vs Local SHA-256)
 * 6. Installed Model Library
 * 7. Runtime Controls
 * 8. Scheduler View
 * 9. Diagnostics
 */
@Composable
fun ModelHubScreen(
    state: ModelHubUiState,
    actions: ModelHubActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    val primaryTabs = listOf(
        ModelHubRoute.DISCOVER,
        ModelHubRoute.LIBRARY,
        ModelHubRoute.INSTALL_PROGRESS,
        ModelHubRoute.SCHEDULER,
        ModelHubRoute.DIAGNOSTICS,
    )
    val isSubRoute = state.currentRoute !in primaryTabs

    Column(modifier = modifier.fillMaxSize()) {
        // Sub-navigation strip covering all primary AMO hubs + back affordance for drill-down screens
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, semantic.subtleBorder),
        ) {
            if (isSubRoute) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = actions::onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = state.currentRoute.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    primaryTabs.forEach { route ->
                        FilterChip(
                            selected = state.currentRoute == route,
                            onClick = { actions.onNavigate(route) },
                            label = { Text(route.label) },
                        )
                    }
                }
            }
        }

        if (!state.noticeBanner.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = MaterialTheme.shapes.small,
                color = semantic.skyContainer,
                border = BorderStroke(1.dp, semantic.sky.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = state.noticeBanner,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            when (state.currentRoute) {
                ModelHubRoute.DISCOVER -> DiscoverScreen(
                    state = state,
                    actions = actions,
                )

                ModelHubRoute.MODEL_DETAILS -> ModelDetailsScreen(
                    model = state.selectedModel,
                    actions = actions,
                )

                ModelHubRoute.COMPATIBILITY -> CompatibilityAssessmentScreen(
                    assessment = state.compatibilityAssessment,
                    actions = actions,
                )

                ModelHubRoute.INSTALL_REVIEW -> InstallReviewScreen(
                    review = state.installReview,
                    isOfflineFlavor = state.isOfflineFlavor,
                    actions = actions,
                )

                ModelHubRoute.INSTALL_PROGRESS -> InstallProgressScreen(
                    progress = state.installProgress,
                    actions = actions,
                )

                ModelHubRoute.LIBRARY -> InstalledLibraryScreen(
                    models = state.installedModels,
                    actions = actions,
                )

                ModelHubRoute.RUNTIME_CONTROLS -> RuntimeControlsScreen(
                    profile = state.runtimeProfile,
                    actions = actions,
                )

                ModelHubRoute.SCHEDULER -> SchedulerScreen(
                    scheduler = state.scheduler,
                    actions = actions,
                )

                ModelHubRoute.DIAGNOSTICS -> DiagnosticsScreen(
                    diagnostics = state.diagnostics,
                    actions = actions,
                )
            }
        }
    }
}
