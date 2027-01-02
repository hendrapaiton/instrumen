package id.instrumen.features.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.AuthMode
import id.instrumen.features.domain.AddApiKeyUseCase
import id.instrumen.features.domain.ConnectionHealth
import id.instrumen.features.domain.CredentialItem
import id.instrumen.features.domain.CredentialSaver
import id.instrumen.features.domain.DeleteProfileUseCase
import id.instrumen.features.domain.ProfileItem
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.TestConnectionUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConnectionsUiState(
    val profiles: List<ProfileItem> = emptyList(),
    val activeProfileId: String? = null,
    val selectedProfileId: String? = null,
    val credentials: List<CredentialItem> = emptyList(),
    val healthByProfile: Map<String, ConnectionHealth> = emptyMap(),
    val isLoading: Boolean = false
)

sealed interface ConnectionsUiAction {
    data class SelectProfile(val profileId: String) : ConnectionsUiAction
    data class SetActive(val profileId: String) : ConnectionsUiAction
    data class CreateProfile(
        val name: String,
        val chatBaseUrl: String,
        val embedBaseUrl: String?,
        val authMode: AuthMode
    ) : ConnectionsUiAction
    data class DeleteProfile(val profileId: String) : ConnectionsUiAction
    data class TestConnection(val profile: ProfileItem) : ConnectionsUiAction
    data class SubmitKey(
        val profile: ProfileItem,
        val rawKey: String
    ) : ConnectionsUiAction
    data class DeleteCredential(val credentialId: String) : ConnectionsUiAction
}

/** Efek sekali-jalan untuk Snackbar/pesan sesaat (`02` §5 UDF). */
sealed interface ConnectionsUiEffect {
    data class ShowMessage(val text: String) : ConnectionsUiEffect
}

