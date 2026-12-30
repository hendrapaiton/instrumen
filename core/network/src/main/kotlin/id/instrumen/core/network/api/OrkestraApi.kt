package id.instrumen.core.network.api

import id.instrumen.core.network.dto.ChatCompletionRequest
import id.instrumen.core.network.dto.ChatCompletionResponse
import id.instrumen.core.network.dto.CompletionRequest
import id.instrumen.core.network.dto.CreateResponseRequest
import id.instrumen.core.network.dto.EmbeddingsRequest
import id.instrumen.core.network.dto.EmbeddingsResponse
import id.instrumen.core.network.dto.ModelDto
import id.instrumen.core.network.dto.ModelsListResponse
import id.instrumen.core.network.dto.ProtectedResourceMetadata
import id.instrumen.core.network.dto.ReadyDto
import id.instrumen.core.network.dto.ResponseDto
import id.instrumen.core.network.dto.TextCompletionResponse
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

/** Endpoint unary JSON saja — streaming berjalan lewat stream client OkHttp mentah. */
interface ModelsApi {
    @GET("v1/models")
    suspend fun list(): ModelsListResponse

    @GET("v1/models/{id}")
    suspend fun detail(
        @Path("id") id: String
    ): ModelDto
}

interface ChatApi {
    @POST("v1/chat/completions")
    suspend fun create(
        @Body request: ChatCompletionRequest
    ): ChatCompletionResponse
}

interface CompletionsApi {
    @POST("v1/completions")
    suspend fun create(
        @Body request: CompletionRequest
    ): TextCompletionResponse
}

interface EmbeddingsApi {
    @POST("v1/embeddings")
    suspend fun create(
        @Body request: EmbeddingsRequest
    ): EmbeddingsResponse
}

interface ResponsesApi {
    @POST("v1/responses")
    suspend fun create(
        @Body request: CreateResponseRequest
    ): ResponseDto

    @GET("v1/responses/{id}")
    suspend fun get(
        @Path("id") id: String
    ): ResponseDto

    @POST("v1/responses/{id}/cancel")
    suspend fun cancel(
        @Path("id") id: String
    ): ResponseDto
}

interface HealthApi {
    @GET("healthz")
    suspend fun healthz(): String

    @GET("readyz")
    suspend fun readyz(): ReadyDto

    /** Placeholder diagnostik — hanya developer mode, bukan default release (`01` §6.3). */
    @GET("metrics")
    suspend fun metrics(): String

    @GET(".well-known/oauth-protected-resource")
    suspend fun oauthMetadata(): ProtectedResourceMetadata
}
