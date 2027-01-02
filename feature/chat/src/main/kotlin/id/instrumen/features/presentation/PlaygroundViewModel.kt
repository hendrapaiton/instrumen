package id.instrumen.features.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.ResponseRecordStatus
import id.instrumen.features.domain.CompletionParams
import id.instrumen.features.domain.CompletionRunItem
import id.instrumen.features.domain.EmbeddingEncoding
import id.instrumen.features.domain.EmbeddingHistoryItem
import id.instrumen.features.domain.EmbeddingVectorResult
import id.instrumen.features.domain.PlaygroundRepository
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.ResponseRecordItem
import id.instrumen.features.domain.SamplingParams
import id.instrumen.features.domain.SettingsStore
import id.instrumen.features.domain.cosineSimilarity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PlaygroundSegment { COMPLETIONS, RESPONSES, EMBEDDINGS }

data class PlaygroundUiState(
    val segment: PlaygroundSegment = PlaygroundSegment.COMPLETIONS,
    val embedAvailable: Boolean = false,
    val completionInput: String = "",
    val completionOutput: String = "",
    val completionRunning: Boolean = false,
    val completionError: String? = null,
    val completionSampling: SamplingParams = SamplingParams(),
    val completionStream: Boolean = true,
    val completionRuns: List<CompletionRunItem> = emptyList(),
    val saveCompletionHistory: Boolean = false,
    val responsesInput: String = "",
    val responsesOutput: String = "",
    val responsesRunning: Boolean = false,
    val responsesError: String? = null,
    val responsesStore: Boolean = true,
    val responsesStream: Boolean = true,
    val responsesServerId: String? = null,
    val responsesStatus: ResponseRecordStatus? = null,
    val responsesMaxTokensText: String = "",
    val responsesTemperatureText: String = "",
    val responses: List<ResponseRecordItem> = emptyList(),
    val embeddingsInput: String = "",
    val embeddingFormat: EmbeddingEncoding = EmbeddingEncoding.FLOAT,
    val embeddingDimensions: Int? = null,
    val embeddingResults: List<EmbeddingVectorResult> = emptyList(),
    val embeddingsRunning: Boolean = false,
    val embeddingsError: String? = null,
    val embeddingHistory: List<EmbeddingHistoryItem> = emptyList(),
    val saveEmbeddingHistory: Boolean = false,
    val cosineLabelA: String? = null,
    val cosineLabelB: String? = null,
    val cosine: Double? = null
)

sealed interface PlaygroundUiAction {
    data class SelectSegment(val segment: PlaygroundSegment) : PlaygroundUiAction
    data class CompletionInputChanged(val text: String) : PlaygroundUiAction
    data class UpdateCompletionSampling(
        val sampling: SamplingParams,
        val stream: Boolean
    ) : PlaygroundUiAction
    data object CompletionRun : PlaygroundUiAction
    data object CompletionStop : PlaygroundUiAction
    data class ResponsesInputChanged(val text: String) : PlaygroundUiAction
    data class ResponsesStoreChanged(val store: Boolean) : PlaygroundUiAction
    data class ResponsesStreamChanged(val stream: Boolean) : PlaygroundUiAction
    data class ResponsesParamsChanged(val maxTokensText: String, val temperatureText: String) : PlaygroundUiAction
    data object ResponsesRun : PlaygroundUiAction
    data object ResponsesStop : PlaygroundUiAction
    data class ResponsesSync(val serverId: String) : PlaygroundUiAction
    data class ResponsesCancel(val serverId: String) : PlaygroundUiAction
    data class EmbeddingsInputChanged(val text: String) : PlaygroundUiAction
    data class EmbeddingsFormatChanged(val format: EmbeddingEncoding) : PlaygroundUiAction
    data class EmbeddingsDimensionsChanged(val dimensions: Int?) : PlaygroundUiAction
    data object EmbeddingsRun : PlaygroundUiAction
    data class SelectCosineVector(val slot: Int, val index: Int) : PlaygroundUiAction
    data class SelectHistoryVector(val slot: Int, val id: String) : PlaygroundUiAction
}

