package id.instrumen.core.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import id.instrumen.core.database.entity.CredentialEntity
import id.instrumen.core.database.entity.ModelCacheEntity
import id.instrumen.core.database.entity.QuotaSnapshotEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.CredentialStatus
import id.instrumen.core.model.HealthStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface ServerProfileDao {

    @Query("SELECT * FROM server_profiles ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<ServerProfileEntity>>

    @Query("SELECT * FROM server_profiles WHERE id = :id")
    suspend fun getById(id: String): ServerProfileEntity?

    @Upsert
    suspend fun upsert(profile: ServerProfileEntity)

    @Delete
    suspend fun delete(profile: ServerProfileEntity)

    @Query(
        "UPDATE server_profiles SET last_health = :health, last_ready_model = :readyModel, " +
            "last_connected_at = :connectedAt, updated_at = :updatedAt WHERE id = :id"
    )
    suspend fun updateHealth(
        id: String,
        health: HealthStatus,
        readyModel: String?,
        connectedAt: Long?,
        updatedAt: Long
    )
}

@Dao
interface CredentialDao {

    @Query("SELECT * FROM credentials WHERE profile_id = :profileId ORDER BY created_at ASC")
    fun observeForProfile(profileId: String): Flow<List<CredentialEntity>>

    @Query("SELECT * FROM credentials WHERE profile_id = :profileId ORDER BY created_at ASC")
    suspend fun getForProfile(profileId: String): List<CredentialEntity>

    @Query(
        "SELECT * FROM credentials WHERE profile_id = :profileId AND kind = :kind " +
            "AND status = :activeStatus LIMIT 1"
    )
    suspend fun getActive(
        profileId: String,
        kind: CredentialKind,
        activeStatus: CredentialStatus = CredentialStatus.ACTIVE
    ): CredentialEntity?

    @Query(
        "SELECT * FROM credentials WHERE profile_id = :profileId AND kind = :kind " +
            "ORDER BY created_at DESC LIMIT 1"
    )
    suspend fun getLatestForProfileKind(
        profileId: String,
        kind: CredentialKind
    ): CredentialEntity?

    @Query("SELECT * FROM credentials WHERE id = :id")
    suspend fun getById(id: String): CredentialEntity?

    @Upsert
    suspend fun upsert(credential: CredentialEntity)

    @Query("UPDATE credentials SET status = :status, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateStatus(
        id: String,
        status: CredentialStatus,
        updatedAt: Long
    )

    @Query("DELETE FROM credentials WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT storage_key FROM credentials")
    suspend fun allStorageKeys(): List<String>
}

@Dao
interface ModelCacheDao {

    @Query("SELECT * FROM models_cache WHERE profile_id = :profileId ORDER BY model_id ASC")
    fun observeModels(profileId: String): Flow<List<ModelCacheEntity>>

    @Query("SELECT * FROM models_cache WHERE profile_id = :profileId ORDER BY model_id ASC")
    suspend fun getModels(profileId: String): List<ModelCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(models: List<ModelCacheEntity>)

    @Query("DELETE FROM models_cache WHERE profile_id = :profileId")
    suspend fun deleteForProfile(profileId: String)

    @Query("UPDATE models_cache SET is_default = (model_id = :modelId) WHERE profile_id = :profileId")
    suspend fun setDefault(
        profileId: String,
        modelId: String
    )
}

@Dao
interface QuotaSnapshotDao {

    @Query(
        "SELECT * FROM quota_snapshots WHERE profile_id = :profileId AND credential_id = :credentialId"
    )
    fun observe(
        profileId: String,
        credentialId: String
    ): Flow<QuotaSnapshotEntity?>

    @Upsert
    suspend fun upsert(snapshot: QuotaSnapshotEntity)
}
