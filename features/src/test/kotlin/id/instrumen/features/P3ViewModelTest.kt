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
import id.instrumen.features.presentation.ConnectionsUiAction
import id.instrumen.features.presentation.ConnectionsUiEffect
import id.instrumen.features.presentation.ConnectionsViewModel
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

private class FakeTester(var keyResult: AppResult<KeyTestResult>) : ConnectionTester {
    var testKeyCalls = 0

    override suspend fun testConnection(chatBaseUrl: String): AppResult<ConnectionHealth> =
        AppResult.Success(ConnectionHealth(reachable = true, ready = true, readyModel = "pinned"))

    override suspend fun testKey(
        chatBaseUrl: String,
        token: String
    ): AppResult<KeyTestResult> {
        testKeyCalls++
        return keyResult
    }
}

private class FakeSaver : CredentialSaver {
    val savedSecrets = mutableListOf<String>()

    override suspend fun saveApiKey(
        profileId: String,
        secret: String
    ): AppResult<CredentialItem> {
        savedSecrets += secret
        return AppResult.Success(
            CredentialItem(
                id = "cred-1",
                profileId = profileId,
                label = "API key",
                keyPrefix = secret.substringBefore("."),
                status = CredentialStatus.ACTIVE
            )
        )
    }

    override suspend fun deleteCredential(id: String): AppResult<Unit> = AppResult.Success(Unit)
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
class P3ViewModelTest {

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
    fun addKeyValidFormatSavesAfterOkTest() = runTest(dispatcher) {
        val tester = FakeTester(AppResult.Success(KeyTestResult.OK))
        val saver = FakeSaver()
        val useCase = AddApiKeyUseCase(tester, saver)
        val result = useCase(profile(), "  $VALID_KEY\n")
        val outcome = (result as AppResult.Success).value
        assertFalse(outcome.chatOnlyScope)
        assertEquals(listOf(VALID_KEY), saver.savedSecrets)
        assertEquals(1, tester.testKeyCalls)
    }

    @Test
    fun addKeyInvalidFormatNeverTouchesNetworkOrSaver() = runTest(dispatcher) {
        val tester = FakeTester(AppResult.Success(KeyTestResult.OK))
        val saver = FakeSaver()
        val useCase = AddApiKeyUseCase(tester, saver)
        val invalidKeys = listOf(
            "llm_prod_a1b2c3d4." + "A".repeat(43),
            "llm_test_a1b2c3d4.short",
            "llm_test_a1b2c3d4.${"A".repeat(21)} ${"A".repeat(21)}",
            "bukan-key"
        )
        invalidKeys.forEach { raw ->
            val result = useCase(profile(), raw)
            assertEquals("invalid_key_format", (result as AppResult.Failure).error.errorCode)
        }
        assertEquals(0, tester.testKeyCalls)
        assertTrue(saver.savedSecrets.isEmpty())
    }

    @Test
    fun addKey403SavesAsChatOnlyAnd401DoesNotSave() = runTest(dispatcher) {
        val saver403 = FakeSaver()
        val chatOnly = AddApiKeyUseCase(
            FakeTester(AppResult.Success(KeyTestResult.CHAT_ONLY_SCOPE)), saver403
        )(profile(), VALID_KEY)
        assertTrue((chatOnly as AppResult.Success).value.chatOnlyScope)
        assertEquals(1, saver403.savedSecrets.size)

        val saver401 = FakeSaver()
        val rejected = AddApiKeyUseCase(
            FakeTester(failure(AppError.Kind.CREDENTIALS, "invalid_api_key")), saver401
        )(profile(), VALID_KEY)
        assertEquals(AppError.Kind.CREDENTIALS, (rejected as AppResult.Failure).error.kind)
        assertTrue(saver401.savedSecrets.isEmpty())
    }

    @Test
    fun connectionsViewModelCreateSubmitAndDeleteFlow() = runTest(dispatcher) {
        val store = FakeProfileStore()
        val saver = FakeSaver()
        val tester = FakeTester(AppResult.Success(KeyTestResult.OK))
        val clock = Clock { 1000L }
        val viewModel = ConnectionsViewModel(
            profileStore = store,
            credentialSaver = saver,
            testConnection = TestConnectionUseCase(tester, store, clock),
            addApiKey = AddApiKeyUseCase(tester, saver),
            deleteProfile = DeleteProfileUseCase(store)
        )
        val effects = mutableListOf<ConnectionsUiEffect>()
        val collectJob = launch { viewModel.effects.collect { effects += it } }

        viewModel.onAction(
            ConnectionsUiAction.CreateProfile("Studio", "http://10.0.2.2:3000", null, AuthMode.API_KEY)
        )
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.profiles.size)
        val created = viewModel.uiState.value.profiles.single()

        viewModel.onAction(ConnectionsUiAction.SubmitKey(created, VALID_KEY))
        advanceUntilIdle()
        assertEquals(listOf(VALID_KEY), saver.savedSecrets)
        assertTrue(effects.toString(), effects.any { it is ConnectionsUiEffect.ShowMessage })

        viewModel.onAction(ConnectionsUiAction.SubmitKey(created, "key-salah-format"))
        advanceUntilIdle()
        assertEquals(listOf(VALID_KEY), saver.savedSecrets)

        viewModel.onAction(ConnectionsUiAction.DeleteProfile(created.id))
        advanceUntilIdle()
        assertEquals(created.id, store.deletedId)
        assertTrue(viewModel.uiState.value.profiles.isEmpty())
        collectJob.cancel()
    }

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
