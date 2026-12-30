package id.instrumen.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import id.instrumen.core.database.entity.CompletionRunEntity
import id.instrumen.core.database.entity.EmbeddingRecordEntity
import id.instrumen.core.database.entity.ResponseRecordEntity
import id.instrumen.core.model.ResponseRecordStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface ResponseRecordDao {

    @Query(
        "SELECT * FROM response_records WHERE (:profileId IS NULL OR profile_id = :profileId) " +
            "ORDER BY created_at DESC"
    )
    fun observeAll(profileId: String?): Flow<List<ResponseRecordEntity>>

    @Query("SELECT * FROM response_records WHERE id = :id")
    suspend fun getById(id: String): ResponseRecordEntity?

    @Upsert
    suspend fun upsert(record: ResponseRecordEntity)

    @Query(
        "UPDATE response_records SET status = :status, output_text = :outputText, " +
            "prompt_tokens = :promptTokens, completion_tokens = :completionTokens, " +
            "total_tokens = :totalTokens, last_synced_at = :syncedAt, updated_at = :updatedAt WHERE id = :id"
    )
    suspend fun updateStatusAndOutput(
        id: String,
        status: ResponseRecordStatus,
        outputText: String,
        promptTokens: Int?,
        completionTokens: Int?,
        totalTokens: Int?,
        syncedAt: Long?,
        updatedAt: Long
    )

    @Query(
        "DELETE FROM response_records WHERE (expires_at IS NOT NULL AND expires_at < :nowSeconds) " +
            "OR created_at < :olderThanMs"
    )
    suspend fun deleteExpired(
        nowSeconds: Long,
        olderThanMs: Long
    ): Int
}

@Dao
interface EmbeddingRecordDao {

    @Query("SELECT * FROM embedding_records ORDER BY created_at DESC")
    fun observeRecent(): Flow<List<EmbeddingRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: EmbeddingRecordEntity)

    @Query("DELETE FROM embedding_records")
    suspend fun deleteAll()

    @Query("DELETE FROM embedding_records WHERE created_at < :olderThan")
    suspend fun deleteOlderThan(olderThan: Long): Int
}

@Dao
interface CompletionRunDao {

    @Query("SELECT * FROM completion_runs ORDER BY created_at DESC")
    fun observeRecent(): Flow<List<CompletionRunEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(run: CompletionRunEntity)

    @Query("DELETE FROM completion_runs WHERE created_at < :olderThan")
    suspend fun deleteOlderThan(olderThan: Long): Int
}
