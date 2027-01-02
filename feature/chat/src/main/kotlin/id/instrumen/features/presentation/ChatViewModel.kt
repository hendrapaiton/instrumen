package id.instrumen.features.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.MessageRole
import id.instrumen.features.domain.ChatMessageItem
import id.instrumen.features.domain.ChatRepository
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.GenerationController
import id.instrumen.features.domain.GenerationPhase
import id.instrumen.features.domain.GenerationSnapshot
import id.instrumen.features.domain.OutputMode
import id.instrumen.features.domain.ProfileItem
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.SamplingParams
import id.instrumen.features.domain.ToolChoiceMode
import id.instrumen.features.domain.ToolDefinitionItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatUiState(
    val profiles: List<ProfileItem> = emptyList(),
    val activeProfileId: String? = null,
    val conversations: List<id.instrumen.features.domain.ConversationItem> = emptyList(),
    val selectedConversationId: String? = null,
    val messages: List<ChatMessageItem> = emptyList(),
    val input: String = "",
    val sampling: SamplingParams = SamplingParams(),
    val stream: Boolean = true,
    val includeUsage: Boolean = true,
    val generation: GenerationSnapshot? = null,
    val showSamplingPanel: Boolean = false,
    val showOutputPanel: Boolean = false,
    val showToolsPanel: Boolean = false,
    val outputMode: OutputMode = OutputMode.Text,
    val toolChoice: ToolChoiceMode? = null,
    val useTools: Boolean = false,
    val toolDefinitions: List<ToolDefinitionItem> = emptyList(),
    val toolResultDrafts: Map<String, String> = emptyMap(),
    val configErrorMessage: String? = null,
    val errorMessage: String? = null,
    val rateLimitSecondsLeft: Int? = null
) {
    val isGenerating: Boolean =
        generation?.phase == GenerationPhase.CONNECTING || generation?.phase == GenerationPhase.STREAMING
}

sealed interface ChatUiAction {
    data class InputChanged(val text: String) : ChatUiAction
    data class SelectConversation(val conversationId: String) : ChatUiAction
    data object CreateConversation : ChatUiAction
    data class DeleteConversation(val conversationId: String) : ChatUiAction
    data class ArchiveConversation(
        val conversationId: String,
        val archived: Boolean
    ) : ChatUiAction
    data object Send : ChatUiAction
    data object Stop : ChatUiAction
    data object RetryLast : ChatUiAction
    data object ToggleSamplingPanel : ChatUiAction
    data class UpdateSampling(
        val sampling: SamplingParams,
        val stream: Boolean,
        val includeUsage: Boolean
    ) : ChatUiAction
    data object ToggleOutputPanel : ChatUiAction
    data object ToggleToolsPanel : ChatUiAction
    data class UpdateOutputConfig(
        val outputMode: OutputMode,
        val toolChoice: ToolChoiceMode?,
        val useTools: Boolean
    ) : ChatUiAction
    data class UpsertToolDefinition(val definition: ToolDefinitionItem) : ChatUiAction
    data class DeleteToolDefinition(val id: String) : ChatUiAction
    data class SetToolEnabled(val id: String, val enabled: Boolean) : ChatUiAction
    data class ToolResultDraftChanged(val toolCallId: String, val text: String) : ChatUiAction
    data class SubmitToolResult(val toolCallId: String) : ChatUiAction
}

