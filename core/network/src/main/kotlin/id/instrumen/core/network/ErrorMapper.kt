package id.instrumen.core.network

import id.instrumen.core.model.AppError
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Headers

/**
 * Pemetaan respons error HTTP ke [AppError] (`01` §4).
 *
 * Envelope JSON dipetakan dari status + `error.code` + `error.param`. Body
 * kosong/non-JSON (408, 413) jatuh ke fallback berbasis status — body tidak
 * pernah diteruskan sebagai pesan error. `401` selalu generik; tidak ada
 * stack trace, path, isi prompt, atau secret yang ikut ke pesan.
 */
object ErrorMapper {

    fun map(
        status: Int,
        headers: Headers,
        body: ByteArray
    ): AppError {
        val requestId = headers["x-request-id"]?.takeIf { it.isNotBlank() && it != "-" }
        val retryAfter = headers["retry-after"]?.toLongOrNull()
        val envelope = parseEnvelope(body)
        return AppError(
            kind = kindForStatus(status),
            message = envelope?.message ?: fallbackMessage(status),
            requestId = requestId,
            statusCode = status,
            errorCode = envelope?.code,
            param = envelope?.param,
            retryAfterSeconds = retryAfter
        )
    }

    /** Error dari frame SSE `event: error` (selalu setelah HTTP 200). */
    fun streamError(message: String?): AppError = AppError(
        kind = AppError.Kind.STREAM,
        message = message ?: "stream error",
        errorCode = "stream_error"
    )

    private fun kindForStatus(status: Int): AppError.Kind = when (status) {
        HTTP_BAD_REQUEST -> AppError.Kind.VALIDATION
        HTTP_UNAUTHORIZED -> AppError.Kind.CREDENTIALS
        HTTP_FORBIDDEN -> AppError.Kind.FORBIDDEN
        HTTP_NOT_FOUND -> AppError.Kind.NOT_FOUND
        HTTP_REQUEST_TIMEOUT -> AppError.Kind.TIMEOUT
        HTTP_PAYLOAD_TOO_LARGE -> AppError.Kind.PAYLOAD_TOO_LARGE
        HTTP_TOO_MANY_REQUESTS -> AppError.Kind.RATE_LIMITED
        else -> AppError.Kind.SERVER
    }

    private fun fallbackMessage(status: Int): String = when (status) {
        HTTP_BAD_REQUEST -> "invalid request"
        HTTP_UNAUTHORIZED -> "invalid authentication credentials"
        HTTP_FORBIDDEN -> "insufficient permissions"
        HTTP_NOT_FOUND -> "not found"
        HTTP_REQUEST_TIMEOUT -> "request timed out"
        HTTP_PAYLOAD_TOO_LARGE -> "request payload too large"
        HTTP_TOO_MANY_REQUESTS -> "rate limited"
        else -> "internal server error"
    }

    private data class Envelope(
        val message: String?,
        val code: String?,
        val param: String?
    )

    private fun parseEnvelope(body: ByteArray): Envelope? {
        val text = body.decodeToString().trim()
        if (body.isEmpty() || !text.startsWith("{")) return null
        return parseEnvelopeText(text)
    }

    private fun parseEnvelopeText(text: String): Envelope? {
        val root = runCatching { OrkestraJson.parseToJsonElement(text) }.getOrNull() as? JsonObject
        val error = root?.get("error") as? JsonObject
        return error?.let {
            Envelope(
                message = it.string("message"),
                code = it.string("code"),
                param = it.string("param")
            )
        }
    }

    private fun JsonObject.string(field: String): String? =
        (this[field] as? JsonPrimitive)?.contentOrNull

    private const val HTTP_BAD_REQUEST = 400
    private const val HTTP_UNAUTHORIZED = 401
    private const val HTTP_FORBIDDEN = 403
    private const val HTTP_NOT_FOUND = 404
    private const val HTTP_REQUEST_TIMEOUT = 408
    private const val HTTP_PAYLOAD_TOO_LARGE = 413
    private const val HTTP_TOO_MANY_REQUESTS = 429
}
