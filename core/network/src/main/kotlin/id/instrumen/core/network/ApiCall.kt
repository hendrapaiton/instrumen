package id.instrumen.core.network

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import retrofit2.HttpException
import java.io.IOException

/**
 * Menjalankan panggilan API unary dan memetakan kegagalan ke [AppResult]:
 * HTTP non-2xx → [ErrorMapper] dari response Retrofit, IO → `NETWORK`,
 * credential hilang → `CREDENTIALS`. Tidak pernah me-retry otomatis —
 * terutama POST generasi yang berisiko duplikasi (`01` §3).
 */
suspend fun <T> runApi(block: suspend () -> T): AppResult<T> = try {
    AppResult.Success(block())
} catch (ignored: MissingCredentialException) {
    AppResult.Failure(
        AppError(
            kind = AppError.Kind.CREDENTIALS,
            message = "credential tidak tersedia",
            errorCode = "missing_credential"
        )
    )
} catch (e: HttpException) {
    val response = e.response()
    val body = response?.errorBody()?.bytes() ?: ByteArray(0)
    val headers = response?.headers() ?: okhttp3.Headers.headersOf()
    AppResult.Failure(ErrorMapper.map(e.code(), headers, body))
} catch (ignored: IOException) {
    AppResult.Failure(
        AppError(kind = AppError.Kind.NETWORK, message = "jaringan tidak terjangkau")
    )
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    // Pembatalan coroutine (mis. Stop) bukan kegagalan API: propagasikan.
    throw cancelled
} catch (ignored: IllegalStateException) {
    // Converter/serialisasi menerima respons di luar kontrak.
    AppResult.Failure(
        AppError(kind = AppError.Kind.STREAM, message = "respons tidak sesuai kontrak")
    )
}
