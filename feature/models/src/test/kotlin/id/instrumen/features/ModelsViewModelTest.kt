package id.instrumen.features

import id.instrumen.core.common.Clock
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.AuthMode
import id.instrumen.core.model.CredentialStatus
import id.instrumen.core.model.HealthStatus
import id.instrumen.features.domain.AddApiKeyUseCase
import id.instrumen.features.domain.ConnectionHealth
import id.instrumen.features.domain.ConnectionTester
import id.instrumen.features.domain.CredentialItem
import id.instrumen.features.domain.CredentialSaver
import id.instrumen.features.domain.DeleteProfileUseCase
import id.instrumen.features.domain.KeyTestResult
import id.instrumen.features.domain.LoadModelsUseCase
import id.instrumen.features.domain.ModelItem
import id.instrumen.features.domain.ModelsStore
import id.instrumen.features.domain.ProfileItem
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.TestConnectionUseCase
import id.instrumen.features.presentation.ModelsUiAction
import id.instrumen.features.presentation.ModelsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private val VALID_KEY = "llm_test_a1b2c3d4." + "A".repeat(43)

private class FakeProfileStore : ProfileStore {
    val profiles = MutableStateFlow<List<ProfileItem>>(emptyList())
    val activeId = MutableStateFlow<String?>(null)
    val credentials = MutableStateFlow<List<CredentialItem>>(emptyList())
    var deletedId: String? = null
    var recordedHealth: ConnectionHealth? = null

    override fun observeProfiles(): Flow<List<ProfileItem>> = profiles
    override fun observeActiveProfileId(): Flow<String?> = activeId
    override fun observeCredentials(profileId: String): Flow<List<CredentialItem>> = credentials

    override suspend fun createProfile(
        name: String,
        chatBaseUrl: String,
        embedBaseUrl: String?,
        authMode: AuthMode
    ): AppResult<ProfileItem> {
        val item = ProfileItem(
            id = "prof-" + name,
            name = name,
            chatBaseUrl = chatBaseUrl,
            embedBaseUrl = embedBaseUrl,
            authMode = authMode,
            defaultModel = null,
            defaultEmbedModel = null,
            lastHealth = HealthStatus.UNKNOWN,
            lastReadyModel = null,
            lastConnectedAt = null
        )
        profiles.value = profiles.value + item
        activeId.value = item.id
        return AppResult.Success(item)
    }

    override suspend fun deleteProfile(id: String): AppResult<Unit> {
        deletedId = id
        profiles.value = profiles.value.filterNot { it.id == id }
        return AppResult.Success(Unit)
    }

    override suspend fun setActiveProfile(id: String): AppResult<Unit> {
        activeId.value = id
        return AppResult.Success(Unit)
    }

    override suspend fun recordHealth(
        profileId: String,
        health: ConnectionHealth,
        connectedAt: Long?
    ): AppResult<Unit> {
        recordedHealth = health
        return AppResult.Success(Unit)
    }
}

private class FakeModelsStore : ModelsStore {
    val models = MutableStateFlow<List<ModelItem>>(emptyList())
    var refreshCalls = 0
    var selectedDefault: String? = null

    override fun observeModels(profileId: String): Flow<List<ModelItem>> = models

    override suspend fun refreshModels(
        profileId: String,
        force: Boolean
    ): AppResult<List<ModelItem>> {
        refreshCalls++
        val fetched = listOf(
            ModelItem("pinned", "model", "orkestra", 0L, 1000L, isDefault = true)
        )
        models.value = fetched
        return AppResult.Success(fetched)
    }

    override suspend fun selectDefault(
        profileId: String,
        modelId: String
    ): AppResult<Unit> {
        selectedDefault = modelId
        return AppResult.Success(Unit)
    }
}

private fun profile(id: String = "prof-1") = ProfileItem(
    id = id,
    name = "Studio",
    chatBaseUrl = "http://10.0.2.2:3000",
    embedBaseUrl = null,
    authMode = AuthMode.API_KEY,
    defaultModel = "pinned",
    defaultEmbedModel = null,
    lastHealth = HealthStatus.UNKNOWN,
    lastReadyModel = null,
    lastConnectedAt = null
)
@OptIn(ExperimentalCoroutinesApi::class)
class ModelsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun failure(kind: AppError.Kind, code: String) = AppResult.Failure(
        AppError(kind = kind, message = "error-$code", errorCode = code)
    )
    @Test
    fun modelsViewModelRefreshAndSelectDefault() = runTest(dispatcher) {
        val store = FakeProfileStore().apply { profiles.value = listOf(profile()) }
        val modelsStore = FakeModelsStore()
        val viewModel = ModelsViewModel(store, modelsStore, LoadModelsUseCase(modelsStore))
        advanceUntilIdle()

        viewModel.onAction(ModelsUiAction.Refresh(force = true))
        advanceUntilIdle()
        assertEquals(listOf("pinned"), viewModel.uiState.value.models.map { it.modelId })
        assertEquals(1, modelsStore.refreshCalls)

        viewModel.onAction(ModelsUiAction.SelectDefault("pinned"))
        advanceUntilIdle()
        assertEquals("pinned", modelsStore.selectedDefault)
    }
}
