package id.instrumen.android.data

import androidx.room.withTransaction
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.dao.CredentialDao
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.CredentialSecretStore
import id.instrumen.features.domain.RetentionPolicy
import id.instrumen.features.domain.orphanCredentialFiles
import kotlinx.coroutines.flow.first

/** Hasil satu run retensi (jumlah baris/file yang dihapus). */
data class RetentionReport(
    val responsesDeleted: Int,
    val usageDeleted: Int,
    val embeddingsDeleted: Int,
    val completionsDeleted: Int,
    val orphanFilesDeleted: Int
)

/**
 * Pelaksana kebijakan retensi (`02` §9.2): membaca SettingsState, menghitung
 * plan via `RetentionPolicy`, lalu menjalankan penghapusan pada DAO dan file
 * kredensial yatim. Dipanggil sekali sehari oleh RetentionWorker dan dapat
 * dipanggil manual untuk pengujian.
 */
class RetentionExecutor(
    private val database: AppDatabase,
    private val settingsDataStore: SettingsDataStore,
    private val credentialSecretStore: CredentialSecretStore,
    private val credentialDao: CredentialDao,
    private val clock: Clock
) {

    suspend fun runRetention(): RetentionReport {
        val settings = settingsDataStore.settings.first()
        val now = clock.nowMillis()
        val plan = RetentionPolicy.plan(
            nowMillis = now,
            usageRetentionDays = settings.usageRetentionDays,
            responseRetentionDays = settings.responseRetentionDays,
            embeddingHistoryEnabled = settings.saveEmbeddingHistory,
            completionHistoryEnabled = settings.saveCompletionHistory
        )
        val responsesDeleted = database.responseRecordDao().deleteExpired(
            nowSeconds = now / MILLIS_PER_SECOND,
            olderThanMs = plan.responseCutoffMillis
        )
        val usageDeleted = database.usageEventDao().deleteOlderThan(plan.usageCutoffMillis)
        val embeddingsDeleted = plan.embeddingCutoffMillis?.let { cutoff ->
            database.embeddingRecordDao().deleteOlderThan(cutoff)
        } ?: 0
        val completionsDeleted = plan.completionCutoffMillis?.let { cutoff ->
            database.completionRunDao().deleteOlderThan(cutoff)
        } ?: 0
        val orphanFiles = orphanCredentialFiles(
            fileNames = credentialSecretStore.listEntryFiles(),
            storageKeys = credentialDao.allStorageKeys()
        )
        var orphanFilesDeleted = 0
        orphanFiles.forEach { fileName ->
            // Hapus nama file hasil listing secara langsung (tanpa sanitasi ulang)
            // agar nama asing dengan karakter tidak aman tidak meleset ke file lain.
            if (credentialSecretStore.deleteEntryFile(fileName)) orphanFilesDeleted++
        }
        return RetentionReport(
            responsesDeleted = responsesDeleted,
            usageDeleted = usageDeleted,
            embeddingsDeleted = embeddingsDeleted,
            completionsDeleted = completionsDeleted,
            orphanFilesDeleted = orphanFilesDeleted
        )
    }

    /** Hapus semua data: Room, file kredensial, dan reset DataStore ke default. */
    suspend fun wipeAllData() {
        database.withTransaction {
            database.clearAllTables()
        }
        credentialSecretStore.deleteAllEntries()
        settingsDataStore.resetAll()
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
    }
}
