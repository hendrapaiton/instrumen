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
        val url = raw.trim().takeIf { it.isNotEmpty() }?.toHttpUrlOrNull()
        val rejection = rejectionReason(url, requireHttps)
        return if (url == null || rejection != null) {
            AppResult.Failure(
                AppError(
                    AppError.Kind.VALIDATION,
                    message = rejection ?: "base URL kosong atau tidak valid"
                )
            )
        } else {
            AppResult.Success(normalize(url))
        }
    }

    private fun rejectionReason(
        url: HttpUrl?,
        requireHttps: Boolean
    ): String? = when {
        url == null -> "base URL tidak valid"
        url.scheme != "http" && url.scheme != "https" -> "skema harus http atau https"
        requireHttps && url.scheme != "https" -> "https wajib untuk konfigurasi ini"
        url.username.isNotEmpty() || url.password.isNotEmpty() -> "userinfo tidak diizinkan"
        url.fragment != null -> "fragment tidak diizinkan"
        url.query != null -> "query tidak diizinkan"
        url.host.isBlank() -> "host wajib ada"
        else -> null
    }

    private fun normalize(url: HttpUrl): String =
        if (url.pathSegments.lastOrNull().isNullOrEmpty() && url.toString().endsWith("/")) {
            url.toString()
        } else {
            url.newBuilder().addPathSegment("").build().toString()
        }
}
