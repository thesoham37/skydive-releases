package com.soham.skydive.pocketpal

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Offline-flavor PocketPal transport.
 * Strictly zero networking imports/permissions — keeps `offlineDebug` air-gapped.
 * Users can still open PocketPal via Android Intent handoff (`pocketpal://hub/run`).
 */
class OfflinePocketPalTransport : PocketPalTransport {
    override val isHttpSupported: Boolean = false

    override suspend fun fetchModels(
        config: PocketPalConfig,
        apiKey: String?,
    ): PocketPalDiscoveryResult = PocketPalDiscoveryResult(
        models = emptyList(),
        latencyMs = 0L,
        error = PocketPalError.OfflineFlavor,
    )

    override fun streamChatCompletion(
        config: PocketPalConfig,
        apiKey: String?,
        request: PocketPalChatRequest,
    ): Flow<PocketPalStreamEvent> = flowOf(
        PocketPalStreamEvent.Failed(PocketPalError.OfflineFlavor),
    )

    override fun cancelRequest(requestId: String) = Unit

    override fun shutdown() = Unit
}

object PlatformPocketPalTransportProvider : FlavorPocketPalTransportProvider {
    override fun createTransport(): PocketPalTransport = OfflinePocketPalTransport()
}
