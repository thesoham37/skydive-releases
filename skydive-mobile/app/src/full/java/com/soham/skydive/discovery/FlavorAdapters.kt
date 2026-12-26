package com.soham.skydive.discovery

import android.content.Context
import com.soham.skydive.app.VariantConfig
import com.soham.skydive.installation.ModelDownloader
import com.soham.skydive.installation.OkHttpResumableDownloader

/**
 * Full-flavor discovery provider.
 * Enables local SAF + Hugging Face Hub + user-configured HTTPS JSON registries + resumable OkHttp downloader.
 * Inference, conversations, and memory remain strictly local on device.
 */
object PlatformFlavorDiscoveryProvider : FlavorDiscoveryProvider {
    override val flavorName: String = VariantConfig.FLAVOR_NAME
    override val isNetworkAllowed: Boolean = VariantConfig.IS_NETWORK_ALLOWED

    override fun createLocalSafAdapter(context: Context): LocalSafRepositoryAdapter =
        LocalSafRepositoryAdapter(context)

    override fun createAdapters(
        context: Context,
        configuredGenericRegistries: List<GenericRegistryEndpoint>,
        huggingFaceAuthTokenProvider: (() -> String?)?,
    ): List<ModelRepositoryAdapter> {
        val list = mutableListOf<ModelRepositoryAdapter>()
        list += createLocalSafAdapter(context)
        list += HuggingFaceRepositoryAdapter(
            authTokenProvider = huggingFaceAuthTokenProvider,
        )
        for (endpoint in configuredGenericRegistries) {
            runCatching {
                list += GenericCompatibleRepositoryAdapter(
                    repositoryId = endpoint.repositoryId,
                    displayName = endpoint.displayName,
                    indexUrl = endpoint.indexUrl,
                    authTokenProvider = endpoint.authTokenProvider,
                )
            }
        }
        return list
    }

    override fun createDownloader(context: Context): ModelDownloader =
        OkHttpResumableDownloader(context.applicationContext)
}
