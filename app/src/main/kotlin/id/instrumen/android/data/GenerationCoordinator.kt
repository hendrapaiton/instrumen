package id.instrumen.android.data

import androidx.room.withTransaction
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.MessageEntity
import id.instrumen.core.database.entity.ToolCallEntity
import id.instrumen.core.database.entity.UsageEventEntity
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.MessageRole
import id.instrumen.core.model.MessageStatus
import id.instrumen.core.model.RequestKind
import id.instrumen.core.model.ToolCallStatus
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.core.network.ApiClientSet
import id.instrumen.core.network.AuthTokenProvider
import id.instrumen.core.network.OrkestraJson
import id.instrumen.core.network.dto.ChatCompletionRequest
import id.instrumen.core.network.dto.ChatMessageDto
import id.instrumen.core.network.dto.StreamOptionsDto
import id.instrumen.core.network.dto.UsageDto
import id.instrumen.core.network.runApi
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.GenerationController
import id.instrumen.features.domain.GenerationPhase
import id.instrumen.features.domain.GenerationSnapshot
import id.instrumen.features.domain.SamplingParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * GenerationCoordinator application-scoped (`02` §5.2–5.3): satu generasi
 * aktif per percakapan, berjalan di application scope (rotasi/navigasi
 * tidak memutus), throttle persistensi Room, finalisasi selalu dalam
 * transaksi, tanpa auto-retry POST generasi.
 */
