package id.instrumen.android.p7

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.instrumen.android.data.RetentionExecutor
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.CompletionRunEntity
import id.instrumen.core.database.entity.CredentialEntity
import id.instrumen.core.database.entity.EmbeddingRecordEntity
import id.instrumen.core.database.entity.ResponseRecordEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.database.entity.UsageEventEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.KeystoreCredentialStore
import id.instrumen.core.datastore.security.SecureKeyMaterial
import id.instrumen.core.model.CompletionRunStatus
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.CredentialStatus
import id.instrumen.core.model.RequestKind
import id.instrumen.core.model.ResponseRecordStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

private class RetentionTestClock(var now: Long) : Clock {
    override fun nowMillis(): Long = now
}

class RetentionInstrumentedTest {

    private lateinit var db: AppDatabase
    private lateinit var store: KeystoreCredentialStore
    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var executor: RetentionExecutor
    private lateinit var keyMaterial: SecureKeyMaterial
    private val clock = RetentionTestClock(NOW)

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        keyMaterial = SecureKeyMaterial("instrumen_p7_retention_" + System.nanoTime())
        store = KeystoreCredentialStore(context, keyMaterial)
        settingsDataStore = SettingsDataStore(context)
        executor = RetentionExecutor(
            database = db,
            settingsDataStore = settingsDataStore,
            credentialSecretStore = store,
            credentialDao = db.credentialDao(),
            clock = clock
        )
        settingsDataStore.setUsageRetentionDays(7)
        settingsDataStore.setResponseRetentionDays(7)
        settingsDataStore.setSaveEmbeddingHistory(true)
        settingsDataStore.setSaveCompletionHistory(true)
    }

    @After
    fun tearDown() {
        runCatching { store.deleteAllEntries() }
        runCatching { keyMaterial.deleteKey() }
        runCatching { db.close() }
    }

    private suspend fun seedProfileAndCredential() {
        db.serverProfileDao().upsert(
            ServerProfileEntity(
                id = "prof-r",
                name = "Retensi",
                chatBaseUrl = "http://127.0.0.1:3000",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        db.credentialDao().upsert(
            CredentialEntity(
                id = "cred-1",
                profileId = "prof-r",
                kind = CredentialKind.API_KEY,
                label = "kunci",
                storageKey = "known-key",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
    }

    private fun usage(id: Long, createdAt: Long) = UsageEventEntity(
        id = id,
        profileId = "prof-r",
        credentialId = null,
        conversationId = null,
        messageId = null,
        requestKind = RequestKind.CHAT_STREAM,
        modelId = "pinned",
        createdAt = createdAt
    )

    private fun response(id: String, createdAt: Long, expiresAt: Long?) = ResponseRecordEntity(
        id = id,
        profileId = "prof-r",
        credentialId = null,
        modelId = "pinned",
        status = ResponseRecordStatus.COMPLETED,
        inputJson = "\"halo\"",
        outputText = "Halo",
        storedOnServer = true,
        serverCreatedAt = createdAt / 1000,
        expiresAt = expiresAt,
        createdAt = createdAt,
        updatedAt = createdAt
    )

    private fun embedding(id: String, createdAt: Long) = EmbeddingRecordEntity(
        id = id,
        profileId = "prof-r",
        credentialId = null,
        modelId = "pinned-embed",
        inputText = "teks",
        encodingFormat = "float",
        dimensions = 2,
        vectorBlob = byteArrayOf(1, 0, 0, 0),
        createdAt = createdAt
    )

    private fun completion(id: String, createdAt: Long) = CompletionRunEntity(
        id = id,
        profileId = "prof-r",
        credentialId = null,
        modelId = "pinned",
        promptJson = "[\"halo\"]",
        paramsJson = "{}",
        outputText = "Halo",
        status = CompletionRunStatus.COMPLETE,
        createdAt = createdAt,
        updatedAt = createdAt
    )

    @Test
    fun retentionDeletesOnlyExpiredRowsAndOrphanFiles() = runBlocking {
        seedProfileAndCredential()
        val cutoff = NOW - 7 * DAY
        db.usageEventDao().insert(usage(1, NOW - 30 * DAY))
        db.usageEventDao().insert(usage(2, cutoff))
        db.usageEventDao().insert(usage(3, NOW - DAY))
        db.responseRecordDao().upsert(response("resp-expired", NOW - DAY, expiresAt = NOW / 1000 - 10))
        db.responseRecordDao().upsert(response("resp-old", NOW - 30 * DAY, expiresAt = NOW / 1000 + 100_000))
        db.responseRecordDao().upsert(response("resp-fresh", NOW - DAY, expiresAt = NOW / 1000 + 100_000))
        db.embeddingRecordDao().insert(embedding("emb-old", NOW - 30 * DAY))
        db.embeddingRecordDao().insert(embedding("emb-new", NOW - DAY))
        db.completionRunDao().insert(completion("run-old", NOW - 30 * DAY))
        db.completionRunDao().insert(completion("run-new", NOW - DAY))

        store.save("known-key", "cred-1", "prof-r", "llm_test_secret_value")
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "credentials/ghost.bin").writeBytes(byteArrayOf(9, 9))

        val report = executor.runRetention()

        assertEquals(1, report.usageDeleted)
        assertEquals(2, report.responsesDeleted)
        assertEquals(1, report.embeddingsDeleted)
        assertEquals(1, report.completionsDeleted)
        assertEquals(1, report.orphanFilesDeleted)

        val usageLeft = db.usageEventDao().observeRecent(null, 0L).first()
        assertEquals(listOf(2L, 3L), usageLeft.map { it.id }.sorted())
        val responsesLeft = db.responseRecordDao().observeAll(null).first().map { it.id }.sorted()
        assertEquals(listOf("resp-fresh"), responsesLeft)
        assertEquals(listOf("emb-new"), db.embeddingRecordDao().observeRecent().first().map { it.id })
        assertEquals(
            listOf("run-new"),
            db.completionRunDao().observeRecent().first().map { it.id }
        )
        assertTrue(store.load("known-key", "cred-1", "prof-r") != null)
        assertFalse(File(context.filesDir, "credentials/ghost.bin").exists())
    }

    @Test
    fun retentionSkipsOptInHistoryWhenDisabled() = runBlocking {
        seedProfileAndCredential()
        settingsDataStore.setSaveEmbeddingHistory(false)
        settingsDataStore.setSaveCompletionHistory(false)
        db.embeddingRecordDao().insert(embedding("emb-old", NOW - 30 * DAY))
        db.completionRunDao().insert(completion("run-old", NOW - 30 * DAY))

        val report = executor.runRetention()

        assertEquals(0, report.embeddingsDeleted)
        assertEquals(0, report.completionsDeleted)
        assertEquals(1, db.embeddingRecordDao().observeRecent().first().size)
        assertEquals(1, db.completionRunDao().observeRecent().first().size)
    }

    @Test
    fun wipeAllDataClearsRoomFilesAndSettings() = runBlocking {
        seedProfileAndCredential()
        settingsDataStore.setActiveProfileId("prof-r")
        store.save("known-key", "cred-1", "prof-r", "llm_test_secret_value")
        db.usageEventDao().insert(usage(1, NOW))

        executor.wipeAllData()

        assertTrue(db.responseRecordDao().observeAll(null).first().isEmpty())
        assertTrue(db.usageEventDao().observeRecent(null, 0L).first().isEmpty())
        assertTrue(db.embeddingRecordDao().observeRecent().first().isEmpty())
        assertTrue(store.listEntryFiles().isEmpty())
        val settings = settingsDataStore.settings.first()
        assertNull(settings.activeProfileId)
        assertEquals(90, settings.usageRetentionDays)
        assertEquals(false, settings.developerMetricsEnabled)
    }

    private companion object {
        const val DAY = 86_400_000L
        const val NOW = 40L * DAY
    }
}
