package id.instrumen.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import id.instrumen.core.model.CompletionRunStatus
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.ResponseRecordStatus

/** Cermin lokal record `/v1/responses` (`02` §3.10); server TTL 3600 s. */
@Entity(
    tableName = "response_records",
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
        )
    ],
    indices = [
        Index(value = ["profile_id", "created_at"], name = "idx_response_profile_created"),
        Index(value = ["expires_at"], name = "idx_response_expires"),
        Index(value = ["status"], name = "idx_response_status")
    ]
)
data class ResponseRecordEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "profile_id") val profileId: String? = null,
    @ColumnInfo(name = "credential_id") val credentialId: String? = null,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "status") val status: ResponseRecordStatus,
    @ColumnInfo(name = "input_json") val inputJson: String,
    @ColumnInfo(name = "output_text") val outputText: String,
    @ColumnInfo(name = "prompt_tokens") val promptTokens: Int? = null,
    @ColumnInfo(name = "completion_tokens") val completionTokens: Int? = null,
    @ColumnInfo(name = "total_tokens") val totalTokens: Int? = null,
    @ColumnInfo(name = "stored_on_server") val storedOnServer: Boolean = true,
    @ColumnInfo(name = "server_created_at") val serverCreatedAt: Long? = null,
    @ColumnInfo(name = "expires_at") val expiresAt: Long? = null,
    @ColumnInfo(name = "last_synced_at") val lastSyncedAt: Long? = null,
    @ColumnInfo(name = "error_message") val errorMessage: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/** Riwayat embedding opt-in (`02` §3.11); vektor disimpan sebagai float32 LE. */
@Entity(
    tableName = "embedding_records",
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
        )
    ],
    indices = [
        Index(value = ["created_at"], name = "idx_embedding_created"),
        Index(value = ["profile_id", "created_at"], name = "idx_embedding_profile_created")
    ]
)
data class EmbeddingRecordEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "profile_id") val profileId: String? = null,
    @ColumnInfo(name = "credential_id") val credentialId: String? = null,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "input_text") val inputText: String,
    @ColumnInfo(name = "encoding_format") val encodingFormat: String,
    @ColumnInfo(name = "dimensions") val dimensions: Int,
    @ColumnInfo(name = "vector_blob") val vectorBlob: ByteArray,
    @ColumnInfo(name = "prompt_tokens") val promptTokens: Int? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmbeddingRecordEntity) return false
        return id == other.id && profileId == other.profileId && credentialId == other.credentialId &&
            modelId == other.modelId && inputText == other.inputText &&
            encodingFormat == other.encodingFormat && dimensions == other.dimensions &&
            vectorBlob.contentEquals(other.vectorBlob) && promptTokens == other.promptTokens &&
            createdAt == other.createdAt
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + vectorBlob.contentHashCode()
        result = 31 * result + createdAt.hashCode()
        return result
    }
}

/** Riwayat completion legacy opt-in (`02` §3.12). */
@Entity(
    tableName = "completion_runs",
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
        )
    ],
    indices = [Index(value = ["created_at"], name = "idx_completion_runs_created")]
)
data class CompletionRunEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "profile_id") val profileId: String? = null,
    @ColumnInfo(name = "credential_id") val credentialId: String? = null,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "prompt_json") val promptJson: String,
    @ColumnInfo(name = "params_json") val paramsJson: String,
    @ColumnInfo(name = "output_text") val outputText: String,
    @ColumnInfo(name = "finish_reason") val finishReason: LocalFinishReason? = null,
    @ColumnInfo(name = "prompt_tokens") val promptTokens: Int? = null,
    @ColumnInfo(name = "completion_tokens") val completionTokens: Int? = null,
    @ColumnInfo(name = "total_tokens") val totalTokens: Int? = null,
    @ColumnInfo(name = "status") val status: CompletionRunStatus,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)
