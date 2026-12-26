package com.soham.skydive.pocketpal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Discovers loaded models from PocketPal's `GET /v1/models` endpoint and coordinates
 * honest user-assisted handoffs to PocketPal AI for downloads, loading, and unloading.
 *
 * Does NOT fabricate download progress or claim internal control over PocketPal's storage.
 */
class PocketPalModelManager(
    private val connectionManager: PocketPalConnectionManager,
    private val transport: PocketPalTransport,
    private val capabilityRegistry: PocketPalCapabilityRegistry,
) {
    private val _loadedModels = MutableStateFlow<List<PocketPalModelInfo>>(emptyList())
    val loadedModels: StateFlow<List<PocketPalModelInfo>> = _loadedModels.asStateFlow()

    private val _activeModel = MutableStateFlow<PocketPalModelInfo?>(null)
    val activeModel: StateFlow<PocketPalModelInfo?> = _activeModel.asStateFlow()

    private val _lastDiscoveryLatencyMs = MutableStateFlow<Long?>(null)
    val lastDiscoveryLatencyMs: StateFlow<Long?> = _lastDiscoveryLatencyMs.asStateFlow()

    private val _lastHandoffNote = MutableStateFlow<String?>(null)
    val lastHandoffNote: StateFlow<String?> = _lastHandoffNote.asStateFlow()

    suspend fun refreshLoadedModels(): PocketPalDiscoveryResult {
        val result = transport.fetchModels(
            config = connectionManager.config.value,
            apiKey = connectionManager.getApiKey(),
        )
        _lastDiscoveryLatencyMs.value = result.latencyMs
        if (result.error == null) {
            _loadedModels.value = result.models
            val current = result.models.firstOrNull()
            _activeModel.value = current
            capabilityRegistry.evaluateModel(current)
        } else {
            _loadedModels.value = emptyList()
            _activeModel.value = null
            capabilityRegistry.evaluateModel(null)
        }
        return result
    }

    /**
     * Hands off a Hugging Face model selection to PocketPal's official `pocketpal://hub/run`
     * deep link so PocketPal handles download, storage, and model loading without duplicating files.
     */
    fun handoffModelDownloadToPocketPal(repoId: String, filename: String? = null): Boolean {
        val launched = connectionManager.openModelInPocketPalHub(repoId, filename)
        _lastHandoffNote.value = if (launched) {
            "Opened $repoId in PocketPal. Download & load the model there (disable 'Auto Offload/Load' in PocketPal Settings), then return to SKYDIVE to reconnect automatically."
        } else {
            "PocketPal AI (com.pocketpalai) is not installed on this device. Install PocketPal or import a .gguf model directly in SKYDIVE."
        }
        return launched
    }

    fun openPocketPalApp(): Boolean {
        val launched = connectionManager.launchPocketPal()
        _lastHandoffNote.value = if (launched) {
            "Switched to PocketPal AI. Enable Settings → Local API server and load a model, then return to SKYDIVE."
        } else {
            "PocketPal AI (com.pocketpalai) is not installed."
        }
        return launched
    }

    fun clearHandoffNote() {
        _lastHandoffNote.value = null
    }
}
