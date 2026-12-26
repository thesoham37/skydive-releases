package com.soham.skydive.discovery

import android.content.Context
import com.soham.skydive.installation.ModelDownloader

/**
 * Configuration descriptor for a user-added generic HTTPS JSON registry endpoint.
 */
data class GenericRegistryEndpoint(
    val repositoryId: String,
    val displayName: String,
    val indexUrl: String,
    val authTokenProvider: (() -> String?)? = null,
)

/**
 * Flavor isolation boundary implemented separately in `app/src/offline` (local SAF + no-op downloader,
 * zero networking imports) and `app/src/full` (local SAF + Hugging Face + generic registry + OkHttp downloader).
 */
interface FlavorDiscoveryProvider {
    val flavorName: String
    val isNetworkAllowed: Boolean

    fun createLocalSafAdapter(context: Context): LocalSafRepositoryAdapter

    fun createAdapters(
        context: Context,
        configuredGenericRegistries: List<GenericRegistryEndpoint> = emptyList(),
        huggingFaceAuthTokenProvider: (() -> String?)? = null,
    ): List<ModelRepositoryAdapter>

    fun createDownloader(context: Context): ModelDownloader
}

object FlavorDiscoveryFactory {
    fun provider(): FlavorDiscoveryProvider = PlatformFlavorDiscoveryProvider
}
