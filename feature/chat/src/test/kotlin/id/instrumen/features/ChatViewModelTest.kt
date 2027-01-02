package id.instrumen.features

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.AuthMode
import id.instrumen.core.model.HealthStatus
import id.instrumen.core.model.MessageRole
import id.instrumen.core.model.MessageStatus
import id.instrumen.features.domain.ChatMessageItem
import id.instrumen.features.domain.ChatRepository
import id.instrumen.features.domain.ConversationItem
import id.instrumen.features.domain.CredentialItem
import id.instrumen.features.domain.GenerationController
import id.instrumen.features.domain.GenerationPhase
import id.instrumen.features.domain.GenerationSnapshot
import id.instrumen.features.domain.OutputMode
import id.instrumen.features.domain.ProfileItem
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.SamplingParams
import id.instrumen.features.domain.ToolChoiceMode
import id.instrumen.features.domain.ToolDefinitionItem
import id.instrumen.features.presentation.ChatUiAction
import id.instrumen.features.presentation.ChatViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeChatProfileStore : ProfileStore {
    val profiles = MutableStateFlow<List<ProfileItem>>(emptyList())
    val activeId = MutableStateFlow<String?>(null)

    override fun observeProfiles(): Flow<List<ProfileItem>> = profiles
    override fun observeActiveProfileId(): Flow<String?> = activeId
    override fun observeCredentials(profileId: String): Flow<List<CredentialItem>> = emptyFlow()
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
        health: id.instrumen.features.domain.ConnectionHealth,
        connectedAt: Long?
    ): AppResult<Unit> = AppResult.Success(Unit)
}

private class FakeChatRepository : ChatRepository {
    val conversations = MutableStateFlow<List<ConversationItem>>(emptyList())
    val messages = MutableStateFlow<List<ChatMessageItem>>(emptyList())
    var samplingUpdates = 0
    var deletedId: String? = null

    override fun observeConversations(profileId: String?): Flow<List<ConversationItem>> = conversations
    override fun observeMessages(conversationId: String): Flow<List<ChatMessageItem>> = messages
    override suspend fun createConversation(
        profileId: String,
        modelId: String,
        title: String
    ): AppResult<ConversationItem> {
        val item = ConversationItem(
            id = "conv-new", profileId = profileId, modelId = modelId, title = title,
            systemPrompt = null, sampling = SamplingParams(), stream = true,
            includeUsage = true, createdAt = 1L, updatedAt = 1L, archivedAt = null
        )
        conversations.value = conversations.value + item
        return AppResult.Success(item)
    }
    override suspend fun archiveConversation(
        id: String,
        archived: Boolean
    ): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun deleteConversation(id: String): AppResult<Unit> {
        deletedId = id
        conversations.value = conversations.value.filterNot { it.id == id }
        return AppResult.Success(Unit)
    }
    override suspend fun updateSampling(
        id: String,
        sampling: SamplingParams,
        stream: Boolean,
        includeUsage: Boolean
    ): AppResult<Unit> {
        samplingUpdates++
        return AppResult.Success(Unit)
    }
    var outputConfigUpdates = 0
    override suspend fun updateOutputConfig(
        id: String,
        outputMode: OutputMode,
        toolChoice: ToolChoiceMode?,
        useTools: Boolean
    ): AppResult<Unit> {
        outputConfigUpdates++
        conversations.value = conversations.value.map { item ->
            if (item.id == id) {
                item.copy(outputMode = outputMode, toolChoice = toolChoice, useTools = useTools)
            } else {
                item
            }
        }
        return AppResult.Success(Unit)
    }
    val toolDefinitions = MutableStateFlow<List<ToolDefinitionItem>>(emptyList())
    override fun observeToolDefinitions(): Flow<List<ToolDefinitionItem>> = toolDefinitions
    override suspend fun upsertToolDefinition(definition: ToolDefinitionItem): AppResult<Unit> =
        AppResult.Success(Unit)
    override suspend fun deleteToolDefinition(id: String): AppResult<Unit> = AppResult.Success(Unit)
    var setEnabledResult: AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun setToolEnabled(id: String, enabled: Boolean): AppResult<Unit> = setEnabledResult
}

private class FakeController : GenerationController {
    val snapshots = MutableStateFlow(GenerationSnapshot("conv-1"))
    val sentTexts = mutableListOf<String>()
    var stoppedId: String? = null
    var sendResult: AppResult<Unit> = AppResult.Success(Unit)
    var recovered = false

