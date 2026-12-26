package com.soham.skydive.pocketpal

import android.content.Context
import com.soham.skydive.security.SecureTokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Top-level facade orchestrating the complete PocketPal AI engine integration:
 * - [connectionManager] (localhost endpoint, Keystore API key, `pocketpal://hub/run` deep link)
 * - [modelManager] (`GET /v1/models` discovery, user-assisted handoff)
 * - [capabilityRegistry] (verified vs inferred vs unsupported capability tracking)
 * - [healthMonitor] (foreground connectivity & loaded-model monitoring)
 * - [provider] (primary [com.soham.skydive.provider.InferenceProvider])
 */
class PocketPalIntegrationManager(
    context: Context,
    secureTokenStore: SecureTokenStore,
    scope: CoroutineScope,
    val transport: PocketPalTransport = PlatformPocketPalTransportProvider.createTransport(),
) : AutoCloseable {

    val connectionManager = PocketPalConnectionManager(context, secureTokenStore)
    val capabilityRegistry = PocketPalCapabilityRegistry()
    val modelManager = PocketPalModelManager(connectionManager, transport, capabilityRegistry)
    val healthMonitor = PocketPalHealthMonitor(connectionManager, modelManager, transport, scope)
    val provider = PocketPalProvider(
        connectionManager = connectionManager,
        modelManager = modelManager,
        capabilityRegistry = capabilityRegistry,
        healthMonitor = healthMonitor,
        transport = transport,
    )

    val healthSnapshot: StateFlow<PocketPalHealthSnapshot> = healthMonitor.snapshot
    val config: StateFlow<PocketPalConfig> = connectionManager.config
    val activeModel: StateFlow<PocketPalModelInfo?> = modelManager.activeModel
    val loadedModels: StateFlow<List<PocketPalModelInfo>> = modelManager.loadedModels
    val capabilityNotes: StateFlow<List<String>> = capabilityRegistry.notes
    val lastHandoffNote: StateFlow<String?> = modelManager.lastHandoffNote

    init {
        scope.launch {
            healthMonitor.snapshot.collect {
                provider.syncHealthFromMonitor()
            }
        }
    }

    suspend fun reconnectAndRefresh(): PocketPalHealthSnapshot {
        val snap = healthMonitor.checkNow()
        provider.syncHealthFromMonitor()
        return snap
    }

    fun diagnose(): PocketPalDiagnostics = provider.diagnose()

    fun startMonitoring() = healthMonitor.startForegroundMonitoring()
    fun stopMonitoring() = healthMonitor.stopMonitoring()

    override fun close() {
        healthMonitor.stopMonitoring()
        transport.shutdown()
    }
}

data class PocketPalDiagnostics(
    val isAppInstalled: Boolean,
    val endpointUrl: String,
    val httpSupported: Boolean,
    val hasApiKeyConfigured: Boolean,
    val status: PocketPalConnectionStatus,
    val loadedModelId: String?,
    val latencyMs: Long?,
    val textSupported: Boolean,
    val imageSupportedOnApi: Boolean,
    val audioSupportedOnApi: Boolean,
    val nativeToolsSupportedOnApi: Boolean,
    val detail: String,
    val hint: String?,
)
