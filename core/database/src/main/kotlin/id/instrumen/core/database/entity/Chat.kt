package id.instrumen.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.MessageRole
import id.instrumen.core.model.MessageStatus
import id.instrumen.core.model.RequestKind
import id.instrumen.core.model.ToolCallStatus

/** Percakapan chat + parameter sampling per percakapan (`02` §3.4). */
@Entity(
    tableName = "conversations",
    foreignKeys = [
        ForeignKey(
            entity = ServerProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["profile_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["updated_at"], name = "idx_conversations_updated"),
        Index(value = ["profile_id"], name = "idx_conversations_profile"),
        Index(value = ["archived_at"], name = "idx_conversations_archived")
    ]
)
data class ConversationEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "profile_id") val profileId: String? = null,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "system_prompt") val systemPrompt: String? = null,
    @ColumnInfo(name = "temperature") val temperature: Float = 1.0f,
    @ColumnInfo(name = "top_p") val topP: Float = 1.0f,
    @ColumnInfo(name = "top_k") val topK: Int? = null,
    @ColumnInfo(name = "max_tokens") val maxTokens: Int = 256,
    @ColumnInfo(name = "repetition_penalty") val repetitionPenalty: Float = 1.0f,
    @ColumnInfo(name = "seed") val seed: Long? = null,
    @ColumnInfo(name = "stop_json") val stopJson: String = "[]",
    @ColumnInfo(name = "response_format_json") val responseFormatJson: String? = null,
    @ColumnInfo(name = "tool_choice") val toolChoice: String? = null,
    @ColumnInfo(name = "use_tools") val useTools: Boolean = false,
    @ColumnInfo(name = "stream") val stream: Boolean = true,
    @ColumnInfo(name = "include_usage") val includeUsage: Boolean = true,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "archived_at") val archivedAt: Long? = null
)

/** Pesan dalam percakapan (`02` §3.5); unique `(conversation_id, sequence)`. */
@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(
            value = ["conversation_id", "sequence"],
            name = "idx_messages_conversation_sequence",
            unique = true
        ),
        Index(value = ["status"], name = "idx_messages_status")
    ]
)
data class MessageEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    @ColumnInfo(name = "sequence") val sequence: Int,
    @ColumnInfo(name = "role") val role: MessageRole,
    @ColumnInfo(name = "content") val content: String,
    @ColumnInfo(name = "tool_call_id") val toolCallId: String? = null,
    @ColumnInfo(name = "status") val status: MessageStatus = MessageStatus.COMPLETE,
    @ColumnInfo(name = "finish_reason") val finishReason: LocalFinishReason? = null,
    @ColumnInfo(name = "remote_id") val remoteId: String? = null,
    @ColumnInfo(name = "prompt_tokens") val promptTokens: Int? = null,
    @ColumnInfo(name = "completion_tokens") val completionTokens: Int? = null,
    @ColumnInfo(name = "total_tokens") val totalTokens: Int? = null,
    @ColumnInfo(name = "usage_partial") val usagePartial: Boolean = false,
    @ColumnInfo(name = "error_code") val errorCode: String? = null,
    @ColumnInfo(name = "error_message") val errorMessage: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "completed_at") val completedAt: Long? = null
)

/** Definisi tool yang dapat diaktifkan per percakapan (`02` §3.6). */
@Entity(
    tableName = "tool_definitions",
    indices = [Index(value = ["name"], name = "idx_tool_definitions_name", unique = true)]
)
data class ToolDefinitionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "description") val description: String = "",
    @ColumnInfo(name = "parameters_json") val parametersJson: String,
    @ColumnInfo(name = "strict") val strict: Boolean? = null,
    @ColumnInfo(name = "enabled") val enabled: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/** Tool call yang menempel pada pesan (`02` §3.7). */
@Entity(
    tableName = "tool_calls",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ToolDefinitionEntity::class,
            parentColumns = ["id"],
            childColumns = ["tool_definition_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index(value = ["message_id"], name = "idx_tool_calls_message")]
)
data class ToolCallEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "message_id") val messageId: String,
    @ColumnInfo(name = "tool_definition_id") val toolDefinitionId: String? = null,
    @ColumnInfo(name = "tool_name") val toolName: String,
    @ColumnInfo(name = "arguments_json") val argumentsJson: String,
    @ColumnInfo(name = "arguments_valid") val argumentsValid: Boolean = false,
    @ColumnInfo(name = "status") val status: ToolCallStatus = ToolCallStatus.STREAMING,
    @ColumnInfo(name = "result_json") val resultJson: String? = null,
    @ColumnInfo(name = "error_message") val errorMessage: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/** Event pemakaian token (`02` §3.8); token NULL + `partial` bila tidak diterima. */
@Entity(
    tableName = "usage_events",
    foreignKeys = [
        ForeignKey(
            entity = ServerProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["profile_id"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = CredentialEntity::class,
            parentColumns = ["id"],
            childColumns = ["credential_id"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["created_at"], name = "idx_usage_created"),
        Index(value = ["profile_id", "created_at"], name = "idx_usage_profile_created"),
        Index(value = ["credential_id", "created_at"], name = "idx_usage_credential_created")
    ]
)
data class UsageEventEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(name = "profile_id") val profileId: String? = null,
    @ColumnInfo(name = "credential_id") val credentialId: String? = null,
    @ColumnInfo(name = "conversation_id") val conversationId: String? = null,
    @ColumnInfo(name = "message_id") val messageId: String? = null,
    @ColumnInfo(name = "request_kind") val requestKind: RequestKind,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "prompt_tokens") val promptTokens: Int? = null,
    @ColumnInfo(name = "completion_tokens") val completionTokens: Int? = null,
    @ColumnInfo(name = "total_tokens") val totalTokens: Int? = null,
    @ColumnInfo(name = "cancelled") val cancelled: Boolean = false,
    @ColumnInfo(name = "partial") val partial: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long
)
