package id.instrumen.core.network

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.network.dto.ChatCompletionRequest
import id.instrumen.core.network.dto.ChatMessageDto
import id.instrumen.core.network.dto.CompletionRequest
import id.instrumen.core.network.dto.CreateResponseRequest
import id.instrumen.core.network.dto.EmbeddingVectors
import id.instrumen.core.network.dto.EmbeddingsRequest
import id.instrumen.core.network.dto.FinishReason
import id.instrumen.core.network.dto.ResponseInput
import id.instrumen.core.network.dto.ResponseStreamEvent
import id.instrumen.core.network.dto.StringOrArray
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ContractTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResource("/contract/$name")) { "fixture hilang: $name" }.readText()

    private fun fixtureBytes(name: String): ByteArray =
        requireNotNull(javaClass.getResource("/contract/$name")) { "fixture hilang: $name" }.readBytes()

    private fun json(
        body: String,
        code: Int = 200,
        vararg headers: Pair<String, String>
    ): MockResponse {
        val response = MockResponse()
            .setResponseCode(code)
            .setHeader("Content-Type", "application/json")
            .setBody(body)
        headers.forEach { response.setHeader(it.first, it.second) }
        return response
    }

    private fun sse(
        body: String,
        throttleBytesPerPeriod: Long = 0,
        throttlePeriodMs: Long = 0
    ): MockResponse {
        val response = MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "text/event-stream; charset=utf-8")
            .setBody(body)
        if (throttleBytesPerPeriod > 0) {
            response.throttleBody(throttleBytesPerPeriod, throttlePeriodMs, TimeUnit.MILLISECONDS)
        }
        return response
    }

    private fun clients(
        token: String? = FAKE_TOKEN,
        onQuota: (QuotaSnapshot) -> Unit = {},
        debugLogger: ((String) -> Unit)? = null
    ): ApiClientSet {
        val factory = ApiClientFactory(onQuotaSnapshot = onQuota, debugLogger = debugLogger)
        val result = factory.clientFor(
            baseUrl = server.url("/").toString(),
            credentialId = "cred-1",
            authMode = "api_key",
            tokenProvider = AuthTokenProvider { token }
        )
        return (result as AppResult.Success).value
    }

    private fun <T> AppResult<T>.successValue(): T = (this as AppResult.Success).value

    private fun <T> AppResult<T>.failureError(): AppError = (this as AppResult.Failure).error

    private fun chatRequest(content: String = "hi") = ChatCompletionRequest(
        model = "pinned",
        messages = listOf(ChatMessageDto(role = "user", content = content))
    )

    // --- Models ---

    @Test
    fun modelsListSuccessSendsBearerHeaderOnlyAndCapturesQuota() = runBlocking {
        val quota = AtomicReference<QuotaSnapshot>()
        server.enqueue(
            json(
                fixture("models/list_chat_200.json"),
                headers = arrayOf(
                    "x-ratelimit-remaining" to "59",
                    "x-ratelimit-reset" to "42",
                    "x-request-id" to "req-models-1"
                )
            )
        )
        val result = runApi { clients(onQuota = { quota.set(it) }).models.list() }
        assertEquals("pinned", result.successValue().data.single().id)

        val recorded = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("Bearer $FAKE_TOKEN", recorded.getHeader("Authorization"))
        assertNull(recorded.getHeader("X-API-Key"))
        assertNull(recorded.requestUrl?.query)
        assertEquals(59, quota.get().remainingRequests)
        assertEquals(42L, quota.get().resetSeconds)
    }

    @Test
    fun modelsDetailEmbedSuccess() = runBlocking {
        server.enqueue(json(fixture("models/list_embed_200.json")))
        val list = runApi { clients().models.list() }
        assertEquals("pinned-embed", list.successValue().data.single().id)
        server.enqueue(json(fixture("models/model_pinned_200.json")))
        val detail = runApi { clients().models.detail("pinned") }
        assertEquals("pinned", detail.successValue().id)
    }

    @Test
    fun modelsErrorsMapByStatus() = runBlocking {
        server.enqueue(json(fixture("errors/not_found_404.json"), 404))
        assertEquals(AppError.Kind.NOT_FOUND, runApi { clients().models.detail("nope") }.failureError().kind)
        server.enqueue(json(fixture("auth/credentials_401.json"), 401))
        assertEquals(AppError.Kind.CREDENTIALS, runApi { clients().models.list() }.failureError().kind)
        server.enqueue(json(fixture("errors/forbidden_403.json"), 403))
        assertEquals(AppError.Kind.FORBIDDEN, runApi { clients().models.list() }.failureError().kind)
    }

    // --- Chat JSON ---

    @Test
    fun chatJsonSuccessBodyCaptureHasNoForbiddenFields() = runBlocking {
        server.enqueue(json(fixture("chat/complete_200.json")))
        val result = runApi { clients().chat.create(chatRequest()) }
        val response = result.successValue()
        assertEquals("Halo!", response.choices.single().message.content)
        assertEquals(10, response.usage?.totalTokens)

        val recorded = server.takeRequest(5, TimeUnit.SECONDS)!!
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"model\":\"pinned\""))
        assertFalse(body, body.contains("tool_calls"))
        assertFalse(body, body.contains("logprobs"))
        assertNull(recorded.requestUrl?.query)
    }

    @Test
    fun chat400MapsParamAnd429IsNotRetried() = runBlocking {
        server.enqueue(json(fixture("errors/invalid_400_prompt.json"), 400))
        val bad = runApi { clients().chat.create(chatRequest()) }
        assertEquals(AppError.Kind.VALIDATION, bad.failureError().kind)
        assertEquals("prompt", bad.failureError().param)

        server.enqueue(
            json(fixture("errors/rate_limited_429.json"), 429, "Retry-After" to "3")
        )
        val limited = runApi { clients().chat.create(chatRequest()) }
        assertEquals(AppError.Kind.RATE_LIMITED, limited.failureError().kind)
        assertEquals(3L, limited.failureError().retryAfterSeconds)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun chat500And413MapWithoutEnvelope() = runBlocking {
        server.enqueue(json(fixture("errors/internal_500.json"), 500, "x-request-id" to "req-500"))
        val serverError = runApi { clients().chat.create(chatRequest()) }
        assertEquals(AppError.Kind.SERVER, serverError.failureError().kind)
        assertEquals("req-500", serverError.failureError().requestId)

        server.enqueue(
            MockResponse().setResponseCode(413).setHeader("Content-Type", "text/plain")
                .setBody(fixture("errors/body_limit_413.txt"))
        )
        val tooLarge = runApi { clients().chat.create(chatRequest()) }
        assertEquals(AppError.Kind.PAYLOAD_TOO_LARGE, tooLarge.failureError().kind)
    }

    // --- Completions / Embeddings / Responses JSON ---

    @Test
    fun completionsJsonSuccess() = runBlocking {
        server.enqueue(json(fixture("completions/complete_200.json")))
        val result = runApi {
            clients().completions.create(CompletionRequest(model = "pinned", prompt = StringOrArray.Single("hello")))
        }
        assertEquals("Halo!", result.successValue().choices.single().text)
    }

    @Test
    fun embeddingsFloatAndBase64Equivalent() = runBlocking {
        server.enqueue(json(fixture("embeddings/float_200.json")))
        server.enqueue(json(fixture("embeddings/base64_200.json")))
        val api = clients()
        val floatResponse = runApi {
            api.embeddings.create(EmbeddingsRequest(model = "pinned-embed", input = StringOrArray.Single("hello")))
        }.successValue()
        val base64Response = runApi {
            api.embeddings.create(
                EmbeddingsRequest(
                    model = "pinned-embed",
                    input = StringOrArray.Single("hello"),
                    encodingFormat = id.instrumen.core.network.dto.EncodingFormat.BASE64
                )
            )
        }.successValue()
        assertEquals(
            EmbeddingVectors.decode(floatResponse.data.single().embedding).contentToString(),
            EmbeddingVectors.decode(base64Response.data.single().embedding).contentToString()
        )

        server.enqueue(json(fixture("embeddings/dimensions_400.json"), 400))
        val bad = runApi {
            api.embeddings.create(
                EmbeddingsRequest(model = "pinned-embed", input = StringOrArray.Single("hello"), dimensions = 8)
            )
        }
        assertEquals("dimensions", bad.failureError().param)
    }

    @Test
    fun responsesCreateGetCancelLifecycle() = runBlocking {
        server.enqueue(json(fixture("responses/create_200.json")))
        server.enqueue(json(fixture("responses/get_cancelled_200.json")))
        server.enqueue(json(fixture("responses/create_200.json")))
        val api = clients()
        val created = runApi { api.responses.create(CreateResponseRequest(input = "hello")) }.successValue()
        assertEquals("completed", created.status)
        assertEquals("Halo!", created.outputText)

        val fetched = runApi { api.responses.get(created.id) }.successValue()
        assertEquals("cancelled", fetched.status)

        val cancelled = runApi { api.responses.cancel(created.id) }.successValue()
        assertEquals("completed", cancelled.status)

        val paths = generateSequence {
            if (server.requestCount > 0) server.takeRequest(1, TimeUnit.SECONDS)?.path else null
        }
            .take(3)
            .toList()
        assertEquals(
            listOf(
                "/v1/responses",
                "/v1/responses/${created.id}",
                "/v1/responses/${created.id}/cancel"
            ),
            paths
        )
    }

    @Test
    fun responsesFailedUsageNullAndGet404() = runBlocking {
        server.enqueue(json(fixture("responses/status_failed_200.json")))
        val failed = runApi { clients().responses.get("resp_x") }.successValue()
        assertEquals("failed", failed.status)
        assertNull(failed.usage)

        server.enqueue(json(fixture("errors/not_found_404.json"), 404))
        assertEquals(
            AppError.Kind.NOT_FOUND,
            runApi { clients().responses.get("resp_missing") }.failureError().kind
        )
    }

    // --- Health / OAuth ---

    @Test
    fun healthzAndReadyzArePublic() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/plain").setBody("ok"))
        assertEquals("ok", runApi { clients().health.healthz() }.successValue())
        val healthRequest = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertNull(healthRequest.getHeader("Authorization"))

        server.enqueue(json("""{"ready":true,"model":"pinned"}"""))
        assertTrue(runApi { clients().health.readyz() }.successValue().ready)

        server.enqueue(json(fixture("errors/model_unavailable_503.json"), 503))
        val notReady = runApi { clients().health.readyz() }
        assertEquals("model_unavailable", notReady.failureError().errorCode)
    }

    @Test
    fun oauthMetadata200And404Empty() = runBlocking {
        server.enqueue(json(fixture("oauth/protected_resource_200.json")))
        val metadata = runApi { clients().health.oauthMetadata() }.successValue()
        assertEquals(listOf("orkestra-api"), metadata.audience)

        server.enqueue(MockResponse().setResponseCode(404).setBody(""))
        assertEquals(AppError.Kind.NOT_FOUND, runApi { clients().health.oauthMetadata() }.failureError().kind)
    }

    @Test
    fun metricsPlaceholderReturnsPlainText() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "text/plain; version=0.0.4")
                .setBody("requests_total 1\n")
        )
        assertTrue(runApi { clients().health.metrics() }.successValue().contains("requests_total"))
    }

    // --- Auth absence, cache, logging ---

    @Test
    fun missingCredentialFailsLocallyWithoutTouchingServer() = runBlocking {
        val before = server.requestCount
        val result = runApi { clients(token = null).models.list() }
        assertEquals(AppError.Kind.CREDENTIALS, result.failureError().kind)
        assertEquals("missing_credential", result.failureError().errorCode)
        assertEquals(before, server.requestCount)
    }

    @Test
    fun factoryCachesPerCredentialAndInvalidates() {
        val factory = ApiClientFactory()
        val provider = AuthTokenProvider { FAKE_TOKEN }
        val first = factory.clientFor(server.url("/").toString(), "cred-1", "api_key", provider).successValue()
        val second = factory.clientFor(server.url("/").toString() + "", "cred-1", "api_key", provider).successValue()
        assertSame(first, second)
        assertEquals(1, factory.cachedCount())

        factory.invalidate(server.url("/").toString(), "cred-1", "api_key")
        val third = factory.clientFor(server.url("/").toString(), "cred-1", "api_key", provider).successValue()
        assertNotSame(first, third)
    }

    @Test
    fun debugLoggingRedactsSecretAndOmitsBody() = runBlocking {
        val lines = mutableListOf<String>()
        server.enqueue(json(fixture("chat/complete_200.json")))
        val api = clients(debugLogger = { lines += it })
        runApi { api.chat.create(chatRequest("SECRET_PROMPT_XYZ")) }
        val joined = lines.joinToString("\n")
        assertFalse(joined, joined.contains(FAKE_TOKEN))
        assertFalse(joined, joined.contains("SECRET_PROMPT_XYZ"))
        assertTrue(joined, joined.contains("██"))
    }

    // --- Streaming ---

    @Test
    fun chatStreamWithUsageAccumulatesText() = runBlocking {
        server.enqueue(sse(fixture("chat/stream_usage.sse")))
        val results = clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList()
        assertTrue(results.toString(), results.all { it is AppResult.Success })
        val chunks = results.map { it.successValue() }
        assertEquals("Halo", chunks.flatMap { it.choices }.joinToString("") { it.delta.content.orEmpty() })
        assertEquals(10, chunks.last().usage?.totalTokens)
        assertTrue(chunks.flatMap { it.choices }.any { it.finishReason == FinishReason.STOP })
    }

    @Test
    fun chatStreamWithoutUsageHasNullUsage() = runBlocking {
        server.enqueue(sse(fixture("chat/stream_no_usage.sse")))
        val results = clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList()
        assertTrue(results.all { it is AppResult.Success })
        assertTrue(results.map { it.successValue() }.all { it.usage == null })
    }

    @Test
    fun chatStreamToolCallArgumentsAccumulate() = runBlocking {
        server.enqueue(sse(fixture("chat/stream_tool_calls.sse")))
        val results = clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList()
        val chunks = results.map { it.successValue() }
        val arguments = chunks.flatMap { it.choices }
            .flatMap { it.delta.toolCalls }
            .joinToString("") { it.function?.arguments.orEmpty() }
        assertEquals("""{"city":"Jakarta"}""", arguments)
        assertTrue(chunks.flatMap { it.choices }.any { it.finishReason == FinishReason.TOOL_CALLS })
    }

    @Test
    fun chatStreamPrepareErrorIsFailureNotSuccess() = runBlocking {
        server.enqueue(sse(fixture("chat/stream_error_prepare.sse")))
        val results = clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList()
        assertEquals(1, results.size)
        val error = results.single().failureError()
        assertEquals(AppError.Kind.STREAM, error.kind)
        assertTrue(error.message.orEmpty().contains("invalid request"))
    }

    @Test
    fun chatStreamMidErrorKeepsPartialButFails() = runBlocking {
        server.enqueue(sse(fixture("chat/stream_error_mid.sse")))
        val results = clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList()
        assertTrue(results.any { it is AppResult.Success })
        assertTrue(results.any { it is AppResult.Failure && it.error.message == "generation failed" })
    }

    @Test
    fun chatStreamEofWithoutDoneIsIncomplete() = runBlocking {
        server.enqueue(sse(fixture("chat/stream_eof_no_done.sse")))
        val results = clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList()
        val last = results.last().failureError()
        assertEquals("incomplete_stream", last.errorCode)
    }

    @Test
    fun chatStreamMultibyteSplitByThrottleDecodesCleanly() = runBlocking {
        server.enqueue(sse(fixture("chat/stream_multibyte.sse"), throttleBytesPerPeriod = 1, throttlePeriodMs = 1))
        val results = clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList()
        assertTrue(results.toString(), results.all { it is AppResult.Success })
        val text = results.map { it.successValue() }.flatMap { it.choices }
            .joinToString("") { it.delta.content.orEmpty() }
        assertEquals("😀日本", text)
        assertFalse(text.contains('\uFFFD'))
    }

    @Test
    fun chatStreamCrlfKeepAliveFixtureParses() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(Buffer().write(fixtureBytes("chat/stream_crlf_keepalive.sse")))
        )
        val results = clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList()
        assertTrue(results.toString(), results.all { it is AppResult.Success })
        assertEquals(
            "ok",
            results.map { it.successValue() }.flatMap { it.choices }.joinToString("") { it.delta.content.orEmpty() }
        )
    }

    @Test
    fun completionsStreamJoinsTextWithoutUsage() = runBlocking {
        server.enqueue(sse(fixture("completions/stream.sse")))
        val request = CompletionRequest(model = "pinned", prompt = StringOrArray.Single("hello"), stream = true)
        val results = clients().streams.completionStream(server.url("/").toString(), request).toList()
        assertTrue(results.toString(), results.all { it is AppResult.Success })
        assertEquals(
            "Halo",
            results.map { it.successValue() }.flatMap { it.choices }.joinToString("") { it.text }
        )
    }

    @Test
    fun completionsStreamErrorIsFailure() = runBlocking {
        server.enqueue(sse(fixture("completions/stream_error.sse")))
        val request = CompletionRequest(model = "pinned", prompt = StringOrArray.Single("hello"), stream = true)
        val results = clients().streams.completionStream(server.url("/").toString(), request).toList()
        assertTrue(results.single().failureError().kind == AppError.Kind.STREAM)
    }

    @Test
    fun responsesStreamDeltaThenCompleted() = runBlocking {
        server.enqueue(sse(fixture("responses/stream_delta_completed.sse")))
        val request = CreateResponseRequest(input = ResponseInput.Text("hello"))
        val results = clients().streams.responseStream(server.url("/").toString(), request).toList()
        assertTrue(results.toString(), results.all { it is AppResult.Success })
        val events = results.map { it.successValue() }
        assertEquals("Halo", events.mapNotNull { it.delta }.joinToString(""))
        assertEquals("completed", events.last().status)
        assertEquals("resp_18f2c1a3b7d_1", events.first().id)
    }

    @Test
    fun responsesStreamCancelledUsageNullNotZero() = runBlocking {
        server.enqueue(sse(fixture("responses/stream_cancelled.sse")))
        val request = CreateResponseRequest(input = ResponseInput.Text("hello"))
        val results = clients().streams.responseStream(server.url("/").toString(), request).toList()
        val events = results.map { it.successValue() }
        assertEquals("cancelled", events.last().status)
        assertNull(events.last().usage)
    }

    @Test
    fun responsesStreamErrorWithoutDoneFails() = runBlocking {
        server.enqueue(sse(fixture("responses/stream_error_no_done.sse")))
        val request = CreateResponseRequest(input = ResponseInput.Text("hello"))
        val results = clients().streams.responseStream(server.url("/").toString(), request).toList()
        assertTrue(results.any { it is AppResult.Failure && it.failureError().errorCode == "stream_error" })
        assertTrue(
            results.filterIsInstance<AppResult.Success<ResponseStreamEvent>>()
                .none { it.value.status == "completed" }
        )
    }

    @Test
    fun cancellingStreamCollectionCancelsCallWithoutRetry() = runBlocking {
        server.enqueue(sse(fixture("chat/stream_slow.sse"), throttleBytesPerPeriod = 8, throttlePeriodMs = 40))
        val collected = mutableListOf<AppResult<id.instrumen.core.network.dto.ChatCompletionChunk>>()
        val job = async {
            clients().streams.chatStream(server.url("/").toString(), chatRequest()).toList(collected)
        }
        delay(250)
        job.cancel()
        val finished = withTimeoutOrNull(5000) {
            runCatching { job.await() }
            true
        }
        assertEquals(true, finished)
        assertEquals(1, server.requestCount)
    }

    private companion object {
        val FAKE_TOKEN: String = "llm_test_a1b2c3d4." + "A".repeat(43)
    }
}
