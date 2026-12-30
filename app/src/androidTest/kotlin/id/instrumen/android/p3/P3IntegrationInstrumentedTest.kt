package id.instrumen.android.p3

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.instrumen.android.data.ApiConnectionTester
import id.instrumen.android.data.AppCredentialSaver
import id.instrumen.android.data.AppModelsStore
import id.instrumen.android.data.AppProfileStore
import id.instrumen.android.data.CredentialRepository
import id.instrumen.android.data.NewCredential
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.repository.ModelCacheRepository
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.CredentialMetadataLookup
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.datastore.security.CredentialRef
import id.instrumen.core.datastore.security.KeystoreCredentialStore
import id.instrumen.core.datastore.security.SecureKeyMaterial
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.AuthMode
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.HealthStatus
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.features.domain.AddApiKeyUseCase
import id.instrumen.features.domain.DeleteProfileUseCase
import id.instrumen.features.domain.ProfileItem
import id.instrumen.features.domain.TestConnectionUseCase
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

private class TestClock(var now: Long) : Clock {
    override fun nowMillis(): Long = now
}

/**
 * Integrasi P3 di perangkat nyata/simulator: stack jaringan P1 (MockWebServer),
 * use case P3, Room, dan Keystore asli. Berjalan di apksim CI (app androidTest).
 */
