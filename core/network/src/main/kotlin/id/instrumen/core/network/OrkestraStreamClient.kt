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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Klien streaming SSE di atas OkHttp mentah (`01` §6.5–6.8, §7).
 *
 * Setiap frame menjadi satu [AppResult]: sukses berisi [SseEvent] mentah,
 * `event: error` menjadi `Failure(STREAM)` — HTTP 200 bukan berarti sukses.
 * EOF tanpa `[DONE]` (dan tanpa error yang sudah dilaporkan) menjadi
 * `Failure(STREAM, incomplete_stream)`, sesuai cabang error Responses.
 * Membatalkan pengumpulan flow membatalkan [Call] OkHttp yang berjalan.
 */
class OrkestraStreamClient(
    private val sseClient: OkHttpClient
) {

    fun chatStream(
        baseUrl: String,
        request: ChatCompletionRequest
    ): Flow<AppResult<ChatCompletionChunk>> =
        executeSse(postRequest(baseUrl, "v1/chat/completions", OrkestraJson.encodeToString(request.copy(stream = true))))
            .decodeFrames { data -> OrkestraJson.decodeFromString(data) }

    fun completionStream(
        baseUrl: String,
        request: CompletionRequest
    ): Flow<AppResult<TextCompletionChunk>> =
        executeSse(postRequest(baseUrl, "v1/completions", OrkestraJson.encodeToString(request.copy(stream = true))))
            .decodeFrames { data -> OrkestraJson.decodeFromString(data) }

    fun responseStream(
        baseUrl: String,
        request: CreateResponseRequest
    ): Flow<AppResult<ResponseStreamEvent>> =
        executeSse(
            postRequest(
                baseUrl,
                "v1/responses",
                OrkestraJson.encodeToString(request.copy(stream = true))
            )
        ).decodeFrames { data -> OrkestraJson.decodeFromString(data) }

    /** Titik ekstensi tingkat rendah untuk pemanggil yang membangun [Request] sendiri. */
    fun executeSse(request: Request): Flow<AppResult<SseEvent>> = flow {
        val call = sseClient.newCall(request)
        // Kaitan pembatalan coroutine -> OkHttp Call, agar Stop memutus
        // socket yang sedang dibaca blocking di thread IO.
        currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) call.cancel()
        }
        var doneSeen = false
        var errorSeen = false
        try {
            val response = call.execute()
            response.use {
                if (!it.isSuccessful) {
                    emit(AppResult.Failure(ErrorMapper.map(it.code, it.headers, it.body?.bytes() ?: ByteArray(0))))
                    return@use
                }
                val source = it.body?.source() ?: run {
                    emit(
                        AppResult.Failure(
                            AppError(AppError.Kind.STREAM, message = "body stream kosong", errorCode = "empty_body")
                        )
                    )
                    return@use
                }
                val parser = SseParser()
                while (!source.exhausted()) {
                    val buffer = ByteArray(BUFFER_SIZE)
                    val read = source.read(buffer)
                    if (read <= 0) break
                    for (event in parser.feed(buffer, 0, read)) {
                        when {
                            event.event == "error" -> {
                                errorSeen = true
                                emit(AppResult.Failure(SseError.classify(event.data)))
                            }
                            event.data == "[DONE]" -> {
                                doneSeen = true
                                emit(AppResult.Success(event))
                            }
                            else -> emit(AppResult.Success(event))
                        }
                    }
                }
                for (event in parser.finish()) {
                    when {
                        event.event == "error" -> {
                            errorSeen = true
                            emit(AppResult.Failure(SseError.classify(event.data)))
                        }
                        event.data == "[DONE]" -> {
                            doneSeen = true
                            emit(AppResult.Success(event))
                        }
                        else -> emit(AppResult.Success(event))
                    }
                }
            }
        } catch (e: MissingCredentialException) {
            emit(
                AppResult.Failure(
                    AppError(
                        kind = AppError.Kind.CREDENTIALS,
                        message = "credential tidak tersedia",
                        errorCode = "missing_credential"
                    )
                )
            )
            return@flow
        } catch (e: IOException) {
            if (call.isCanceled()) throw CancellationException("stream cancelled")
            emit(AppResult.Failure(AppError(AppError.Kind.NETWORK, message = "jaringan tidak terjangkau")))
            return@flow
        }
        if (!doneSeen && !errorSeen) {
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
            is AppResult.Success -> {
                val data = result.value.data
                if (data == "[DONE]") {
                    // stream selesai normal; tidak ada yang di-emit
                } else {
                    val decoded = runCatching { decode(data) }.fold(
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
            }
        }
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

