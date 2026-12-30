package id.instrumen.core.network

import id.instrumen.core.network.api.ChatApi
import id.instrumen.core.network.api.CompletionsApi
import id.instrumen.core.network.api.EmbeddingsApi
import id.instrumen.core.network.api.HealthApi
import id.instrumen.core.network.api.ModelsApi
import id.instrumen.core.network.api.ResponsesApi
import id.instrumen.core.model.AppResult
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Satu set klien ter-cache per (baseUrl ternormalisasi, credentialId, authMode). */
class ApiClientSet(
    val baseUrl: String,
    val credentialId: String?,
    retrofit: Retrofit,
    val streams: OrkestraStreamClient,
    val jsonClient: OkHttpClient,
    val sseClient: OkHttpClient
) {
    val models: ModelsApi = retrofit.create(ModelsApi::class.java)
    val chat: ChatApi = retrofit.create(ChatApi::class.java)
    val completions: CompletionsApi = retrofit.create(CompletionsApi::class.java)
    val embeddings: EmbeddingsApi = retrofit.create(EmbeddingsApi::class.java)
    val responses: ResponsesApi = retrofit.create(ResponsesApi::class.java)
    val health: HealthApi = retrofit.create(HealthApi::class.java)
}

/**
 * Factory + cache klien per profil (`01` §1, `03` Fase P1).
 *
 * Timeout mengikuti kontrak: JSON connect 10 s / read 130 s / call 130 s;
 * SSE connect 10 s / read 30 s / callTimeout 0 (watchdog aplikasi di P4).
 * Bila [debugLogger] diberikan, ditambahkan `HttpLoggingInterceptor`
 * level HEADERS tanpa BODY dengan header Authorization/X-API-Key
 * teredaksi — secret dan prompt tidak pernah masuk log.
 */
class ApiClientFactory(
    private val onQuotaSnapshot: (QuotaSnapshot) -> Unit = {},
    private val debugLogger: ((String) -> Unit)? = null
) {
    private val cache = ConcurrentHashMap<String, ApiClientSet>()

    fun clientFor(
        baseUrl: String,
        credentialId: String?,
        authMode: String,
        tokenProvider: AuthTokenProvider,
        requireHttps: Boolean = false
    ): AppResult<ApiClientSet> = when (val result = BaseUrlValidator.validate(baseUrl, requireHttps)) {
        is AppResult.Failure -> result
        is AppResult.Success -> AppResult.Success(
            cachedOrCreate(result.value, credentialId, authMode, tokenProvider)
        )
    }

    private fun cachedOrCreate(
        normalizedBaseUrl: String,
        credentialId: String?,
        authMode: String,
        tokenProvider: AuthTokenProvider
    ): ApiClientSet {
        val key = cacheKey(normalizedBaseUrl, credentialId, authMode)
        return cache[key] ?: createClientSet(normalizedBaseUrl, credentialId, tokenProvider)
            .also { cache[key] = it }
    }

    private fun createClientSet(
        normalizedBaseUrl: String,
        credentialId: String?,
        tokenProvider: AuthTokenProvider
    ): ApiClientSet {
        val base = createBaseClient(tokenProvider)
        val jsonClient = base.newBuilder()
            .readTimeout(JSON_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(JSON_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
        val sseClient = base.newBuilder()
            .readTimeout(SSE_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(NO_CALL_TIMEOUT, TimeUnit.SECONDS)
            .build()
        val retrofit = Retrofit.Builder()
            .baseUrl(normalizedBaseUrl)
            .client(jsonClient)
            .addConverterFactory(KotlinxSerializationConverterFactory())
            .build()
        return ApiClientSet(
            baseUrl = normalizedBaseUrl,
            credentialId = credentialId,
            retrofit = retrofit,
            streams = OrkestraStreamClient(sseClient),
            jsonClient = jsonClient,
            sseClient = sseClient
        )
    }

    private fun createBaseClient(tokenProvider: AuthTokenProvider): OkHttpClient {
        val logger = debugLogger
        return OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(AuthInterceptor(tokenProvider))
            .addInterceptor(QuotaHeaderInterceptor(onQuotaSnapshot))
            .apply {
                if (logger != null) addInterceptor(loggingInterceptor(logger))
            }
            .build()
    }

    private fun loggingInterceptor(logger: (String) -> Unit): HttpLoggingInterceptor =
        HttpLoggingInterceptor { logger(it) }.apply {
            level = HttpLoggingInterceptor.Level.HEADERS
            redactHeader("Authorization")
            redactHeader("X-API-Key")
        }

    fun invalidate(
        baseUrl: String,
        credentialId: String?,
        authMode: String
    ) {
        val normalized = (BaseUrlValidator.validate(baseUrl) as? AppResult.Success)?.value ?: baseUrl
        cache.remove(cacheKey(normalized, credentialId, authMode))
    }

    fun invalidateAll() {
        cache.clear()
    }

    fun cachedCount(): Int = cache.size

    private fun cacheKey(
        normalizedBaseUrl: String,
        credentialId: String?,
        authMode: String
    ): String = "$normalizedBaseUrl|$credentialId|$authMode"

    private companion object {
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val JSON_TIMEOUT_SECONDS = 130L
        const val SSE_READ_TIMEOUT_SECONDS = 30L
        const val NO_CALL_TIMEOUT = 0L
    }
}