class P3IntegrationInstrumentedTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var keyMaterial: SecureKeyMaterial
    private lateinit var store: KeystoreCredentialStore
    private lateinit var provider: CredentialProvider
    private lateinit var credentialRepository: CredentialRepository
    private lateinit var profileStore: AppProfileStore
    private lateinit var tester: ApiConnectionTester
    private lateinit var modelsStore: AppModelsStore
    private val clock = TestClock(1_000_000L)

    private val rawKey = "llm_test_a1b2c3d4." + "A".repeat(43)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        server = MockWebServer().apply { start() }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        keyMaterial = SecureKeyMaterial("instrumen_p3_test_key_" + System.nanoTime())
        store = KeystoreCredentialStore(context, keyMaterial)
        val credentialDao = db.credentialDao()
        provider = CredentialProvider(
            store = store,
            lookup = CredentialMetadataLookup { profileId, kind ->
                credentialDao.getLatestForProfileKind(profileId, kind)?.let { entity ->
                    CredentialRef(entity.id, entity.profileId, entity.storageKey, entity.kind, entity.status)
                }
            }
        )
        credentialRepository = CredentialRepository(credentialDao, store, provider, clock)
        profileStore = AppProfileStore(
            profileDao = db.serverProfileDao(),
            credentialRepository = credentialRepository,
            settingsDataStore = SettingsDataStore(context),
            clock = clock
        )
        val factory = ApiClientFactory()
        tester = ApiConnectionTester(factory)
        modelsStore = AppModelsStore(
            profileDao = db.serverProfileDao(),
            modelCacheDao = db.modelCacheDao(),
            modelCacheRepository = ModelCacheRepository(db, db.modelCacheDao()),
            factory = factory,
            credentialProvider = provider,
            clock = clock
        )
    }

    @After
    fun tearDown() {
        runCatching { keyMaterial.deleteKey() }
        runCatching { db.close() }
        runCatching { server.shutdown() }
    }

    private fun modelsJson() =
        """{"object":"list","data":[{"id":"pinned","object":"model","created":0,"owned_by":"orkestra"}]}"""

    private fun errorJson(code: String, message: String, type: String = "invalid_request_error") =
        """{"error":{"message":"$message","type":"$type","param":null,"code":"$code"}}"""

    private fun json(body: String, code: Int = 200): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private suspend fun createProfile(): ProfileItem {
        val created = profileStore.createProfile(
            name = "Studio",
            chatBaseUrl = server.url("/").toString(),
            embedBaseUrl = null,
            authMode = AuthMode.API_KEY
        )
        return (created as AppResult.Success).value
    }

    @Test
    fun addKey200SavesToKeystoreAndProviderReveals() = runBlocking {
        val profile = createProfile()
        server.enqueue(json(modelsJson()))
        val saver = AppCredentialSaver(credentialRepository)
        val result = AddApiKeyUseCase(tester, saver)(profile, rawKey)
        val outcome = (result as AppResult.Success).value
        assertTrue(!outcome.chatOnlyScope)
        assertEquals("llm_test_a1b2c3d4", outcome.credential.keyPrefix)

        val recorded = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("Bearer $rawKey", recorded.getHeader("Authorization"))
        assertNull(recorded.requestUrl?.query)

        val token = provider.tokenFor(profile.id, CredentialKind.API_KEY)
        assertEquals(rawKey, (token as AppResult.Success).value.reveal())
    }

    @Test
    fun addKey401IsRejectedWithoutSaving() = runBlocking {
        val profile = createProfile()
        server.enqueue(json(errorJson("invalid_api_key", "invalid authentication credentials"), 401))
        val saver = AppCredentialSaver(credentialRepository)
        val result = AddApiKeyUseCase(tester, saver)(profile, rawKey)
        assertEquals(AppError.Kind.CREDENTIALS, (result as AppResult.Failure).error.kind)
        assertTrue(db.credentialDao().getForProfile(profile.id).isEmpty())
    }

    @Test
    fun addKey403IsSavedAsChatOnly() = runBlocking {
        val profile = createProfile()
        server.enqueue(json(errorJson("insufficient_scope", "insufficient permissions"), 403))
        val saver = AppCredentialSaver(credentialRepository)
        val result = AddApiKeyUseCase(tester, saver)(profile, rawKey)
        val outcome = (result as AppResult.Success).value
        assertTrue(outcome.chatOnlyScope)
        assertEquals(1, db.credentialDao().getForProfile(profile.id).size)
    }

    @Test
    fun addKeyInvalidFormatNeverHitsNetwork() = runBlocking {
        val profile = createProfile()
        val before = server.requestCount
        val saver = AppCredentialSaver(credentialRepository)
        val result = AddApiKeyUseCase(tester, saver)(profile, "bukan-key")
        assertEquals("invalid_key_format", (result as AppResult.Failure).error.errorCode)
        assertEquals(before, server.requestCount)
    }

    @Test
    fun testConnectionRecordsHealth() = runBlocking {
        val profile = createProfile()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/plain").setBody("ok"))
        server.enqueue(json("""{"ready":true,"model":"pinned"}"""))
        val useCase = TestConnectionUseCase(tester, profileStore, clock)
        val result = useCase(profile)
        val health = (result as AppResult.Success).value
        assertTrue(health.reachable)
        assertTrue(health.ready)
        val stored = db.serverProfileDao().getById(profile.id)
        assertEquals(HealthStatus.OK, stored?.lastHealth)
        assertEquals("pinned", stored?.lastReadyModel)
    }

    @Test
    fun loadModelsCachesThrottlesAndSelectsDefault() = runBlocking {
        val profile = createProfile()
        credentialRepository.saveNew(
            NewCredential(profile.id, CredentialKind.API_KEY, "API key", "llm_test_a1b2c3d4", rawKey)
        )
        server.enqueue(json(modelsJson()))
        val first = modelsStore.refreshModels(profile.id, force = false)
        assertEquals(listOf("pinned"), (first as AppResult.Success).value.map { it.modelId })
        assertEquals(1, server.requestCount)
        assertEquals("pinned", db.serverProfileDao().getById(profile.id)?.defaultModel)

        // Masih dalam jendela 5 menit: tidak ada request baru.
        val second = modelsStore.refreshModels(profile.id, force = false)
        assertEquals(listOf("pinned"), (second as AppResult.Success).value.map { it.modelId })
        assertEquals(1, server.requestCount)

        server.enqueue(json(modelsJson()))
        modelsStore.refreshModels(profile.id, force = true)
        assertEquals(2, server.requestCount)

        modelsStore.selectDefault(profile.id, "pinned")
        val cached = db.modelCacheDao().getModels(profile.id)
        assertEquals(listOf(true), cached.map { it.isDefault })
    }

    @Test
    fun deleteProfileRemovesKeystoreEntry() = runBlocking {
        val profile = createProfile()
        val saved = credentialRepository.saveNew(
            NewCredential(profile.id, CredentialKind.API_KEY, "API key", "llm_test_a1b2c3d4", rawKey)
        )
        assertEquals(rawKey, store.load(saved.storageKey, saved.id, profile.id))

        val result = DeleteProfileUseCase(profileStore)(profile.id)
        assertTrue(result is AppResult.Success)
        assertNull(db.serverProfileDao().getById(profile.id))
        assertTrue(db.credentialDao().getForProfile(profile.id).isEmpty())
        assertNull(store.load(saved.storageKey, saved.id, profile.id))
    }
}
