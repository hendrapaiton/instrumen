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
        400 -> AppError.Kind.VALIDATION
        401 -> AppError.Kind.CREDENTIALS
        403 -> AppError.Kind.FORBIDDEN
        404 -> AppError.Kind.NOT_FOUND
        408 -> AppError.Kind.TIMEOUT
        413 -> AppError.Kind.PAYLOAD_TOO_LARGE
        429 -> AppError.Kind.RATE_LIMITED
        else -> AppError.Kind.SERVER
    }

    private fun fallbackMessage(status: Int): String = when (status) {
        400 -> "invalid request"
        401 -> "invalid authentication credentials"
        403 -> "insufficient permissions"
        404 -> "not found"
        408 -> "request timed out"
        413 -> "request payload too large"
        429 -> "rate limited"
        else -> "internal server error"
    }

    private data class Envelope(
        val message: String?,
        val code: String?,
        val param: String?
    )

    private fun parseEnvelope(body: ByteArray): Envelope? {
        if (body.isEmpty()) return null
        val text = body.decodeToString().trim()
        if (!text.startsWith("{")) return null
        val root = runCatching { OrkestraJson.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        val error = root["error"] as? JsonObject ?: return null
        return Envelope(
            message = error.string("message"),
            code = error.string("code"),
            param = error.string("param")
        )
    }

    private fun JsonObject.string(field: String): String? =
        (this[field] as? JsonPrimitive)?.contentOrNull
}
