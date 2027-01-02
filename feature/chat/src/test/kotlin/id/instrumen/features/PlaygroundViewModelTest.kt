package id.instrumen.features

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.AuthMode
import id.instrumen.core.model.HealthStatus
import id.instrumen.core.model.ResponseRecordStatus
import id.instrumen.features.domain.CompletionParams
import id.instrumen.features.domain.CompletionProgress
import id.instrumen.features.domain.CompletionRunItem
import id.instrumen.features.domain.ConnectionHealth
import id.instrumen.features.domain.CredentialItem
import id.instrumen.features.domain.EmbeddingEncoding
import id.instrumen.features.domain.EmbeddingHistoryItem
import id.instrumen.features.domain.EmbeddingVectorResult
import id.instrumen.features.domain.MetricLine
import id.instrumen.features.domain.PlaygroundRepository
import id.instrumen.features.domain.ProfileItem
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.ResponseProgress
import id.instrumen.features.domain.ResponseRecordItem
import id.instrumen.features.domain.SettingsItem
import id.instrumen.features.domain.SettingsStore
import id.instrumen.features.presentation.PlaygroundUiAction
import id.instrumen.features.presentation.PlaygroundViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakePgProfileStore : ProfileStore {
    val profiles = MutableStateFlow<List<ProfileItem>>(emptyList())
    val activeId = MutableStateFlow<String?>(null)

    override fun observeProfiles(): Flow<List<ProfileItem>> = profiles
    override fun observeActiveProfileId(): Flow<String?> = activeId
    override fun observeCredentials(profileId: String): Flow<List<CredentialItem>> = flowOf(emptyList())
    override suspend fun createProfile(
        name: String,
        chatBaseUrl: String,
        embedBaseUrl: String?,
        authMode: AuthMode
    ): AppResult<ProfileItem> = AppResult.Failure(AppError(AppError.Kind.VALIDATION))
    override suspend fun deleteProfile(id: String): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setActiveProfile(id: String): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun recordHealth(
        profileId: String,
        health: ConnectionHealth,
        connectedAt: Long?
    ): AppResult<Unit> = AppResult.Success(Unit)
}

private class FakePgSettingsStore(initial: SettingsItem = SettingsItem()) : SettingsStore {
    val settings = MutableStateFlow(initial)

    override fun observeSettings(): Flow<SettingsItem> = settings
    override suspend fun setThemeMode(themeMode: String): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setSaveEmbeddingHistory(enabled: Boolean): AppResult<Unit> {
        settings.value = settings.value.copy(saveEmbeddingHistory = enabled)
        return AppResult.Success(Unit)
    }
    override suspend fun setSaveCompletionHistory(enabled: Boolean): AppResult<Unit> {
        settings.value = settings.value.copy(saveCompletionHistory = enabled)
        return AppResult.Success(Unit)
    }
    override suspend fun setUsageRetentionDays(days: Int): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setResponseRetentionDays(days: Int): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setDeveloperMetricsEnabled(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setOnboardingCompleted(completed: Boolean): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun wipeAllData(): AppResult<Unit> = AppResult.Success(Unit)
}

private class FakePgRepository : PlaygroundRepository {
    val events = mutableListOf<String>()
    var streamProgress: List<CompletionProgress> = emptyList()
    var responseEvents: List<ResponseProgress> = emptyList()
    var responseIdToReport: String? = null
    var embeddingsResult: List<EmbeddingVectorResult> = emptyList()
    var historyVectors: Map<String, FloatArray> = emptyMap()
    val completionRuns = MutableStateFlow<List<CompletionRunItem>>(emptyList())
    val embeddingHistory = MutableStateFlow<List<EmbeddingHistoryItem>>(emptyList())
    val responses = MutableStateFlow<List<ResponseRecordItem>>(emptyList())
    var lastCompletionParams: CompletionParams? = null

    override suspend fun fetchMetrics(): AppResult<List<MetricLine>> = AppResult.Success(emptyList())

    override fun observeCompletionRuns(): Flow<List<CompletionRunItem>> = completionRuns

    override suspend fun createCompletion(params: CompletionParams): AppResult<CompletionRunItem> {
        lastCompletionParams = params
        return AppResult.Success(
            CompletionRunItem(
                "run-1",
                params.promptLines.joinToString("\n"),
                "Halo!",
                null,
                id.instrumen.core.model.CompletionRunStatus.COMPLETE,
                null,
                null,
                1L
            )
        )
    }

