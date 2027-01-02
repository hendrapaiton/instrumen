package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.dao.ConversationDao
import id.instrumen.core.database.dao.MessageDao
import id.instrumen.core.database.dao.ToolDefinitionDao
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.ToolDefinitionEntity
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.network.OrkestraJson
import id.instrumen.core.network.StrictJsonSchemaValidator
import id.instrumen.core.network.dto.ResponseFormatDto
import id.instrumen.features.domain.ChatMessageItem
import id.instrumen.features.domain.ChatRepository
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.ConversationItem
import id.instrumen.features.domain.OutputMode
import id.instrumen.features.domain.SamplingParams
import id.instrumen.features.domain.ToolCallItem
import id.instrumen.features.domain.ToolChoiceMode
import id.instrumen.features.domain.ToolDefinitionItem
import id.instrumen.features.domain.outputModeFromResponseFormatJson
import id.instrumen.features.domain.toResponseFormatJson
import id.instrumen.features.domain.toolChoiceFromColumn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.util.UUID

private const val MAX_TITLE_LENGTH = 60

/** Batas server untuk `tools[].parameters` yang terserialisasi (`01` §6.5). */
private const val MAX_PARAMETERS_BYTES = 65_536

/** Repository percakapan/pesan berbasis Room (`02` §4). */
@Suppress("TooManyFunctions")
class AppChatRepository(
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val clock: Clock,
    private val toolDefinitionDao: ToolDefinitionDao
) : ChatRepository {

    override fun observeConversations(profileId: String?): Flow<List<ConversationItem>> =
        conversationDao.observeAll(profileId).map { list -> list.map { it.toItem() } }

    override fun observeMessages(conversationId: String): Flow<List<ChatMessageItem>> =
        messageDao.observeByConversation(conversationId).map { list ->
            list.map { relation ->
                ChatMessageItem(
                    id = relation.message.id,
                    sequence = relation.message.sequence,
                    role = relation.message.role,
                    content = relation.message.content,
                    status = relation.message.status,
                    finishReason = relation.message.finishReason,
                    totalTokens = relation.message.totalTokens,
                    usagePartial = relation.message.usagePartial,
                    errorMessage = relation.message.errorMessage,
                    toolCalls = relation.toolCalls.map { call ->
                        ToolCallItem(
                            call.id,
                            call.toolName,
                            call.argumentsJson,
                            call.status,
                            resultJson = call.resultJson,
                            errorMessage = call.errorMessage
                        )
                    }
                )
            }
        }

    override suspend fun createConversation(
        profileId: String,
        modelId: String,
        title: String
    ): AppResult<ConversationItem> {
        val now = clock.nowMillis()
        val entity = ConversationEntity(
            id = UUID.randomUUID().toString(),
            profileId = profileId,
            modelId = modelId,
            title = title.trim().take(MAX_TITLE_LENGTH).ifBlank { "Percakapan baru" },
            createdAt = now,
            updatedAt = now
        )
        conversationDao.upsert(entity)
        return AppResult.Success(entity.toItem())
    }

    override suspend fun archiveConversation(
        id: String,
        archived: Boolean
    ): AppResult<Unit> {
        val existing = conversationDao.getById(id) ?: return notFound()
        conversationDao.upsert(
            existing.copy(
                archivedAt = if (archived) clock.nowMillis() else null,
                updatedAt = clock.nowMillis()
            )
        )
        return AppResult.Success(Unit)
    }

    override suspend fun deleteConversation(id: String): AppResult<Unit> {
        conversationDao.deleteById(id)
        return AppResult.Success(Unit)
    }

    override suspend fun updateSampling(
        id: String,
        sampling: SamplingParams,
        stream: Boolean,
        includeUsage: Boolean
    ): AppResult<Unit> {
        val validation = ChatRequestValidator.validateSampling(sampling)
        val existing = conversationDao.getById(id)
        return when {
            validation is AppResult.Failure -> validation
            existing == null -> notFound()
            else -> {
                conversationDao.upsert(
                    existing.copy(
                        temperature = sampling.temperature,
                        topP = sampling.topP,
                        topK = sampling.topK,
                        maxTokens = sampling.maxTokens,
                        repetitionPenalty = sampling.repetitionPenalty,
                        seed = sampling.seed,
                        stopJson = OrkestraJson.encodeToString(sampling.stop),
                        stream = stream,
                        includeUsage = includeUsage,
                        updatedAt = clock.nowMillis()
                    )
                )
                AppResult.Success(Unit)
            }
        }
    }

    override suspend fun updateOutputConfig(
        id: String,
        outputMode: OutputMode,
        toolChoice: ToolChoiceMode?,
        useTools: Boolean
    ): AppResult<Unit> {
        val existing = conversationDao.getById(id)
        val enabledTools = toolDefinitionDao.getEnabled().map { it.toItem() }
        val structural = ChatRequestValidator.validateOutputConfig(outputMode, toolChoice, enabledTools)
        val schemaFailure = (outputMode as? OutputMode.JsonSchema)?.let {
            strictSchemaFailure(it.schemaJson, "response_format")
        }
        return when {
            existing == null -> notFound()
            structural is AppResult.Failure -> structural
            schemaFailure != null -> schemaFailure
            else -> {
                conversationDao.upsert(
                    existing.copy(
                        responseFormatJson = outputMode.toResponseFormatJson(),
                        toolChoice = toolChoice?.toColumn(),
                        useTools = useTools,
                        updatedAt = clock.nowMillis()
                    )
                )
                AppResult.Success(Unit)
            }
        }
    }

    override fun observeToolDefinitions(): Flow<List<ToolDefinitionItem>> =
        toolDefinitionDao.observeAll().map { list -> list.map { it.toItem() } }

    override suspend fun upsertToolDefinition(definition: ToolDefinitionItem): AppResult<Unit> {
        val schemaFailure = if (definition.name.isBlank() ||
            definition.parametersJson.toByteArray(Charsets.UTF_8).size > MAX_PARAMETERS_BYTES
        ) {
            null
        } else {
            strictSchemaFailure(definition.parametersJson, "tools")
        }
        val duplicate = toolDefinitionDao.getAll()
            .firstOrNull { it.name == definition.name.trim() && it.id != definition.id }
        return when {
            definition.name.isBlank() -> invalidTool("Nama tool tidak boleh kosong")
            definition.parametersJson.toByteArray(Charsets.UTF_8).size > MAX_PARAMETERS_BYTES ->
                invalidTool("Parameter tool melebihi batas 64 KiB")
            schemaFailure != null -> schemaFailure
            duplicate != null -> invalidTool("Nama tool sudah ada")
            else -> {
                val now = clock.nowMillis()
                toolDefinitionDao.upsert(
                    ToolDefinitionEntity(
                        id = definition.id.ifBlank { UUID.randomUUID().toString() },
                        name = definition.name.trim(),
                        description = definition.description,
                        parametersJson = definition.parametersJson,
                        strict = definition.strict,
                        enabled = definition.enabled,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                AppResult.Success(Unit)
            }
        }
    }

    override suspend fun deleteToolDefinition(id: String): AppResult<Unit> {
        val existing = toolDefinitionDao.getById(id) ?: return notFound()
        toolDefinitionDao.delete(existing)
        return AppResult.Success(Unit)
    }

    override suspend fun setToolEnabled(id: String, enabled: Boolean): AppResult<Unit> {
        val existing = toolDefinitionDao.getById(id)
        val limitReached = existing != null && enabled && !existing.enabled &&
            toolDefinitionDao.countEnabled() >= ChatRequestValidator.MAX_ENABLED_TOOLS
        return when {
            existing == null -> notFound()
            limitReached -> invalidTool("Tool yang diaktifkan maksimal 16")
            else -> {
                toolDefinitionDao.upsert(existing.copy(enabled = enabled, updatedAt = clock.nowMillis()))
                AppResult.Success(Unit)
            }
        }
    }

    private fun strictSchemaFailure(schemaJson: String, param: String): AppResult.Failure? {
        val element = runCatching { OrkestraJson.parseToJsonElement(schemaJson) }.getOrNull()
        val firstViolation = element?.let { StrictJsonSchemaValidator.validate(it).firstOrNull() }
        return when {
            element == null -> AppResult.Failure(
                AppError(
                    kind = AppError.Kind.VALIDATION,
                    message = "JSON skema tidak valid",
                    param = param,
                    errorCode = "invalid_value"
                )
            )
            firstViolation != null -> AppResult.Failure(
                AppError(
                    kind = AppError.Kind.VALIDATION,
                    message = firstViolation,
                    param = param,
                    errorCode = "invalid_value"
                )
            )
            else -> null
        }
    }

    private fun invalidTool(message: String): AppResult.Failure = AppResult.Failure(
        AppError(kind = AppError.Kind.VALIDATION, message = message, param = "tools", errorCode = "invalid_value")
    )

    private fun ToolDefinitionEntity.toItem(): ToolDefinitionItem = ToolDefinitionItem(
        id = id,
        name = name,
        description = description,
        parametersJson = parametersJson,
        strict = strict,
        enabled = enabled
    )

    /** Decode persis `response_format_json` memakai serializer (choke-point tunggal di lapisan data). */
    private fun decodeOutputMode(json: String?): OutputMode {
        val dto = json?.let {
            runCatching { OrkestraJson.decodeFromString<ResponseFormatDto>(it) }.getOrNull()
        }
        return when (dto) {
            is ResponseFormatDto.JsonSchema -> OutputMode.JsonSchema(name = dto.name, schemaJson = dto.schemaJson)
            ResponseFormatDto.JsonObjectType -> OutputMode.JsonObject
            else -> outputModeFromResponseFormatJson(json)
        }
    }

    private fun ConversationEntity.toItem(): ConversationItem = ConversationItem(
        id = id,
        profileId = profileId,
        modelId = modelId,
        title = title,
        systemPrompt = systemPrompt,
        sampling = SamplingParams(
            temperature = temperature,
            topP = topP,
            topK = topK,
            maxTokens = maxTokens,
            repetitionPenalty = repetitionPenalty,
            seed = seed,
            stop = decodeStop(stopJson)
        ),
        stream = stream,
        includeUsage = includeUsage,
        outputMode = decodeOutputMode(responseFormatJson),
        toolChoice = toolChoiceFromColumn(toolChoice),
        useTools = useTools,
        createdAt = createdAt,
        updatedAt = updatedAt,
        archivedAt = archivedAt
    )

    private fun decodeStop(stopJson: String): List<String> =
        runCatching { OrkestraJson.decodeFromString<List<String>>(stopJson) }.getOrDefault(emptyList())

    private fun notFound(): AppResult.Failure = AppResult.Failure(
        AppError(kind = AppError.Kind.NOT_FOUND, message = "percakapan tidak ditemukan")
    )
}
