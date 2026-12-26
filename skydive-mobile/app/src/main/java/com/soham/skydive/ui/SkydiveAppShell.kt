package com.soham.skydive.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soham.skydive.modelhub.ModelHubActions
import com.soham.skydive.modelhub.ModelHubScreen
import com.soham.skydive.ui.components.ActiveRunStopBanner
import com.soham.skydive.ui.components.SkydiveBrandLogo
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.theme.SkydiveTheme
import com.soham.skydive.ui.theme.SkydiveThemeTokens

/**
 * Top-level Material 3 shell hosting all 5 SKYDIVE MOBILE tabs, persistent Stop banner,
 * error/snackbar surface, and edge-to-edge safe insets.
 */
@Composable
fun SkydiveAppShell(
    uiState: SkydiveUiState,
    actions: SkydiveUiActions,
    modelHubActions: ModelHubActions,
    modifier: Modifier = Modifier,
    initialDestination: SkydiveDestination = SkydiveDestination.CHAT,
    wrapInTheme: Boolean = true,
    onRequestImportGguf: () -> Unit = { modelHubActions.onImportGgufSaf() },
) {
    val content: @Composable () -> Unit = {
        SkydiveAppShellContent(
            uiState = uiState,
            actions = actions,
            modelHubActions = modelHubActions,
            initialDestination = initialDestination,
            onRequestImportGguf = onRequestImportGguf,
            modifier = modifier,
        )
    }
    if (wrapInTheme) {
        SkydiveTheme(themeMode = uiState.settings.themeMode, content = content)
    } else {
        content()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkydiveAppShellContent(
    uiState: SkydiveUiState,
    actions: SkydiveUiActions,
    modelHubActions: ModelHubActions,
    initialDestination: SkydiveDestination,
    onRequestImportGguf: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    var currentDestination by rememberSaveable { mutableStateOf(initialDestination) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            actions.onDismissSnackbar()
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SkydiveBrandLogo(size = 30.dp, orbState = uiState.orbState)
                        Text(
                            text = "SKYDIVE MOBILE",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    val isOffline = uiState.modelHubState.isOfflineFlavor
                    StatusPill(
                        text = if (isOffline) "OFFLINE" else "FULL",
                        contentColor = if (isOffline) semantic.emerald else semantic.sky,
                        containerColor = if (isOffline) semantic.emeraldContainer else semantic.skyContainer,
                        modifier = Modifier.padding(end = 12.dp),
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    actionColor = semantic.sky,
                )
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
            ) {
                SkydiveDestination.entries.forEach { destination ->
                    val selected = currentDestination == destination
                    val icon = when (destination) {
                        SkydiveDestination.CHAT -> Icons.Rounded.ChatBubbleOutline
                        SkydiveDestination.TASKS -> Icons.Rounded.TaskAlt
                        SkydiveDestination.MODEL_HUB -> Icons.Rounded.Hub
                        SkydiveDestination.MEMORY -> Icons.Rounded.Psychology
                        SkydiveDestination.SETTINGS -> Icons.Rounded.Settings
                    }
                    NavigationBarItem(
                        selected = selected,
                        onClick = { currentDestination = destination },
                        icon = { Icon(icon, contentDescription = destination.label) },
                        label = {
                            Text(
                                text = destination.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = semantic.sky,
                            selectedTextColor = semantic.sky,
                            indicatorColor = semantic.skyContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            ActiveRunStopBanner(
                visible = uiState.hasActiveRun,
                orbState = uiState.orbState,
                sessionState = uiState.activeSessionState,
                statusDetail = uiState.statusDetail,
                onStop = actions::onStopSession,
            )

            if (!uiState.errorMessage.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = semantic.coralContainer,
                    border = BorderStroke(1.dp, semantic.coral.copy(alpha = 0.5f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = semantic.coral,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = uiState.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = actions::onDismissError) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss error")
                        }
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (currentDestination) {
                    SkydiveDestination.CHAT -> ChatScreen(
                        uiState = uiState,
                        actions = actions,
                        onOpenModelHub = { currentDestination = SkydiveDestination.MODEL_HUB },
                        onImportGguf = onRequestImportGguf,
                    )

                    SkydiveDestination.TASKS -> TasksScreen(
                        tasks = uiState.tasks,
                        actions = actions,
                    )

                    SkydiveDestination.MODEL_HUB -> ModelHubScreen(
                        state = uiState.modelHubState,
                        actions = modelHubActions,
                    )

                    SkydiveDestination.MEMORY -> MemoryScreen(
                        query = uiState.memoryQuery,
                        memories = uiState.memoryItems,
                        conversations = uiState.conversations,
                        actions = actions,
                    )

                    SkydiveDestination.SETTINGS -> SettingsScreen(
                        settings = uiState.settings,
                        actions = actions,
                    )
                }
            }
        }
    }
}
