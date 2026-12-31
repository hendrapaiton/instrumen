package id.instrumen.android.p6

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.instrumen.android.data.AppPlaygroundRepository
import id.instrumen.android.data.CredentialRepository
import id.instrumen.android.data.NewCredential
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.CredentialMetadataLookup
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.datastore.security.CredentialRef
import id.instrumen.core.datastore.security.KeystoreCredentialStore
import id.instrumen.core.datastore.security.SecureKeyMaterial
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CompletionRunStatus
import id.instrumen.core.model.CredentialKind
import id.instrumen.features.domain.CompletionParams
import id.instrumen.features.domain.SamplingParams
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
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

private class PlaygroundTestClock(var now: Long = 1_000_000L) : Clock {
    override fun nowMillis(): Long = now
}

/**
 * Integrasi AppPlaygroundRepository dengan MockWebServer + Room + Keystore
 * (pola mengikuti GenerationCoordinatorInstrumentedTest Fase 5).
 */
class PlaygroundRepositoryInstrumentedTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var keyMaterial: SecureKeyMaterial
    private lateinit var repository: AppPlaygroundRepository
    private val clock = PlaygroundTestClock()
    private val rawKey = "llm_test_a1b2c3d4." + "A".repeat(43)

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        server = MockWebServer().apply { start() }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        keyMaterial = SecureKeyMaterial("instrumen_p6_test_key_" + System.nanoTime())
        val store = KeystoreCredentialStore(context, keyMaterial)
        val credentialDao = db.credentialDao()
        val provider = CredentialProvider(
            store = store,
            lookup = CredentialMetadataLookup { profileId, kind ->
                credentialDao.getLatestForProfileKind(profileId, kind)?.let { entity ->
                    CredentialRef(entity.id, entity.profileId, entity.storageKey, entity.kind, entity.status)
                }
            }
        )
        val credentialRepository = CredentialRepository(credentialDao, store, provider, clock)
        db.serverProfileDao().upsert(
            ServerProfileEntity(
                id = "prof-1",
                name = "Studio",
                chatBaseUrl = server.url("/").toString().trimEnd('/'),
                embedBaseUrl = server.url("/").toString().trimEnd('/'),
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        credentialRepository.saveNew(
            NewCredential("prof-1", CredentialKind.API_KEY, "API key", "llm_test_a1b2c3d4", rawKey)
        )
        val settingsDataStore = SettingsDataStore(context)
        settingsDataStore.setActiveProfileId("prof-1")
        repository = AppPlaygroundRepository(
            database = db,
            credentialProvider = provider,
            factory = id.instrumen.core.network.ApiClientFactory(),
            settingsDataStore = settingsDataStore,
            clock = clock
        )
    }

    @After
    fun tearDown() {
        runCatching { keyMaterial.deleteKey() }
        runCatching { db.close() }
        runCatching { server.shutdown() }
    }

    private fun completionJson(): MockResponse = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(
            """{"id":"chatcmpl-c1","object":"text_completion","created":1,"model":"pinned",""" +
                """"choices":[{"index":0,"text":"Halo!","finish_reason":"stop"}],""" +
                """"usage":{"prompt_tokens":4,"completion_tokens":2,"total_tokens":6}}"""
        )

    private fun completionSse(): MockResponse = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "text/event-stream; charset=utf-8")
        .setBody(
            """data: {"id":"chatcmpl-c2","object":"text_completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"text":"Ha","finish_reason":null}]}""" +
                "\n\n" +
                """data: {"id":"chatcmpl-c2","object":"text_completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"text":"lo","finish_reason":null}]}""" +
                "\n\n" +
                """data: {"id":"chatcmpl-c2","object":"text_completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"text":"","finish_reason":"stop"}]}""" +
                "\n\n" +
                "data: [DONE]\n\n"
        )

    private fun params(
        saveHistory: Boolean = true,
        stream: Boolean = false,
        echo: Boolean = false
    ) = CompletionParams(
        promptLines = listOf("halo"),
        sampling = SamplingParams(),
        stream = stream,
        saveHistory = saveHistory,
        echo = echo
    )

    @Test
    fun completionJsonSucceedsAndPersistsWhenOptedIn() = runBlocking {
        server.enqueue(completionJson())
        val result = repository.createCompletion(params(saveHistory = true))
        assertTrue(result.toString(), result is AppResult.Success)
        val item = (result as AppResult.Success).value
        assertEquals("Halo!", item.outputText)
        assertEquals(CompletionRunStatus.COMPLETE, item.status)
        assertEquals(6, item.promptTokens?.plus(item.completionTokens ?: -99))
        val recorded = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertTrue(recorded.body.readUtf8(), recorded.path!!.contains("/v1/completions"))

        val runs = repository.observeCompletionRuns().first()
        assertEquals(1, runs.size)
        assertEquals("Halo!", runs.single().outputText)
    }

    @Test
    fun completionNotPersistedWhenHistoryOff() = runBlocking {
        server.enqueue(completionJson())
        val result = repository.createCompletion(params(saveHistory = false))
        assertTrue(result is AppResult.Success)
        assertTrue(repository.observeCompletionRuns().first().isEmpty())
        assertTrue(db.completionRunDao().observeRecent().first().isEmpty())
    }

    @Test
    fun completionStreamAccumulatesWithoutUsage() = runBlocking {
        server.enqueue(completionSse())
        val updates = repository.streamCompletion(params(stream = true)).toList()
        assertTrue(updates.toString(), updates.all { it is AppResult.Success })
        val progresses = updates.map { (it as AppResult.Success).value }
        assertEquals("Ha", progresses.first().text)
        assertEquals("Halo", progresses.last().text)
        assertTrue(progresses.last().finished)
        val runs = repository.observeCompletionRuns().first()
        assertEquals(1, runs.size)
        assertNull(runs.single().promptTokens)
        assertNull(runs.single().completionTokens)
    }

    @Test
    fun completionEchoRejectedLocallyWithoutRequest() = runBlocking {
        val result = repository.createCompletion(params(echo = true))
        assertTrue(result is AppResult.Failure)
        assertEquals("echo", (result as AppResult.Failure).error.param)
        assertEquals(0, server.requestCount)
    }
}
