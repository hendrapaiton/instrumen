package id.instrumen.core.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Penyedia token untuk header `Authorization: Bearer` (`01` §2.1).
 * Implementasi produksi di Fase P2 membaca dari Keystore; di sini hanya
 * kontraknya. Token tidak pernah ditulis ke URL/query/log.
 */
fun interface AuthTokenProvider {
    fun token(): String?
}

/** Dilempar lokal sebelum request dikirim bila credential tidak ada. */
class MissingCredentialException : java.io.IOException("missing credential")

/** Header publik yang tidak memerlukan auth pada katalog endpoint (`01` §5). */
private val PUBLIC_PATHS = setOf(
    "/healthz",
    "/readyz",
    "/metrics",
    "/.well-known/oauth-protected-resource"
)

/**
 * Menambahkan `Authorization: Bearer <token>` HANYA sebagai header.
 * Route publik dilewati. Tanpa token: gagal lokal dengan
 * [MissingCredentialException] — request tidak pernah menembak server,
 * dan tidak ada `X-API-Key` ganda yang ditambahkan.
 */
class AuthInterceptor(
    private val tokenProvider: AuthTokenProvider
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.encodedPath in PUBLIC_PATHS) {
            return chain.proceed(request)
        }
        val token = tokenProvider.token()?.trim().orEmpty()
        if (token.isEmpty()) throw MissingCredentialException()
        val authenticated = request.newBuilder()
            .removeHeader("Authorization")
            .removeHeader("X-API-Key")
            .header("Authorization", "Bearer $token")
            .build()
        return chain.proceed(authenticated)
    }
}

/** Snapshot header kuota dari satu respons ber-scope (`01` §1/§3). */
data class QuotaSnapshot(
    val remainingRequests: Int? = null,
    val resetSeconds: Long? = null,
    val retryAfterSeconds: Long? = null,
    val requestId: String? = null
)

/** Membaca header `x-ratelimit-*`/`retry-after` tanpa menyentuh body. */
class QuotaHeaderInterceptor(
    private val onSnapshot: (QuotaSnapshot) -> Unit
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        onSnapshot(
            QuotaSnapshot(
                remainingRequests = response.header("x-ratelimit-remaining")?.toIntOrNull(),
                resetSeconds = response.header("x-ratelimit-reset")?.toLongOrNull(),
                retryAfterSeconds = response.header("retry-after")?.toLongOrNull(),
                requestId = response.header("x-request-id")?.takeIf { it != "-" }
            )
        )
        return response
    }
}
