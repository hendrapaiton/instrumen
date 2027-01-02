package id.instrumen.features.domain

import id.instrumen.core.model.AppResult
import kotlinx.coroutines.flow.Flow

/** Item model dari cache Room (`02` §3.3 dipetakan ke domain presentation). */
data class ModelItem(
    val modelId: String,
    val objectType: String,
    val ownedBy: String,
    val createdServer: Long,
    val fetchedAt: Long,
    val isDefault: Boolean
)

/** Cache model + refresh hemat kuota (implementasi di app/data). */
interface ModelsStore {
    fun observeModels(profileId: String): Flow<List<ModelItem>>
    suspend fun refreshModels(
        profileId: String,
        force: Boolean
    ): AppResult<List<ModelItem>>
    suspend fun selectDefault(
        profileId: String,
        modelId: String
    ): AppResult<Unit>
}

/** Preferensi non-rahasia untuk layar Pengaturan (implementasi di app/data). */
interface SettingsStore {
    fun observeSettings(): Flow<SettingsItem>
    suspend fun setThemeMode(themeMode: String): AppResult<Unit>
    suspend fun setSaveEmbeddingHistory(enabled: Boolean): AppResult<Unit>
    suspend fun setSaveCompletionHistory(enabled: Boolean): AppResult<Unit>
    suspend fun setUsageRetentionDays(days: Int): AppResult<Unit>
    suspend fun setResponseRetentionDays(days: Int): AppResult<Unit>
    suspend fun setDeveloperMetricsEnabled(enabled: Boolean): AppResult<Unit>
    suspend fun setOnboardingCompleted(completed: Boolean): AppResult<Unit>

    /** Hapus semua data pengguna: Room, file kredensial, dan reset preferensi. */
    suspend fun wipeAllData(): AppResult<Unit>
}

data class SettingsItem(
    val themeMode: String = "system",
    val saveEmbeddingHistory: Boolean = false,
    val saveCompletionHistory: Boolean = false,
    val usageRetentionDays: Int = 90,
    val responseRetentionDays: Int = 7,
    val developerMetricsEnabled: Boolean = false,
    val onboardingCompleted: Boolean = false
)
