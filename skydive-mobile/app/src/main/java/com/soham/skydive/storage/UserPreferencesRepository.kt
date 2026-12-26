package com.soham.skydive.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.skydivePreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "skydive_user_preferences",
)

data class UserPreferences(
    val orbEnabled: Boolean = false,
    val orbXFraction: Float = 0.88f,
    val orbYFraction: Float = 0.65f,
    val installMode: InstallMode = InstallMode.AUTOMATIC_CONTROL,
    val wifiOnlyDefault: Boolean = true,
    val preferredModelKey: String? = null,
    val privacyDisclosuresAccepted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
)

interface UserPreferencesRepository {
    val preferencesFlow: Flow<UserPreferences>

    suspend fun setOrbEnabled(enabled: Boolean)
    suspend fun setOrbPosition(xFraction: Float, yFraction: Float)
    suspend fun setInstallMode(mode: InstallMode)
    suspend fun setWifiOnlyDefault(wifiOnly: Boolean)
    suspend fun setPreferredModelKey(modelKey: String?)
    suspend fun setPrivacyDisclosuresAccepted(accepted: Boolean)
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun clearAll()
}

class DataStoreUserPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) : UserPreferencesRepository {

    constructor(context: Context) : this(context.applicationContext.skydivePreferencesDataStore)

    override val preferencesFlow: Flow<UserPreferences> = dataStore.data.map { prefs ->
        UserPreferences(
            orbEnabled = prefs[KEY_ORB_ENABLED] ?: false,
            orbXFraction = (prefs[KEY_ORB_X_FRACTION] ?: 0.88f).coerceIn(0f, 1f),
            orbYFraction = (prefs[KEY_ORB_Y_FRACTION] ?: 0.65f).coerceIn(0f, 1f),
            installMode = prefs[KEY_INSTALL_MODE]
                ?.let { raw -> runCatching { InstallMode.valueOf(raw) }.getOrNull() }
                ?: InstallMode.AUTOMATIC_CONTROL,
            wifiOnlyDefault = prefs[KEY_WIFI_ONLY_DEFAULT] ?: true,
            preferredModelKey = prefs[KEY_PREFERRED_MODEL_KEY],
            privacyDisclosuresAccepted = prefs[KEY_PRIVACY_DISCLOSURES_ACCEPTED] ?: false,
            themeMode = prefs[KEY_THEME_MODE]
                ?.let { raw -> runCatching { ThemeMode.valueOf(raw) }.getOrNull() }
                ?: ThemeMode.SYSTEM,
        )
    }

    override suspend fun setOrbEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_ORB_ENABLED] = enabled }
    }

    override suspend fun setOrbPosition(xFraction: Float, yFraction: Float) {
        dataStore.edit {
            it[KEY_ORB_X_FRACTION] = xFraction.coerceIn(0f, 1f)
            it[KEY_ORB_Y_FRACTION] = yFraction.coerceIn(0f, 1f)
        }
    }

    override suspend fun setInstallMode(mode: InstallMode) {
        dataStore.edit { it[KEY_INSTALL_MODE] = mode.name }
    }

    override suspend fun setWifiOnlyDefault(wifiOnly: Boolean) {
        dataStore.edit { it[KEY_WIFI_ONLY_DEFAULT] = wifiOnly }
    }

    override suspend fun setPreferredModelKey(modelKey: String?) {
        dataStore.edit {
            if (modelKey.isNullOrBlank()) it.remove(KEY_PREFERRED_MODEL_KEY)
            else it[KEY_PREFERRED_MODEL_KEY] = modelKey
        }
    }

    override suspend fun setPrivacyDisclosuresAccepted(accepted: Boolean) {
        dataStore.edit { it[KEY_PRIVACY_DISCLOSURES_ACCEPTED] = accepted }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    override suspend fun clearAll() {
        dataStore.edit { it.clear() }
    }

    private companion object {
        val KEY_ORB_ENABLED = booleanPreferencesKey("orb_enabled")
        val KEY_ORB_X_FRACTION = floatPreferencesKey("orb_x_fraction")
        val KEY_ORB_Y_FRACTION = floatPreferencesKey("orb_y_fraction")
        val KEY_INSTALL_MODE = stringPreferencesKey("install_mode")
        val KEY_WIFI_ONLY_DEFAULT = booleanPreferencesKey("wifi_only_default")
        val KEY_PREFERRED_MODEL_KEY = stringPreferencesKey("preferred_model_key")
        val KEY_PRIVACY_DISCLOSURES_ACCEPTED = booleanPreferencesKey("privacy_disclosures_accepted")
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
    }
}
