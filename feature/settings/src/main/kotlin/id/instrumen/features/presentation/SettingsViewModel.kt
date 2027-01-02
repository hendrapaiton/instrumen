package id.instrumen.features.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.instrumen.core.model.AppResult
import id.instrumen.features.domain.LoadModelsUseCase
import id.instrumen.features.domain.MetricLine
import id.instrumen.features.domain.ModelItem
import id.instrumen.features.domain.ModelsStore
import id.instrumen.features.domain.PlaygroundRepository
import id.instrumen.features.domain.ProfileItem
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.SettingsItem
import id.instrumen.features.domain.SettingsStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: SettingsItem = SettingsItem(),
    val metrics: List<MetricLine> = emptyList(),
    val metricsLoading: Boolean = false,
    val metricsError: String? = null,
    val wipeConfirmPending: Boolean = false,
    val wipeError: String? = null
)

sealed interface SettingsUiAction {
    data class SetThemeMode(val themeMode: String) : SettingsUiAction
    data class SetSaveEmbeddingHistory(val enabled: Boolean) : SettingsUiAction
    data class SetSaveCompletionHistory(val enabled: Boolean) : SettingsUiAction
    data class SetUsageRetentionDays(val days: Int) : SettingsUiAction
    data class SetResponseRetentionDays(val days: Int) : SettingsUiAction
    data class SetDeveloperMetricsEnabled(val enabled: Boolean) : SettingsUiAction
    data object LoadMetrics : SettingsUiAction
    data object RequestWipeAllData : SettingsUiAction
    data object CancelWipeAllData : SettingsUiAction
    data object ConfirmWipeAllData : SettingsUiAction
}

/** ViewModel Pengaturan: preferensi non-rahasia (`02` §7.3) + diagnostik metrics. */
class SettingsViewModel(
    private val settingsStore: SettingsStore,
    private val playgroundRepository: PlaygroundRepository
) : ViewModel() {

    private val mutableState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            settingsStore.observeSettings().collect { settings ->
                mutableState.update { it.copy(settings = settings) }
            }
        }
    }

    fun onAction(action: SettingsUiAction) {
        if (action == SettingsUiAction.LoadMetrics) {
            loadMetrics()
            return
        }
        if (handleWipeAction(action)) return
        viewModelScope.launch {
            when (action) {
                is SettingsUiAction.SetThemeMode -> settingsStore.setThemeMode(action.themeMode)
                is SettingsUiAction.SetSaveEmbeddingHistory ->
                    settingsStore.setSaveEmbeddingHistory(action.enabled)
                is SettingsUiAction.SetSaveCompletionHistory ->
                    settingsStore.setSaveCompletionHistory(action.enabled)
                is SettingsUiAction.SetUsageRetentionDays ->
                    settingsStore.setUsageRetentionDays(action.days)
                is SettingsUiAction.SetResponseRetentionDays ->
                    settingsStore.setResponseRetentionDays(action.days)
                is SettingsUiAction.SetDeveloperMetricsEnabled ->
                    settingsStore.setDeveloperMetricsEnabled(action.enabled)
                SettingsUiAction.LoadMetrics -> Unit
                SettingsUiAction.RequestWipeAllData -> Unit
                SettingsUiAction.CancelWipeAllData -> Unit
                SettingsUiAction.ConfirmWipeAllData -> Unit
            }
        }
    }

    private fun handleWipeAction(action: SettingsUiAction): Boolean = when (action) {
        SettingsUiAction.RequestWipeAllData -> {
            mutableState.update { it.copy(wipeConfirmPending = true, wipeError = null) }
            true
        }
        SettingsUiAction.CancelWipeAllData -> {
            mutableState.update { it.copy(wipeConfirmPending = false) }
            true
        }
        SettingsUiAction.ConfirmWipeAllData -> {
            confirmWipeAllData()
            true
        }
        else -> false
    }

    private fun confirmWipeAllData() {
        viewModelScope.launch {
            when (val result = settingsStore.wipeAllData()) {
                is AppResult.Success -> mutableState.update {
                    it.copy(wipeConfirmPending = false, wipeError = null, metrics = emptyList())
                }
                is AppResult.Failure -> mutableState.update {
                    it.copy(
                        wipeConfirmPending = false,
                        wipeError = result.error.message ?: "Gagal menghapus data"
                    )
                }
            }
        }
    }

    private fun loadMetrics() {
        viewModelScope.launch {
            mutableState.update { it.copy(metricsLoading = true, metricsError = null) }
            when (val result = playgroundRepository.fetchMetrics()) {
                is AppResult.Success -> mutableState.update {
                    it.copy(metrics = result.value, metricsLoading = false)
                }
                is AppResult.Failure -> mutableState.update {
                    it.copy(
                        metricsLoading = false,
                        metricsError = result.error.message ?: "Gagal memuat metrik"
                    )
                }
            }
        }
    }
}
