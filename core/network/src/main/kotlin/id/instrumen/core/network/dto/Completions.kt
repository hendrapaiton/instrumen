package id.instrumen.core.network.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class CompletionRequest(
    val model: String,
    val prompt: StringOrArray,
    @SerialName("max_tokens") val maxTokens: Int = 256,
    val temperature: Float = 1.0f,
    @SerialName("top_p") val topP: Float = 1.0f,
    @SerialName("top_k") val topK: Int? = null,
    @SerialName("repetition_penalty") val repetitionPenalty: Float = 1.0f,
    val seed: Long? = null,
    val stop: List<String>? = null,
    val stream: Boolean = false,
    val echo: Boolean? = null
)

@Serializable
data class TextChoiceDto(
    val index: Int,
    val text: String,
    @SerialName("finish_reason") val finishReason: FinishReason? = null
)

@Serializable
data class TextCompletionResponse(
    val id: String,
    @SerialName("object") val objectType: String,
    val created: Long,
    val model: String,
    val choices: List<TextChoiceDto>,
    val usage: UsageDto? = null
)

@Serializable
data class TextCompletionChunk(
    val id: String,
    @SerialName("object") val objectType: String,
    val created: Long,
    val model: String,
    val choices: List<TextChoiceDto> = emptyList()
)
