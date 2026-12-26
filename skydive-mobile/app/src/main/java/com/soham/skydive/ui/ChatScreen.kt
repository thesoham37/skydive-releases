package com.soham.skydive.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.storage.ActionExecutionStatus
import com.soham.skydive.storage.MessageRole
import com.soham.skydive.ui.components.EmptyStateCard
import com.soham.skydive.ui.components.SkydiveBrandLogo
import com.soham.skydive.ui.components.SkydiveOrbEmblem
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.theme.SkydiveThemeTokens
import java.util.Locale

@Composable
fun ChatScreen(
    uiState: SkydiveUiState,
    actions: SkydiveUiActions,
    onOpenModelHub: () -> Unit,
    onImportGguf: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    var composerText by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
    ) {
        // Active model badge bar
        ActiveModelHeaderCard(
            activeModel = uiState.activeModel,
            conversationTitle = uiState.activeConversationTitle,
            onNewConversation = actions::onNewConversation,
            onOpenModelHub = onOpenModelHub,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        // Compact PocketPal AI / Active Provider status strip
        val pp = uiState.pocketPalStatus
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                when {
                    pp.status == com.soham.skydive.pocketpal.PocketPalConnectionStatus.CONNECTED_READY -> semantic.emerald.copy(alpha = 0.5f)
                    pp.isUsingFallback -> semantic.amber.copy(alpha = 0.5f)
                    else -> semantic.subtleBorder
                },
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusPill(
                    text = if (pp.isUsingFallback) "${pp.activeProviderLabel} (Backup)" else pp.activeProviderLabel,
                    contentColor = when {
                        pp.status == com.soham.skydive.pocketpal.PocketPalConnectionStatus.CONNECTED_READY -> semantic.emerald
                        pp.isUsingFallback -> semantic.amber
                        else -> semantic.sky
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                )
                Text(
                    text = pp.loadedModelId ?: pp.status.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.TextButton(onClick = actions::onRefreshPocketPal) {
                    Text("Sync", style = MaterialTheme.typography.labelSmall)
                }
                if (uiState.screenCaptureActive) {
                    StatusPill(
                        text = "Screen ON",
                        contentColor = semantic.coral,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    )
                }
            }
        }

        // Messages area
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (uiState.messages.isEmpty()) {
                item(key = "empty_chat") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        SkydiveBrandLogo(size = 64.dp, orbState = uiState.orbState)
                        Spacer(modifier = Modifier.height(12.dp))
                        if (uiState.activeModel == null) {
                            EmptyStateCard(
                                icon = Icons.Rounded.FileOpen,
                                title = "No local GGUF model installed",
                                message = "SKYDIVE MOBILE never generates fake or cloud fallback replies. Import a local .gguf model or browse the Model Hub to start private on-device chat.",
                                primaryActionLabel = "Import GGUF",
                                onPrimaryAction = onImportGguf,
                                secondaryActionLabel = "Open Model Hub",
                                onSecondaryAction = onOpenModelHub,
                            )
                        } else {
                            EmptyStateCard(
                                icon = Icons.Rounded.Memory,
                                title = "Ready on-device with ${uiState.activeModel.displayName}",
                                message = "Your prompts, memory, and inference stay strictly on this device. Press Stop anytime to cancel generation immediately.",
                                primaryActionLabel = "Summarize a note",
                                onPrimaryAction = {
                                    actions.onSendMessage("Help me organize my tasks for today.")
                                },
                                secondaryActionLabel = "Model Hub",
                                onSecondaryAction = onOpenModelHub,
                            )
                        }
                    }
                }
            } else {
                items(uiState.messages, key = { it.id }) { msg ->
                    ChatMessageItem(
                        message = msg,
                        onApproveProposal = actions::onApproveProposal,
                        onRejectProposal = actions::onRejectProposal,
                        onManualHandoff = actions::onManualHandoffProposal,
                    )
                }
            }
        }

        // V2 Live Autonomous Execution Progress Card
        val autoProgress = uiState.autonomousProgress
        if (autoProgress.runStatus != com.soham.skydive.autonomy.AutonomousRunStatus.IDLE) {
            AutonomousProgressBanner(
                snapshot = autoProgress,
                onPause = actions::onPauseAutonomous,
                onResume = actions::onResumeAutonomous,
                onCancel = actions::onStopSession,
                onApprove = actions::onApproveAutonomousStep,
                onReject = actions::onRejectAutonomousStep,
                onDismiss = actions::onDismissAutonomousCard,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        // V2 Live Voice Listening / Transcribing Banner
        if (uiState.isVoiceListening || uiState.voiceStatusDetail.isNotBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(14.dp),
                color = if (uiState.isVoiceListening) semantic.skyContainer else MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, if (uiState.isVoiceListening) semantic.sky else semantic.subtleBorder),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = androidx.compose.material.icons.Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = if (uiState.isVoiceListening) semantic.sky else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = uiState.voiceTranscript.ifBlank { uiState.voiceStatusDetail },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (uiState.isVoiceListening) {
                        androidx.compose.material3.TextButton(onClick = actions::onStopVoiceCommand) {
                            Text("Stop")
                        }
                    }
                }
            }
        }

        // Composer dock
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            border = BorderStroke(1.dp, semantic.subtleBorder),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledIconButton(
                    onClick = {
                        if (uiState.isVoiceListening) {
                            actions.onStopVoiceCommand()
                        } else {
                            actions.onStartVoiceCommand()
                        }
                    },
                    modifier = Modifier
                        .size(46.dp)
                        .semantics {
                            contentDescription = if (uiState.isVoiceListening) "Stop voice input" else "Start on-device voice command"
                        },
                    shape = RoundedCornerShape(14.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (uiState.isVoiceListening) semantic.coral else semantic.skyContainer,
                        contentColor = if (uiState.isVoiceListening) Color.White else semantic.sky,
                    ),
                ) {
                    Icon(
                        imageVector = if (uiState.isVoiceListening) Icons.Rounded.Stop else androidx.compose.material.icons.Icons.Rounded.Mic,
                        contentDescription = if (uiState.isVoiceListening) "Stop listening" else "Voice",
                    )
                }

                androidx.compose.material3.IconButton(
                    onClick = actions::onPickImageForAnalysis,
                    modifier = Modifier
                        .size(46.dp)
                        .semantics {
                            contentDescription = "Attach image for capability-checked analysis"
                        },
                ) {
                    Icon(
                        imageVector = androidx.compose.material.icons.Icons.Rounded.Add,
                        contentDescription = "Attach image",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OutlinedTextField(
                    value = composerText,
                    onValueChange = { composerText = it },
                    modifier = Modifier.weight(1f),
                    enabled = true,
                    placeholder = {
                        Text(
                            text = if (uiState.activeModel == null) {
                                "Say/type a command or load a GGUF…"
                            } else {
                                "Message or instruct SKYDIVE…"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = semantic.sky,
                        unfocusedBorderColor = semantic.subtleBorder,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )

                AnimatedContent(
                    targetState = uiState.hasActiveRun,
                    label = "composerActionToggle",
                ) { running ->
                    if (running) {
                        FilledIconButton(
                            onClick = actions::onStopSession,
                            modifier = Modifier
                                .size(50.dp)
                                .semantics { contentDescription = "Stop local execution immediately" },
                            shape = RoundedCornerShape(16.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = semantic.coral,
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = "Stop")
                        }
                    } else {
                        val canSend = composerText.isNotBlank()
                        FilledIconButton(
                            onClick = {
                                val trimmed = composerText.trim()
                                if (trimmed.isNotEmpty()) {
                                    actions.onSendMessage(trimmed)
                                    composerText = ""
                                }
                            },
                            enabled = canSend,
                            modifier = Modifier
                                .size(50.dp)
                                .semantics { contentDescription = "Send message" },
                            shape = RoundedCornerShape(16.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveModelHeaderCard(
    activeModel: ActiveModelBadgeUi?,
    conversationTitle: String,
    onNewConversation: () -> Unit,
    onOpenModelHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, semantic.subtleBorder),
        onClick = onOpenModelHub,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SkydiveOrbEmblem(size = 28.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeModel?.displayName ?: "No active model",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (activeModel != null) {
                            StatusPill(
                                text = activeModel.quantization ?: "GGUF",
                                contentColor = semantic.sky,
                                containerColor = semantic.skyContainer,
                            )
                            StatusPill(
                                text = activeModel.ramClassLabel,
                                contentColor = if (activeModel.isMeasured) semantic.emerald else semantic.amber,
                                containerColor = if (activeModel.isMeasured) semantic.emeraldContainer else semantic.amberContainer,
                            )
                        } else {
                            Text(
                                text = "$conversationTitle • Tap to choose or import",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            TextButton(
                onClick = onNewConversation,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(2.dp))
                Text("New")
            }
        }
    }
}

@Composable
private fun ChatMessageItem(
    message: ChatMessageUi,
    onApproveProposal: (String) -> Unit,
    onRejectProposal: (String) -> Unit,
    onManualHandoff: (String) -> Unit,
) {
    val proposal = message.proposal
    if (proposal != null) {
        ActionProposalCard(
            proposal = proposal,
            onApprove = { onApproveProposal(proposal.actionId) },
            onReject = { onRejectProposal(proposal.actionId) },
            onManualHandoff = { onManualHandoff(proposal.actionId) },
        )
        return
    }

    val isUser = message.role == MessageRole.USER
    val semantic = SkydiveThemeTokens.colors
    val containerColor = when (message.role) {
        MessageRole.USER -> MaterialTheme.colorScheme.primaryContainer
        MessageRole.ASSISTANT -> MaterialTheme.colorScheme.surfaceContainer
        MessageRole.SYSTEM, MessageRole.TOOL_RESULT, MessageRole.TOOL_PROPOSAL ->
            MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val borderColor = if (isUser) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    } else {
        semantic.subtleBorder
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 320.dp),
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp,
            ),
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = message.content + if (message.isStreaming) " ▍" else "",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message.timestampLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (message.isCancelled) {
                        StatusPill(
                            text = "Stopped",
                            contentColor = semantic.amber,
                            containerColor = semantic.amberContainer,
                        )
                    }
                    if (message.ttftMs != null) {
                        Text(
                            text = "TTFT ${message.ttftMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    if (message.tokensPerSec != null) {
                        Text(
                            text = String.format(Locale.US, "%.1f tok/s", message.tokensPerSec),
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.emerald,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ActionProposalCard(
    proposal: ActionProposalUi,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onManualHandoff: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    val (riskColor, riskBg, riskIcon) = when (proposal.risk) {
        ActionRisk.LOW -> Triple(semantic.emerald, semantic.emeraldContainer, Icons.Rounded.Verified)
        ActionRisk.ELEVATED -> Triple(semantic.amber, semantic.amberContainer, Icons.Rounded.Warning)
        ActionRisk.SENSITIVE -> Triple(semantic.coral, semantic.coralContainer, Icons.Rounded.Shield)
    }
    val awaitingDecision = proposal.status == ActionExecutionStatus.PROPOSED ||
        proposal.status == ActionExecutionStatus.AWAITING_APPROVAL

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, riskColor.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = riskIcon,
                        contentDescription = null,
                        tint = riskColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Action Proposal",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                StatusPill(
                    text = "${proposal.risk.name} RISK",
                    contentColor = riskColor,
                    containerColor = riskBg,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = proposal.humanSummary,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Kind: ${proposal.kind.name.lowercase().replace('_', ' ')}  •  Target: ${proposal.targetLabel}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Expected state: ${proposal.expectedState}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (proposal.arguments.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        proposal.arguments.entries.take(5).forEach { (key, value) ->
                            Text(
                                text = "$key: $value",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            if (awaitingDecision) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onApprove,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = semantic.emerald,
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Approve", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onReject,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Reject", maxLines = 1)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(
                    onClick = onManualHandoff,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.PanTool, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Manual Handoff (do it myself)")
                }
            } else {
                StatusPill(
                    text = "Status: ${proposal.status.name.replace('_', ' ')}",
                    contentColor = when (proposal.status) {
                        ActionExecutionStatus.EXECUTED, ActionExecutionStatus.APPROVED -> semantic.emerald
                        ActionExecutionStatus.MANUAL_HANDOFF -> semantic.sky
                        ActionExecutionStatus.REJECTED, ActionExecutionStatus.CANCELLED, ActionExecutionStatus.FAILED -> semantic.coral
                        else -> semantic.amber
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                )
            }
        }
    }
}

@Composable
private fun AutonomousProgressBanner(
    snapshot: com.soham.skydive.autonomy.AutonomousProgressSnapshot,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    val accent = when (snapshot.runStatus) {
        com.soham.skydive.autonomy.AutonomousRunStatus.COMPLETED -> semantic.emerald
        com.soham.skydive.autonomy.AutonomousRunStatus.PARTIAL,
        com.soham.skydive.autonomy.AutonomousRunStatus.AWAITING_APPROVAL,
        com.soham.skydive.autonomy.AutonomousRunStatus.PAUSED,
        -> semantic.amber
        com.soham.skydive.autonomy.AutonomousRunStatus.FAILED -> semantic.coral
        else -> semantic.sky
    }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    StatusPill(
                        text = snapshot.runStatus.name.replace('_', ' '),
                        contentColor = accent,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    )
                    snapshot.planSource?.let { src ->
                        Text(
                            text = src.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!snapshot.isActive) {
                    androidx.compose.material3.IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Dismiss progress", modifier = Modifier.size(16.dp))
                    }
                }
            }

            if (snapshot.statusMessage.isNotBlank()) {
                Text(
                    text = snapshot.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            if (snapshot.steps.isNotEmpty()) {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { snapshot.progressFraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = accent,
                )
                snapshot.steps.take(4).forEach { step ->
                    val statusGlyph = when (step.status) {
                        com.soham.skydive.autonomy.AutonomousStepStatus.COMPLETED -> "✓"
                        com.soham.skydive.autonomy.AutonomousStepStatus.RUNNING -> "▸"
                        com.soham.skydive.autonomy.AutonomousStepStatus.AWAITING_APPROVAL -> "?"
                        com.soham.skydive.autonomy.AutonomousStepStatus.FAILED -> "✕"
                        com.soham.skydive.autonomy.AutonomousStepStatus.SKIPPED -> "−"
                        com.soham.skydive.autonomy.AutonomousStepStatus.CANCELLED -> "⊘"
                        com.soham.skydive.autonomy.AutonomousStepStatus.PAUSED -> "‖"
                        com.soham.skydive.autonomy.AutonomousStepStatus.PENDING -> "·"
                    }
                    Text(
                        text = "$statusGlyph ${step.title}${step.outcomeDetail?.let { " — $it" } ?: ""}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (snapshot.steps.size > 4) {
                    Text(
                        text = "+${snapshot.steps.size - 4} more step(s)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val pending = snapshot.pendingApprovalStep
            if (pending != null && snapshot.runStatus == com.soham.skydive.autonomy.AutonomousRunStatus.AWAITING_APPROVAL) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onApprove,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = semantic.emerald, contentColor = Color.White),
                    ) {
                        Text("Approve step")
                    }
                    OutlinedButton(onClick = onReject, modifier = Modifier.weight(1f)) {
                        Text("Skip / Reject")
                    }
                }
            } else if (snapshot.isActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (snapshot.runStatus == com.soham.skydive.autonomy.AutonomousRunStatus.PAUSED) {
                        Button(onClick = onResume, modifier = Modifier.weight(1f)) {
                            Text("Resume")
                        }
                    } else {
                        OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                            Text("Pause")
                        }
                    }
                    OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                        Text("Cancel", color = semantic.coral)
                    }
                }
            }
        }
    }
}
