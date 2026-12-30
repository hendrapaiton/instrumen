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
    val models: ModelsApi,
    val chat: ChatApi,
    val completions: CompletionsApi,
    val embeddings: EmbeddingsApi,
    val responses: ResponsesApi,
    val health: HealthApi,
    val streams: OrkestraStreamClient,
    val jsonClient: OkHttpClient,
    val sseClient: OkHttpClient
)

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
    ): AppResult<ApiClientSet> {
        val normalized = when (val result = BaseUrlValidator.validate(baseUrl, requireHttps)) {
            is AppResult.Success -> result.value
            is AppResult.Failure -> return result
        }
        val key = "$normalized|$credentialId|$authMode"
        val cached = cache[key]
        if (cached != null) return AppResult.Success(cached)

        val logger = debugLogger
        val base = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .addInterceptor(AuthInterceptor(tokenProvider))
            .addInterceptor(QuotaHeaderInterceptor(onQuotaSnapshot))
            .apply {
                if (logger != null) {
                    addInterceptor(
                        HttpLoggingInterceptor { logger(it) }.apply {
                            level = HttpLoggingInterceptor.Level.HEADERS
                            redactHeader("Authorization")
                            redactHeader("X-API-Key")
                        }
                    )
                }
            }
            .build()
        val jsonClient = base.newBuilder()
            .readTimeout(130, TimeUnit.SECONDS)
            .callTimeout(130, TimeUnit.SECONDS)
            .build()
        val sseClient = base.newBuilder()
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()

        val retrofit = Retrofit.Builder()
            .baseUrl(normalized)
            .client(jsonClient)
            .addConverterFactory(KotlinxSerializationConverterFactory())
            .build()

        val created = ApiClientSet(
            baseUrl = normalized,
            credentialId = credentialId,
            models = retrofit.create(ModelsApi::class.java),
            chat = retrofit.create(ChatApi::class.java),
            completions = retrofit.create(CompletionsApi::class.java),
            embeddings = retrofit.create(EmbeddingsApi::class.java),
            responses = retrofit.create(ResponsesApi::class.java),
            health = retrofit.create(HealthApi::class.java),
            streams = OrkestraStreamClient(sseClient),
            jsonClient = jsonClient,
            sseClient = sseClient
        )
        cache[key] = created
        return AppResult.Success(created)
    }

    fun invalidate(
        baseUrl: String,
        credentialId: String?,
        authMode: String
    ) {
        val normalized = (BaseUrlValidator.validate(baseUrl) as? AppResult.Success)?.value ?: baseUrl
        cache.remove("$normalized|$credentialId|$authMode")
    }

    fun invalidateAll() {
        cache.clear()
    }

    fun cachedCount(): Int = cache.size
}
