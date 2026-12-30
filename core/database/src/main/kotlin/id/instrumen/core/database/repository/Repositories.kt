package id.instrumen.core.database.repository

import androidx.room.withTransaction
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.dao.MessageDao
import id.instrumen.core.database.dao.ModelCacheDao
import id.instrumen.core.database.dao.ServerProfileDao
import id.instrumen.core.database.entity.ModelCacheEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.database.entity.UsageEventEntity
import id.instrumen.core.model.HealthStatus
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.MessageStatus
import kotlinx.coroutines.flow.Flow

/** Repository profil server (`02` §4). */
class ServerProfileRepository(private val dao: ServerProfileDao) {

    fun observeAll(): Flow<List<ServerProfileEntity>> = dao.observeAll()

    suspend fun getById(id: String): ServerProfileEntity? = dao.getById(id)

    suspend fun upsert(profile: ServerProfileEntity) = dao.upsert(profile)

    suspend fun delete(profile: ServerProfileEntity) = dao.delete(profile)

    suspend fun updateHealth(
        id: String,
        health: HealthStatus,
        readyModel: String?,
        connectedAt: Long?,
        updatedAt: Long
    ) = dao.updateHealth(id, health, readyModel, connectedAt, updatedAt)
}

/**
 * Repository cache model: `replaceAll` adalah SATU transaksi delete+insert,
 * sehingga pembaca tidak pernah melihat daftar model kosong di tengah refresh.
 */
class ModelCacheRepository(
    private val database: AppDatabase,
    private val dao: ModelCacheDao
) {

    fun observeModels(profileId: String): Flow<List<ModelCacheEntity>> = dao.observeModels(profileId)

    suspend fun replaceAll(
        profileId: String,
        models: List<ModelCacheEntity>
    ) {
        database.withTransaction {
            dao.deleteForProfile(profileId)
            dao.insertAll(models)
            Unit
        }
    }
}

/** Parameter finalisasi satu pesan assistant (`02` §4 aturan transaksi). */
data class FinalizeMessageParams(
    val messageId: String,
    val conversationId: String,
    val content: String,
    val status: MessageStatus,
    val finishReason: LocalFinishReason?,
    val remoteId: String?,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val totalTokens: Int?,
    val usagePartial: Boolean,
    val errorCode: String?,
    val errorMessage: String?,
    val usageEvent: UsageEventEntity?,
    val completedAt: Long?,
    val updatedAt: Long
)

/**
 * Finalisasi pesan + usage event + touch percakapan dalam SATU transaksi
 * Room agar tidak ada keadaan parsial bila proses mati di tengah finalisasi.
 */
class MessageFinalizer(
    private val database: AppDatabase,
    private val messageDao: MessageDao
) {

    suspend fun finalize(params: FinalizeMessageParams) {
        database.withTransaction {
            val current = checkNotNull(messageDao.getById(params.messageId)) {
                "pesan tidak ditemukan: ${params.messageId}"
            }
            messageDao.finalizeMessage(
                current.copy(
                    content = params.content,
                    status = params.status,
                    finishReason = params.finishReason,
                    remoteId = params.remoteId,
                    promptTokens = params.promptTokens,
                    completionTokens = params.completionTokens,
                    totalTokens = params.totalTokens,
                    usagePartial = params.usagePartial,
                    errorCode = params.errorCode,
                    errorMessage = params.errorMessage,
                    completedAt = params.completedAt,
                    updatedAt = params.updatedAt
                )
            )
            params.usageEvent?.let { database.usageEventDao().insert(it) }
            database.conversationDao().touch(params.conversationId, params.updatedAt)
        }
    }
}