class GenerationCoordinator(
    private val database: AppDatabase,
    private val finalizer: id.instrumen.core.database.repository.MessageFinalizer,
    private val appScope: CoroutineScope,
    private val credentialProvider: CredentialProvider,
    private val credentialRepository: CredentialRepository,
    private val factory: ApiClientFactory,
    private val quotaRecorder: QuotaRecorder,
    private val clock: Clock
) : GenerationController {

    private val snapshots = ConcurrentHashMap<String, MutableStateFlow<GenerationSnapshot>>()
    private val jobs = ConcurrentHashMap<String, Job>()

    override fun snapshot(conversationId: String): StateFlow<GenerationSnapshot> =
        snapshots.getOrPut(conversationId) {
            MutableStateFlow(GenerationSnapshot(conversationId = conversationId))
        }

    override fun recoverInterrupted() {
        appScope.launch {
            database.messageDao().markInterruptedForStreaming(clock.nowMillis())
        }
    }

    override fun stop(conversationId: String) {
        jobs[conversationId]?.cancel()
    }

    override suspend fun send(
        conversationId: String,
        profileId: String,
        userText: String
    ): AppResult<Unit> {
        if (userText.isBlank()) {
            return failure(AppError.Kind.VALIDATION, "Pesan tidak boleh kosong", "content")
        }
        if (jobs[conversationId]?.isActive == true) {
            return failure(AppError.Kind.VALIDATION, "Generasi masih berjalan", "generation_in_progress")
        }
        val profile = database.serverProfileDao().getById(profileId)
            ?: return failure(AppError.Kind.NOT_FOUND, "Profil tidak ditemukan", "not_found")
        val conversation = database.conversationDao().getById(conversationId)
            ?: return failure(AppError.Kind.NOT_FOUND, "Percakapan tidak ditemukan", "not_found")
        val sampling = conversation.toSampling()
        val samplingCheck = ChatRequestValidator.validateSampling(sampling)
        if (samplingCheck is AppResult.Failure) return samplingCheck

        val history = database.messageDao().getByConversation(conversationId)
            .filter { it.status == MessageStatus.COMPLETE }
        val promptTexts = listOfNotNull(conversation.systemPrompt) +
            history.map { it.content } + userText
        val promptCheck = ChatRequestValidator.validatePromptLength(promptTexts, profile.contextWindowHint)
        if (promptCheck is AppResult.Failure) return promptCheck

        val request = buildRequest(conversation, sampling, history, userText)
        val bodyBytes = OrkestraJson.encodeToString(request).toByteArray(Charsets.UTF_8).size
        val bodyCheck = ChatRequestValidator.validateBodySize(bodyBytes)
        if (bodyCheck is AppResult.Failure) return bodyCheck

        val now = clock.nowMillis()
        val baseSequence = database.messageDao().nextSequence(conversationId)
        val userMessage = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            sequence = baseSequence,
            role = MessageRole.USER,
            content = userText,
            status = MessageStatus.COMPLETE,
            createdAt = now,
            updatedAt = now,
            completedAt = now
        )
        val assistantMessage = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            sequence = baseSequence + 1,
            role = MessageRole.ASSISTANT,
            content = "",
            status = MessageStatus.STREAMING,
            createdAt = now,
            updatedAt = now
        )
        database.withTransaction {
            database.messageDao().insert(userMessage)
            database.conversationDao().touch(conversationId, now)
            database.messageDao().insert(assistantMessage)
        }
        updateSnapshot(conversationId) {
            it.copy(
                assistantMessageId = assistantMessage.id,
                phase = GenerationPhase.CONNECTING,
                streamText = "",
                usageTotalTokens = null,
                error = null
            )
        }

        val credentialEntity = database.credentialDao()
            .getLatestForProfileKind(profileId, CredentialKind.API_KEY)
        quotaRecorder.setContext(profileId, credentialEntity?.id)
        val chatRequest = PreparedRequest(
            conversationId = conversationId,
            profileId = profileId,
            chatBaseUrl = profile.chatBaseUrl,
            authMode = profile.authMode.name,
            credentialId = credentialEntity?.id,
            modelId = conversation.modelId,
            request = request,
            stream = conversation.stream,
            assistantMessageId = assistantMessage.id
        )
        jobs[conversationId] = appScope.launch {
            try {
                runGeneration(chatRequest)
            } finally {
                jobs.remove(conversationId)
            }
        }
        return AppResult.Success(Unit)
    }

    private data class PreparedRequest(
        val conversationId: String,
        val profileId: String,
        val chatBaseUrl: String,
        val authMode: String,
        val credentialId: String?,
        val modelId: String,
        val request: ChatCompletionRequest,
        val stream: Boolean,
        val assistantMessageId: String
    )

    private class ToolAccumulator(
        var id: String,
        var name: String,
        val arguments: StringBuilder = StringBuilder()
    )

    private suspend fun runGeneration(prepared: PreparedRequest) {
        val tokenResult = credentialProvider.tokenFor(prepared.profileId, CredentialKind.API_KEY)
        if (tokenResult is AppResult.Failure) {
            finalize(prepared, "", null, null, emptyMap(), MessageStatus.ERROR, tokenResult.error)
            return
        }
        val token = (tokenResult as AppResult.Success).value.reveal()
        val clients = when (
            val created = factory.clientFor(
                baseUrl = prepared.chatBaseUrl,
                credentialId = "profile-${prepared.profileId}",
                authMode = prepared.authMode,
                tokenProvider = AuthTokenProvider { token }
            )
        ) {
            is AppResult.Success -> created.value
            is AppResult.Failure -> {
                finalize(prepared, "", null, null, emptyMap(), MessageStatus.ERROR, created.error)
                return
            }
        }
        try {
            if (prepared.stream) {
                runStreaming(prepared, clients)
            } else {
                runJson(prepared, clients)
            }
        } catch (cancelled: CancellationException) {
            finalizeCancelled(prepared)
            throw cancelled
        }
    }

    private suspend fun runStreaming(
        prepared: PreparedRequest,
        clients: ApiClientSet
    ) {
        val text = StringBuilder()
        var usage: UsageDto? = null
        var finishReason: LocalFinishReason? = null
        var remoteId: String? = null
        val tools = mutableMapOf<Int, ToolAccumulator>()
        var lastPersistAt = 0L
        var streamError: AppError? = null

        val completed = withTimeoutOrNull(GENERATION_WATCHDOG_MS) {
            clients.streams.chatStream(prepared.chatBaseUrl, prepared.request).collect { update ->
                when (update) {
                    is AppResult.Failure -> streamError = update.error
                    is AppResult.Success -> {
                        val chunk = update.value
                        remoteId = chunk.id
                        chunk.usage?.let { usage = it }
                        chunk.choices.forEach { choice ->
                            choice.finishReason?.let { finishReason = it.toLocal() }
                            choice.delta.content?.let { text.append(it) }
                            choice.delta.toolCalls.forEach { delta ->
                                val tool = tools.getOrPut(delta.index) {
                                    ToolAccumulator(delta.id ?: "call-${delta.index}", delta.function?.name ?: "")
                                }
                                delta.id?.let { tool.id = it }
                                delta.function?.name?.let { tool.name = it }
                                delta.function?.arguments?.let { tool.arguments.append(it) }
                            }
                        }
                        if (text.isNotEmpty() || tools.isNotEmpty()) {
                            updateSnapshot(prepared.conversationId) {
                                it.copy(
                                    phase = GenerationPhase.STREAMING,
                                    streamText = text.toString(),
                                    usageTotalTokens = usage?.totalTokens
                                )
                            }
                            val now = clock.nowMillis()
                            if (now - lastPersistAt >= PERSIST_THROTTLE_MS) {
                                database.messageDao().appendContent(
                                    prepared.assistantMessageId, text.toString(), now
                                )
                                lastPersistAt = now
                            }
                        }
                    }
                }
            }
            true
        }

        val toolsSnapshot = tools.values.map { Triple(it.id, it.name, it.arguments.toString()) }.associateBy { it.first }
        when {
            completed == null -> finalize(
                prepared, text.toString(), remoteId, usage, toolsSnapshot,
                MessageStatus.ERROR,
                AppError(kind = AppError.Kind.TIMEOUT, message = "generation timeout", errorCode = "watchdog_timeout")
            )
            streamError != null -> finalize(
                prepared, text.toString(), remoteId, usage, toolsSnapshot,
                MessageStatus.ERROR, streamError
            )
            else -> finalize(prepared, text.toString(), remoteId, usage, toolsSnapshot, MessageStatus.COMPLETE, null, finishReason)
        }
    }

    private suspend fun runJson(
        prepared: PreparedRequest,
        clients: ApiClientSet
    ) {
        when (val result = runApi { clients.chat.create(prepared.request) }) {
            is AppResult.Success -> {
                val choice = result.value.choices.firstOrNull()
                finalize(
                    prepared,
                    content = choice?.message?.content.orEmpty(),
                    remoteId = result.value.id,
                    usage = result.value.usage,
                    tools = emptyMap(),
                    status = MessageStatus.COMPLETE,
                    error = null,
                    finishReason = choice?.finishReason?.toLocal()
                )
            }
            is AppResult.Failure -> finalize(
                prepared, "", null, null, emptyMap(), MessageStatus.ERROR, result.error
            )
        }
    }

    private suspend fun finalizeCancelled(prepared: PreparedRequest) {
        withContext(NonCancellable) {
            val current = database.messageDao().getById(prepared.assistantMessageId)
            val snapshotText = snapshot(prepared.conversationId).value.streamText
            finalize(
                prepared,
                content = snapshotText.ifBlank { current?.content.orEmpty() },
                remoteId = current?.remoteId,
                usage = null,
                tools = emptyMap(),
                status = MessageStatus.CANCELLED,
                error = null,
                finishReason = LocalFinishReason.CANCELLED
            )
        }
    }

    private suspend fun finalize(
        prepared: PreparedRequest,
        content: String,
        remoteId: String?,
        usage: UsageDto?,
        tools: Map<String, Triple<String, String, String>>,
        status: MessageStatus,
        error: AppError?,
        finishReason: LocalFinishReason? = null
    ) {
        val now = clock.nowMillis()
        val resolvedFinish = finishReason ?: error?.let { LocalFinishReason.UNKNOWN }
        val toolEntities = tools.values.map { (id, name, arguments) ->
            val valid = runCatching { OrkestraJson.parseToJsonElement(arguments) }.isSuccess &&
                arguments.isNotBlank()
            ToolCallEntity(
                id = id,
                messageId = prepared.assistantMessageId,
                toolName = name,
                argumentsJson = arguments,
                argumentsValid = valid,
                status = if (valid) ToolCallStatus.RECEIVED else ToolCallStatus.INVALID,
                createdAt = now,
                updatedAt = now
            )
        }
        toolEntities.forEach { database.toolCallDao().upsert(it) }
        finalizer.finalize(
            id.instrumen.core.database.repository.FinalizeMessageParams(
                messageId = prepared.assistantMessageId,
                conversationId = prepared.conversationId,
                content = content,
                status = status,
                finishReason = resolvedFinish,
                remoteId = remoteId,
                promptTokens = usage?.promptTokens,
                completionTokens = usage?.completionTokens,
                totalTokens = usage?.totalTokens,
                usagePartial = usage == null,
                errorCode = error?.errorCode,
                errorMessage = error?.message,
                usageEvent = UsageEventEntity(
                    profileId = prepared.profileId,
                    credentialId = prepared.credentialId,
                    conversationId = prepared.conversationId,
                    messageId = prepared.assistantMessageId,
                    requestKind = if (prepared.stream) RequestKind.CHAT_STREAM else RequestKind.CHAT_JSON,
                    modelId = prepared.modelId,
                    promptTokens = usage?.promptTokens,
                    completionTokens = usage?.completionTokens,
                    totalTokens = usage?.totalTokens,
                    cancelled = status == MessageStatus.CANCELLED,
                    partial = usage == null,
                    createdAt = now
                ),
                completedAt = now,
                updatedAt = now
            )
        )
        if (error?.kind == AppError.Kind.CREDENTIALS) {
            prepared.credentialId?.let { credentialRepository.markInvalid(it) }
        }
        val phase = when (status) {
            MessageStatus.COMPLETE -> GenerationPhase.DONE
            MessageStatus.CANCELLED -> GenerationPhase.CANCELLED
            else -> GenerationPhase.ERROR
        }
        updateSnapshot(prepared.conversationId) {
            it.copy(
                phase = phase,
                streamText = content,
                usageTotalTokens = usage?.totalTokens,
                error = error
            )
        }
    }

    private fun buildRequest(
        conversation: id.instrumen.core.database.entity.ConversationEntity,
        sampling: SamplingParams,
        history: List<MessageEntity>,
        userText: String
    ): ChatCompletionRequest {
        val messages = mutableListOf<ChatMessageDto>()
        conversation.systemPrompt?.takeIf { it.isNotBlank() }?.let {
            messages += ChatMessageDto(role = "system", content = it)
        }
        history.forEach { message ->
            messages += ChatMessageDto(
                role = message.role.wireRole(),
                content = message.content,
                toolCallId = if (message.role == MessageRole.TOOL) message.toolCallId else null
            )
        }
        messages += ChatMessageDto(role = "user", content = userText)
        return ChatCompletionRequest(
            model = conversation.modelId,
            messages = messages,
            temperature = sampling.temperature,
            topP = sampling.topP,
            topK = sampling.topK,
            maxTokens = sampling.maxTokens,
            repetitionPenalty = sampling.repetitionPenalty,
            seed = sampling.seed,
            stop = sampling.stop.ifEmpty { null },
            stream = conversation.stream,
            streamOptions = if (conversation.stream && conversation.includeUsage) {
                StreamOptionsDto(includeUsage = true)
            } else {
                null
            }
        )
    }

    private fun id.instrumen.core.database.entity.ConversationEntity.toSampling(): SamplingParams =
        SamplingParams(
            temperature = temperature,
            topP = topP,
            topK = topK,
            maxTokens = maxTokens,
            repetitionPenalty = repetitionPenalty,
            seed = seed,
            stop = runCatching { OrkestraJson.decodeFromString<List<String>>(stopJson) }.getOrDefault(emptyList())
        )

    private fun MessageRole.wireRole(): String = when (this) {
        MessageRole.SYSTEM -> "system"
        MessageRole.DEVELOPER -> "developer"
        MessageRole.USER -> "user"
        MessageRole.ASSISTANT -> "assistant"
        MessageRole.TOOL -> "tool"
    }

    private fun id.instrumen.core.network.dto.FinishReason.toLocal(): LocalFinishReason = when (this) {
        id.instrumen.core.network.dto.FinishReason.STOP -> LocalFinishReason.STOP
        id.instrumen.core.network.dto.FinishReason.LENGTH -> LocalFinishReason.LENGTH
        id.instrumen.core.network.dto.FinishReason.TOOL_CALLS -> LocalFinishReason.TOOL_CALLS
        id.instrumen.core.network.dto.FinishReason.CANCELLED -> LocalFinishReason.CANCELLED
        id.instrumen.core.network.dto.FinishReason.UNKNOWN -> LocalFinishReason.UNKNOWN
    }

    private fun failure(
        kind: AppError.Kind,
        message: String,
        code: String
    ): AppResult.Failure = AppResult.Failure(
        AppError(kind = kind, message = message, errorCode = code)
    )

    private fun updateSnapshot(
        conversationId: String,
        transform: (GenerationSnapshot) -> GenerationSnapshot
    ) {
        val flow = snapshots.getOrPut(conversationId) {
            MutableStateFlow(GenerationSnapshot(conversationId = conversationId))
        }
        flow.value = transform(flow.value)
    }

    private companion object {
        const val PERSIST_THROTTLE_MS = 200L
        const val GENERATION_WATCHDOG_MS = 130_000L
    }
}
