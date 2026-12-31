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

data class ModelsUiState(
    val profiles: List<ProfileItem> = emptyList(),
    val selectedProfileId: String? = null,
    val models: List<ModelItem> = emptyList(),
    val selectedModel: ModelItem? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

sealed interface ModelsUiAction {
    data class SelectProfile(val profileId: String) : ModelsUiAction
    data class Refresh(val force: Boolean) : ModelsUiAction
    data class SelectDefault(val modelId: String) : ModelsUiAction
    data class ShowDetail(val model: ModelItem) : ModelsUiAction
    data object DismissDetail : ModelsUiAction
}

/** ViewModel Models UDF: cache Room sebagai sumber kebenaran UI. */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelsViewModel(
    private val profileStore: ProfileStore,
    private val modelsStore: ModelsStore,
    private val loadModels: LoadModelsUseCase
) : ViewModel() {

    private val mutableState = MutableStateFlow(ModelsUiState())
    val uiState: StateFlow<ModelsUiState> = mutableState.asStateFlow()

    private val mutableEffects = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val effects: MutableSharedFlow<String> = mutableEffects

    init {
        viewModelScope.launch {
            profileStore.observeProfiles().collect { profiles ->
                mutableState.update { state ->
                    val selected = state.selectedProfileId?.takeIf { id -> profiles.any { it.id == id } }
                        ?: profiles.firstOrNull()?.id
                    state.copy(profiles = profiles, selectedProfileId = selected)
                }
            }
        }
        viewModelScope.launch {
            mutableState
                .map { it.selectedProfileId }
                .distinctUntilChanged()
                .collectLatest { profileId ->
                    if (profileId != null) {
                        modelsStore.observeModels(profileId).collect { models ->
                            mutableState.update { it.copy(models = models) }
                        }
                    }
                }
        }
    }

    fun onAction(action: ModelsUiAction) {
        when (action) {
            is ModelsUiAction.SelectProfile -> {
                mutableState.update { it.copy(selectedProfileId = action.profileId, models = emptyList()) }
                refresh(force = false)
            }
            is ModelsUiAction.Refresh -> refresh(force = action.force)
            is ModelsUiAction.SelectDefault -> viewModelScope.launch {
                val profileId = mutableState.value.selectedProfileId ?: return@launch
                when (val result = modelsStore.selectDefault(profileId, action.modelId)) {
                    is AppResult.Success ->
                        mutableEffects.tryEmit("Model default diganti ke ${action.modelId}")
                    is AppResult.Failure ->
                        mutableEffects.tryEmit(result.error.message ?: "Gagal mengganti model default")
                }
            }
            is ModelsUiAction.ShowDetail ->
                mutableState.update { it.copy(selectedModel = action.model) }
            ModelsUiAction.DismissDetail ->
                mutableState.update { it.copy(selectedModel = null) }
        }
    }

    private fun refresh(force: Boolean) {
        val profileId = mutableState.value.selectedProfileId ?: return
        viewModelScope.launch {
            mutableState.update { it.copy(isLoading = true, errorMessage = null) }
            when (val result = loadModels(profileId, force)) {
                is AppResult.Success ->
                    mutableState.update { it.copy(models = result.value, isLoading = false) }
                is AppResult.Failure ->
                    mutableState.update {
                        it.copy(isLoading = false, errorMessage = result.error.message ?: "Gagal memuat model")
                    }
            }
        }
    }
}

data class SettingsUiState(
    val settings: SettingsItem = SettingsItem(),
    val metrics: List<MetricLine> = emptyList(),
    val metricsLoading: Boolean = false,
    val metricsError: String? = null
)

sealed interface SettingsUiAction {
    data class SetThemeMode(val themeMode: String) : SettingsUiAction
    data class SetSaveEmbeddingHistory(val enabled: Boolean) : SettingsUiAction
    data class SetSaveCompletionHistory(val enabled: Boolean) : SettingsUiAction
    data class SetUsageRetentionDays(val days: Int) : SettingsUiAction
    data class SetResponseRetentionDays(val days: Int) : SettingsUiAction
    data class SetDeveloperMetricsEnabled(val enabled: Boolean) : SettingsUiAction
    data object LoadMetrics : SettingsUiAction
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
