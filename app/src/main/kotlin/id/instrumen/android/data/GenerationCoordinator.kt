package id.instrumen.android.data

import androidx.room.withTransaction
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.MessageEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.database.entity.ToolCallEntity
import id.instrumen.core.database.entity.ToolDefinitionEntity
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
import id.instrumen.core.network.StrictJsonSchemaValidator
import id.instrumen.core.network.dto.ChatCompletionChunk
import id.instrumen.core.network.dto.ChatCompletionRequest
import id.instrumen.core.network.dto.ChatMessageDto
import id.instrumen.core.network.dto.FinishReason
import id.instrumen.core.network.dto.FunctionToolDto
import id.instrumen.core.network.dto.ResponseFormatDto
import id.instrumen.core.network.dto.StreamOptionsDto
import id.instrumen.core.network.dto.ToolChoiceDto
import id.instrumen.core.network.dto.ToolDto
import id.instrumen.core.network.dto.UsageDto
import id.instrumen.core.network.runApi
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.GenerationController
import id.instrumen.features.domain.GenerationPhase
import id.instrumen.features.domain.GenerationSnapshot
import id.instrumen.features.domain.OutputMode
import id.instrumen.features.domain.SamplingParams
import id.instrumen.features.domain.ToolChoiceMode
import id.instrumen.features.domain.ToolDefinitionItem
import id.instrumen.features.domain.toolChoiceFromColumn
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
    val assistantMessageId: String,
    val toolDefinitionIds: Map<String, String> = emptyMap()
)

private class ToolSubmitConflictException : Exception("tool call sudah diklaim submit lain")

private data class ToolSubmission(
    val toolCall: ToolCallEntity,
    val profile: ServerProfileEntity,
    val conversation: ConversationEntity
)

