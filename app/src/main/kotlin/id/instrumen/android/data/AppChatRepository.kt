package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.dao.ConversationDao
import id.instrumen.core.database.dao.MessageDao
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.network.OrkestraJson
import id.instrumen.features.domain.ChatMessageItem
import id.instrumen.features.domain.ChatRepository
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.ConversationItem
import id.instrumen.features.domain.SamplingParams
import id.instrumen.features.domain.ToolCallItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.util.UUID

private const val MAX_TITLE_LENGTH = 60

/** Repository percakapan/pesan berbasis Room (`02` §4). */
class AppChatRepository(
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val clock: Clock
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
                        ToolCallItem(call.id, call.toolName, call.argumentsJson, call.status)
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
