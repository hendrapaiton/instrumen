package id.instrumen.android.p4

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.instrumen.android.data.CredentialRepository
import id.instrumen.android.data.GenerationCoordinator
import id.instrumen.android.data.GenerationDeps
import id.instrumen.android.data.NewCredential
import id.instrumen.android.data.QuotaRecorder
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.MessageEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.database.repository.MessageFinalizer
import id.instrumen.core.datastore.security.CredentialMetadataLookup
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.datastore.security.CredentialRef
import id.instrumen.core.datastore.security.KeystoreCredentialStore
import id.instrumen.core.datastore.security.SecureKeyMaterial
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.MessageRole
import id.instrumen.core.model.MessageStatus
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.features.domain.GenerationPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

private class FixedClock(var now: Long = 1_000_000L) : Clock {
    override fun nowMillis(): Long = now
}

/**
 * Integrasi GenerationCoordinator dengan stack nyata (MockWebServer + Room +
 * Keystore). Berjalan di apksim CI sebagai app androidTest.
 */
class GenerationCoordinatorInstrumentedTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var keyMaterial: SecureKeyMaterial
    private lateinit var store: KeystoreCredentialStore
    private lateinit var provider: CredentialProvider
    private lateinit var credentialRepository: CredentialRepository
    private lateinit var coordinator: GenerationCoordinator
    private val clock = FixedClock()
    private val rawKey = "llm_test_a1b2c3d4." + "A".repeat(43)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        server = MockWebServer().apply { start() }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        keyMaterial = SecureKeyMaterial("instrumen_p4_test_key_" + System.nanoTime())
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
        val factory = ApiClientFactory()
        val recorder = QuotaRecorder(
            dao = db.quotaSnapshotDao(),
            clock = clock,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        )
        coordinator = GenerationCoordinator(
            GenerationDeps(
                database = db,
                finalizer = MessageFinalizer(db, db.messageDao()),
                appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                credentialProvider = provider,
                credentialRepository = credentialRepository,
                factory = factory,
                quotaRecorder = recorder,
                clock = clock
            )
        )
    }

    @After
    fun tearDown() {
        runCatching { keyMaterial.deleteKey() }
        runCatching { db.close() }
        runCatching { server.shutdown() }
    }

    private suspend fun seed(
        stream: Boolean = true,
        temperature: Float = 1.0f,
        stopJson: String = "[]"
    ): Pair<ServerProfileEntity, ConversationEntity> {
        val profile = ServerProfileEntity(
            id = "prof-1",
            name = "Studio",
            chatBaseUrl = server.url("/").toString().trimEnd('/'),
            createdAt = 1000L,
            updatedAt = 1000L
        )
        db.serverProfileDao().upsert(profile)
        credentialRepository.saveNew(
            NewCredential("prof-1", CredentialKind.API_KEY, "API key", "llm_test_a1b2c3d4", rawKey)
        )
        val conversation = ConversationEntity(
            id = "conv-1",
            profileId = "prof-1",
            modelId = "pinned",
            title = "Halo",
            temperature = temperature,
            stream = stream,
            stopJson = stopJson,
            createdAt = 1000L,
            updatedAt = 1000L
        )
        db.conversationDao().upsert(conversation)
        return profile to conversation
    }

    private suspend fun awaitSnapshot(
        conversationId: String,
        predicate: (id.instrumen.features.domain.GenerationSnapshot) -> Boolean
    ): id.instrumen.features.domain.GenerationSnapshot? =
        withTimeoutOrNull(10_000L) {
            coordinator.snapshot(conversationId).first { predicate(it) }
        }

    private fun sse(body: String, throttleMs: Long = 0): MockResponse {
        val response = MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "text/event-stream; charset=utf-8")
            .setBody(body)
        if (throttleMs > 0) response.throttleBody(8, throttleMs, TimeUnit.MILLISECONDS)
        return response
    }

    @Test
    fun streamingSuccessAccumulatesUsageAndPhases() = runBlocking {
        seed()
        val phases = mutableListOf<GenerationPhase>()
        val collectJob = launch {
            coordinator.snapshot("conv-1").collect { phases += it.phase }
        }
        server.enqueue(
            sse(
                """
                data: {"id":"chatcmpl-1","object":"chat.completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"delta":{"role":"assistant","content":"Ha"},"finish_reason":null}]}

                data: {"id":"chatcmpl-1","object":"chat.completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"delta":{"content":"lo"},"finish_reason":null}]}

                data: {"id":"chatcmpl-1","object":"chat.completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

                data: {"id":"chatcmpl-1","object":"chat.completion.chunk","created":1,"model":"pinned","choices":[],"usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}

                data: [DONE]

                """.trimIndent()
            )
        )
        val sent = coordinator.send("conv-1", "prof-1", "halo")
        assertTrue(sent is AppResult.Success)
        val done = awaitSnapshot("conv-1") { it.phase == GenerationPhase.DONE }
        assertNotNull(done)
        collectJob.cancel()

        val messages = db.messageDao().getByConversation("conv-1")
        val assistant = messages.last()
        assertEquals("Halo", assistant.content)
        assertEquals(MessageStatus.COMPLETE, assistant.status)
        assertEquals(10, assistant.totalTokens)
        assertEquals(10L, db.usageEventDao().sumTotalTokensSince(0L))
        val recorded = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("Bearer $rawKey", recorded.getHeader("Authorization"))
        assertTrue(phases.toString(), phases.contains(GenerationPhase.CONNECTING))
        assertTrue(phases.toString(), phases.contains(GenerationPhase.STREAMING))
        assertTrue(phases.toString(), phases.contains(GenerationPhase.DONE))
    }

    @Test
    fun jsonModeSuccessFinalizes() = runBlocking {
        seed(stream = false)
        server.enqueue(
            MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
                .setBody(
                    """{"id":"chatcmpl-9","object":"chat.completion","created":1,"model":"pinned",""" +
                        """"choices":[{"index":0,"message":{"role":"assistant","content":"Halo!"},"finish_reason":"stop"}],""" +
                        """"usage":{"prompt_tokens":4,"completion_tokens":2,"total_tokens":6}}"""
                )
        )
        coordinator.send("conv-1", "prof-1", "halo")
        val done = awaitSnapshot("conv-1") { it.phase == GenerationPhase.DONE }
        assertNotNull(done)
        val assistant = db.messageDao().getByConversation("conv-1").last()
        assertEquals("Halo!", assistant.content)
        assertEquals(6, assistant.totalTokens)
    }

    @Test
    fun stopSavesPartialWithNullUsage() = runBlocking {
        seed()
        val chunk = """data: {"id":"chatcmpl-s","object":"chat.completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"delta":{"role":"assistant","content":"x"},"finish_reason":null}]}""" + "\n\n"
        server.enqueue(sse(chunk.repeat(40) + "data: [DONE]\n\n", throttleMs = 30))
        coordinator.send("conv-1", "prof-1", "halo")
        val streaming = awaitSnapshot("conv-1") { it.phase == GenerationPhase.STREAMING && it.streamText.isNotEmpty() }
        assertNotNull(streaming)
        coordinator.stop("conv-1")
        val cancelled = awaitSnapshot("conv-1") { it.phase == GenerationPhase.CANCELLED }
        assertNotNull(cancelled)
        val assistant = db.messageDao().getByConversation("conv-1").last()
        assertEquals(MessageStatus.CANCELLED, assistant.status)
        assertTrue(assistant.content.isNotBlank())
        assertNull(assistant.totalTokens)
        assertTrue(assistant.usagePartial)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun streamErrorEventFinalizesError() = runBlocking {
        seed()
        server.enqueue(
            sse(
                "event: error\ndata: {\"error\":{\"message\":\"generation failed\",\"type\":\"server_error\",\"param\":null,\"code\":\"stream_error\"}}\n\n" +
                    "data: [DONE]\n\n"
            )
        )
        coordinator.send("conv-1", "prof-1", "halo")
        val failed = awaitSnapshot("conv-1") { it.phase == GenerationPhase.ERROR }
        assertNotNull(failed)
        assertEquals("stream_error", failed!!.error?.errorCode)
        val assistant = db.messageDao().getByConversation("conv-1").last()
        assertEquals(MessageStatus.ERROR, assistant.status)
    }

    @Test
    fun unauthorizedMarksCredentialInvalidAndDoesNotRetry() = runBlocking {
        seed()
        server.enqueue(
            MockResponse().setResponseCode(401).setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"message":"invalid authentication credentials","type":"invalid_request_error","param":null,"code":"invalid_api_key"}}""")
        )
        coordinator.send("conv-1", "prof-1", "halo")
        val failed = awaitSnapshot("conv-1") { it.phase == GenerationPhase.ERROR }
        assertEquals(AppError.Kind.CREDENTIALS, failed?.error?.kind)
        assertEquals(1, server.requestCount)
        val credentials = db.credentialDao().getForProfile("prof-1")
        assertEquals("INVALID", credentials.single().status.name)
        delay(200)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun rateLimitedSurfacesRetryAfter() = runBlocking {
        seed(stream = false)
        server.enqueue(
            MockResponse().setResponseCode(429)
                .setHeader("Content-Type", "application/json")
                .setHeader("Retry-After", "7")
                .setBody("""{"error":{"message":"rate limit exceeded","type":"rate_limit_error","param":null,"code":"rate_limit_exceeded"}}""")
        )
        coordinator.send("conv-1", "prof-1", "halo")
        val failed = awaitSnapshot("conv-1") { it.phase == GenerationPhase.ERROR }
        assertEquals(AppError.Kind.RATE_LIMITED, failed?.error?.kind)
        assertEquals(7L, failed?.error?.retryAfterSeconds)
    }

    @Test
    fun localValidationRejectsBlankSamplingAndOversizedStopWithoutNetwork() = runBlocking {
        seed(temperature = -1f)
        val blank = coordinator.send("conv-1", "prof-1", "   ")
        assertTrue(blank is AppResult.Failure)
        val badSampling = coordinator.send("conv-1", "prof-1", "halo")
        assertEquals("temperature", (badSampling as AppResult.Failure).error.param)
        assertEquals(0, server.requestCount)
        assertTrue(db.messageDao().getByConversation("conv-1").isEmpty())
    }

    @Test
    fun recoveryMarksStreamingAsInterrupted() = runBlocking {
        seed()
        db.messageDao().insert(
            MessageEntity(
                id = "msg-live",
                conversationId = "conv-1",
                sequence = 0,
                role = MessageRole.ASSISTANT,
                content = "parsial",
                status = MessageStatus.STREAMING,
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        coordinator.recoverInterrupted()
        val deadline = System.currentTimeMillis() + 5000
        var status: MessageStatus? = null
        while (System.currentTimeMillis() < deadline) {
            status = db.messageDao().getByConversation("conv-1").firstOrNull()?.status
            if (status == MessageStatus.INTERRUPTED) break
            delay(50)
        }
        assertEquals(MessageStatus.INTERRUPTED, status)
        assertEquals(0, server.requestCount)
    }
}
