package id.instrumen.core.network

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Validasi & normalisasi base URL server (`01` §1, `03` Fase P1):
 * hanya `http`/`https`, tanpa userinfo/query/fragment, host wajib ada,
 * dan selalu diakhiri `/` (syarat Retrofit). [requireHttps] untuk konteks
 * release/non-lokal. Pesan kegagalan tidak pernah menggemakan input mentah
 * (yang bisa mengandung kredensial bila salah tempel).
 */
object BaseUrlValidator {

    fun validate(
        raw: String,
        requireHttps: Boolean = false
    ): AppResult<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return failure("base URL kosong")
        val url = trimmed.toHttpUrlOrNull() ?: return failure("base URL tidak valid")
        if (url.scheme != "http" && url.scheme != "https") return failure("skema harus http atau https")
        if (requireHttps && url.scheme != "https") return failure("https wajib untuk konfigurasi ini")
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return failure("userinfo tidak diizinkan")
        if (url.fragment != null) return failure("fragment tidak diizinkan")
        if (url.query != null) return failure("query tidak diizinkan")
        if (url.host.isBlank()) return failure("host wajib ada")
        val normalized = if (url.pathSegments.lastOrNull().isNullOrEmpty() && url.toString().endsWith("/")) {
            url.toString()
        } else {
            url.newBuilder().addPathSegment("").build().toString()
        }
        return AppResult.Success(normalized)
    }

    private fun failure(message: String): AppResult.Failure =
        AppResult.Failure(AppError(AppError.Kind.VALIDATION, message = message))
}
