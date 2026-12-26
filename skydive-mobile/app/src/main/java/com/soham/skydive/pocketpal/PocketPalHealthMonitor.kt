package com.soham.skydive.pocketpal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Lightweight, non-spammy health monitor for PocketPal AI.
 *
 * Only runs periodic checks while explicitly active (foreground / user-connected) to
 * preserve battery on constrained Android devices, and supports immediate on-resume refresh.
 */
class PocketPalHealthMonitor(
    private val connectionManager: PocketPalConnectionManager,
    private val modelManager: PocketPalModelManager,
    private val transport: PocketPalTransport,
    private val scope: CoroutineScope,
) {
    private val _snapshot = MutableStateFlow(
        PocketPalHealthSnapshot(
            endpointUrl = connectionManager.config.value.baseUrl,
            isAppInstalled = connectionManager.isPocketPalInstalled(),
        ),
    )
    val snapshot: StateFlow<PocketPalHealthSnapshot> = _snapshot.asStateFlow()

    private var monitorJob: Job? = null

    suspend fun checkNow(): PocketPalHealthSnapshot {
        val cfg = connectionManager.config.value
        val installed = connectionManager.isPocketPalInstalled()

        if (!transport.isHttpSupported) {
            val snap = PocketPalHealthSnapshot(
                status = PocketPalConnectionStatus.OFFLINE_FLAVOR,
                endpointUrl = cfg.baseUrl,
                isAppInstalled = installed,
                loadedModel = null,
                lastCheckedAtMs = System.currentTimeMillis(),
                detail = PocketPalError.OfflineFlavor.message,
                troubleshootingHint = PocketPalError.OfflineFlavor.hint,
            )
            _snapshot.value = snap
            return snap
        }

        val discovery = modelManager.refreshLoadedModels()
        val now = System.currentTimeMillis()
        val snap = when (val err = discovery.error) {
            null -> {
                val model = discovery.models.firstOrNull()
                if (model != null) {
                    PocketPalHealthSnapshot(
                        status = PocketPalConnectionStatus.CONNECTED_READY,
                        endpointUrl = cfg.baseUrl,
                        isAppInstalled = installed,
                        loadedModel = model,
                        lastLatencyMs = discovery.latencyMs,
                        lastCheckedAtMs = now,
                        detail = "Connected to ${model.id} (${discovery.latencyMs} ms)",
                    )
                } else {
                    PocketPalHealthSnapshot(
                        status = PocketPalConnectionStatus.CONNECTED_NO_MODEL,
                        endpointUrl = cfg.baseUrl,
                        isAppInstalled = installed,
                        loadedModel = null,
                        lastLatencyMs = discovery.latencyMs,
                        lastCheckedAtMs = now,
                        detail = "PocketPal server running, but no model is loaded.",
                        troubleshootingHint = "Open PocketPal, load a model, and turn off 'Auto Offload/Load' in Settings.",
                    )
                }
            }

            is PocketPalError.Unauthorized -> PocketPalHealthSnapshot(
                status = PocketPalConnectionStatus.AUTH_REQUIRED,
                endpointUrl = cfg.baseUrl,
                isAppInstalled = installed,
                lastLatencyMs = discovery.latencyMs,
                lastCheckedAtMs = now,
                detail = err.message,
                troubleshootingHint = err.hint,
            )

            is PocketPalError.NoModelLoaded -> PocketPalHealthSnapshot(
                status = PocketPalConnectionStatus.CONNECTED_NO_MODEL,
                endpointUrl = cfg.baseUrl,
                isAppInstalled = installed,
                lastLatencyMs = discovery.latencyMs,
                lastCheckedAtMs = now,
                detail = err.message,
                troubleshootingHint = err.hint,
            )

            else -> PocketPalHealthSnapshot(
                status = PocketPalConnectionStatus.DISCONNECTED,
                endpointUrl = cfg.baseUrl,
                isAppInstalled = installed,
                lastLatencyMs = discovery.latencyMs,
                lastCheckedAtMs = now,
                detail = err.message,
                troubleshootingHint = err.hint,
            )
        }
        _snapshot.value = snap
        return snap
    }

    fun startForegroundMonitoring(intervalMs: Long = 15_000L) {
        if (!transport.isHttpSupported) return
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            while (isActive) {
                checkNow()
                delay(intervalMs.coerceAtLeast(5_000L))
            }
        }
    }

    fun stopMonitoring() {
        monitorJob?.cancel()
        monitorJob = null
    }
}
