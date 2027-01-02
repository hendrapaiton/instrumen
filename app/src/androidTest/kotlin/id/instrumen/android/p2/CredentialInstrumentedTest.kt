package id.instrumen.android.p2

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.instrumen.android.data.CredentialRepository
import id.instrumen.android.data.NewCredential
import id.instrumen.core.common.SystemClock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.dao.CredentialDao
import id.instrumen.core.database.entity.CredentialEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.security.CredentialMetadataLookup
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.datastore.security.CredentialRef
import id.instrumen.core.datastore.security.KeystoreCredentialStore
import id.instrumen.core.datastore.security.SecureKeyMaterial
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.CredentialStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CredentialInstrumentedTest {

    private lateinit var db: AppDatabase
    private lateinit var keyMaterial: SecureKeyMaterial
    private lateinit var store: KeystoreCredentialStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        keyMaterial = SecureKeyMaterial("instrumen_test_key_" + System.nanoTime())
        store = KeystoreCredentialStore(context, keyMaterial)
    }

    @After
    fun tearDown() {
        runCatching { keyMaterial.deleteKey() }
        db.close()
    }

    private fun providerFor(dao: CredentialDao): CredentialProvider = CredentialProvider(
        store = store,
        lookup = CredentialMetadataLookup { profileId, kind ->
            dao.getLatestForProfileKind(profileId, kind)?.let { entity ->
                CredentialRef(entity.id, entity.profileId, entity.storageKey, entity.kind, entity.status)
            }
        }
    )

    @Test
    fun keystoreRoundtripAndWrongAadFails() {
        store.save("entry-1", "cred-1", "prof-1", "llm_test_a1b2c3d4.FAKESECRETVALUE")
        assertEquals(
            "llm_test_a1b2c3d4.FAKESECRETVALUE",
            store.load("entry-1", "cred-1", "prof-1")
        )
        assertNull(store.load("entry-1", "cred-1", "prof-lain"))
        assertNull(store.load("entry-1", "cred-lain", "prof-1"))
        store.delete("entry-1")
        assertNull(store.load("entry-1", "cred-1", "prof-1"))
    }

    @Test
    fun repositoryStoresNoSecretInAnyCredentialColumn() = runBlocking {
        db.serverProfileDao().upsert(
            ServerProfileEntity(
                id = "prof-1",
                name = "Studio",
                chatBaseUrl = "http://10.0.2.2:3000",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        val dao = db.credentialDao()
        val provider = providerFor(dao)
        val repository = CredentialRepository(dao, store, provider, SystemClock)
        val secret = "llm_test_a1b2c3d4." + "Z".repeat(43)
        val saved = repository.saveNew(
            NewCredential(
                profileId = "prof-1",
                kind = CredentialKind.API_KEY,
                label = "Key tim A",
                keyPrefix = "llm_test_a1b2c3d4",
                secret = secret
            )
        )

        val token = provider.tokenFor("prof-1", CredentialKind.API_KEY)
        assertEquals(secret, (token as AppResult.Success).value.reveal())
        assertEquals("***", token.value.toString())

        // Bukti: tidak ada kolom string mana pun di tabel credentials yang
        // mengandung secret (termasuk label/storage_key/key_prefix).
        val rows = dao.getForProfile("prof-1")
        assertEquals(listOf(saved.id), rows.map { it.id })
        val stringValues = rows.flatMap { row ->
            listOfNotNull(
                row.id,
                row.profileId,
                row.kind.name,
                row.label,
                row.keyPrefix,
                row.status.name,
                row.storageKey
            )
        }
        assertTrue(stringValues.none { it.contains(secret) })

        // Raw cursor check atas semua kolom TEXT tabel credentials.
        db.openHelper.readableDatabase.query("SELECT * FROM credentials").use { cursor ->
            while (cursor.moveToNext()) {
                for (column in 0 until cursor.columnCount) {
                    val value = cursor.getString(column)
                    assertFalse("kolom ${cursor.getColumnName(column)} membocorkan secret", value?.contains(secret) == true)
                }
            }
        }
    }

    @Test
    fun secondSaveDeactivatesPreviousActiveCredential() = runBlocking {
        db.serverProfileDao().upsert(
            ServerProfileEntity(
                id = "prof-1",
                name = "Studio",
                chatBaseUrl = "http://10.0.2.2:3000",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        val dao = db.credentialDao()
        val provider = providerFor(dao)
        val repository = CredentialRepository(dao, store, provider, SystemClock)
        val first = repository.saveNew(
            NewCredential("prof-1", CredentialKind.API_KEY, "Lama", "llm_test_11111111", "secret-lama")
        )
        val second = repository.saveNew(
            NewCredential("prof-1", CredentialKind.API_KEY, "Baru", "llm_test_22222222", "secret-baru")
        )

        val rows = dao.getForProfile("prof-1").associateBy { it.id }
        assertEquals(CredentialStatus.EXPIRED, rows[first.id]?.status)
        assertEquals(CredentialStatus.ACTIVE, rows[second.id]?.status)
        val token = provider.tokenFor("prof-1", CredentialKind.API_KEY)
        assertEquals("secret-baru", (token as AppResult.Success).value.reveal())
        assertNotNull(dao.observeForProfile("prof-1").first())
    }

    @Test
    fun deleteRemovesStoreEntryAndMetadata() = runBlocking {
        db.serverProfileDao().upsert(
            ServerProfileEntity(
                id = "prof-1",
                name = "Studio",
                chatBaseUrl = "http://10.0.2.2:3000",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        val dao = db.credentialDao()
        val repository = CredentialRepository(dao, store, providerFor(dao), SystemClock)
        val saved: CredentialEntity = repository.saveNew(
            NewCredential("prof-1", CredentialKind.API_KEY, "Hapus", "llm_test_33333333", "secret-hapus")
        )
        repository.delete(saved.id)
        assertNull(dao.getById(saved.id))
        assertNull(store.load(saved.storageKey, saved.id, "prof-1"))
    }
}