    var hangCompletionStream = false

    override fun streamCompletion(params: CompletionParams): Flow<AppResult<CompletionProgress>> = flow {
        lastCompletionParams = params
        try {
            streamProgress.forEach { emit(AppResult.Success(it)) }
            if (hangCompletionStream) kotlinx.coroutines.awaitCancellation()
        } finally {
            events += "completion-stream-cancelled"
        }
    }

    override fun observeResponses(): Flow<List<ResponseRecordItem>> = responses

    override suspend fun createResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?
    ): AppResult<ResponseRecordItem> = AppResult.Failure(AppError(AppError.Kind.VALIDATION, message = "stub"))

    override fun streamResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?,
        onRecordId: (String) -> Unit
    ): Flow<AppResult<ResponseProgress>> = flow {
        try {
            responseIdToReport?.let(onRecordId)
            responseEvents.forEach { emit(AppResult.Success(it)) }
            kotlinx.coroutines.awaitCancellation()
        } finally {
            events += "response-stream-cancelled"
        }
    }

    override suspend fun cancelResponse(serverId: String): AppResult<Unit> {
        events += "cancel:$serverId"
        return AppResult.Success(Unit)
    }

    override suspend fun syncResponse(serverId: String): AppResult<ResponseRecordItem> =
        AppResult.Failure(AppError(AppError.Kind.VALIDATION, message = "stub"))

    override fun observeEmbeddingHistory(): Flow<List<EmbeddingHistoryItem>> = embeddingHistory

    override suspend fun embeddingVector(id: String): FloatArray? = historyVectors[id]

    override suspend fun createEmbeddings(
        inputs: List<String>,
        format: EmbeddingEncoding,
        dimensions: Int?,
        saveHistory: Boolean
    ): AppResult<List<EmbeddingVectorResult>> = AppResult.Success(embeddingsResult)
}

private fun profile(embedBaseUrl: String?) = ProfileItem(
    id = "prof-1",
    name = "Studio",
    chatBaseUrl = "http://10.0.2.2:3000",
    embedBaseUrl = embedBaseUrl,
    authMode = AuthMode.API_KEY,
    defaultModel = "pinned",
    defaultEmbedModel = "pinned-embed",
    lastHealth = HealthStatus.OK,
    lastReadyModel = "pinned",
    lastConnectedAt = 1L
)

