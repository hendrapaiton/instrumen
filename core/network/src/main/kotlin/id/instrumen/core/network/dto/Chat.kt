package id.instrumen.core.network.dto

import id.instrumen.core.network.OrkestraJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Pesan riwayat yang dikirim ke server. Sengaja TANPA field `tool_calls`:
 * server menolak field itu (`deny_unknown_fields`, `01` §6.5 poin 5).
 * Hasil tool dikirim sebagai role `tool` + [toolCallId].
 */
@Serializable
data class ChatMessageDto(
    val role: String,
    val content: String,
    @SerialName("tool_call_id") val toolCallId: String? = null
)

@Serializable
data class StreamOptionsDto(
    @SerialName("include_usage") val includeUsage: Boolean
)

@Serializable(with = ResponseFormatSerializer::class)
sealed class ResponseFormatDto {
    object JsonObjectType : ResponseFormatDto()

    data class JsonSchema(
        val name: String,
        val strict: Boolean = true,
        val schemaJson: String
    ) : ResponseFormatDto()
}

object ResponseFormatSerializer : KSerializer<ResponseFormatDto> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("ResponseFormat")

    override fun serialize(
        encoder: Encoder,
        value: ResponseFormatDto
    ) {
        val element = when (value) {
            is ResponseFormatDto.JsonObjectType -> buildJsonObject { put("type", "json_object") }
            is ResponseFormatDto.JsonSchema -> buildJsonObject {
                put("type", "json_schema")
                put(
                    "json_schema",
                    buildJsonObject {
                        put("name", value.name)
                        put("strict", value.strict)
                        put("schema", OrkestraJson.parseToJsonElement(value.schemaJson))
                    }
                )
            }
        }
        (encoder as JsonEncoder).encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): ResponseFormatDto {
        val obj = (decoder as JsonDecoder).decodeJsonElement() as? JsonObject
            ?: throw SerializationException("expected object")
        return when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "json_object" -> ResponseFormatDto.JsonObjectType
            "json_schema" -> {
                val inner = obj["json_schema"] as? JsonObject ?: throw SerializationException("missing json_schema")
                ResponseFormatDto.JsonSchema(
                    name = inner["name"]?.jsonPrimitive?.contentOrNull ?: "",
                    strict = inner["strict"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: true,
                    schemaJson = (inner["schema"] ?: JsonNull).toString()
                )
            }
            else -> throw SerializationException("unknown response_format type")
        }
    }
}

@Serializable(with = ToolChoiceSerializer::class)
sealed class ToolChoiceDto {
    data class Keyword(val value: String) : ToolChoiceDto()
    data class Function(val name: String) : ToolChoiceDto()
}

object ToolChoiceSerializer : KSerializer<ToolChoiceDto> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("ToolChoice")

    override fun serialize(
        encoder: Encoder,
        value: ToolChoiceDto
    ) {
        val element: JsonElement = when (value) {
            is ToolChoiceDto.Keyword -> JsonPrimitive(value.value)
            is ToolChoiceDto.Function -> buildJsonObject {
                put("type", "function")
                put("function", buildJsonObject { put("name", value.name) })
            }
        }
        (encoder as JsonEncoder).encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): ToolChoiceDto {
        val element = (decoder as JsonDecoder).decodeJsonElement()
        val obj = element as? JsonObject
        val type = obj?.get("type")?.jsonPrimitive?.contentOrNull
        return when {
            element is JsonPrimitive -> ToolChoiceDto.Keyword(element.content)
            type == "function" -> ToolChoiceDto.Function(functionName(obj))
            obj != null -> ToolChoiceDto.Keyword(type ?: "")
            else -> throw SerializationException("expected string or object")
        }
    }

    private fun functionName(obj: JsonObject?): String {
        val fn = obj?.get("function") as? JsonObject ?: throw SerializationException("missing function")
        return fn["name"]?.jsonPrimitive?.contentOrNull ?: ""
    }
}

/** Definisi function tool. [parametersJson] adalah teks JSON schema asli. */
@Serializable
data class FunctionToolDto(
    val name: String,
    val description: String? = null,
    val parameters: JsonElement? = null,
    val strict: Boolean? = null
) {
    val parametersJson: String get() = parameters?.toString() ?: "{}"

    constructor(
        name: String,
        description: String? = null,
        parametersJson: String,
        strict: Boolean? = null
    ) : this(name, description, OrkestraJson.parseToJsonElement(parametersJson), strict)
}

@Serializable
data class ToolDto(
    val type: String = "function",
    val function: FunctionToolDto
)

@Serializable
data class ChatCompletionRequest(
    val model: String,
    val messages: List<ChatMessageDto>,
    val temperature: Float = 1.0f,
    @SerialName("top_p") val topP: Float = 1.0f,
    @SerialName("top_k") val topK: Int? = null,
    @SerialName("max_tokens") val maxTokens: Int = 256,
    @SerialName("repetition_penalty") val repetitionPenalty: Float = 1.0f,
    val seed: Long? = null,
    val stop: List<String>? = null,
    val stream: Boolean = false,
    @SerialName("stream_options") val streamOptions: StreamOptionsDto? = null,
    @SerialName("response_format") val responseFormat: ResponseFormatDto? = null,
    val tools: List<ToolDto>? = null,
    @SerialName("tool_choice") val toolChoice: ToolChoiceDto? = null
)

@Serializable
data class ChatMessageResponseDto(
    val role: String,
    val content: String
)

@Serializable
data class ToolCallDeltaFunctionDto(
    val name: String? = null,
    val arguments: String? = null
)

@Serializable
data class ToolCallDeltaDto(
    val index: Int,
    val id: String? = null,
    val type: String? = null,
    val function: ToolCallDeltaFunctionDto? = null
)

@Serializable
data class ChatDeltaDto(
    val role: String? = null,
    val content: String? = null,
    @SerialName("tool_calls") val toolCalls: List<ToolCallDeltaDto> = emptyList()
)

@Serializable
data class ChatChoiceResponseDto(
    val index: Int,
    val message: ChatMessageResponseDto,
    @SerialName("finish_reason") val finishReason: FinishReason? = null
)

@Serializable
data class ChatCompletionResponse(
    val id: String,
    @SerialName("object") val objectType: String,
    val created: Long,
    val model: String,
    val choices: List<ChatChoiceResponseDto>,
    val usage: UsageDto? = null
)

@Serializable
data class ChatChoiceChunkDto(
    val index: Int,
    val delta: ChatDeltaDto = ChatDeltaDto(),
    @SerialName("finish_reason") val finishReason: FinishReason? = null
)

@Serializable
data class ChatCompletionChunk(
    val id: String,
    @SerialName("object") val objectType: String,
    val created: Long,
    val model: String,
    val choices: List<ChatChoiceChunkDto> = emptyList(),
    val usage: UsageDto? = null
)
