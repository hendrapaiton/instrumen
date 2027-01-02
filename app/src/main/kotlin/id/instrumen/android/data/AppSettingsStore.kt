package id.instrumen.android.data

import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.features.domain.SettingsItem
import id.instrumen.features.domain.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Adapter [SettingsDataStore] ke domain presentation (`02` §7.3). */
class AppSettingsStore(
    private val settingsDataStore: SettingsDataStore,
    private val retentionExecutor: RetentionExecutor
) : SettingsStore {

    override fun observeSettings(): Flow<SettingsItem> =
        settingsDataStore.settings.map { state ->
            SettingsItem(
                themeMode = state.themeMode,
                saveEmbeddingHistory = state.saveEmbeddingHistory,
                saveCompletionHistory = state.saveCompletionHistory,
                usageRetentionDays = state.usageRetentionDays,
                responseRetentionDays = state.responseRetentionDays,
                developerMetricsEnabled = state.developerMetricsEnabled,
                onboardingCompleted = state.onboardingCompleted
            )
        }

    override suspend fun setThemeMode(themeMode: String): AppResult<Unit> =
        wrap { settingsDataStore.setThemeMode(themeMode) }

    override suspend fun setSaveEmbeddingHistory(enabled: Boolean): AppResult<Unit> =
        wrap { settingsDataStore.setSaveEmbeddingHistory(enabled) }

    override suspend fun setSaveCompletionHistory(enabled: Boolean): AppResult<Unit> =
        wrap { settingsDataStore.setSaveCompletionHistory(enabled) }

    override suspend fun setUsageRetentionDays(days: Int): AppResult<Unit> =
        wrap { settingsDataStore.setUsageRetentionDays(days) }

    override suspend fun setResponseRetentionDays(days: Int): AppResult<Unit> =
        wrap { settingsDataStore.setResponseRetentionDays(days) }

    override suspend fun setDeveloperMetricsEnabled(enabled: Boolean): AppResult<Unit> =
        wrap { settingsDataStore.setDeveloperMetricsEnabled(enabled) }

    override suspend fun setOnboardingCompleted(completed: Boolean): AppResult<Unit> =
        wrap { settingsDataStore.setOnboardingCompleted(completed) }

    override suspend fun wipeAllData(): AppResult<Unit> =
        wrap { retentionExecutor.wipeAllData() }

    private suspend inline fun wrap(crossinline block: suspend () -> Unit): AppResult<Unit> = runCatching {
        block()
        AppResult.Success(Unit)
    }.getOrElse {
        AppResult.Failure(
            AppError(kind = AppError.Kind.NETWORK, message = "data store tidak tersedia")
        )
    }
}