/**
 * ViewModel Playground P6: generasi berjalan di scope ViewModel (playground
 * sekali jalan, bukan application-scoped seperti Chat). Stop Responses
 * memanggil endpoint cancel SEBELUM koleksi stream dibatalkan.
 */
@Suppress("TooManyFunctions")
class PlaygroundViewModel(
    private val profileStore: ProfileStore,
    private val repository: PlaygroundRepository,
    private val settingsStore: SettingsStore
) : ViewModel() {

    private val mutableState = MutableStateFlow(PlaygroundUiState())
    val uiState: StateFlow<PlaygroundUiState> = mutableState.asStateFlow()

    private var activeJob: Job? = null
    private var cosineVectorA: FloatArray? = null
    private var cosineVectorB: FloatArray? = null

    init {
        viewModelScope.launch {
            combine(profileStore.observeProfiles(), profileStore.observeActiveProfileId()) { profiles, activeId ->
                profiles.firstOrNull { it.id == activeId }?.embedBaseUrl?.isNotBlank() == true
            }.collect { available ->
                mutableState.update { it.copy(embedAvailable = available) }
            }
        }
        viewModelScope.launch {
            settingsStore.observeSettings().collect { settings ->
                mutableState.update {
                    it.copy(
                        saveCompletionHistory = settings.saveCompletionHistory,
                        saveEmbeddingHistory = settings.saveEmbeddingHistory
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.observeCompletionRuns().collect { runs ->
                mutableState.update { it.copy(completionRuns = runs) }
            }
        }
        viewModelScope.launch {
            repository.observeResponses().collect { records ->
                mutableState.update { state -> state.copy(responses = records) }
            }
        }
        viewModelScope.launch {
            repository.observeEmbeddingHistory().collect { history ->
                mutableState.update { it.copy(embeddingHistory = history) }
            }
        }
        viewModelScope.launch {
            mutableState.collectLatest { state ->
                if (state.segment == PlaygroundSegment.EMBEDDINGS && !state.embedAvailable) {
                    mutableState.update { it.copy(segment = PlaygroundSegment.COMPLETIONS) }
                }
            }
        }
    }

    fun onAction(action: PlaygroundUiAction) {
        if (handleCompletionAction(action) ||
            handleResponsesAction(action) ||
            handleEmbeddingsAction(action)
        ) {
            return
        }
        when (action) {
            is PlaygroundUiAction.SelectSegment -> selectSegment(action.segment)
            else -> Unit
        }
    }

    private fun handleCompletionAction(action: PlaygroundUiAction): Boolean = when (action) {
        is PlaygroundUiAction.CompletionInputChanged -> {
            mutableState.update { it.copy(completionInput = action.text) }
            true
        }
        is PlaygroundUiAction.UpdateCompletionSampling -> {
            mutableState.update {
                it.copy(completionSampling = action.sampling, completionStream = action.stream)
            }
            true
        }
        PlaygroundUiAction.CompletionRun -> {
            runCompletion()
            true
        }
        PlaygroundUiAction.CompletionStop -> {
            activeJob?.cancel()
            true
        }
        else -> false
    }

    private fun handleResponsesAction(action: PlaygroundUiAction): Boolean = when (action) {
        is PlaygroundUiAction.ResponsesInputChanged -> {
            mutableState.update { it.copy(responsesInput = action.text) }
            true
        }
        is PlaygroundUiAction.ResponsesStoreChanged -> {
            mutableState.update { it.copy(responsesStore = action.store) }
            true
        }
        is PlaygroundUiAction.ResponsesStreamChanged -> {
            mutableState.update { it.copy(responsesStream = action.stream) }
            true
        }
        is PlaygroundUiAction.ResponsesParamsChanged -> {
            mutableState.update {
                it.copy(
                    responsesMaxTokensText = action.maxTokensText,
                    responsesTemperatureText = action.temperatureText
                )
            }
            true
        }
        PlaygroundUiAction.ResponsesRun -> {
            runResponses()
            true
        }
        PlaygroundUiAction.ResponsesStop -> {
            stopResponses()
            true
        }
        is PlaygroundUiAction.ResponsesSync -> {
            syncResponse(action.serverId)
            true
        }
        is PlaygroundUiAction.ResponsesCancel -> {
            cancelResponse(action.serverId)
            true
        }
        else -> false
    }

    private fun handleEmbeddingsAction(action: PlaygroundUiAction): Boolean = when (action) {
        is PlaygroundUiAction.EmbeddingsInputChanged -> {
            mutableState.update { it.copy(embeddingsInput = action.text) }
            true
        }
        is PlaygroundUiAction.EmbeddingsFormatChanged -> {
            mutableState.update { it.copy(embeddingFormat = action.format) }
            true
        }
        is PlaygroundUiAction.EmbeddingsDimensionsChanged -> {
            mutableState.update { it.copy(embeddingDimensions = action.dimensions) }
            true
        }
        PlaygroundUiAction.EmbeddingsRun -> {
            runEmbeddings()
            true
        }
        is PlaygroundUiAction.SelectCosineVector -> {
            selectCosineVector(action.slot, action.index)
            true
        }
        is PlaygroundUiAction.SelectHistoryVector -> {
            selectHistoryVector(action.slot, action.id)
            true
        }
        else -> false
    }

    private fun selectSegment(segment: PlaygroundSegment) {
        if (segment != PlaygroundSegment.EMBEDDINGS || mutableState.value.embedAvailable) {
            mutableState.update { it.copy(segment = segment) }
        }
    }

    private fun runCompletion() {
        if (activeJob?.isActive == true) return
        val state = mutableState.value
        val params = CompletionParams(
            promptLines = state.completionInput.lines(),
            sampling = state.completionSampling,
            stream = state.completionStream,
            saveHistory = state.saveCompletionHistory
        )
        activeJob = viewModelScope.launch {
            mutableState.update { it.copy(completionRunning = true, completionError = null, completionOutput = "") }
            try {
                if (params.stream) {
                    repository.streamCompletion(params).collect { update ->
                        when (update) {
                            is AppResult.Success ->
                                mutableState.update { it.copy(completionOutput = update.value.text) }
                            is AppResult.Failure -> mutableState.update {
                                it.copy(completionRunning = false, completionError = update.error.message)
                            }
                        }
                    }
                } else {
                    when (val result = repository.createCompletion(params)) {
                        is AppResult.Success ->
                            mutableState.update { it.copy(completionOutput = result.value.outputText) }
                        is AppResult.Failure -> mutableState.update {
                            it.copy(completionError = result.error.message)
                        }
                    }
                }
            } finally {
                mutableState.update { it.copy(completionRunning = false) }
            }
        }
    }

    private fun runResponses() {
        if (activeJob?.isActive == true) return
        val state = mutableState.value
        val maxTokens = state.responsesMaxTokensText.toIntOrNull()
        val temperature = state.responsesTemperatureText.toFloatOrNull()
        activeJob = viewModelScope.launch {
            resetResponsesState()
            try {
                if (state.responsesStream) {
                    repository.streamResponse(
                        input = state.responsesInput,
                        store = state.responsesStore,
                        maxOutputTokens = maxTokens,
                        temperature = temperature,
                        onRecordId = { id -> mutableState.update { it.copy(responsesServerId = id) } }
                    ).collect { update ->
                        when (update) {
                            is AppResult.Success -> mutableState.update {
                                it.copy(
                                    responsesOutput = update.value.text,
                                    responsesStatus = update.value.status,
                                    responsesServerId = update.value.serverId ?: it.responsesServerId
                                )
                            }
                            is AppResult.Failure -> mutableState.update {
                                it.copy(responsesRunning = false, responsesError = update.error.message)
                            }
                        }
                    }
                } else {
                    when (
                        val result = repository.createResponse(
                            state.responsesInput,
                            state.responsesStore,
                            maxTokens,
                            temperature
                        )
                    ) {
                        is AppResult.Success -> mutableState.update {
                            it.copy(
                                responsesOutput = result.value.outputText,
                                responsesStatus = result.value.status,
                                responsesServerId = result.value.id
                            )
                        }
                        is AppResult.Failure -> mutableState.update {
                            it.copy(responsesError = result.error.message)
                        }
                    }
                }
            } finally {
                mutableState.update { it.copy(responsesRunning = false) }
            }
        }
    }

    private fun resetResponsesState() {
        mutableState.update {
            it.copy(
                responsesRunning = true,
                responsesError = null,
                responsesOutput = "",
                responsesServerId = null,
                responsesStatus = null
            )
        }
    }

    private fun stopResponses() {
        val serverId = mutableState.value.responsesServerId
        val job = activeJob
        viewModelScope.launch {
            if (serverId != null) {
                repository.cancelResponse(serverId)
            }
            job?.cancel()
        }
    }

    private fun syncResponse(serverId: String) {
        viewModelScope.launch {
            when (val result = repository.syncResponse(serverId)) {
                is AppResult.Success -> Unit
                is AppResult.Failure -> mutableState.update { it.copy(responsesError = result.error.message) }
            }
        }
    }

    private fun cancelResponse(serverId: String) {
        viewModelScope.launch {
            when (val result = repository.cancelResponse(serverId)) {
                is AppResult.Success -> Unit
                is AppResult.Failure -> mutableState.update { it.copy(responsesError = result.error.message) }
            }
        }
    }

    private fun runEmbeddings() {
        if (activeJob?.isActive == true) return
        val state = mutableState.value
        val inputs = state.embeddingsInput.lines().filter { it.isNotBlank() }
        activeJob = viewModelScope.launch {
            mutableState.update { it.copy(embeddingsRunning = true, embeddingsError = null, cosine = null) }
            cosineVectorA = null
            cosineVectorB = null
            try {
                when (
                    val result = repository.createEmbeddings(
                        inputs = inputs,
                        format = state.embeddingFormat,
                        dimensions = state.embeddingDimensions,
                        saveHistory = state.saveEmbeddingHistory
                    )
                ) {
                    is AppResult.Success -> mutableState.update {
                        it.copy(
                            embeddingResults = result.value,
                            cosineLabelA = null,
                            cosineLabelB = null
                        )
                    }
                    is AppResult.Failure -> mutableState.update { it.copy(embeddingsError = result.error.message) }
                }
            } finally {
                mutableState.update { it.copy(embeddingsRunning = false) }
            }
        }
    }

    private fun selectCosineVector(slot: Int, index: Int) {
        val result = mutableState.value.embeddingResults.getOrNull(index) ?: return
        setCosineVector(slot, result.vector, result.inputText)
    }

    private fun selectHistoryVector(slot: Int, id: String) {
        viewModelScope.launch {
            val item = mutableState.value.embeddingHistory.firstOrNull { it.id == id } ?: return@launch
            val vector = repository.embeddingVector(id) ?: return@launch
            setCosineVector(slot, vector, item.inputText)
        }
    }

    private fun setCosineVector(slot: Int, vector: FloatArray, label: String) {
        if (slot == 0) {
            cosineVectorA = vector
        } else {
            cosineVectorB = vector
        }
        val a = cosineVectorA
        val b = cosineVectorB
        mutableState.update {
            it.copy(
                cosineLabelA = if (slot == 0) label else it.cosineLabelA,
                cosineLabelB = if (slot == 1) label else it.cosineLabelB,
                cosine = if (a != null && b != null) cosineSimilarity(a, b) else it.cosine
            )
        }
    }
}
