package com.soham.skydive.app

/**
 * Flavor-scoped discovery adapter identifiers compiled identically for both distribution variants.
 */
enum class DiscoveryAdapterKind {
    LOCAL_SAF,
    HUGGING_FACE,
    GENERIC_REPOSITORY,
}

/**
 * Full distribution configuration: enables Model Hub search, metadata, and resumable downloads.
 * Inference, conversations, and memory remain strictly local on device.
 */
object VariantConfig {
    const val FLAVOR_NAME: String = "full"
    const val IS_NETWORK_ALLOWED: Boolean = true
    const val SUPPORTS_REMOTE_DISCOVERY: Boolean = true
    const val SUPPORTS_RESUMABLE_DOWNLOAD: Boolean = true

    val enabledDiscoveryAdapters: List<DiscoveryAdapterKind> = listOf(
        DiscoveryAdapterKind.LOCAL_SAF,
        DiscoveryAdapterKind.HUGGING_FACE,
        DiscoveryAdapterKind.GENERIC_REPOSITORY,
    )

    const val flavorDisplayName: String = "Full"
    const val networkPolicySummary: String =
        "Network is permitted only for explicit Model Hub search, metadata, downloads, and updates. Inference remains local."
}