    override fun snapshot(conversationId: String): StateFlow<GenerationSnapshot> = snapshots

    override suspend fun send(
        conversationId: String,
        profileId: String,
        userText: String
    ): AppResult<Unit> {
        sentTexts += userText
        return sendResult
    }

    override fun stop(conversationId: String) {
        stoppedId = conversationId
    }

    override fun recoverInterrupted() {
        recovered = true
    }

    val submittedResults = mutableListOf<Triple<String, String, String>>()
    override suspend fun submitToolResult(
        conversationId: String,
        profileId: String,
        toolCallId: String,
        resultJson: String
    ): AppResult<Unit> {
        submittedResults += Triple(toolCallId, resultJson, conversationId)
        return AppResult.Success(Unit)
    }
}

private fun conversationItem() = ConversationItem(
    id = "conv-1",
    profileId = "prof-1",
    modelId = "pinned",
    title = "Halo",
    systemPrompt = null,
    sampling = SamplingParams(temperature = 0.5f),
    stream = true,
    includeUsage = true,
    createdAt = 1L,
    updatedAt = 2L,
    archivedAt = null
)

private fun profileItem() = ProfileItem(
    id = "prof-1",
    name = "Studio",
    chatBaseUrl = "http://10.0.2.2:3000",
    embedBaseUrl = null,
    authMode = AuthMode.API_KEY,
    defaultModel = "pinned",
    defaultEmbedModel = null,
    lastHealth = HealthStatus.OK,
    lastReadyModel = "pinned",
    lastConnectedAt = 1L
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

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
        profiles: FakeChatProfileStore,
        conversations: FakeChatRepository,
        controller: FakeController
    ): ChatViewModel {
        profiles.profiles.value = listOf(profileItem())
        profiles.activeId.value = "prof-1"
        conversations.conversations.value = listOf(conversationItem())
        return ChatViewModel(profiles, conversations, controller)
    }

    @Test
    fun sendDelegatesAndClearsInputOnSuccess() = runTest(dispatcher) {
        val controller = FakeController()
        val viewModel = viewModel(FakeChatProfileStore(), FakeChatRepository(), controller)
        advanceUntilIdle()
        assertEquals("conv-1", viewModel.uiState.value.selectedConversationId)
        assertEquals(0.5f, viewModel.uiState.value.sampling.temperature)

        viewModel.onAction(ChatUiAction.InputChanged("halo"))
        viewModel.onAction(ChatUiAction.Send)
        advanceUntilIdle()
        assertEquals(listOf("halo"), controller.sentTexts)
        assertEquals("", viewModel.uiState.value.input)
    }

    @Test
    fun blankSendNeverReachesController() = runTest(dispatcher) {
        val controller = FakeController()
        val viewModel = viewModel(FakeChatProfileStore(), FakeChatRepository(), controller)
        advanceUntilIdle()
        viewModel.onAction(ChatUiAction.Send)
        advanceUntilIdle()
        assertTrue(controller.sentTexts.isEmpty())
        assertEquals("Pesan tidak boleh kosong", viewModel.uiState.value.errorMessage)
    }

    @Test
    fun rateLimitFailureStartsCountdown() = runTest(dispatcher) {
        val controller = FakeController().apply {
            sendResult = AppResult.Failure(
                AppError(
                    kind = AppError.Kind.RATE_LIMITED,
                    message = "rate limited",
                    errorCode = "rate_limit_exceeded",
                    retryAfterSeconds = 3L
                )
            )
        }
        val viewModel = viewModel(FakeChatProfileStore(), FakeChatRepository(), controller)
        advanceUntilIdle()
        viewModel.onAction(ChatUiAction.InputChanged("halo"))
        viewModel.onAction(ChatUiAction.Send)
        testScheduler.runCurrent()
        assertEquals(3, viewModel.uiState.value.rateLimitSecondsLeft)
        advanceTimeBy(1000L)
        testScheduler.runCurrent()
        assertEquals(2, viewModel.uiState.value.rateLimitSecondsLeft)
        advanceTimeBy(2000L)
        testScheduler.runCurrent()
        assertNull(viewModel.uiState.value.rateLimitSecondsLeft)
    }

    @Test
    fun stopDelegatesToControllerForSelectedConversation() = runTest(dispatcher) {
        val controller = FakeController().apply {
            snapshots.value = GenerationSnapshot("conv-1", phase = GenerationPhase.STREAMING, streamText = "sebagian")
        }
        val viewModel = viewModel(FakeChatProfileStore(), FakeChatRepository(), controller)
        advanceUntilIdle()
        viewModel.onAction(ChatUiAction.Stop)
        assertEquals("conv-1", controller.stoppedId)
        assertTrue(viewModel.uiState.value.isGenerating)
    }

    @Test
    fun retryResendsLastUserMessage() = runTest(dispatcher) {
        val controller = FakeController()
        val conversations = FakeChatRepository().apply {
            messages.value = listOf(
                ChatMessageItem(
                    id = "m1", sequence = 0, role = MessageRole.USER, content = "pertanyaan",
                    status = MessageStatus.COMPLETE, finishReason = null,
                    totalTokens = null, usagePartial = false, errorMessage = null
                )
            )
        }
        val viewModel = viewModel(FakeChatProfileStore(), conversations, controller)
        advanceUntilIdle()
        viewModel.onAction(ChatUiAction.RetryLast)
        advanceUntilIdle()
        assertEquals(listOf("pertanyaan"), controller.sentTexts)
    }

    @Test
    fun updateOutputConfigBlankSchemaNameSetsConfigErrorWithoutRepositoryCall() = runTest(dispatcher) {
        val conversations = FakeChatRepository()
        val viewModel = viewModel(FakeChatProfileStore(), conversations, FakeController())
        advanceUntilIdle()
        viewModel.onAction(
            ChatUiAction.UpdateOutputConfig(
                outputMode = OutputMode.JsonSchema(name = " ", schemaJson = "{}"),
                toolChoice = null,
                useTools = false
            )
        )
        advanceUntilIdle()
        assertEquals(0, conversations.outputConfigUpdates)
        assertTrue(
            viewModel.uiState.value.configErrorMessage.toString(),
            viewModel.uiState.value.configErrorMessage != null
        )
    }

    @Test
    fun updateOutputConfigValidDelegatesAndUpdatesState() = runTest(dispatcher) {
        val conversations = FakeChatRepository()
        val viewModel = viewModel(FakeChatProfileStore(), conversations, FakeController())
        advanceUntilIdle()
        viewModel.onAction(
            ChatUiAction.UpdateOutputConfig(
                outputMode = OutputMode.JsonObject,
                toolChoice = ToolChoiceMode.Auto,
                useTools = false
            )
        )
        advanceUntilIdle()
        assertEquals(1, conversations.outputConfigUpdates)
        assertEquals(OutputMode.JsonObject, viewModel.uiState.value.outputMode)
        assertEquals(ToolChoiceMode.Auto, viewModel.uiState.value.toolChoice)
        assertNull(viewModel.uiState.value.configErrorMessage)
    }

    @Test
    fun submitToolResultForwardsDraftToController() = runTest(dispatcher) {
        val controller = FakeController()
        val viewModel = viewModel(FakeChatProfileStore(), FakeChatRepository(), controller)
        advanceUntilIdle()
        viewModel.onAction(ChatUiAction.ToolResultDraftChanged("call_1", """{"temp":30}"""))
        viewModel.onAction(ChatUiAction.SubmitToolResult("call_1"))
        advanceUntilIdle()
        assertEquals(
            listOf(Triple("call_1", """{"temp":30}""", "conv-1")),
            controller.submittedResults
        )
    }

    @Test
    fun setToolEnabledFailureSurfacesConfigError() = runTest(dispatcher) {
        val conversations = FakeChatRepository().apply {
            setEnabledResult = AppResult.Failure(
                AppError(
                    kind = AppError.Kind.VALIDATION,
                    message = "Tool yang diaktifkan maksimal 16",
                    param = "tools",
                    errorCode = "invalid_value"
                )
            )
        }
        val viewModel = viewModel(FakeChatProfileStore(), conversations, FakeController())
        advanceUntilIdle()
        viewModel.onAction(ChatUiAction.SetToolEnabled("tool-17", true))
        advanceUntilIdle()
        assertEquals("Tool yang diaktifkan maksimal 16", viewModel.uiState.value.configErrorMessage)
    }
}
