package id.instrumen.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Snapshot seluruh preferensi non-rahasia (`02` §7.3). */
data class SettingsState(
    val activeProfileId: String? = null,
    val onboardingCompleted: Boolean = false,
    val themeMode: String = "system",
    val defaultStream: Boolean = true,
    val defaultIncludeUsage: Boolean = true,
    val saveEmbeddingHistory: Boolean = false,
    val saveCompletionHistory: Boolean = false,
    val usageRetentionDays: Int = 90,
    val responseRetentionDays: Int = 7,
    val developerMetricsEnabled: Boolean = false
)

/**
 * Preferences DataStore untuk data NON-rahasia saja (`02` §7.3).
 * Tidak pernah menyimpan API key/token/header apa pun di sini.
 */
@Suppress("TooManyFunctions")
class SettingsDataStore(context: Context) {

    private val dataStore: DataStore<Preferences> = context.settingsDataStore

    val settings: Flow<SettingsState> = dataStore.data.map { prefs ->
        SettingsState(
            activeProfileId = prefs[Keys.ACTIVE_PROFILE_ID],
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            themeMode = prefs[Keys.THEME_MODE] ?: "system",
            defaultStream = prefs[Keys.DEFAULT_STREAM] ?: true,
            defaultIncludeUsage = prefs[Keys.DEFAULT_INCLUDE_USAGE] ?: true,
            saveEmbeddingHistory = prefs[Keys.SAVE_EMBEDDING_HISTORY] ?: false,
            saveCompletionHistory = prefs[Keys.SAVE_COMPLETION_HISTORY] ?: false,
            usageRetentionDays = prefs[Keys.USAGE_RETENTION_DAYS] ?: 90,
            responseRetentionDays = prefs[Keys.RESPONSE_RETENTION_DAYS] ?: 7,
            developerMetricsEnabled = prefs[Keys.DEVELOPER_METRICS_ENABLED] ?: false
        )
    }

    suspend fun setActiveProfileId(profileId: String?) {
        dataStore.edit { prefs ->
            if (profileId == null) prefs.remove(Keys.ACTIVE_PROFILE_ID) else prefs[Keys.ACTIVE_PROFILE_ID] = profileId
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        dataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setThemeMode(themeMode: String) {
        dataStore.edit { it[Keys.THEME_MODE] = themeMode }
    }

    suspend fun setDefaultStream(enabled: Boolean) {
        dataStore.edit { it[Keys.DEFAULT_STREAM] = enabled }
    }

    suspend fun setDefaultIncludeUsage(enabled: Boolean) {
        dataStore.edit { it[Keys.DEFAULT_INCLUDE_USAGE] = enabled }
    }

    suspend fun setSaveEmbeddingHistory(enabled: Boolean) {
        dataStore.edit { it[Keys.SAVE_EMBEDDING_HISTORY] = enabled }
    }

    suspend fun setSaveCompletionHistory(enabled: Boolean) {
        dataStore.edit { it[Keys.SAVE_COMPLETION_HISTORY] = enabled }
    }

    suspend fun setUsageRetentionDays(days: Int) {
        dataStore.edit { it[Keys.USAGE_RETENTION_DAYS] = days }
    }

    suspend fun setResponseRetentionDays(days: Int) {
        dataStore.edit { it[Keys.RESPONSE_RETENTION_DAYS] = days }
    }

    suspend fun setDeveloperMetricsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.DEVELOPER_METRICS_ENABLED] = enabled }
    }

    /** Reset seluruh preferensi ke default (hapus-semua-data). */
    suspend fun resetAll() {
        dataStore.edit { it.clear() }
    }

    private object Keys {
        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DEFAULT_STREAM = booleanPreferencesKey("default_stream")
        val DEFAULT_INCLUDE_USAGE = booleanPreferencesKey("default_include_usage")
        val SAVE_EMBEDDING_HISTORY = booleanPreferencesKey("save_embedding_history")
        val SAVE_COMPLETION_HISTORY = booleanPreferencesKey("save_completion_history")
        val USAGE_RETENTION_DAYS = intPreferencesKey("usage_retention_days")
        val RESPONSE_RETENTION_DAYS = intPreferencesKey("response_retention_days")
        val DEVELOPER_METRICS_ENABLED = booleanPreferencesKey("developer_metrics_enabled")
    }
}
