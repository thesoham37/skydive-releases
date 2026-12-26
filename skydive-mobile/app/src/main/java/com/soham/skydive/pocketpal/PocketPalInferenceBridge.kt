package com.soham.skydive.pocketpal

import kotlinx.coroutines.flow.Flow

/**
 * Flavor-isolated transport contract for PocketPal AI's OpenAI-compatible Local API Server.
 *
 * - `full` flavor provides `FullPocketPalTransport` backed by a persistent pooled `OkHttpClient`.
 * - `offline` flavor provides `OfflinePocketPalTransport` with zero networking imports/permissions.
 */
interface PocketPalTransport {
    val isHttpSupported: Boolean

    suspend fun fetchModels(
        config: PocketPalConfig,
        apiKey: String?,
    ): PocketPalDiscoveryResult

    fun streamChatCompletion(
        config: PocketPalConfig,
        apiKey: String?,
        request: PocketPalChatRequest,
    ): Flow<PocketPalStreamEvent>

    fun cancelRequest(requestId: String)

    fun shutdown()
}

/**
 * Factory implemented per product flavor (`src/offline/` and `src/full/`).
 */
interface FlavorPocketPalTransportProvider {
    fun createTransport(): PocketPalTransport
}
