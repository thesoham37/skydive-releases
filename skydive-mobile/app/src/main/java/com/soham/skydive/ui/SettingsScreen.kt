package com.soham.skydive.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.ScreenshotMonitor
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import com.soham.skydive.overlay.OverlayPermissionHelper
import com.soham.skydive.storage.InstallMode
import com.soham.skydive.storage.ThemeMode
import com.soham.skydive.ui.components.ConfirmDestructiveDialog
import com.soham.skydive.ui.components.SkydiveBrandLogo
import com.soham.skydive.ui.components.SkydiveOrbEmblem
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.components.formatBytes
import com.soham.skydive.ui.theme.SkydiveThemeTokens

@Composable
fun SettingsScreen(
    settings: SettingsUiState,
    actions: SkydiveUiActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    var showOverlayRationale by remember { mutableStateOf(false) }
    var showClearCacheConfirm by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    val device = settings.deviceSummary
    val isOffline = !device.isNetworkAllowed

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Brand identity header
        item(key = "brand_header") {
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
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SkydiveBrandLogo(size = 48.dp, orbState = settings.orbState)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SKYDIVE MOBILE",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Local-first AI assistant • ${if (isOffline) "Offline" else "Full"} build",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 1. Floating Assistant Orb
        item(key = "orb_section") {
            SettingsCard(title = "Floating Assistant Orb") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SkydiveOrbEmblem(orbState = settings.orbState, size = 34.dp)
                        Column {
                            Text(
                                text = "Show floating orb",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "State: ${settings.orbState.name} • Draggable, zero idle animation cost",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Switch(
                        checked = settings.orbEnabled,
                        onCheckedChange = { enable ->
                            if (enable && !device.overlayPermissionGranted) {
                                showOverlayRationale = true
                            } else {
                                actions.onSetOrbEnabled(enable)
                            }
                        },
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        text = if (device.overlayPermissionGranted) "OVERLAY GRANTED" else "PERMISSION REQUIRED",
                        contentColor = if (device.overlayPermissionGranted) semantic.emerald else semantic.amber,
                        containerColor = if (device.overlayPermissionGranted) semantic.emeraldContainer else semantic.amberContainer,
                    )
                    TextButton(
                        onClick = { showOverlayRationale = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (device.overlayPermissionGranted) "How it works" else "Grant permission")
                    }
                }
            }
        }

        // 2. Installation & Network Policy
        item(key = "install_policy") {
            SettingsCard(title = "Model & Installation Policy") {
                Text(
                    text = "Control mode",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.installMode == InstallMode.AUTOMATIC_CONTROL,
                        onClick = { actions.onSetInstallMode(InstallMode.AUTOMATIC_CONTROL) },
                        label = { Text("Auto-control") },
                    )
                    FilterChip(
                        selected = settings.installMode == InstallMode.MANUAL,
                        onClick = { actions.onSetInstallMode(InstallMode.MANUAL) },
                        label = { Text("Manual") },
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = semantic.subtleBorder)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Wi-Fi only downloads",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (isOffline) {
                                "Offline flavor has zero INTERNET permission."
                            } else {
                                "Require explicit override before using mobile data."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.wifiOnlyDefault,
                        onCheckedChange = actions::onSetWifiOnlyDefault,
                        enabled = !isOffline,
                    )
                }
            }
        }

        // 3. Appearance
        item(key = "appearance") {
            SettingsCard(title = "Appearance") {
                Text(
                    text = "Theme mode",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { actions.onSetThemeMode(mode) },
                            label = {
                                Text(mode.name.lowercase().replaceFirstChar { it.uppercase() })
                            },
                        )
                    }
                }
            }
        }

        // 4. Device Profile
        item(key = "device_profile") {
            SettingsCard(title = "Device Profile") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.Devices, contentDescription = null, tint = semantic.sky, modifier = Modifier.size(20.dp))
                        Text(
                            text = "${device.manufacturer} ${device.modelName}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    StatusPill(
                        text = if (isOffline) "OFFLINE FLAVOR" else "FULL FLAVOR",
                        contentColor = if (isOffline) semantic.emerald else semantic.sky,
                        containerColor = if (isOffline) semantic.emeraldContainer else semantic.skyContainer,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                DeviceSpecRow("Total RAM", formatBytes(device.totalRamBytes))
                DeviceSpecRow("Available RAM", formatBytes(device.availableRamBytes))
                DeviceSpecRow("RAM class", device.ramClassLabel)
                DeviceSpecRow("ABIs", device.supportedAbis.joinToString(", ").ifBlank { "unknown" })
                DeviceSpecRow("Thermal status", device.thermalStatusLabel)
                DeviceSpecRow("Free storage", formatBytes(device.availableStorageBytes))
                if (device.androidVersionLabel.isNotBlank()) {
                    DeviceSpecRow("Android", device.androidVersionLabel)
                }
                DeviceSpecRow("Network allowed", if (device.isNetworkAllowed) "Yes (explicit user-initiated)" else "No (zero INTERNET permission)")
            }
        }

        // 5. Privacy & Security Disclosures
        item(key = "privacy") {
            SettingsCard(title = "Privacy & Security Disclosures") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Security, contentDescription = null, tint = semantic.emerald, modifier = Modifier.size(20.dp))
                    Text(
                        text = "Local-first architecture guarantees",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                val bullets = listOf(
                    "No AccessibilityService or hidden background screen reading.",
                    "No RECORD_AUDIO or CAMERA permissions in Local Core.",
                    "No cloud fallback — chat fails honestly if no local model is loaded.",
                    "Diagnostic exports redact local paths, tokens, filenames, prompts, and memory.",
                    "Sensitive actions require explicit human approval or manual handoff.",
                )
                bullets.forEach { bullet ->
                    Text(
                        text = "• $bullet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (settings.privacyDisclosuresAccepted) {
                    StatusPill(
                        text = "DISCLOSURES ACKNOWLEDGED",
                        contentColor = semantic.emerald,
                        containerColor = semantic.emeraldContainer,
                    )
                } else {
                    Button(
                        onClick = actions::onAcceptPrivacyDisclosures,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Acknowledge disclosures")
                    }
                }
            }
        }

        // 6. V2 Capabilities (On-device voice active; Screen Understanding planned)
        item(key = "future_capabilities") {
            var hfTokenDraft by remember { mutableStateOf("") }
            SettingsCard(title = "Voice, Autonomy & Repository Access") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "On-device Voice Input",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = when {
                                !settings.onDeviceVoiceAvailable ->
                                    "Requires Android 12+ on-device speech pack (never uploads audio silently)."
                                !settings.micPermissionGranted ->
                                    "Available — grant mic permission for orb double-tap & voice commands."
                                else ->
                                    "Ready — uses Android on-device SpeechRecognizer."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!settings.micPermissionGranted && settings.onDeviceVoiceAvailable) {
                        androidx.compose.material3.TextButton(onClick = actions::onRequestMicPermission) {
                            Text("Grant")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = semantic.subtleBorder)
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Autonomous Execution Mode",
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    com.soham.skydive.autonomy.AutonomousExecutionMode.entries.forEach { mode ->
                        androidx.compose.material3.FilterChip(
                            selected = settings.autonomousMode == mode,
                            onClick = { actions.onSetAutonomousMode(mode) },
                            label = {
                                Text(
                                    text = if (mode == com.soham.skydive.autonomy.AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK) {
                                        "Hybrid Auto"
                                    } else {
                                        "Confirm All"
                                    },
                                )
                            },
                        )
                    }
                }
                if (settings.deviceSummary.isNetworkAllowed) {
                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = semantic.subtleBorder)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Hugging Face Token (optional)",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = if (settings.hasHuggingFaceToken) {
                            "Encrypted token saved via Android Keystore. Public models work without a token."
                        } else {
                            "Not set. Public ungated models work with zero authentication; add a token only for gated/private repos."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        androidx.compose.material3.OutlinedTextField(
                            value = hfTokenDraft,
                            onValueChange = { hfTokenDraft = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text("hf_…") },
                        )
                        Button(
                            onClick = {
                                if (hfTokenDraft.isNotBlank()) {
                                    actions.onSaveHuggingFaceToken(hfTokenDraft)
                                    hfTokenDraft = ""
                                }
                            },
                            enabled = hfTokenDraft.isNotBlank(),
                        ) {
                            Text("Save")
                        }
                    }
                    if (settings.hasHuggingFaceToken) {
                        androidx.compose.material3.TextButton(onClick = actions::onClearHuggingFaceToken) {
                            Text("Clear saved token")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = semantic.subtleBorder)
                Spacer(modifier = Modifier.height(10.dp))

                // PocketPal AI — PRIMARY Model & Inference Engine
                val pp = settings.pocketPal
                var hostDraft by remember(pp.host) { mutableStateOf(pp.host) }
                var portDraft by remember(pp.port) { mutableStateOf(pp.port.toString()) }
                var apiKeyDraft by remember { mutableStateOf("") }
                Text(
                    text = "PocketPal AI — Primary Engine",
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(modifier = Modifier.height(4.dp))
                StatusPill(
                    text = pp.status.label + (pp.lastLatencyMs?.let { " • ${it}ms" } ?: ""),
                    contentColor = when (pp.status) {
                        com.soham.skydive.pocketpal.PocketPalConnectionStatus.CONNECTED_READY -> semantic.emerald
                        com.soham.skydive.pocketpal.PocketPalConnectionStatus.CONNECTED_NO_MODEL,
                        com.soham.skydive.pocketpal.PocketPalConnectionStatus.AUTH_REQUIRED,
                        -> semantic.amber
                        else -> semantic.coral
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                )
                Text(
                    text = buildString {
                        append(pp.statusDetail)
                        if (pp.loadedModelId != null) append(" • Model: ${pp.loadedModelId}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                pp.troubleshootingHint?.let { hint ->
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.amber,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = actions::onRefreshPocketPal,
                        modifier = Modifier.weight(1f),
                    ) { Text("Reconnect") }
                    OutlinedButton(
                        onClick = actions::onOpenPocketPalApp,
                        modifier = Modifier.weight(1f),
                    ) { Text("Open PocketPal") }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.OutlinedTextField(
                        value = hostDraft,
                        onValueChange = { hostDraft = it },
                        label = { Text("Host") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f),
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = portDraft,
                        onValueChange = { portDraft = it.filter(Char::isDigit).take(5) },
                        label = { Text("Port") },
                        singleLine = true,
                        modifier = Modifier.weight(0.8f),
                    )
                    androidx.compose.material3.TextButton(
                        onClick = {
                            val parsedPort = portDraft.toIntOrNull() ?: 8080
                            actions.onUpdatePocketPalEndpoint(hostDraft.trim(), parsedPort)
                        },
                    ) { Text("Save") }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = { apiKeyDraft = it },
                        placeholder = { Text(if (pp.hasApiKey) "API key saved (encrypted)" else "Optional Bearer API key") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.TextButton(
                        onClick = {
                            if (apiKeyDraft.isNotBlank()) {
                                actions.onSavePocketPalApiKey(apiKeyDraft)
                                apiKeyDraft = ""
                            }
                        },
                    ) { Text("Save") }
                }
                if (pp.hasApiKey) {
                    androidx.compose.material3.TextButton(onClick = actions::onClearPocketPalApiKey) {
                        Text("Clear PocketPal API key")
                    }
                }
                pp.capabilitySummary.take(4).forEach { note ->
                    Text(
                        text = "• $note",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = semantic.subtleBorder)
                Spacer(modifier = Modifier.height(10.dp))

                // Real Screen Perception (MediaProjection — explicit per-session OS consent)
                Text(
                    text = "Screen Perception (MediaProjection)",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "State: ${settings.screenCaptureState.name} • Explicit OS consent per session. Frames stay volatile in RAM (1 fps adaptive).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (settings.screenCaptureState) {
                        com.soham.skydive.perception.ScreenCaptureState.ACTIVE -> {
                            OutlinedButton(onClick = actions::onPauseScreenSharing, modifier = Modifier.weight(1f)) {
                                Text("Pause")
                            }
                            Button(
                                onClick = actions::onStopScreenSharing,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = semantic.coral, contentColor = Color.White),
                            ) { Text("Stop Sharing") }
                        }
                        com.soham.skydive.perception.ScreenCaptureState.PAUSED -> {
                            Button(onClick = actions::onResumeScreenSharing, modifier = Modifier.weight(1f)) {
                                Text("Resume")
                            }
                            OutlinedButton(onClick = actions::onStopScreenSharing, modifier = Modifier.weight(1f)) {
                                Text("Stop")
                            }
                        }
                        else -> {
                            Button(onClick = actions::onStartScreenSharing, modifier = Modifier.weight(1f)) {
                                Text("Start Screen Sharing")
                            }
                            OutlinedButton(onClick = actions::onPickImageForAnalysis, modifier = Modifier.weight(1f)) {
                                Text("Inspect Image")
                            }
                        }
                    }
                }
            }
        }

        // 7. Destructive Data Management
        item(key = "data_mgmt") {
            SettingsCard(title = "Data Management") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { showClearCacheConfirm = true },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Clear Cache", maxLines = 1)
                    }
                    Button(
                        onClick = { showResetConfirm = true },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = semantic.coral,
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Reset App", maxLines = 1)
                    }
                }
            }
        }
    }

    if (showOverlayRationale) {
        val rationale = OverlayPermissionHelper.buildRationale()
        AlertDialog(
            onDismissRequest = { showOverlayRationale = false },
            title = { Text(rationale.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(rationale.summary, style = MaterialTheme.typography.bodyMedium)
                    rationale.disclosures.forEach { item ->
                        Text(
                            text = "• $item",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showOverlayRationale = false
                        actions.onRequestOverlayPermission()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(rationale.primaryActionLabel)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showOverlayRationale = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(rationale.secondaryActionLabel)
                }
            },
        )
    }

    if (showClearCacheConfirm) {
        ConfirmDestructiveDialog(
            title = "Clear temporary cache?",
            message = "Removes temporary staging artifacts and diagnostic caches. Installed verified models, chats, and memories are kept.",
            confirmLabel = "Clear Cache",
            onConfirm = {
                actions.onClearCache()
                showClearCacheConfirm = false
            },
            onDismiss = { showClearCacheConfirm = false },
        )
    }

    if (showResetConfirm) {
        ConfirmDestructiveDialog(
            title = "Factory reset workspace?",
            message = "Clears preferences, conversations, tasks, memory items, and cached diagnostics. This action cannot be undone.",
            confirmLabel = "Reset Workspace",
            onConfirm = {
                actions.onResetWorkspace()
                showResetConfirm = false
            },
            onDismiss = { showResetConfirm = false },
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val semantic = SkydiveThemeTokens.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, semantic.subtleBorder),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun DeviceSpecRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun FutureCapabilityRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
) {
    val semantic = SkydiveThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(2.dp))
                StatusPill(
                    text = subtitle,
                    contentColor = semantic.amber,
                    containerColor = semantic.amberContainer,
                )
            }
        }
        Switch(
            checked = false,
            onCheckedChange = null,
            enabled = false,
        )
    }
}