/** ViewModel Chat UDF (`02` §5.1): Room + snapshot coordinator adalah sumber state. */
@Suppress("TooManyFunctions")
class ChatViewModel(
    private val profileStore: ProfileStore,
    private val chatRepository: ChatRepository,
    private val controller: GenerationController
) : ViewModel() {

    private val mutableState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = mutableState.asStateFlow()

    val effects: MutableSharedFlow<String> = MutableSharedFlow(extraBufferCapacity = 1)

    private var countdownJob: Job? = null

    init {
        viewModelScope.launch {
            profileStore.observeProfiles().collect { profiles ->
                mutableState.update { it.copy(profiles = profiles) }
            }
        }
        viewModelScope.launch {
            profileStore.observeActiveProfileId().collect { activeId ->
                mutableState.update { it.copy(activeProfileId = activeId) }
            }
        }
        viewModelScope.launch {
            chatRepository.observeToolDefinitions().collect { definitions ->
                mutableState.update { it.copy(toolDefinitions = definitions) }
            }
        }
        viewModelScope.launch {
            mutableState.collectLatest { state ->
                val profileId = state.activeProfileId
                if (profileId == null) {
                    if (state.conversations.isNotEmpty()) {
                        mutableState.update { it.copy(conversations = emptyList()) }
                    }
                } else {
                    chatRepository.observeConversations(profileId).collect { conversations ->
                        mutableState.update { current ->
                            val selected = current.selectedConversationId
                                ?.takeIf { id -> conversations.any { it.id == id } }
                                ?: conversations.firstOrNull()?.id
                            current.copy(conversations = conversations, selectedConversationId = selected)
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            mutableState.collectLatest { state ->
                val conversationId = state.selectedConversationId
                if (conversationId == null) {
                    if (state.messages.isNotEmpty()) {
                        mutableState.update { it.copy(messages = emptyList(), generation = null) }
                    }
                } else {
                    loadSelectedConversation(conversationId)
                }
            }
        }
    }

    private suspend fun loadSelectedConversation(conversationId: String) {
        val conversation = mutableState.value.conversations.firstOrNull { it.id == conversationId }
        if (conversation != null) {
            mutableState.update {
                it.copy(
                    sampling = conversation.sampling,
                    stream = conversation.stream,
                    includeUsage = conversation.includeUsage,
                    outputMode = conversation.outputMode,
                    toolChoice = conversation.toolChoice,
                    useTools = conversation.useTools
                )
            }
        }
        kotlinx.coroutines.coroutineScope {
            launch {
                chatRepository.observeMessages(conversationId).collect { messages ->
                    mutableState.update { it.copy(messages = messages) }
                }
            }
            controller.snapshot(conversationId).collect { snapshot ->
                mutableState.update { it.copy(generation = snapshot) }
                handleRateLimitFrom(snapshot)
            }
        }
    }

    fun onAction(action: ChatUiAction) {
        if (handleAuxiliaryAction(action)) return
        when (action) {
            is ChatUiAction.InputChanged -> mutableState.update { it.copy(input = action.text) }
            is ChatUiAction.SelectConversation -> selectConversation(action.conversationId)
            ChatUiAction.CreateConversation -> createConversation()
            is ChatUiAction.DeleteConversation -> deleteConversation(action.conversationId)
            is ChatUiAction.ArchiveConversation -> viewModelScope.launch {
                chatRepository.archiveConversation(action.conversationId, action.archived)
            }
            ChatUiAction.Send -> sendMessage(mutableState.value.input)
            ChatUiAction.RetryLast -> retryLast()
            ChatUiAction.Stop -> mutableState.value.selectedConversationId?.let(controller::stop)
            is ChatUiAction.UpdateSampling -> updateSampling(action)
            is ChatUiAction.UpdateOutputConfig -> updateOutputConfig(action)
            is ChatUiAction.SubmitToolResult -> submitToolResult(action.toolCallId)
            else -> Unit
        }
    }

    /** Panel toggles + CRUD definisi tool (Fase P5); true bila aksi tertangani di sini. */
    private fun handleAuxiliaryAction(action: ChatUiAction): Boolean = when (action) {
        ChatUiAction.ToggleSamplingPanel -> {
            mutableState.update { it.copy(showSamplingPanel = !it.showSamplingPanel) }
            true
        }
        ChatUiAction.ToggleOutputPanel -> {
            mutableState.update { it.copy(showOutputPanel = !it.showOutputPanel) }
            true
        }
        ChatUiAction.ToggleToolsPanel -> {
            mutableState.update { it.copy(showToolsPanel = !it.showToolsPanel) }
            true
        }
        is ChatUiAction.UpsertToolDefinition ->
            launchConfigCall { chatRepository.upsertToolDefinition(action.definition) }
        is ChatUiAction.DeleteToolDefinition ->
            launchConfigCall { chatRepository.deleteToolDefinition(action.id) }
        is ChatUiAction.SetToolEnabled ->
            launchConfigCall { chatRepository.setToolEnabled(action.id, action.enabled) }
        is ChatUiAction.ToolResultDraftChanged -> {
            mutableState.update {
                it.copy(toolResultDrafts = it.toolResultDrafts + (action.toolCallId to action.text))
            }
            true
        }
        else -> false
    }

    private fun launchConfigCall(call: suspend () -> AppResult<Unit>): Boolean {
        viewModelScope.launch {
            when (val result = call()) {
                is AppResult.Success -> mutableState.update { it.copy(configErrorMessage = null) }
                is AppResult.Failure -> mutableState.update {
                    it.copy(configErrorMessage = result.error.message)
                }
            }
        }
        return true
    }

    private fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            chatRepository.deleteConversation(conversationId)
            mutableState.update { state ->
                if (state.selectedConversationId == conversationId) {
                    state.copy(selectedConversationId = null, messages = emptyList(), generation = null)
                } else {
                    state
                }
            }
        }
    }

    private fun selectConversation(conversationId: String) {
        val conversation = mutableState.value.conversations.firstOrNull { it.id == conversationId }
        mutableState.update { state ->
            state.copy(
                selectedConversationId = conversationId,
                messages = emptyList(),
                generation = null,
                sampling = conversation?.sampling ?: state.sampling,
                stream = conversation?.stream ?: state.stream,
                includeUsage = conversation?.includeUsage ?: state.includeUsage,
                outputMode = conversation?.outputMode ?: state.outputMode,
                toolChoice = conversation?.toolChoice ?: state.toolChoice,
                useTools = conversation?.useTools ?: state.useTools
            )
        }
    }

    private fun createConversation() {
        val profile = mutableState.value.profiles.firstOrNull { it.id == mutableState.value.activeProfileId }
            ?: mutableState.value.profiles.firstOrNull()
            ?: return
        viewModelScope.launch {
            when (
                val created = chatRepository.createConversation(
                    profileId = profile.id,
                    modelId = profile.defaultModel ?: "pinned",
                    title = "Percakapan baru"
                )
            ) {
                is AppResult.Success ->
                    mutableState.update { it.copy(selectedConversationId = created.value.id) }
                is AppResult.Failure ->
                    mutableState.update { it.copy(errorMessage = created.error.message) }
            }
        }
    }

    private fun sendMessage(text: String) {
        val state = mutableState.value
        val ready = if (text.isNotBlank() && state.selectedConversationId != null && state.activeProfileId != null) {
            state.selectedConversationId to state.activeProfileId
        } else {
            null
        }
        if (ready == null) {
            if (text.isBlank()) {
                mutableState.update { it.copy(errorMessage = "Pesan tidak boleh kosong") }
            }
            return
        }
        val (conversationId, profileId) = ready
        viewModelScope.launch {
            when (val result = controller.send(conversationId, profileId, text)) {
                is AppResult.Success -> mutableState.update { it.copy(input = "", errorMessage = null) }
                is AppResult.Failure -> handleSendFailure(result.error)
            }
        }
    }

    private fun retryLast() {
        val lastUser = mutableState.value.messages.lastOrNull { it.role == MessageRole.USER }
            ?: return
        sendMessage(lastUser.content)
    }

    private fun updateSampling(action: ChatUiAction.UpdateSampling) {
        val conversationId = mutableState.value.selectedConversationId ?: return
        viewModelScope.launch {
            when (
                val result = chatRepository.updateSampling(
                    conversationId,
                    action.sampling,
                    action.stream,
                    action.includeUsage
                )
            ) {
                is AppResult.Success -> mutableState.update {
                    it.copy(
                        sampling = action.sampling,
                        stream = action.stream,
                        includeUsage = action.includeUsage
                    )
                }
                is AppResult.Failure ->
                    mutableState.update { it.copy(errorMessage = result.error.message) }
            }
        }
    }

    private fun updateOutputConfig(action: ChatUiAction.UpdateOutputConfig) {
        val enabledTools = mutableState.value.toolDefinitions.filter { it.enabled }
        val structural = ChatRequestValidator.validateOutputConfig(
            action.outputMode,
            action.toolChoice,
            enabledTools
        )
        if (structural is AppResult.Failure) {
            mutableState.update { it.copy(configErrorMessage = structural.error.message) }
            return
        }
        val conversationId = mutableState.value.selectedConversationId ?: return
        viewModelScope.launch {
            when (
                val result = chatRepository.updateOutputConfig(
                    conversationId,
                    action.outputMode,
                    action.toolChoice,
                    action.useTools
                )
            ) {
                is AppResult.Success -> mutableState.update {
                    it.copy(
                        outputMode = action.outputMode,
                        toolChoice = action.toolChoice,
                        useTools = action.useTools,
                        configErrorMessage = null
                    )
                }
                is AppResult.Failure -> mutableState.update {
                    it.copy(configErrorMessage = result.error.message)
                }
            }
        }
    }

    private fun submitToolResult(toolCallId: String) {
        val state = mutableState.value
        val conversationId = state.selectedConversationId ?: return
        val profileId = state.activeProfileId ?: return
        val draft = state.toolResultDrafts[toolCallId].orEmpty()
        viewModelScope.launch {
            when (val result = controller.submitToolResult(conversationId, profileId, toolCallId, draft)) {
                is AppResult.Success -> mutableState.update {
                    it.copy(
                        toolResultDrafts = it.toolResultDrafts - toolCallId,
                        errorMessage = null
                    )
                }
                is AppResult.Failure -> handleSendFailure(result.error)
            }
        }
    }

    private fun handleSendFailure(error: AppError) {
        mutableState.update { it.copy(errorMessage = error.message ?: "Gagal mengirim pesan") }
        if (error.kind == AppError.Kind.RATE_LIMITED) {
            startRateLimitCountdown((error.retryAfterSeconds ?: 1L).toInt().coerceAtLeast(1))
        }
    }

    private fun handleRateLimitFrom(snapshot: GenerationSnapshot) {
        val error = snapshot.error ?: return
        if (error.kind == AppError.Kind.RATE_LIMITED &&
            mutableState.value.rateLimitSecondsLeft == null
        ) {
            startRateLimitCountdown((error.retryAfterSeconds ?: 1L).toInt().coerceAtLeast(1))
        }
    }

    private fun startRateLimitCountdown(seconds: Int) {
        countdownJob?.cancel()
        mutableState.update { it.copy(rateLimitSecondsLeft = seconds) }
        countdownJob = viewModelScope.launch {
            var remaining = seconds
            while (remaining > 0) {
                delay(COUNTDOWN_STEP_MS)
                remaining--
                mutableState.update { it.copy(rateLimitSecondsLeft = remaining.takeIf { value -> value > 0 }) }
            }
        }
    }

    private companion object {
        const val COUNTDOWN_STEP_MS = 1000L
    }
}
