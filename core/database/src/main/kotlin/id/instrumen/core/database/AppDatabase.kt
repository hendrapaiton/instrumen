package id.instrumen.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import id.instrumen.core.database.dao.CompletionRunDao
import id.instrumen.core.database.dao.ConversationDao
import id.instrumen.core.database.dao.CredentialDao
import id.instrumen.core.database.dao.EmbeddingRecordDao
import id.instrumen.core.database.dao.MessageDao
import id.instrumen.core.database.dao.ModelCacheDao
import id.instrumen.core.database.dao.QuotaSnapshotDao
import id.instrumen.core.database.dao.ResponseRecordDao
import id.instrumen.core.database.dao.ServerProfileDao
import id.instrumen.core.database.dao.ToolCallDao
import id.instrumen.core.database.dao.ToolDefinitionDao
import id.instrumen.core.database.dao.UsageEventDao
import id.instrumen.core.database.entity.CompletionRunEntity
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.CredentialEntity
import id.instrumen.core.database.entity.EmbeddingRecordEntity
import id.instrumen.core.database.entity.MessageEntity
import id.instrumen.core.database.entity.ModelCacheEntity
import id.instrumen.core.database.entity.QuotaSnapshotEntity
import id.instrumen.core.database.entity.ResponseRecordEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.database.entity.ToolCallEntity
import id.instrumen.core.database.entity.ToolDefinitionEntity
import id.instrumen.core.database.entity.UsageEventEntity

/**
 * Database lokal v1 (`02` §3, §9.1): 12 tabel, skema diekspor ke `schemas/`.
 * Tanpa `fallbackToDestructiveMigration` — perubahan skema berikutnya wajib
 * `Migration(n, n+1)` eksplisit + migration test.
 */
@Database(
    version = 1,
    exportSchema = true,
    entities = [
        ServerProfileEntity::class,
        CredentialEntity::class,
        ModelCacheEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        ToolDefinitionEntity::class,
        ToolCallEntity::class,
        UsageEventEntity::class,
        QuotaSnapshotEntity::class,
        ResponseRecordEntity::class,
        EmbeddingRecordEntity::class,
        CompletionRunEntity::class
    ]
)
// 12 abstract DAO getter adalah pola wajib Room untuk 12 tabel — bukan kompleksitas nyata.
@Suppress("TooManyFunctions")
abstract class AppDatabase : RoomDatabase() {
    abstract fun serverProfileDao(): ServerProfileDao
    abstract fun credentialDao(): CredentialDao
    abstract fun modelCacheDao(): ModelCacheDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun toolCallDao(): ToolCallDao
    abstract fun toolDefinitionDao(): ToolDefinitionDao
    abstract fun usageEventDao(): UsageEventDao
    abstract fun quotaSnapshotDao(): QuotaSnapshotDao
    abstract fun responseRecordDao(): ResponseRecordDao
    abstract fun embeddingRecordDao(): EmbeddingRecordDao
    abstract fun completionRunDao(): CompletionRunDao
}
