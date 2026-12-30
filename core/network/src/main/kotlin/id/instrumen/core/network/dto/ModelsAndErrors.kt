package id.instrumen.core.network.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ModelDto(
    val id: String,
    @SerialName("object") val objectType: String,
    val created: Long,
    @SerialName("owned_by") val ownedBy: String
)

@Serializable
data class ModelsListResponse(
    @SerialName("object") val objectType: String,
    val data: List<ModelDto>
)

@Serializable
data class UsageDto(
    @SerialName("prompt_tokens") val promptTokens: Int,
    @SerialName("completion_tokens") val completionTokens: Int,
    @SerialName("total_tokens") val totalTokens: Int
)

@Serializable
data class ErrorBodyDto(
    val message: String,
    val type: String? = null,
    val param: String? = null,
    val code: String? = null
)

@Serializable
data class ErrorEnvelope(
    val error: ErrorBodyDto
)

@Serializable
data class ReadyDto(
    val ready: Boolean,
    val model: String
)

@Serializable
data class ProtectedResourceMetadata(
    val resource: String? = null,
    @SerialName("authorization_servers") val authorizationServers: List<String>? = null,
    val audience: List<String>? = null,
    @SerialName("bearer_methods_supported") val bearerMethodsSupported: List<String>? = null,
    @SerialName("scopes_supported") val scopesSupported: List<String>? = null,
    @SerialName("resource_documentation") val resourceDocumentation: String? = null
)