@OptIn(ExperimentalCoroutinesApi::class)
class PlaygroundViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        profiles: FakePgProfileStore,
        repository: FakePgRepository,
        settings: FakePgSettingsStore = FakePgSettingsStore()
    ): PlaygroundViewModel = PlaygroundViewModel(profiles, repository, settings)

    @Test
    fun embedAvailableFollowsActiveProfile() = runTest(dispatcher) {
        val profiles = FakePgProfileStore().apply {
            this.profiles.value = listOf(
                profile(embedBaseUrl = null),
                profile(embedBaseUrl = "http://10.0.2.2:3001").copy(id = "prof-2")
            )
            activeId.value = "prof-1"
        }
        val vm = viewModel(profiles, FakePgRepository())
        advanceUntilIdle()
        assertFalse(vm.uiState.value.embedAvailable)

        profiles.activeId.value = "prof-2"
        advanceUntilIdle()
        assertTrue(vm.uiState.value.embedAvailable)
    }

    @Test
    fun completionStreamAccumulatesIntoState() = runTest(dispatcher) {
        val repository = FakePgRepository().apply {
            streamProgress = listOf(
                CompletionProgress("Ha", finished = false),
                CompletionProgress("Halo", finished = true)
            )
        }
        val profiles = FakePgProfileStore().apply {
            this.profiles.value = listOf(profile(embedBaseUrl = null))
            activeId.value = "prof-1"
        }
        val vm = viewModel(profiles, repository)
        advanceUntilIdle()
        vm.onAction(PlaygroundUiAction.CompletionInputChanged("halo"))
        vm.onAction(PlaygroundUiAction.CompletionRun)
        advanceUntilIdle()

        assertEquals("Halo", vm.uiState.value.completionOutput)
        assertFalse(vm.uiState.value.completionRunning)
        assertEquals(listOf("halo"), repository.lastCompletionParams?.promptLines)
    }

    @Test
    fun completionStopClearsRunningFlag() = runTest(dispatcher) {
        val repository = FakePgRepository().apply {
            streamProgress = listOf(CompletionProgress("sebagian", finished = false))
            hangCompletionStream = true
        }
        val profiles = FakePgProfileStore().apply {
            this.profiles.value = listOf(profile(embedBaseUrl = null))
            activeId.value = "prof-1"
        }
        val vm = viewModel(profiles, repository)
        advanceUntilIdle()
        vm.onAction(PlaygroundUiAction.CompletionInputChanged("halo"))
        vm.onAction(PlaygroundUiAction.CompletionRun)
        testScheduler.runCurrent()
        assertTrue(vm.uiState.value.completionRunning)

        vm.onAction(PlaygroundUiAction.CompletionStop)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.completionRunning)
    }

    @Test
    fun responsesStopAfterIdCancelsEndpointBeforeCancellingStream() = runTest(dispatcher) {
        val repository = FakePgRepository().apply {
            responseIdToReport = "resp_1"
            responseEvents = listOf(ResponseProgress("resp_1", "Ha", ResponseRecordStatus.IN_PROGRESS))
        }
        val profiles = FakePgProfileStore().apply {
            this.profiles.value = listOf(profile(embedBaseUrl = null))
            activeId.value = "prof-1"
        }
        val vm = viewModel(profiles, repository)
        advanceUntilIdle()
        vm.onAction(PlaygroundUiAction.ResponsesInputChanged("halo"))
        vm.onAction(PlaygroundUiAction.ResponsesRun)
        testScheduler.runCurrent()

        vm.onAction(PlaygroundUiAction.ResponsesStop)
        advanceUntilIdle()

        assertEquals(listOf("cancel:resp_1", "response-stream-cancelled"), repository.events)
    }

    @Test
    fun responsesStopBeforeIdDoesNotCallCancelEndpoint() = runTest(dispatcher) {
        val repository = FakePgRepository().apply {
            responseIdToReport = null
            responseEvents = listOf(ResponseProgress(null, "", null))
        }
        val profiles = FakePgProfileStore().apply {
            this.profiles.value = listOf(profile(embedBaseUrl = null))
            activeId.value = "prof-1"
        }
        val vm = viewModel(profiles, repository)
        advanceUntilIdle()
        vm.onAction(PlaygroundUiAction.ResponsesInputChanged("halo"))
        vm.onAction(PlaygroundUiAction.ResponsesRun)
        testScheduler.runCurrent()

        vm.onAction(PlaygroundUiAction.ResponsesStop)
        advanceUntilIdle()

        assertTrue(repository.events.none { it.startsWith("cancel:") })
    }

    @Test
    fun embeddingsRunAndCosineSelectionWork() = runTest(dispatcher) {
        val repository = FakePgRepository().apply {
            embeddingsResult = listOf(
                EmbeddingVectorResult("satu", floatArrayOf(1f, 0f), 2),
                EmbeddingVectorResult("dua", floatArrayOf(0f, 1f), 2),
                EmbeddingVectorResult("nol", floatArrayOf(0f, 0f), 2)
            )
        }
        val profiles = FakePgProfileStore().apply {
            this.profiles.value = listOf(profile(embedBaseUrl = "http://10.0.2.2:3001"))
            activeId.value = "prof-1"
        }
        val vm = viewModel(profiles, repository)
        advanceUntilIdle()
        vm.onAction(PlaygroundUiAction.EmbeddingsInputChanged("satu\ndua\nnol"))
        vm.onAction(PlaygroundUiAction.EmbeddingsRun)
        advanceUntilIdle()
        assertEquals(3, vm.uiState.value.embeddingResults.size)

        vm.onAction(PlaygroundUiAction.SelectCosineVector(slot = 0, index = 0))
        vm.onAction(PlaygroundUiAction.SelectCosineVector(slot = 1, index = 2))
        advanceUntilIdle()
        assertNull(vm.uiState.value.cosine)

        vm.onAction(PlaygroundUiAction.SelectCosineVector(slot = 1, index = 1))
        advanceUntilIdle()
        assertEquals(0.0, vm.uiState.value.cosine!!, 1e-6)
    }
}
