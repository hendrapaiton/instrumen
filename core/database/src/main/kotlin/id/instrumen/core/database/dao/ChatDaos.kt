package id.instrumen.core.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Upsert
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.MessageEntity
import id.instrumen.core.database.entity.ToolCallEntity
import id.instrumen.core.database.entity.ToolDefinitionEntity
import id.instrumen.core.database.entity.UsageEventEntity
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.MessageStatus
import id.instrumen.core.model.ToolCallStatus
import kotlinx.coroutines.flow.Flow

/** Pesan beserta tool call-nya (`02` §4 MessageDao). */
data class MessageWithToolCalls(
    @Embedded val message: MessageEntity,
    @Relation(parentColumn = "id", entityColumn = "message_id")
    val toolCalls: List<ToolCallEntity>
)

@Dao
interface ConversationDao {

    @Query(
        "SELECT * FROM conversations WHERE (:profileId IS NULL OR profile_id = :profileId) " +
            "ORDER BY updated_at DESC"
    )
    fun observeAll(profileId: String?): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun getById(id: String): ConversationEntity?

    @Upsert
    suspend fun upsert(conversation: ConversationEntity)

    @Query("UPDATE conversations SET updated_at = :updatedAt WHERE id = :id")
    suspend fun touch(
        id: String,
        updatedAt: Long
    )

    @Delete
    suspend fun delete(conversation: ConversationEntity)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface MessageDao {

    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId ORDER BY sequence ASC"
    )
    fun observeRawByConversation(conversationId: String): Flow<List<MessageEntity>>

    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId ORDER BY sequence ASC"
    )
    fun observeByConversation(conversationId: String): Flow<List<MessageWithToolCalls>>

    @Query("SELECT COALESCE(MAX(sequence), -1) + 1 FROM messages WHERE conversation_id = :conversationId")
    suspend fun nextSequence(conversationId: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(message: MessageEntity)

    @Query(
        "UPDATE messages SET content = :content, updated_at = :updatedAt WHERE id = :id"
    )
    suspend fun appendContent(
        id: String,
        content: String,
        updatedAt: Long
    )

    @Query(
        "UPDATE messages SET status = :status, finish_reason = :finishReason, remote_id = :remoteId, " +
            "prompt_tokens = :promptTokens, completion_tokens = :completionTokens, " +
            "total_tokens = :totalTokens, usage_partial = :usagePartial, error_code = :errorCode, " +
            "error_message = :errorMessage, content = :content, completed_at = :completedAt, " +
            "updated_at = :updatedAt WHERE id = :id"
    )
    suspend fun finalizeMessage(
        id: String,
        content: String,
        status: MessageStatus,
        finishReason: LocalFinishReason?,
        remoteId: String?,
        promptTokens: Int?,
        completionTokens: Int?,
        totalTokens: Int?,
        usagePartial: Boolean,
        errorCode: String?,
        errorMessage: String?,
        completedAt: Long?,
        updatedAt: Long
    )

    @Query(
        "UPDATE messages SET status = 'INTERRUPTED', updated_at = :updatedAt WHERE status = 'STREAMING'"
    )
    suspend fun markInterruptedForStreaming(updatedAt: Long): Int

    @Query("SELECT * FROM messages WHERE conversation_id = :conversationId ORDER BY sequence ASC")
    suspend fun getByConversation(conversationId: String): List<MessageEntity>
}

@Dao
interface ToolCallDao {

    @Query("SELECT * FROM tool_calls WHERE message_id = :messageId ORDER BY created_at ASC")
    fun observeByMessage(messageId: String): Flow<List<ToolCallEntity>>

    @Upsert
    suspend fun upsert(toolCall: ToolCallEntity)

    @Query(
        "UPDATE tool_calls SET arguments_json = :argumentsJson, updated_at = :updatedAt WHERE id = :id"
    )
    suspend fun updateArguments(
        id: String,
        argumentsJson: String,
        updatedAt: Long
    )

    @Query(
        "UPDATE tool_calls SET status = :status, arguments_valid = :valid, error_message = :errorMessage, " +
            "updated_at = :updatedAt WHERE id = :id"
    )
    suspend fun finishArguments(
        id: String,
        status: ToolCallStatus,
        valid: Boolean,
        errorMessage: String?,
        updatedAt: Long
    )

    @Query("UPDATE tool_calls SET status = 'APPROVED', updated_at = :updatedAt WHERE id = :id")
    suspend fun markApproved(
        id: String,
        updatedAt: Long
    )

    @Query("UPDATE tool_calls SET result_json = :resultJson, status = :status, updated_at = :updatedAt WHERE id = :id")
    suspend fun setResult(
        id: String,
        resultJson: String,
        status: ToolCallStatus,
        updatedAt: Long
    )
}

@Dao
interface ToolDefinitionDao {

    @Query("SELECT * FROM tool_definitions ORDER BY name ASC")
    fun observeAll(): Flow<List<ToolDefinitionEntity>>

    @Query("SELECT COUNT(*) FROM tool_definitions WHERE enabled = 1")
    suspend fun countEnabled(): Int

    @Upsert
    suspend fun upsert(definition: ToolDefinitionEntity)

    @Delete
    suspend fun delete(definition: ToolDefinitionEntity)
}

@Dao
interface UsageEventDao {

    @Query(
        "SELECT * FROM usage_events WHERE (:profileId IS NULL OR profile_id = :profileId) " +
            "AND created_at >= :since ORDER BY created_at DESC"
    )
    fun observeRecent(
        profileId: String?,
        since: Long
    ): Flow<List<UsageEventEntity>>

    @Query(
        "SELECT COALESCE(SUM(total_tokens), 0) FROM usage_events WHERE created_at >= :since"
    )
    suspend fun sumTotalTokensSince(since: Long): Long

    @Insert
    suspend fun insert(event: UsageEventEntity)

    @Query("DELETE FROM usage_events WHERE created_at < :olderThan")
    suspend fun deleteOlderThan(olderThan: Long): Int
}
