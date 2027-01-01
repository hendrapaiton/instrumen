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

    private fun embeddingsFloatJson(): String =
        """{"object":"list","data":[""" +
            """{"object":"embedding","index":0,"embedding":[0.5,-0.25,1.0]},""" +
            """{"object":"embedding","index":1,"embedding":[0.0,1.0,0.0]}],""" +
            """"model":"pinned-embed","usage":{"prompt_tokens":4,"completion_tokens":0,"total_tokens":4}}"""

    private fun embeddingsBase64Json(): String {
        fun encode(values: FloatArray): String {
            val buffer = java.nio.ByteBuffer.allocate(values.size * 4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buffer.asFloatBuffer().put(values)
            return java.util.Base64.getEncoder().encodeToString(buffer.array())
        }
        return """{"object":"list","data":[""" +
            """{"object":"embedding","index":0,"embedding":"${encode(floatArrayOf(0.5f, -0.25f, 1.0f))}"},""" +
            """{"object":"embedding","index":1,"embedding":"${encode(floatArrayOf(0.0f, 1.0f, 0.0f))}"}],""" +
            """"model":"pinned-embed","usage":{"prompt_tokens":4,"completion_tokens":0,"total_tokens":4}}"""
    }

    private fun embeddingsResponse(body: String): MockResponse = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    @Test
    fun embeddingsFloatAndBase64AreEquivalent() = runBlocking {
        server.enqueue(embeddingsResponse(embeddingsFloatJson()))
        val floatResult = repository.createEmbeddings(
            inputs = listOf("satu", "dua"),
            format = id.instrumen.features.domain.EmbeddingEncoding.FLOAT,
            dimensions = null,
            saveHistory = false
        )
        assertTrue(floatResult.toString(), floatResult is AppResult.Success)
        val floatVectors = (floatResult as AppResult.Success).value
        assertEquals(2, floatVectors.size)
        assertEquals(3, floatVectors[0].dimensions)

        server.enqueue(embeddingsResponse(embeddingsBase64Json()))
        val base64Result = repository.createEmbeddings(
            inputs = listOf("satu", "dua"),
            format = id.instrumen.features.domain.EmbeddingEncoding.BASE64,
            dimensions = null,
            saveHistory = false
        )
        assertTrue(base64Result.toString(), base64Result is AppResult.Success)
        val base64Vectors = (base64Result as AppResult.Success).value
        val cosine = id.instrumen.features.domain.cosineSimilarity(
            floatVectors[0].vector, base64Vectors[0].vector
        )
        assertEquals(1.0, cosine!!, 1e-6)
        assertTrue(floatVectors[0].vector.contentEquals(base64Vectors[0].vector))
        assertTrue(repository.observeEmbeddingHistory().first().isEmpty())
    }

    @Test
    fun embeddingsDimensionMismatchMapsServerError() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json")
                .setBody(
                    """{"error":{"message":"dimensions harus sama dengan native","type":"invalid_request_error","param":"dimensions","code":"invalid_value"}}"""
                )
        )
        val result = repository.createEmbeddings(
            inputs = listOf("satu"),
            format = id.instrumen.features.domain.EmbeddingEncoding.FLOAT,
            dimensions = 8,
            saveHistory = false
        )
        assertTrue(result is AppResult.Failure)
        assertEquals("dimensions", (result as AppResult.Failure).error.param)
    }

    @Test
    fun embeddingsWithoutEmbedUrlRejectedLocally() = runBlocking {
        val profile = db.serverProfileDao().getById("prof-1")!!
        db.serverProfileDao().upsert(profile.copy(embedBaseUrl = null))
        val result = repository.createEmbeddings(
            inputs = listOf("satu"),
            format = id.instrumen.features.domain.EmbeddingEncoding.FLOAT,
            dimensions = null,
            saveHistory = false
        )
        assertTrue(result is AppResult.Failure)
        assertEquals("embed_base_url", (result as AppResult.Failure).error.param)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun embeddingsHistoryOptInRoundTripsBlob() = runBlocking {
        server.enqueue(embeddingsResponse(embeddingsFloatJson()))
        val result = repository.createEmbeddings(
            inputs = listOf("satu", "dua"),
            format = id.instrumen.features.domain.EmbeddingEncoding.FLOAT,
            dimensions = null,
            saveHistory = true
        )
        assertTrue(result is AppResult.Success)
        val history = repository.observeEmbeddingHistory().first()
        assertEquals(2, history.size)
        assertEquals(3, history.first().dimensions)
        val satu = history.single { it.inputText == "satu" }
        val vector = repository.embeddingVector(satu.id)!!
        assertTrue(vector.contentEquals(floatArrayOf(0.5f, -0.25f, 1.0f)))
    }

    @Test
    fun completionEchoRejectedLocallyWithoutRequest() = runBlocking {
        val result = repository.createCompletion(params(echo = true))
        assertTrue(result is AppResult.Failure)
        assertEquals("echo", (result as AppResult.Failure).error.param)
        assertEquals(0, server.requestCount)
    }
}