private data class ResolvedOutput(
    val mode: OutputMode,
    val responseFormat: ResponseFormatDto?,
    val toolChoice: ToolChoiceMode?,
    val decodeFailed: Boolean = false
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
    private val activeAccumulators = ConcurrentHashMap<String, StreamAccumulator>()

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
        is AppResult.Success -> startGeneration(
            prepared.value,
            openerText = prepared.value.request.messages.lastOrNull()?.content.orEmpty()
        )
    }

    override suspend fun submitToolResult(
        conversationId: String,
        profileId: String,
        toolCallId: String,
        resultJson: String
    ): AppResult<Unit> {
        val checked = validateToolSubmission(conversationId, profileId, toolCallId, resultJson)
        return when (checked) {
            is AppResult.Failure -> checked
            is AppResult.Success -> persistToolResultAndContinue(checked.value, toolCallId, resultJson)
        }
    }

    private suspend fun validateToolSubmission(
        conversationId: String,
        profileId: String,
        toolCallId: String,
        resultJson: String
    ): AppResult<ToolSubmission> {
        val jsonValid = runCatching { OrkestraJson.parseToJsonElement(resultJson) }.isSuccess
        val toolCall = deps.database.toolCallDao().getById(toolCallId)
        val parent = toolCall?.let { deps.database.messageDao().getById(it.messageId) }
        val profile = deps.database.serverProfileDao().getById(profileId)
        val conversation = deps.database.conversationDao().getById(conversationId)
        return when {
            !jsonValid -> invalidParam("Hasil tool harus JSON valid", "tool_result")
            jobs[conversationId]?.isActive == true ->
                failure(AppError.Kind.VALIDATION, "Generasi masih berjalan", "generation_in_progress")
            toolCall == null || parent == null || parent.conversationId != conversationId ->
                failure(AppError.Kind.NOT_FOUND, "Tool call tidak ditemukan", "not_found")
            toolCall.status != ToolCallStatus.RECEIVED && toolCall.status != ToolCallStatus.APPROVED ->
                invalidParam("Tool call belum dapat dikirim (status ${toolCall.status})", "tool_result")
            profile == null -> failure(AppError.Kind.NOT_FOUND, "Profil tidak ditemukan", "not_found")
            conversation == null ->
                failure(AppError.Kind.NOT_FOUND, "Percakapan tidak ditemukan", "not_found")
            else -> AppResult.Success(ToolSubmission(toolCall, profile, conversation))
        }
    }

    private suspend fun persistToolResultAndContinue(
        submission: ToolSubmission,
        toolCallId: String,
        resultJson: String
    ): AppResult<Unit> {
        val conversationId = submission.conversation.id
        val now = deps.clock.nowMillis()
        // Klaim atomik di dalam transaksi yang sama dengan insert: dua submit
        // konkuren (double-tap) tidak dapat sama-sama lolos — yang kalah membaca
        // ulang status EXECUTED dan transaksinya di-rollback.
        var conflictMessage: String? = null
        val claimed = try {
            deps.database.withTransaction {
                val current = deps.database.toolCallDao().getById(toolCallId)
                if (current == null ||
                    (current.status != ToolCallStatus.RECEIVED && current.status != ToolCallStatus.APPROVED)
                ) {
                    throw ToolSubmitConflictException()
                }
                deps.database.messageDao().insert(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversationId,
                        sequence = deps.database.messageDao().nextSequence(conversationId),
                        role = MessageRole.TOOL,
                        content = resultJson,
                        toolCallId = toolCallId,
                        status = MessageStatus.COMPLETE,
                        createdAt = now,
                        updatedAt = now,
                        completedAt = now
                    )
                )
                deps.database.toolCallDao().setResult(toolCallId, resultJson, ToolCallStatus.EXECUTED, now)
                deps.database.conversationDao().touch(conversationId, now)
            }
            true
        } catch (conflict: ToolSubmitConflictException) {
            conflictMessage = conflict.message
            false
        }
        // Generasi lanjutan adalah request baru yang disengaja pengguna (bukan retry).
        // Pesan tool di atas tetap tersimpan walau validasi berikut gagal; tool call
        // yang sudah EXECUTED tidak dapat dikirim ulang.
        return when {
            !claimed -> invalidParam("Tool call sudah dikirim (${conflictMessage.orEmpty()})", "tool_result")
            else -> when (
                val validated = validateAndBuild(submission.profile, submission.conversation, userText = null)
            ) {
                is AppResult.Failure -> validated
                is AppResult.Success -> startGeneration(validated.value, openerText = null)
            }
        }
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
        userText: String?
    ): AppResult<PreparedRequest> {
        val sampling = conversation.toSampling()
        val samplingCheck = ChatRequestValidator.validateSampling(sampling)
        val history = deps.database.messageDao().getByConversation(conversation.id)
            .filter { it.status == MessageStatus.COMPLETE }
        val promptTexts = listOfNotNull(conversation.systemPrompt, userText) +
            history.map { it.content }
        val promptCheck = ChatRequestValidator.validatePromptLength(promptTexts, profile.contextWindowHint)
        val output = resolveOutputConfig(conversation)
        val enabledTools = if (conversation.useTools) {
            deps.database.toolDefinitionDao().getEnabled()
        } else {
            emptyList()
        }
        val outputCheck = ChatRequestValidator.validateOutputConfig(
            output.mode,
            output.toolChoice,
            enabledTools.map { it.toItem() }
        )
        val schemaCheck = strictSchemaCheck(output.responseFormat)
        val effectiveStream = conversation.stream || output.toolChoice?.isToolMode == true
        val request = buildChatRequest(
            BuildRequestParams(
                conversation = conversation,
                sampling = sampling,
                history = history,
                userText = userText,
                enabledTools = enabledTools,
                responseFormat = output.responseFormat,
                toolChoice = output.toolChoice,
                effectiveStream = effectiveStream
            )
        )
        val bodyBytes = OrkestraJson.encodeToString(request).toByteArray(Charsets.UTF_8).size
        val bodyCheck = ChatRequestValidator.validateBodySize(bodyBytes)
        return when {
            samplingCheck is AppResult.Failure -> samplingCheck
            promptCheck is AppResult.Failure -> promptCheck
            outputCheck is AppResult.Failure -> outputCheck
            output.decodeFailed -> invalidParam("response_format tersimpan tidak valid", "response_format")
            schemaCheck != null -> schemaCheck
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
                    stream = effectiveStream,
                    assistantMessageId = "",
                    toolDefinitionIds = enabledTools.associate { it.name to it.id }
                )
            )
        }
    }

    /** Mode output + tool choice ter-resolve dari kolom percakapan (D-P5-4: validasi ulang). */
    private fun resolveOutputConfig(conversation: ConversationEntity): ResolvedOutput {
        val rawJson = conversation.responseFormatJson
        val responseFormat = rawJson?.let { json ->
            runCatching { OrkestraJson.decodeFromString<ResponseFormatDto>(json) }.getOrNull()
        }
        val mode = when (responseFormat) {
            is ResponseFormatDto.JsonSchema ->
                OutputMode.JsonSchema(name = responseFormat.name, schemaJson = responseFormat.schemaJson)
            ResponseFormatDto.JsonObjectType -> OutputMode.JsonObject
            else -> OutputMode.Text
        }
        return ResolvedOutput(
            mode = mode,
            responseFormat = responseFormat,
            toolChoice = toolChoiceFromColumn(conversation.toolChoice),
            decodeFailed = !rawJson.isNullOrBlank() && responseFormat == null
        )
    }

    private fun strictSchemaCheck(responseFormat: ResponseFormatDto?): AppResult.Failure? {
        val schema = responseFormat as? ResponseFormatDto.JsonSchema
        val element = schema?.let {
            runCatching { OrkestraJson.parseToJsonElement(it.schemaJson) }.getOrNull()
        }
        val firstViolation = element?.let { StrictJsonSchemaValidator.validate(it).firstOrNull() }
        return when {
            schema == null -> null
            element == null -> invalidParam("JSON skema tidak valid", "response_format")
            firstViolation != null -> invalidParam(firstViolation, "response_format")
            else -> null
        }
    }

    private suspend fun startGeneration(
        prepared: PreparedRequest,
        openerText: String?
    ): AppResult<Unit> {
        val now = deps.clock.nowMillis()
        val baseSequence = deps.database.messageDao().nextSequence(prepared.conversationId)
        val conversationId = prepared.conversationId
        val assistantMessage = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            sequence = if (openerText == null) baseSequence else baseSequence + 1,
            role = MessageRole.ASSISTANT,
            content = "",
            status = MessageStatus.STREAMING,
            createdAt = now,
            updatedAt = now
        )
        deps.database.withTransaction {
            if (openerText != null) {
                deps.database.messageDao().insert(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        conversationId = conversationId,
                        sequence = baseSequence,
                        role = MessageRole.USER,
                        content = openerText,
                        status = MessageStatus.COMPLETE,
                        createdAt = now,
                        updatedAt = now,
                        completedAt = now
                    )
                )
            }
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
        when (
            val created = deps.factory.clientFor(
                baseUrl = prepared.chatBaseUrl,
                credentialId = "profile-${prepared.profileId}",
                authMode = prepared.authMode,
                tokenProvider = AuthTokenProvider { token }
            )
        ) {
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
        activeAccumulators[prepared.conversationId] = accumulator
        var lastPersistAt = 0L
        var streamError: AppError? = null
        run {
            val completed = withTimeoutOrNull(GENERATION_WATCHDOG_MS) {
                clients.streams.chatStream(prepared.chatBaseUrl, prepared.request).collect { update ->
                    streamError = applyStreamUpdate(update, prepared, accumulator) ?: streamError
                    if (accumulator.text.isNotEmpty() || accumulator.tools.isNotEmpty()) {
                        val now = deps.clock.nowMillis()
                        if (now - lastPersistAt >= PERSIST_THROTTLE_MS) {
                            deps.database.messageDao().appendContent(
                                prepared.assistantMessageId,
                                accumulator.text.toString(),
                                now
                            )
                            persistStreamingTools(prepared, accumulator, now)
                            lastPersistAt = now
                        }
                    }
                }
                true
            }
            finalizeStreaming(prepared, accumulator, streamError, completed == null)
            activeAccumulators.remove(prepared.conversationId)
        }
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
                prepared,
                accumulator.text.toString(),
                accumulator.remoteId,
                accumulator.usage,
                accumulator.toolsSnapshot(),
                MessageStatus.ERROR,
                AppError(kind = AppError.Kind.TIMEOUT, message = "generation timeout", errorCode = "watchdog_timeout")
            )
            streamError != null -> FinalizeParams(
                prepared,
                accumulator.text.toString(),
                accumulator.remoteId,
                accumulator.usage,
                accumulator.toolsSnapshot(),
                MessageStatus.ERROR,
                streamError
            )
            else -> FinalizeParams(
                prepared,
                accumulator.text.toString(),
                accumulator.remoteId,
                accumulator.usage,
                accumulator.toolsSnapshot(),
                MessageStatus.COMPLETE,
                null,
                accumulator.finishReason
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

    private suspend fun persistStreamingTools(
        prepared: PreparedRequest,
        accumulator: StreamAccumulator,
        now: Long
    ) {
        accumulator.tools.values.forEach { tool ->
            deps.database.toolCallDao().upsert(
                ToolCallEntity(
                    id = tool.id,
                    messageId = prepared.assistantMessageId,
                    toolDefinitionId = prepared.toolDefinitionIds[tool.name],
                    toolName = tool.name,
                    argumentsJson = tool.arguments.toString(),
                    argumentsValid = false,
                    status = ToolCallStatus.STREAMING,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    private suspend fun finalizeCancelled(prepared: PreparedRequest) {
        val current = deps.database.messageDao().getById(prepared.assistantMessageId)
        val snapshotText = snapshot(prepared.conversationId).value.streamText
        val cancelledTools = activeAccumulators.remove(prepared.conversationId)?.toolsSnapshot()
            ?: emptyMap()
        finalize(
            FinalizeParams(
                prepared = prepared,
                content = snapshotText.ifBlank { current?.content.orEmpty() },
                remoteId = current?.remoteId,
                usage = null,
                tools = cancelledTools,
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
                    toolDefinitionId = params.prepared.toolDefinitionIds[name],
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

private data class BuildRequestParams(
    val conversation: ConversationEntity,
    val sampling: SamplingParams,
    val history: List<MessageEntity>,
    val userText: String?,
    val enabledTools: List<ToolDefinitionEntity>,
    val responseFormat: ResponseFormatDto?,
    val toolChoice: ToolChoiceMode?,
    val effectiveStream: Boolean
)

private fun buildChatRequest(params: BuildRequestParams): ChatCompletionRequest {
    val conversation = params.conversation
    val messages = mutableListOf<ChatMessageDto>()
    conversation.systemPrompt?.takeIf { it.isNotBlank() }?.let {
        messages += ChatMessageDto(role = "system", content = it)
    }
    params.history.forEach { message ->
        messages += ChatMessageDto(
            role = message.role.wireRole(),
            content = message.content,
            toolCallId = if (message.role == MessageRole.TOOL) message.toolCallId else null
        )
    }
    if (params.userText != null) {
        messages += ChatMessageDto(role = "user", content = params.userText)
    }
    val tools = buildTools(conversation, params.enabledTools)
    val sampling = params.sampling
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
        stream = params.effectiveStream,
        streamOptions = if (params.effectiveStream && conversation.includeUsage) {
            StreamOptionsDto(includeUsage = true)
        } else {
            null
        },
        responseFormat = params.responseFormat,
        tools = tools,
        toolChoice = buildToolChoice(params.toolChoice, tools)
    )
}

private fun buildTools(
    conversation: ConversationEntity,
    enabledTools: List<ToolDefinitionEntity>
): List<ToolDto>? = if (conversation.useTools && enabledTools.isNotEmpty()) {
    enabledTools.map { definition ->
        ToolDto(
            function = FunctionToolDto(
                name = definition.name,
                description = definition.description.takeIf { it.isNotBlank() },
                parametersJson = definition.parametersJson,
                strict = definition.strict
            )
        )
    }
} else {
    null
}

private fun buildToolChoice(mode: ToolChoiceMode?, tools: List<ToolDto>?): ToolChoiceDto? =
    if (tools == null) {
        null
    } else {
        when (mode) {
            ToolChoiceMode.Auto -> ToolChoiceDto.Keyword("auto")
            ToolChoiceMode.None -> ToolChoiceDto.Keyword("none")
            ToolChoiceMode.Required -> ToolChoiceDto.Keyword("required")
            is ToolChoiceMode.Function -> ToolChoiceDto.Function(mode.name)
            null -> null
        }
    }

private fun ToolDefinitionEntity.toItem(): ToolDefinitionItem = ToolDefinitionItem(
    id = id,
    name = name,
    description = description,
    parametersJson = parametersJson,
    strict = strict,
    enabled = enabled
)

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

private fun invalidParam(message: String, param: String): AppResult.Failure = AppResult.Failure(
    AppError(
        kind = AppError.Kind.VALIDATION,
        message = message,
        param = param,
        errorCode = "invalid_value"
    )
)
