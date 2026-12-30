package id.instrumen.core.network.dto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Pesan input Responses: hanya `role` + `content` (kontrak §6.8). */
@Serializable
data class ResponseMessageDto(
    val role: String,
    val content: String
)

@Serializable(with = ResponseInputSerializer::class)
sealed class ResponseInput {
    data class Text(val value: String) : ResponseInput()
    data class Messages(val messages: List<ResponseMessageDto>) : ResponseInput()
}

object ResponseInputSerializer : KSerializer<ResponseInput> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("ResponseInput")

    override fun serialize(
        encoder: Encoder,
        value: ResponseInput
    ) {
        val element = when (value) {
            is ResponseInput.Text -> JsonPrimitive(value.value)
            is ResponseInput.Messages -> buildJsonArray {
                value.messages.forEach { message ->
                    add(
                        buildJsonObject {
                            put("role", message.role)
                            put("content", message.content)
                        }
                    )
                }
            }
        }
        (encoder as JsonEncoder).encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): ResponseInput {
        val element = (decoder as JsonDecoder).decodeJsonElement()
        return when (element) {
            is JsonPrimitive -> ResponseInput.Text(
                element.contentOrNull ?: throw SerializationException("expected string input")
            )
            is JsonArray -> ResponseInput.Messages(
                element.map { item ->
                    val obj = item as? JsonObject ?: throw SerializationException("expected message object")
                    ResponseMessageDto(
                        role = obj["role"]?.jsonPrimitive?.contentOrNull ?: "",
                        content = obj["content"]?.jsonPrimitive?.contentOrNull ?: ""
                    )
                }
            )
            else -> throw SerializationException("expected string or message array")
        }
    }
}

@Serializable
data class CreateResponseRequest(
    val input: ResponseInput,
    val model: String? = null,
    val stream: Boolean = false,
    val store: Boolean = true,
    @SerialName("max_output_tokens") val maxOutputTokens: Int? = null,
    val temperature: Float? = null
) {
    /** Convenience constructor: input teks polos. */
    constructor(
        input: String,
        maxOutputTokens: Int? = null
    ) : this(ResponseInput.Text(input), null, false, true, maxOutputTokens, null)
}

@Serializable
data class ResponseContentDto(
    val type: String,
    val text: String? = null
)

@Serializable
data class ResponseOutputDto(
    val type: String,
    val role: String? = null,
    val status: String? = null,
    val content: List<ResponseContentDto> = emptyList()
)

@Serializable
data class ResponseDto(
    val id: String,
    @SerialName("object") val objectType: String? = null,
    @SerialName("created_at") val createdAt: Long? = null,
    val status: String,
    val model: String? = null,
    val output: List<ResponseOutputDto> = emptyList(),
    val usage: UsageDto? = null
) {
    val outputText: String? get() = output.firstOrNull()?.content?.firstOrNull()?.text
}

/** Event streaming Responses (`type` membedakan delta/completed/cancelled). */
@Serializable
data class ResponseStreamEvent(
    val type: String,
    val id: String? = null,
    val delta: String? = null,
    val status: String? = null,
    @SerialName("created_at") val createdAt: Long? = null,
    val model: String? = null,
    val usage: UsageDto? = null
)
