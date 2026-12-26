package com.soham.skydive.ui

import com.soham.skydive.actions.ActionKind
import com.soham.skydive.actions.ActionRisk
import com.soham.skydive.modelhub.ModelHubUiState
import com.soham.skydive.session.OrbState
import com.soham.skydive.session.SessionState
import com.soham.skydive.storage.ActionExecutionStatus
import com.soham.skydive.storage.InstallMode
import com.soham.skydive.storage.MemorySource
import com.soham.skydive.storage.MessageRole
import com.soham.skydive.storage.ThemeMode
import com.soham.skydive.task.TaskState

enum class SkydiveDestination(val route: String, val label: String) {
    CHAT("chat", "Chat"),
    TASKS("tasks", "Tasks"),
    MODEL_HUB("model_hub", "Model Hub"),
    MEMORY("memory", "Memory"),
    SETTINGS("settings", "Settings"),
}

data class ActiveModelBadgeUi(
    val modelKey: String,
    val displayName: String,
    val quantization: String?,
    val ramClassLabel: String,
    val stateLabel: String,
    val isMeasured: Boolean = false,
    val contextLimitTokens: Int = 2048,
)

data class ActionProposalUi(
    val actionId: String,
    val taskId: String,
    val kind: ActionKind,
    val targetLabel: String,
    val risk: ActionRisk,
    val approvalRequired: Boolean,
    val humanSummary: String,
    val expectedState: String,
    val status: ActionExecutionStatus,
    val arguments: Map<String, String> = emptyMap(),
)

data class ChatMessageUi(
    val id: String,
    val role: MessageRole,
    val content: String,
    val timestampLabel: String,
    val isStreaming: Boolean = false,
    val isCancelled: Boolean = false,
    val ttftMs: Long? = null,
    val tokensPerSec: Double? = null,
    val modelLabel: String? = null,
    val proposal: ActionProposalUi? = null,
)

data class TaskEventUi(
    val id: Long,
    val revision: Long,
    val eventType: String,
    val fromState: TaskState?,
    val toState: TaskState?,
    val detail: String,
    val timestampLabel: String,
)

data class TaskUi(
    val id: String,
    val title: String,
    val description: String,
    val state: TaskState,
    val priority: Int,
    val revision: Long,
    val currentStep: String? = null,
    val outcomeSummary: String? = null,
    val errorCode: String? = null,
    val modelKey: String? = null,
    val updatedAtLabel: String = "",
    val events: List<TaskEventUi> = emptyList(),
)

data class MemoryItemUi(
    val id: Long,
    val memoryKey: String,
    val title: String,
    val content: String,
    val tags: String = "",
    val source: MemorySource,
    val pinned: Boolean = false,
    val timestampLabel: String = "",
)

data class ConversationSummaryUi(
    val id: String,
    val title: String,
    val messageCount: Int,
    val modelLabel: String? = null,
    val updatedAtLabel: String = "",
)

data class DeviceSummaryUi(
    val manufacturer: String = "Unknown",
    val modelName: String = "Android Device",
    val totalRamBytes: Long = 0L,
    val availableRamBytes: Long = 0L,
    val ramClassLabel: String = "Unknown",
    val supportedAbis: List<String> = emptyList(),
    val thermalStatusLabel: String = "Nominal",
    val availableStorageBytes: Long = 0L,
    val flavorName: String = "offline",
    val isNetworkAllowed: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val androidVersionLabel: String = "",
)

data class PocketPalUiState(
    val status: com.soham.skydive.pocketpal.PocketPalConnectionStatus =
        com.soham.skydive.pocketpal.PocketPalConnectionStatus.DISCONNECTED,
    val host: String = com.soham.skydive.pocketpal.PocketPalConstants.DEFAULT_HOST,
    val port: Int = com.soham.skydive.pocketpal.PocketPalConstants.DEFAULT_PORT,
    val isAppInstalled: Boolean = false,
    val loadedModelId: String? = null,
    val hasApiKey: Boolean = false,
    val lastLatencyMs: Long? = null,
    val activeProviderLabel: String = "PocketPal AI",
    val isUsingFallback: Boolean = false,
    val statusDetail: String = "Not checked yet",
    val troubleshootingHint: String? = null,
    val capabilitySummary: List<String> = emptyList(),
    val handoffNote: String? = null,
)

data class SettingsUiState(
    val orbEnabled: Boolean = false,
    val orbState: OrbState = OrbState.IDLE,
    val installMode: InstallMode = InstallMode.AUTOMATIC_CONTROL,
    val wifiOnlyDefault: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val privacyDisclosuresAccepted: Boolean = false,
    val micPermissionGranted: Boolean = false,
    val onDeviceVoiceAvailable: Boolean = false,
    val hasHuggingFaceToken: Boolean = false,
    val autonomousMode: com.soham.skydive.autonomy.AutonomousExecutionMode =
        com.soham.skydive.autonomy.AutonomousExecutionMode.HYBRID_AUTO_LOW_RISK,
    val pocketPal: PocketPalUiState = PocketPalUiState(),
    val screenCaptureState: com.soham.skydive.perception.ScreenCaptureState =
        com.soham.skydive.perception.ScreenCaptureState.STOPPED,
    val deviceSummary: DeviceSummaryUi = DeviceSummaryUi(),
)