/** ViewModel Connections UDF: state tunggal, intent eksplisit, efek sekali. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionsViewModel(
    private val profileStore: ProfileStore,
    private val credentialSaver: CredentialSaver,
    private val testConnection: TestConnectionUseCase,
    private val addApiKey: AddApiKeyUseCase,
    private val deleteProfile: DeleteProfileUseCase
) : ViewModel() {

    private val mutableState = MutableStateFlow(ConnectionsUiState())
    val uiState: StateFlow<ConnectionsUiState> = mutableState.asStateFlow()

    private val mutableEffects = MutableSharedFlow<ConnectionsUiEffect>(extraBufferCapacity = 1)
    val effects: MutableSharedFlow<ConnectionsUiEffect> = mutableEffects

    init {
        viewModelScope.launch {
            profileStore.observeProfiles().collect { profiles ->
                mutableState.update { state ->
                    val selected = state.selectedProfileId?.takeIf { id -> profiles.any { it.id == id } }
                        ?: state.activeProfileId?.takeIf { id -> profiles.any { it.id == id } }
                        ?: profiles.firstOrNull()?.id
                    state.copy(profiles = profiles, selectedProfileId = selected)
                }
            }
        }
        viewModelScope.launch {
            profileStore.observeActiveProfileId().collect { activeId ->
                mutableState.update { state ->
                    state.copy(
                        activeProfileId = activeId,
                        selectedProfileId = state.selectedProfileId ?: activeId
                    )
                }
            }
        }
        viewModelScope.launch {
            mutableState.collectLatest { state ->
                val selectedId = state.selectedProfileId
                if (selectedId == null) {
                    if (state.credentials.isNotEmpty()) {
                        mutableState.update { it.copy(credentials = emptyList()) }
                    }
                } else {
                    profileStore.observeCredentials(selectedId).collect { credentials ->
                        mutableState.update { it.copy(credentials = credentials) }
                    }
                }
            }
        }
    }

    fun onAction(action: ConnectionsUiAction) {
        when (action) {
            is ConnectionsUiAction.SelectProfile ->
                mutableState.update { it.copy(selectedProfileId = action.profileId, credentials = emptyList()) }
            is ConnectionsUiAction.SetActive -> handleSetActive(action.profileId)
            is ConnectionsUiAction.CreateProfile -> handleCreateProfile(action)
            is ConnectionsUiAction.DeleteProfile -> handleDeleteProfile(action.profileId)
            is ConnectionsUiAction.TestConnection -> handleTestConnection(action.profile)
            is ConnectionsUiAction.SubmitKey -> handleSubmitKey(action)
            is ConnectionsUiAction.DeleteCredential -> handleDeleteCredential(action.credentialId)
        }
    }

    private fun handleSetActive(profileId: String) {
        viewModelScope.launch {
            when (val result = profileStore.setActiveProfile(profileId)) {
                is AppResult.Success ->
                    mutableEffects.tryEmit(ConnectionsUiEffect.ShowMessage("Profil aktif diganti"))
                is AppResult.Failure ->
                    mutableEffects.tryEmit(messageOf(result, "Gagal mengganti profil aktif"))
            }
        }
    }

    private fun handleCreateProfile(action: ConnectionsUiAction.CreateProfile) {
        viewModelScope.launch {
            val result = profileStore.createProfile(
                action.name,
                action.chatBaseUrl,
                action.embedBaseUrl,
                action.authMode
            )
            when (result) {
                is AppResult.Success -> {
                    mutableState.update { it.copy(selectedProfileId = result.value.id) }
                    mutableEffects.tryEmit(ConnectionsUiEffect.ShowMessage("Profil dibuat"))
                }
                is AppResult.Failure ->
                    mutableEffects.tryEmit(messageOf(result, "Gagal membuat profil"))
            }
        }
    }

    private fun handleDeleteProfile(profileId: String) {
        viewModelScope.launch {
            when (val result = deleteProfile(profileId)) {
                is AppResult.Success -> {
                    mutableState.update { state ->
                        if (state.selectedProfileId == profileId) {
                            state.copy(selectedProfileId = null, credentials = emptyList())
                        } else {
                            state
                        }
                    }
                    mutableEffects.tryEmit(ConnectionsUiEffect.ShowMessage("Profil dihapus"))
                }
                is AppResult.Failure ->
                    mutableEffects.tryEmit(messageOf(result, "Gagal menghapus profil"))
            }
        }
    }

    private fun handleTestConnection(profile: ProfileItem) {
        viewModelScope.launch {
            setLoading(true)
            when (val result = testConnection(profile)) {
                is AppResult.Success -> {
                    recordHealth(profile.id, result.value)
                    val text = if (result.value.ready) {
                        "Server terjangkau dan model siap"
                    } else {
                        "Server terjangkau, model belum siap"
                    }
                    mutableEffects.tryEmit(ConnectionsUiEffect.ShowMessage(text))
                }
                is AppResult.Failure -> {
                    recordHealth(profile.id, ConnectionHealth(reachable = false, ready = false))
                    mutableEffects.tryEmit(messageOf(result, "Tes koneksi gagal"))
                }
            }
            setLoading(false)
        }
    }

    private fun handleSubmitKey(action: ConnectionsUiAction.SubmitKey) {
        viewModelScope.launch {
            setLoading(true)
            when (val result = addApiKey(action.profile, action.rawKey)) {
                is AppResult.Success -> {
                    val text = if (result.value.chatOnlyScope) {
                        "Key tersimpan (tanpa scope models:read — daftar model tidak tersedia)"
                    } else {
                        "Key tersimpan dan aktif"
                    }
                    mutableEffects.tryEmit(ConnectionsUiEffect.ShowMessage(text))
                }
                is AppResult.Failure ->
                    mutableEffects.tryEmit(messageOf(result, "Key ditolak server"))
            }
            setLoading(false)
        }
    }

    private fun handleDeleteCredential(credentialId: String) {
        viewModelScope.launch {
            credentialSaver.deleteCredential(credentialId)
            mutableEffects.tryEmit(ConnectionsUiEffect.ShowMessage("Key dihapus"))
        }
    }

    private fun recordHealth(
        profileId: String,
        health: ConnectionHealth
    ) {
        mutableState.update { it.copy(healthByProfile = it.healthByProfile + (profileId to health)) }
    }

    private fun setLoading(loading: Boolean) {
        mutableState.update { it.copy(isLoading = loading) }
    }

    private fun messageOf(
        result: AppResult.Failure,
        fallback: String
    ): ConnectionsUiEffect.ShowMessage =
        ConnectionsUiEffect.ShowMessage(result.error.message ?: fallback)
}
