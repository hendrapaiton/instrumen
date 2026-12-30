package id.instrumen.core.network

import id.instrumen.core.model.AppError
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ErrorMapperTest {

    private fun headers(vararg pairs: Pair<String, String>): Headers =
        Headers.headersOf(*pairs.flatMap { listOf(it.first, it.second) }.toTypedArray())

    @Test
    fun maps400EnvelopeWithParam() {
        val body = """{"error":{"message":"prompt length must be smaller than the context window",""" +
            """"type":"invalid_request_error","param":"prompt","code":"invalid_value"}}"""
        val error = ErrorMapper.map(400, headers("x-request-id" to "req-1"), body.toByteArray())
        assertEquals(AppError.Kind.VALIDATION, error.kind)
        assertEquals("prompt", error.param)
        assertEquals("invalid_value", error.errorCode)
        assertEquals(400, error.statusCode)
        assertEquals("req-1", error.requestId)
    }

    @Test
    fun maps401ToCredentialsKind() {
        val body = """{"error":{"message":"invalid authentication credentials",""" +
            """"type":"invalid_request_error","param":null,"code":"invalid_api_key"}}"""
        val error = ErrorMapper.map(401, headers(), body.toByteArray())
        assertEquals(AppError.Kind.CREDENTIALS, error.kind)
        assertEquals("invalid_api_key", error.errorCode)
    }

    @Test
    fun maps403ToForbiddenAnd404ToNotFound() {
        val forbidden = """{"error":{"message":"insufficient permissions",""" +
            """"type":"invalid_request_error","param":null,"code":"insufficient_scope"}}"""
        val notFound = """{"error":{"message":"not found","type":"invalid_request_error",""" +
            """"param":null,"code":"not_found"}}"""
        assertEquals(AppError.Kind.FORBIDDEN, ErrorMapper.map(403, headers(), forbidden.toByteArray()).kind)
        assertEquals(AppError.Kind.NOT_FOUND, ErrorMapper.map(404, headers(), notFound.toByteArray()).kind)
    }

    @Test
    fun maps429WithRetryAfter() {
        val body = """{"error":{"message":"quota exhausted","type":"rate_limit_error",""" +
            """"param":null,"code":"rate_limit_exceeded"}}"""
        val error = ErrorMapper.map(429, headers("retry-after" to "3"), body.toByteArray())
        assertEquals(AppError.Kind.RATE_LIMITED, error.kind)
        assertEquals(3L, error.retryAfterSeconds)
    }

    @Test
    fun maps503Codes() {
        val overloaded = """{"error":{"message":"busy","type":"server_error",""" +
            """"param":null,"code":"engine_overloaded"}}"""
        val unavailable = """{"error":{"message":"not ready","type":"server_error",""" +
            """"param":null,"code":"model_unavailable"}}"""
        assertEquals("engine_overloaded", ErrorMapper.map(503, headers(), overloaded.toByteArray()).errorCode)
        assertEquals(AppError.Kind.SERVER, ErrorMapper.map(503, headers(), unavailable.toByteArray()).kind)
    }

    @Test
    fun maps500WithRequestIdAndDashRequestIdDropped() {
        val body = """{"error":{"message":"internal server error","type":"server_error",""" +
            """"param":null,"code":"internal_error"}}"""
        val error = ErrorMapper.map(500, headers("x-request-id" to "-"), body.toByteArray())
        assertEquals(AppError.Kind.SERVER, error.kind)
        assertNull(error.requestId)
    }

    @Test
    fun maps408EmptyBodyByStatusFallback() {
        val error = ErrorMapper.map(408, headers(), ByteArray(0))
        assertEquals(AppError.Kind.TIMEOUT, error.kind)
        assertEquals(408, error.statusCode)
    }

    @Test
    fun maps413PlainTextBodyByStatusFallback() {
        val error = ErrorMapper.map(413, headers("x-request-id" to "req-9"), "request too large".toByteArray())
        assertEquals(AppError.Kind.PAYLOAD_TOO_LARGE, error.kind)
        assertEquals("req-9", error.requestId)
    }

    @Test
    fun mapsUnknownStatusNonJsonToServerKind() {
        val error = ErrorMapper.map(502, headers(), "bad gateway".toByteArray())
        assertEquals(AppError.Kind.SERVER, error.kind)
        assertEquals(502, error.statusCode)
    }
}
