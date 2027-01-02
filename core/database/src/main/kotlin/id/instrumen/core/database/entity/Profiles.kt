package id.instrumen.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import id.instrumen.core.model.AuthMode
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.CredentialStatus
import id.instrumen.core.model.HealthStatus

/** Profil koneksi server (`02` §3.1). Satu profil menunjuk chat + embed URL. */
@Entity(
    tableName = "server_profiles",
    indices = [Index(value = ["updated_at"], name = "idx_profiles_updated")]
)
data class ServerProfileEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "chat_base_url") val chatBaseUrl: String,
    @ColumnInfo(name = "embed_base_url") val embedBaseUrl: String? = null,
    @ColumnInfo(name = "auth_mode") val authMode: AuthMode = AuthMode.API_KEY,
    @ColumnInfo(name = "default_model") val defaultModel: String? = null,
    @ColumnInfo(name = "default_embed_model") val defaultEmbedModel: String? = null,
    @ColumnInfo(name = "context_window_hint") val contextWindowHint: Int = 1024,
    @ColumnInfo(name = "hard_max_tokens_hint") val hardMaxTokensHint: Int = 512,
    @ColumnInfo(name = "max_tokens_default") val maxTokensDefault: Int = 256,
    @ColumnInfo(name = "last_health") val lastHealth: HealthStatus = HealthStatus.UNKNOWN,
    @ColumnInfo(name = "last_ready_model") val lastReadyModel: String? = null,
    @ColumnInfo(name = "last_connected_at") val lastConnectedAt: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/**
 * Metadata kredensial TANPA kolom secret (`02` §3.2). Secret hanya berada di
 * KeystoreCredentialStore; `keyPrefix` aman ditampilkan.
 */
@Entity(
    tableName = "credentials",
    foreignKeys = [
        ForeignKey(
            entity = ServerProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["profile_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["profile_id", "status"], name = "idx_credentials_profile_status"),
        Index(value = ["profile_id"], name = "idx_credentials_profile")
    ]
)
data class CredentialEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "profile_id") val profileId: String,
    @ColumnInfo(name = "kind") val kind: CredentialKind,
    @ColumnInfo(name = "label") val label: String,
    @ColumnInfo(name = "key_prefix") val keyPrefix: String? = null,
    @ColumnInfo(name = "status") val status: CredentialStatus = CredentialStatus.ACTIVE,
    @ColumnInfo(name = "storage_key") val storageKey: String,
    @ColumnInfo(name = "token_expires_at") val tokenExpiresAt: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "last_used_at") val lastUsedAt: Long? = null
)

/** Cache daftar model per profil (`02` §3.3); refresh manual/≥5 menit (kuota). */
@Entity(
    tableName = "models_cache",
    primaryKeys = ["profile_id", "model_id"],
    foreignKeys = [
        ForeignKey(
            entity = ServerProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["profile_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ModelCacheEntity(
    @ColumnInfo(name = "profile_id") val profileId: String,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "object_type") val objectType: String,
    @ColumnInfo(name = "owned_by") val ownedBy: String,
    @ColumnInfo(name = "created_server") val createdServer: Long,
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
    @ColumnInfo(name = "is_default") val isDefault: Boolean = false
)

/** Snapshot header kuota terakhir (`02` §3.9); bukan sumber kebenaran server. */
@Entity(
    tableName = "quota_snapshots",
    primaryKeys = ["profile_id", "credential_id"],
    foreignKeys = [
        ForeignKey(
            entity = ServerProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["profile_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = CredentialEntity::class,
            parentColumns = ["id"],
            childColumns = ["credential_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class QuotaSnapshotEntity(
    @ColumnInfo(name = "profile_id") val profileId: String,
    @ColumnInfo(name = "credential_id") val credentialId: String,
    @ColumnInfo(name = "remaining_requests") val remainingRequests: Int? = null,
    @ColumnInfo(name = "reset_after_secs") val resetAfterSecs: Long? = null,
    @ColumnInfo(name = "retry_after_secs") val retryAfterSecs: Long? = null,
    @ColumnInfo(name = "captured_at") val capturedAt: Long,
    @ColumnInfo(name = "estimated") val estimated: Boolean = false
)