data class SkydiveUiState(
    val activeConversationTitle: String = "Local Chat",
    val activeModel: ActiveModelBadgeUi? = null,
    val messages: List<ChatMessageUi> = emptyList(),
    val activeSessionState: SessionState = SessionState.IDLE,
    val orbState: OrbState = OrbState.IDLE,
    val statusDetail: String? = null,
    val isGenerating: Boolean = false,
    val isVoiceListening: Boolean = false,
    val voiceTranscript: String = "",
    val voiceStatusDetail: String = "",
    val screenCaptureActive: Boolean = false,
    val pocketPalStatus: PocketPalUiState = PocketPalUiState(),
    val autonomousProgress: com.soham.skydive.autonomy.AutonomousProgressSnapshot =
        com.soham.skydive.autonomy.AutonomousProgressSnapshot(),
    val tasks: List<TaskUi> = emptyList(),
    val memoryQuery: String = "",
    val memoryItems: List<MemoryItemUi> = emptyList(),
    val conversations: List<ConversationSummaryUi> = emptyList(),
    val settings: SettingsUiState = SettingsUiState(),
    val modelHubState: ModelHubUiState = ModelHubUiState(),
    val errorMessage: String? = null,
    val snackbarMessage: String? = null,
) {
    val hasActiveRun: Boolean
        get() = isGenerating ||
            isVoiceListening ||
            autonomousProgress.isActive ||
            (activeSessionState != SessionState.IDLE && !activeSessionState.isTerminal)
}

interface SkydiveUiActions {
    // Chat & session
    fun onSendMessage(text: String) {}
    fun onStopSession() {}
    fun onNewConversation() {}
    fun onApproveProposal(actionId: String) {}
    fun onRejectProposal(actionId: String) {}
    fun onManualHandoffProposal(actionId: String) {}

    // V2 Voice & Hybrid Autonomous controls
    fun onStartVoiceCommand() {}
    fun onStopVoiceCommand() {}
    fun onRequestMicPermission() {}
    fun onPauseAutonomous() {}
    fun onResumeAutonomous() {}
    fun onApproveAutonomousStep() {}
    fun onRejectAutonomousStep() {}
    fun onDismissAutonomousCard() {}
    fun onSetAutonomousMode(mode: com.soham.skydive.autonomy.AutonomousExecutionMode) {}

    // PocketPal AI PRIMARY engine controls
    fun onRefreshPocketPal() {}
    fun onOpenPocketPalApp() {}
    fun onOpenModelInPocketPal(repoId: String, filename: String? = null) {}
    fun onUpdatePocketPalEndpoint(host: String, port: Int) {}
    fun onSavePocketPalApiKey(apiKey: String) {}
    fun onClearPocketPalApiKey() {}

    // Screen Perception & Multimodal attachments
    fun onStartScreenSharing() {}
    fun onPauseScreenSharing() {}
    fun onResumeScreenSharing() {}
    fun onStopScreenSharing() {}
    fun onPickImageForAnalysis() {}

    // Optional Hugging Face token (encrypted via Keystore; never required for public ungated models)
    fun onSaveHuggingFaceToken(token: String) {}
    fun onClearHuggingFaceToken() {}

    // Tasks
    fun onCreateTask(title: String, description: String, priority: Int) {}
    fun onTransitionTask(taskId: String, expectedRevision: Long, targetState: TaskState, detail: String = "") {}
    fun onDeleteTask(taskId: String) {}

    // Memory & history
    fun onMemorySearchChange(query: String) {}
    fun onAddMemory(title: String, content: String, tags: String, pinned: Boolean) {}
    fun onDeleteMemory(memoryKey: String) {}
    fun onOpenConversation(conversationId: String) {}
    fun onDeleteConversation(conversationId: String) {}
    fun onExportMemoryJson() {}
    fun onClearMemories() {}
    fun onClearConversationHistory() {}

    // Settings & orb
    fun onSetOrbEnabled(enabled: Boolean) {}
    fun onRequestOverlayPermission() {}
    fun onSetInstallMode(mode: InstallMode) {}
    fun onSetWifiOnlyDefault(wifiOnly: Boolean) {}
    fun onSetThemeMode(mode: ThemeMode) {}
    fun onAcceptPrivacyDisclosures() {}
    fun onClearCache() {}
    fun onResetWorkspace() {}

    // Global notifications
    fun onDismissError() {}
    fun onDismissSnackbar() {}
}
