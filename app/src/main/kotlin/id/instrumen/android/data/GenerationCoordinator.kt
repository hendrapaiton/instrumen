package id.instrumen.android.data

import androidx.room.withTransaction
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.MessageEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.database.entity.ToolCallEntity
import id.instrumen.core.database.entity.UsageEventEntity
import id.instrumen.core.database.repository.FinalizeMessageParams
import id.instrumen.core.database.repository.MessageFinalizer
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
import id.instrumen.core.network.dto.ChatCompletionChunk
import id.instrumen.core.network.dto.ChatCompletionRequest
import id.instrumen.core.network.dto.ChatMessageDto
import id.instrumen.core.network.dto.FinishReason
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

/** Bundel dependensi coordinator (data class: dikecualikan dari LongParameterList). */
data class GenerationDeps(
    val database: AppDatabase,
    val finalizer: MessageFinalizer,
    val appScope: CoroutineScope,
    val credentialProvider: CredentialProvider,
    val credentialRepository: CredentialRepository,
    val factory: ApiClientFactory,
    val quotaRecorder: QuotaRecorder,
    val clock: Clock
)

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

private data class FinalizeParams(
    val prepared: PreparedRequest,
    val content: String,
    val remoteId: String?,
    val usage: UsageDto?,
    val tools: Map<String, Triple<String, String, String>>,
    val status: MessageStatus,
    val error: AppError?,
    val finishReason: LocalFinishReason? = null
)

private class ToolAccumulator(
    var id: String,
    var name: String,
    val arguments: StringBuilder = StringBuilder()
)

/** Akumulator satu stream: teks, usage, finish reason, dan tool call per index. */
private class StreamAccumulator {
    val text = StringBuilder()
    var usage: UsageDto? = null
    var finishReason: LocalFinishReason? = null
    var remoteId: String? = null
    val tools = mutableMapOf<Int, ToolAccumulator>()

    fun applyChunk(chunk: ChatCompletionChunk) {
        remoteId = chunk.id
        chunk.usage?.let { usage = it }
        chunk.choices.forEach { choice ->
            choice.finishReason?.let { finishReason = it.toLocal() }
            choice.delta.content?.let { text.append(it) }
            choice.delta.toolCalls.forEach { delta ->
                val tool = tools.getOrPut(delta.index) {
                    ToolAccumulator(delta.id ?: "call-${delta.index}", delta.function?.name.orEmpty())
                }
                delta.id?.let { tool.id = it }
                delta.function?.name?.let { tool.name = it }
                delta.function?.arguments?.let { tool.arguments.append(it) }
            }
        }
    }

    fun toolsSnapshot(): Map<String, Triple<String, String, String>> =
        tools.values.map { Triple(it.id, it.name, it.arguments.toString()) }.associateBy { it.first }
}

/**
 * GenerationCoordinator application-scoped (`02` §5.2–5.3): satu generasi
 * aktif per percakapan, berjalan di application scope (rotasi/navigasi
 * tidak memutus), throttle persistensi Room, finalisasi selalu dalam
 * transaksi, tanpa auto-retry POST generasi.
 */
