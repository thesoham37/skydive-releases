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
 * Offline distribution configuration: zero network permissions, local SAF model import only.
 */
object VariantConfig {
    const val FLAVOR_NAME: String = "offline"
    const val IS_NETWORK_ALLOWED: Boolean = false
    const val SUPPORTS_REMOTE_DISCOVERY: Boolean = false
    const val SUPPORTS_RESUMABLE_DOWNLOAD: Boolean = false

    val enabledDiscoveryAdapters: List<DiscoveryAdapterKind> = listOf(
        DiscoveryAdapterKind.LOCAL_SAF,
    )

    const val flavorDisplayName: String = "Offline"
    const val networkPolicySummary: String =
        "No INTERNET permission. All inference, memory, and local SAF model imports stay offline."
}
