package id.instrumen.core.database.di

import android.content.Context
import androidx.room.Room
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.repository.MessageFinalizer
import id.instrumen.core.database.repository.ModelCacheRepository
import id.instrumen.core.database.repository.ServerProfileRepository
import org.koin.dsl.module

/** Nama file database lokal (`02` §3). */
const val DATABASE_NAME = "instrumen.db"

/**
 * Binding Room + DAO + repository berbasis DAO (`02` §8 databaseModule).
 * Tanpa `fallbackToDestructiveMigration`: migrasi berikutnya wajib eksplisit.
 * Membutuhkan binding [Context] dari `androidContext` di composition root.
 */
val databaseModule = module {
    single {
        Room.databaseBuilder(get<Context>(), AppDatabase::class.java, DATABASE_NAME)
            .build()
    }
    single { get<AppDatabase>().serverProfileDao() }
    single { get<AppDatabase>().credentialDao() }
    single { get<AppDatabase>().modelCacheDao() }
    single { get<AppDatabase>().conversationDao() }
    single { get<AppDatabase>().messageDao() }
    single { get<AppDatabase>().toolCallDao() }
    single { get<AppDatabase>().toolDefinitionDao() }
    single { get<AppDatabase>().usageEventDao() }
    single { get<AppDatabase>().quotaSnapshotDao() }
    single { get<AppDatabase>().responseRecordDao() }
    single { get<AppDatabase>().embeddingRecordDao() }
    single { get<AppDatabase>().completionRunDao() }

    single { ServerProfileRepository(get()) }
    single { ModelCacheRepository(get(), get()) }
    single { MessageFinalizer(get(), get()) }
}
