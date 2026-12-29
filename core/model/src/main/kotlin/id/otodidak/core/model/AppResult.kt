package id.otodidak.core.model

/**
 * Hasil operasi yang dapat gagal secara terstruktur.
 *
 * Dipakai di lapisan domain agar kegagalan jaringan/server tidak dilempar sebagai
 * exception mentah ke UI. Pemetaan HTTP/SSE ke [AppError.Kind] dilakukan di
 * `core:network` (Fase P1, ErrorMapper).
 */
sealed interface AppResult<out T> {
    data class Success<T>(
        val value: T,
    ) : AppResult<T>

    data class Failure(
        val error: AppError,
    ) : AppResult<Nothing>
}

data class AppError(
    val kind: Kind,
    val message: String? = null,
    val requestId: String? = null,
) {
    enum class Kind {
        UNKNOWN,
        VALIDATION,
        NETWORK,
        UNAUTHORIZED,
        FORBIDDEN,
        NOT_FOUND,
        RATE_LIMITED,
        PAYLOAD_TOO_LARGE,
        SERVER,
        STREAM,
        CREDENTIALS,
    }
}

fun <T> AppResult<T>.getOrNull(): T? =
    when (this) {
        is AppResult.Success -> value
        is AppResult.Failure -> null
    }

fun <T> AppResult<T>.errorOrNull(): AppError? =
    when (this) {
        is AppResult.Success -> null
        is AppResult.Failure -> error
    }
