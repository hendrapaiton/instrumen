package id.instrumen.features

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.features.domain.MetricLine
import id.instrumen.features.domain.PlaygroundRepository
import id.instrumen.features.domain.SettingsItem
import id.instrumen.features.domain.SettingsStore
import id.instrumen.features.presentation.SettingsUiAction
import id.instrumen.features.presentation.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

private class FakeSettingsStore : SettingsStore {
    val settings = MutableStateFlow(SettingsItem(developerMetricsEnabled = true))

    override fun observeSettings(): Flow<SettingsItem> = settings
    override suspend fun setThemeMode(themeMode: String): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setSaveEmbeddingHistory(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setSaveCompletionHistory(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setUsageRetentionDays(days: Int): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setResponseRetentionDays(days: Int): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setDeveloperMetricsEnabled(enabled: Boolean): AppResult<Unit> {
        settings.value = settings.value.copy(developerMetricsEnabled = enabled)
        return AppResult.Success(Unit)
    }
    override suspend fun setOnboardingCompleted(completed: Boolean): AppResult<Unit> = AppResult.Success(Unit)
    var wipeCalls = 0
    var wipeResult: AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun wipeAllData(): AppResult<Unit> {
        wipeCalls++
        return wipeResult
    }
}

private class FakePlaygroundRepository(var metricsResult: AppResult<List<MetricLine>>) : PlaygroundRepository {
    var fetchCount = 0

    override suspend fun fetchMetrics(): AppResult<List<MetricLine>> {
        fetchCount++
        return metricsResult
    }

    override fun observeCompletionRuns(): Flow<List<id.instrumen.features.domain.CompletionRunItem>> =
        kotlinx.coroutines.flow.flowOf(emptyList())

    override suspend fun createCompletion(
        params: id.instrumen.features.domain.CompletionParams
    ): AppResult<id.instrumen.features.domain.CompletionRunItem> =
        AppResult.Failure(AppError(kind = AppError.Kind.VALIDATION, message = "stub"))

    override fun streamCompletion(
        params: id.instrumen.features.domain.CompletionParams
    ): Flow<AppResult<id.instrumen.features.domain.CompletionProgress>> =
        kotlinx.coroutines.flow.emptyFlow()

    override suspend fun createEmbeddings(
        inputs: List<String>,
        format: id.instrumen.features.domain.EmbeddingEncoding,
        dimensions: Int?,
        saveHistory: Boolean
    ): AppResult<List<id.instrumen.features.domain.EmbeddingVectorResult>> =
        AppResult.Failure(AppError(kind = AppError.Kind.VALIDATION, message = "stub"))

    override fun observeEmbeddingHistory(): Flow<List<id.instrumen.features.domain.EmbeddingHistoryItem>> =
        kotlinx.coroutines.flow.emptyFlow()

    override suspend fun embeddingVector(id: String): FloatArray? = null

    override fun observeResponses(): Flow<List<id.instrumen.features.domain.ResponseRecordItem>> =
        kotlinx.coroutines.flow.emptyFlow()

    override suspend fun createResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?
    ): AppResult<id.instrumen.features.domain.ResponseRecordItem> =
        AppResult.Failure(AppError(kind = AppError.Kind.VALIDATION, message = "stub"))

    override fun streamResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?,
        onRecordId: (String) -> Unit
    ): Flow<AppResult<id.instrumen.features.domain.ResponseProgress>> =
        kotlinx.coroutines.flow.emptyFlow()

    override suspend fun cancelResponse(serverId: String): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun syncResponse(
        serverId: String
    ): AppResult<id.instrumen.features.domain.ResponseRecordItem> =
        AppResult.Failure(AppError(kind = AppError.Kind.VALIDATION, message = "stub"))
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsDiagnosticsTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun loadMetricsSuccessFillsState() = runTest(dispatcher) {
        val fake = FakePlaygroundRepository(
            AppResult.Success(listOf(MetricLine("orkestra_requests_total", null, 42.0)))
        )
        val viewModel = SettingsViewModel(FakeSettingsStore(), fake)
        advanceUntilIdle()
        assertEquals(emptyList<MetricLine>(), viewModel.uiState.value.metrics)

        viewModel.onAction(SettingsUiAction.LoadMetrics)
        advanceUntilIdle()

        assertEquals(1, fake.fetchCount)
        assertEquals(listOf(MetricLine("orkestra_requests_total", null, 42.0)), viewModel.uiState.value.metrics)
        assertNull(viewModel.uiState.value.metricsError)
    }

    @Test
    fun loadMetricsFailureSetsError() = runTest(dispatcher) {
        val fake = FakePlaygroundRepository(
            AppResult.Failure(
                AppError(kind = AppError.Kind.NETWORK, message = "jaringan tidak terjangkau")
            )
        )
        val viewModel = SettingsViewModel(FakeSettingsStore(), fake)
        advanceUntilIdle()

        viewModel.onAction(SettingsUiAction.LoadMetrics)
        advanceUntilIdle()

        assertEquals("jaringan tidak terjangkau", viewModel.uiState.value.metricsError)
    }

    @Test
    fun wipeAllDataRequiresConfirmationThenCallsStore() = runTest(dispatcher) {
        val store = FakeSettingsStore()
        val viewModel = SettingsViewModel(store, FakePlaygroundRepository(AppResult.Success(emptyList())))
        advanceUntilIdle()

        viewModel.onAction(SettingsUiAction.RequestWipeAllData)
        advanceUntilIdle()
        assertEquals(0, store.wipeCalls)
        assertTrue(viewModel.uiState.value.wipeConfirmPending)

        viewModel.onAction(SettingsUiAction.ConfirmWipeAllData)
        advanceUntilIdle()
        assertEquals(1, store.wipeCalls)
        assertFalse(viewModel.uiState.value.wipeConfirmPending)
        assertNull(viewModel.uiState.value.wipeError)
    }

    @Test
    fun wipeAllDataFailureSurfacesErrorAndClearsConfirmation() = runTest(dispatcher) {
        val store = FakeSettingsStore().apply {
            wipeResult = AppResult.Failure(
                AppError(kind = AppError.Kind.NETWORK, message = "gagal menghapus data")
            )
        }
        val viewModel = SettingsViewModel(store, FakePlaygroundRepository(AppResult.Success(emptyList())))
        advanceUntilIdle()
        viewModel.onAction(SettingsUiAction.RequestWipeAllData)
        viewModel.onAction(SettingsUiAction.ConfirmWipeAllData)
        advanceUntilIdle()

        assertEquals("gagal menghapus data", viewModel.uiState.value.wipeError)
        assertFalse(viewModel.uiState.value.wipeConfirmPending)
    }
}