@Suppress("TooManyFunctions")
class GenerationCoordinator(
    private val deps: GenerationDeps
) : GenerationController {

    private val snapshots = ConcurrentHashMap<String, MutableStateFlow<GenerationSnapshot>>()
    private val jobs = ConcurrentHashMap<String, Job>()

    override fun snapshot(conversationId: String): StateFlow<GenerationSnapshot> =
        snapshots.getOrPut(conversationId) {
            MutableStateFlow(GenerationSnapshot(conversationId = conversationId))
        }

    override fun recoverInterrupted() {
        deps.appScope.launch {
            deps.database.messageDao().markInterruptedForStreaming(deps.clock.nowMillis())
        }
    }

    override fun stop(conversationId: String) {
        jobs[conversationId]?.cancel()
    }

    override suspend fun send(
        conversationId: String,
        profileId: String,
        userText: String
    ): AppResult<Unit> = when (val prepared = prepare(conversationId, profileId, userText)) {
        is AppResult.Failure -> prepared
        is AppResult.Success -> startGeneration(prepared.value)
    }

    private suspend fun prepare(
        conversationId: String,
        profileId: String,
        userText: String
    ): AppResult<PreparedRequest> {
        val profile = deps.database.serverProfileDao().getById(profileId)
        val conversation = deps.database.conversationDao().getById(conversationId)
        return when {
            userText.isBlank() ->
                failure(AppError.Kind.VALIDATION, "Pesan tidak boleh kosong", "content")
            jobs[conversationId]?.isActive == true ->
                failure(AppError.Kind.VALIDATION, "Generasi masih berjalan", "generation_in_progress")
            profile == null -> failure(AppError.Kind.NOT_FOUND, "Profil tidak ditemukan", "not_found")
            conversation == null ->
                failure(AppError.Kind.NOT_FOUND, "Percakapan tidak ditemukan", "not_found")
            else -> validateAndBuild(profile, conversation, userText)
        }
    }

    private suspend fun validateAndBuild(
        profile: ServerProfileEntity,
        conversation: ConversationEntity,
        userText: String
    ): AppResult<PreparedRequest> {
        val sampling = conversation.toSampling()
        val samplingCheck = ChatRequestValidator.validateSampling(sampling)
        val history = deps.database.messageDao().getByConversation(conversation.id)
            .filter { it.status == MessageStatus.COMPLETE }
        val promptTexts = listOfNotNull(conversation.systemPrompt) +
            history.map { it.content } + userText
        val promptCheck = ChatRequestValidator.validatePromptLength(promptTexts, profile.contextWindowHint)
        val request = buildChatRequest(conversation, sampling, history, userText)
        val bodyBytes = OrkestraJson.encodeToString(request).toByteArray(Charsets.UTF_8).size
        val bodyCheck = ChatRequestValidator.validateBodySize(bodyBytes)
        return when {
            samplingCheck is AppResult.Failure -> samplingCheck
            promptCheck is AppResult.Failure -> promptCheck
            bodyCheck is AppResult.Failure -> bodyCheck
            else -> AppResult.Success(
                PreparedRequest(
                    conversationId = conversation.id,
                    profileId = profile.id,
                    chatBaseUrl = profile.chatBaseUrl,
                    authMode = profile.authMode.name,
                    credentialId = deps.database.credentialDao()
                        .getLatestForProfileKind(profile.id, CredentialKind.API_KEY)?.id,
                    modelId = conversation.modelId,
                    request = request,
                    stream = conversation.stream,
                    assistantMessageId = ""
                )
            )
        }
    }

    private suspend fun startGeneration(prepared: PreparedRequest): AppResult<Unit> {
        val now = deps.clock.nowMillis()
        val baseSequence = deps.database.messageDao().nextSequence(prepared.conversationId)
        val conversationId = prepared.conversationId
        val userMessage = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            sequence = baseSequence,
            role = MessageRole.USER,
            content = prepared.request.messages.last().content,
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
        deps.database.withTransaction {
            deps.database.messageDao().insert(userMessage)
            deps.database.conversationDao().touch(conversationId, now)
            deps.database.messageDao().insert(assistantMessage)
        }
        val ready = prepared.copy(assistantMessageId = assistantMessage.id)
        updateSnapshot(conversationId) {
            it.copy(
                assistantMessageId = assistantMessage.id,
                phase = GenerationPhase.CONNECTING,
                streamText = "",
                usageTotalTokens = null,
                error = null
            )
        }
        deps.quotaRecorder.setContext(ready.profileId, ready.credentialId)
        jobs[conversationId] = deps.appScope.launch {
            try {
                runGeneration(ready)
            } finally {
                jobs.remove(conversationId)
            }
        }
        return AppResult.Success(Unit)
    }

    private suspend fun runGeneration(prepared: PreparedRequest) {
        val tokenResult = deps.credentialProvider.tokenFor(prepared.profileId, CredentialKind.API_KEY)
        if (tokenResult is AppResult.Failure) {
            finalize(FinalizeParams(prepared, "", null, null, emptyMap(), MessageStatus.ERROR, tokenResult.error))
            return
        }
        val token = (tokenResult as AppResult.Success).value.reveal()
        when (val created = deps.factory.clientFor(
            baseUrl = prepared.chatBaseUrl,
            credentialId = "profile-${prepared.profileId}",
            authMode = prepared.authMode,
            tokenProvider = AuthTokenProvider { token }
        )) {
            is AppResult.Failure -> finalize(
                FinalizeParams(prepared, "", null, null, emptyMap(), MessageStatus.ERROR, created.error)
            )
            is AppResult.Success -> runWithClients(prepared, created.value)
        }
    }

    private suspend fun runWithClients(
        prepared: PreparedRequest,
        clients: ApiClientSet
    ) {
        try {
            if (prepared.stream) {
                runStreaming(prepared, clients)
            } else {
                runJson(prepared, clients)
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { finalizeCancelled(prepared) }
            throw cancelled
        }
    }

    private suspend fun runStreaming(
        prepared: PreparedRequest,
        clients: ApiClientSet
    ) {
        val accumulator = StreamAccumulator()
        var lastPersistAt = 0L
        var streamError: AppError? = null
        val completed = withTimeoutOrNull(GENERATION_WATCHDOG_MS) {
            clients.streams.chatStream(prepared.chatBaseUrl, prepared.request).collect { update ->
                streamError = applyStreamUpdate(update, prepared, accumulator) ?: streamError
                if (accumulator.text.isNotEmpty() || accumulator.tools.isNotEmpty()) {
                    val now = deps.clock.nowMillis()
                    if (now - lastPersistAt >= PERSIST_THROTTLE_MS) {
                        deps.database.messageDao().appendContent(
                            prepared.assistantMessageId, accumulator.text.toString(), now
                        )
                        lastPersistAt = now
                    }
                }
            }
            true
        }
        finalizeStreaming(prepared, accumulator, streamError, completed == null)
    }

    private fun applyStreamUpdate(
        update: AppResult<ChatCompletionChunk>,
        prepared: PreparedRequest,
        accumulator: StreamAccumulator
    ): AppError? = when (update) {
        is AppResult.Failure -> update.error
        is AppResult.Success -> {
            accumulator.applyChunk(update.value)
            updateSnapshot(prepared.conversationId) {
                it.copy(
                    phase = GenerationPhase.STREAMING,
                    streamText = accumulator.text.toString(),
                    usageTotalTokens = accumulator.usage?.totalTokens
                )
            }
            null
        }
    }

    private suspend fun finalizeStreaming(
        prepared: PreparedRequest,
        accumulator: StreamAccumulator,
        streamError: AppError?,
        timedOut: Boolean
    ) {
        val params = when {
            timedOut -> FinalizeParams(
                prepared, accumulator.text.toString(), accumulator.remoteId, accumulator.usage,
                accumulator.toolsSnapshot(), MessageStatus.ERROR,
                AppError(kind = AppError.Kind.TIMEOUT, message = "generation timeout", errorCode = "watchdog_timeout")
            )
            streamError != null -> FinalizeParams(
                prepared, accumulator.text.toString(), accumulator.remoteId, accumulator.usage,
                accumulator.toolsSnapshot(), MessageStatus.ERROR, streamError
            )
            else -> FinalizeParams(
                prepared, accumulator.text.toString(), accumulator.remoteId, accumulator.usage,
                accumulator.toolsSnapshot(), MessageStatus.COMPLETE, null, accumulator.finishReason
            )
        }
        finalize(params)
    }

    private suspend fun runJson(
        prepared: PreparedRequest,
        clients: ApiClientSet
    ) {
        when (val result = runApi { clients.chat.create(prepared.request) }) {
            is AppResult.Success -> {
                val choice = result.value.choices.firstOrNull()
                finalize(
                    FinalizeParams(
                        prepared = prepared,
                        content = choice?.message?.content.orEmpty(),
                        remoteId = result.value.id,
                        usage = result.value.usage,
                        tools = emptyMap(),
                        status = MessageStatus.COMPLETE,
                        error = null,
                        finishReason = choice?.finishReason?.toLocal()
                    )
                )
            }
            is AppResult.Failure -> finalize(
                FinalizeParams(prepared, "", null, null, emptyMap(), MessageStatus.ERROR, result.error)
            )
        }
    }

    private suspend fun finalizeCancelled(prepared: PreparedRequest) {
        val current = deps.database.messageDao().getById(prepared.assistantMessageId)
        val snapshotText = snapshot(prepared.conversationId).value.streamText
        finalize(
            FinalizeParams(
                prepared = prepared,
                content = snapshotText.ifBlank { current?.content.orEmpty() },
                remoteId = current?.remoteId,
                usage = null,
                tools = emptyMap(),
                status = MessageStatus.CANCELLED,
                error = null,
                finishReason = LocalFinishReason.CANCELLED
            )
        )
    }

    private suspend fun finalize(params: FinalizeParams) {
        val prepared = params.prepared
        val now = deps.clock.nowMillis()
        persistTools(params, now)
        deps.finalizer.finalize(
            FinalizeMessageParams(
                messageId = prepared.assistantMessageId,
                conversationId = prepared.conversationId,
                content = params.content,
                status = params.status,
                finishReason = params.finishReason ?: params.error?.let { LocalFinishReason.UNKNOWN },
                remoteId = params.remoteId,
                promptTokens = params.usage?.promptTokens,
                completionTokens = params.usage?.completionTokens,
                totalTokens = params.usage?.totalTokens,
                usagePartial = params.usage == null,
                errorCode = params.error?.errorCode,
                errorMessage = params.error?.message,
                usageEvent = UsageEventEntity(
                    profileId = prepared.profileId,
                    credentialId = prepared.credentialId,
                    conversationId = prepared.conversationId,
                    messageId = prepared.assistantMessageId,
                    requestKind = if (prepared.stream) RequestKind.CHAT_STREAM else RequestKind.CHAT_JSON,
                    modelId = prepared.modelId,
                    promptTokens = params.usage?.promptTokens,
                    completionTokens = params.usage?.completionTokens,
                    totalTokens = params.usage?.totalTokens,
                    cancelled = params.status == MessageStatus.CANCELLED,
                    partial = params.usage == null,
                    createdAt = now
                ),
                completedAt = now,
                updatedAt = now
            )
        )
        if (params.error?.kind == AppError.Kind.CREDENTIALS) {
            prepared.credentialId?.let { deps.credentialRepository.markInvalid(it) }
        }
        val phase = when (params.status) {
            MessageStatus.COMPLETE -> GenerationPhase.DONE
            MessageStatus.CANCELLED -> GenerationPhase.CANCELLED
            else -> GenerationPhase.ERROR
        }
        updateSnapshot(prepared.conversationId) {
            it.copy(
                phase = phase,
                streamText = params.content,
                usageTotalTokens = params.usage?.totalTokens,
                error = params.error
            )
        }
    }

    private suspend fun persistTools(
        params: FinalizeParams,
        now: Long
    ) {
        params.tools.values.forEach { (id, name, arguments) ->
            val valid = arguments.isNotBlank() &&
                runCatching { OrkestraJson.parseToJsonElement(arguments) }.isSuccess
            deps.database.toolCallDao().upsert(
                ToolCallEntity(
                    id = id,
                    messageId = params.prepared.assistantMessageId,
                    toolName = name,
                    argumentsJson = arguments,
                    argumentsValid = valid,
                    status = if (valid) ToolCallStatus.RECEIVED else ToolCallStatus.INVALID,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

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

private fun buildChatRequest(
    conversation: ConversationEntity,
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

private fun ConversationEntity.toSampling(): SamplingParams = SamplingParams(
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

private fun FinishReason.toLocal(): LocalFinishReason = when (this) {
    FinishReason.STOP -> LocalFinishReason.STOP
    FinishReason.LENGTH -> LocalFinishReason.LENGTH
    FinishReason.TOOL_CALLS -> LocalFinishReason.TOOL_CALLS
    FinishReason.CANCELLED -> LocalFinishReason.CANCELLED
    FinishReason.UNKNOWN -> LocalFinishReason.UNKNOWN
}

private fun failure(
    kind: AppError.Kind,
    message: String,
    code: String
): AppResult.Failure = AppResult.Failure(
    AppError(kind = kind, message = message, errorCode = code)
)
