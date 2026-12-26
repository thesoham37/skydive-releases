package com.soham.skydive.pocketpal

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.soham.skydive.security.SecureTokenStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Manages PocketPal AI connection settings, Keystore-encrypted optional API key,
 * installed-app detection, and official `pocketpal://hub/run` deep-link handoffs.
 *
 * Security:
 * - Never accesses PocketPal's private app storage.
 * - Never exposes PocketPal to external networks.
 * - Stores optional API key strictly via [SecureTokenStore] (Android Keystore AES-256-GCM).
 */
class PocketPalConnectionManager(
    private val context: Context,
    private val secureTokenStore: SecureTokenStore,
) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val configFile = File(appContext.noBackupFilesDir, "pocketpal_config.json")

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<PocketPalConfig> = _config.asStateFlow()

    fun updateConfig(newConfig: PocketPalConfig): Result<PocketPalConfig> {
        val check = newConfig.validate()
        if (check.isFailure) {
            return Result.failure(check.exceptionOrNull() ?: IllegalArgumentException("Invalid PocketPal config"))
        }
        runCatching {
            configFile.writeText(json.encodeToString(newConfig))
        }
        _config.value = newConfig
        return Result.success(newConfig)
    }

    fun saveApiKey(apiKey: String): Result<Unit> =
        secureTokenStore.saveToken(API_KEY_STORE_ID, apiKey)

    fun getApiKey(): String? = secureTokenStore.getToken(API_KEY_STORE_ID)

    fun hasApiKey(): Boolean = secureTokenStore.hasToken(API_KEY_STORE_ID)

    fun clearApiKey() = secureTokenStore.clearToken(API_KEY_STORE_ID)

    fun isPocketPalInstalled(): Boolean {
        val pm = appContext.packageManager
        return runCatching {
            pm.getLaunchIntentForPackage(PocketPalConstants.PACKAGE_NAME) != null ||
                pm.getLaunchIntentForPackage(PocketPalConstants.E2E_PACKAGE_NAME) != null
        }.getOrDefault(false)
    }

    fun buildHubRunDeepLink(repoId: String, filename: String? = null): Uri? {
        val cleanRepo = repoId.trim()
        if (!REPO_ID_REGEX.matches(cleanRepo)) return null
        if (cleanRepo.split('/').any { it == "." || it == ".." }) return null

        return Uri.Builder()
            .scheme(PocketPalConstants.DEEP_LINK_SCHEME)
            .authority(PocketPalConstants.DEEP_LINK_HOST)
            .appendPath(PocketPalConstants.DEEP_LINK_PATH)
            .appendQueryParameter("repo_id", cleanRepo)
            .apply {
                filename?.trim()?.takeIf { it.isNotEmpty() && !it.contains("..") }?.let {
                    appendQueryParameter("filename", it)
                }
            }
            .appendQueryParameter("source", "skydive")
            .build()
    }

    fun launchPocketPal(): Boolean {
        val pm = appContext.packageManager
        val intent = (pm.getLaunchIntentForPackage(PocketPalConstants.PACKAGE_NAME)
            ?: pm.getLaunchIntentForPackage(PocketPalConstants.E2E_PACKAGE_NAME))
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            ?: return false
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /**
     * Hands off a Hugging Face model repository directly to PocketPal AI's official
     * `pocketpal://hub/run` deep link (verified from `a-ghorbani/pocketpal-ai/src/services/hubRunLink.ts`).
     */
    fun openModelInPocketPalHub(repoId: String, filename: String? = null): Boolean {
        val uri = buildHubRunDeepLink(repoId, filename) ?: return false
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrElse {
            // Fall back to opening PocketPal normally if deep link isn't handled by an older build.
            launchPocketPal()
        }
    }

    private fun loadConfig(): PocketPalConfig {
        if (!configFile.isFile) return PocketPalConfig()
        return runCatching {
            val loaded = json.decodeFromString<PocketPalConfig>(configFile.readText())
            if (loaded.validate().isSuccess) loaded else PocketPalConfig()
        }.getOrDefault(PocketPalConfig())
    }

    companion object {
        const val API_KEY_STORE_ID = "pocketpal-local-api-key"
        private val REPO_ID_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
    }
}
