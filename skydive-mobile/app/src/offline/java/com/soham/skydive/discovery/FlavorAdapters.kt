package com.soham.skydive.discovery

import android.content.Context
import com.soham.skydive.app.VariantConfig
import com.soham.skydive.installation.ModelDownloader
import com.soham.skydive.installation.NoOpOfflineDownloader

/**
 * Offline-flavor discovery provider.
 *
 * STRICT INVARIANT: This file contains ZERO networking libraries, OkHttp, HTTP URL connections,
 * or remote repository adapters. Only local Android SAF import is compiled into `offline`.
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
    ): List<ModelRepositoryAdapter> = listOf(createLocalSafAdapter(context))

    override fun createDownloader(context: Context): ModelDownloader = NoOpOfflineDownloader
}
