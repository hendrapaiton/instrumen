package id.instrumen.core.network

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.network.dto.ChatCompletionChunk
import id.instrumen.core.network.dto.ChatCompletionRequest
import id.instrumen.core.network.dto.CompletionRequest
import id.instrumen.core.network.dto.CreateResponseRequest
import id.instrumen.core.network.dto.ResponseStreamEvent
import id.instrumen.core.network.dto.TextCompletionChunk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException

/**
 * Klien streaming SSE di atas OkHttp mentah (`01` §6.5–6.8, §7).
 *
 * Setiap frame menjadi satu [AppResult]: sukses berisi [SseEvent] mentah,
 * `event: error` menjadi `Failure(STREAM)` — HTTP 200 bukan berarti sukses.
 * EOF tanpa `[DONE]` (dan tanpa error yang sudah dilaporkan) menjadi
 * `Failure(STREAM, incomplete_stream)`, sesuai cabang error Responses.
 * Membatalkan pengumpulan flow membatalkan Call OkHttp yang berjalan.
 */
class OrkestraStreamClient(
    private val sseClient: OkHttpClient
) {

    fun chatStream(
        baseUrl: String,
        request: ChatCompletionRequest
    ): Flow<AppResult<ChatCompletionChunk>> {
        val body = OrkestraJson.encodeToString(request.copy(stream = true))
        return executeSse(postRequest(baseUrl, "v1/chat/completions", body))
            .decodeFrames { data -> OrkestraJson.decodeFromString(data) }
    }

    fun completionStream(
        baseUrl: String,
        request: CompletionRequest
    ): Flow<AppResult<TextCompletionChunk>> {
        val body = OrkestraJson.encodeToString(request.copy(stream = true))
        return executeSse(postRequest(baseUrl, "v1/completions", body))
            .decodeFrames { data -> OrkestraJson.decodeFromString(data) }
    }

    fun responseStream(
        baseUrl: String,
        request: CreateResponseRequest
    ): Flow<AppResult<ResponseStreamEvent>> {
        val body = OrkestraJson.encodeToString(request.copy(stream = true))
        return executeSse(postRequest(baseUrl, "v1/responses", body))
            .decodeFrames { data -> OrkestraJson.decodeFromString(data) }
    }

    /** Titik ekstensi tingkat rendah untuk pemanggil yang membangun [Request] sendiri. */
    fun executeSse(request: Request): Flow<AppResult<SseEvent>> = flow {
        val call = sseClient.newCall(request)
        // Kaitan pembatalan coroutine -> OkHttp Call, agar Stop memutus
        // socket yang sedang dibaca blocking di thread IO.
        currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) call.cancel()
        }
        val state = StreamState()
        val reachedEof = try {
            call.execute().use { response -> handleResponse(response, state) }
            true
        } catch (ignored: MissingCredentialException) {
            emit(credentialsFailure())
            false
        } catch (ignored: IOException) {
            if (call.isCanceled()) throw CancellationException("stream cancelled")
            emit(AppResult.Failure(AppError(AppError.Kind.NETWORK, message = "jaringan tidak terjangkau")))
            false
        }
        if (reachedEof && !state.done && !state.error) {
            emit(
                AppResult.Failure(
                    AppError(
                        kind = AppError.Kind.STREAM,
                        message = "stream berakhir tanpa [DONE]",
                        errorCode = "incomplete_stream"
                    )
                )
            )
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<AppResult<SseEvent>>.handleResponse(
        response: Response,
        state: StreamState
    ) {
        if (!response.isSuccessful) {
            val body = response.body?.bytes() ?: ByteArray(0)
            emit(AppResult.Failure(ErrorMapper.map(response.code, response.headers, body)))
            state.error = true
            return
        }
        val source = response.body?.source()
        if (source == null) {
            state.error = true
            emit(
                AppResult.Failure(
                    AppError(AppError.Kind.STREAM, message = "body stream kosong", errorCode = "empty_body")
                )
            )
            return
        }
        pumpEvents(source, state)
    }

    private suspend fun FlowCollector<AppResult<SseEvent>>.pumpEvents(
        source: BufferedSource,
        state: StreamState
    ) {
        val parser = SseParser()
        while (!source.exhausted()) {
            val buffer = ByteArray(BUFFER_SIZE)
            val read = source.read(buffer)
            if (read <= 0) break
            parser.feed(buffer, 0, read).forEach { emitFrame(it, state) }
        }
        parser.finish().forEach { emitFrame(it, state) }
    }

    private suspend fun FlowCollector<AppResult<SseEvent>>.emitFrame(
        event: SseEvent,
        state: StreamState
    ) {
        when {
            event.event == "error" -> {
                state.error = true
                emit(AppResult.Failure(SseError.classify(event.data)))
            }
            event.data == "[DONE]" -> {
                state.done = true
                emit(AppResult.Success(event))
            }
            else -> emit(AppResult.Success(event))
        }
    }

    private fun credentialsFailure(): AppResult.Failure = AppResult.Failure(
        AppError(
            kind = AppError.Kind.CREDENTIALS,
            message = "credential tidak tersedia",
            errorCode = "missing_credential"
        )
    )

    private class StreamState {
        var done: Boolean = false
        var error: Boolean = false
    }

    private fun postRequest(
        baseUrl: String,
        path: String,
        bodyJson: String
    ): Request = Request.Builder()
        .url(baseUrl.trimEnd('/') + "/" + path)
        .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()

    private companion object {
        const val BUFFER_SIZE = 8192
    }
}

/**
 * Decode frame data JSON menjadi DTO typed. Frame `[DONE]` dilewati
 * tanpa emisi; kegagalan decode menjadi `Failure(STREAM, protocol_error)`
 * dan tidak pernah ditampilkan sebagai konten.
 */
private fun <T> Flow<AppResult<SseEvent>>.decodeFrames(
    decode: (String) -> T
): Flow<AppResult<T>> = transform { result ->
    when (result) {
        is AppResult.Failure -> emit(result)
        is AppResult.Success -> emitDecoded(result.value, decode)
    }
}

private suspend fun <T> FlowCollector<AppResult<T>>.emitDecoded(
    event: SseEvent,
    decode: (String) -> T
) {
    if (event.data == "[DONE]") return
    val decoded = runCatching { decode(event.data) }.fold(
        onSuccess = { AppResult.Success(it) },
        onFailure = {
            AppResult.Failure(
                AppError(
                    kind = AppError.Kind.STREAM,
                    message = "frame stream tidak valid",
                    errorCode = "protocol_error"
                )
            )
        }
    )
    emit(decoded)
}
