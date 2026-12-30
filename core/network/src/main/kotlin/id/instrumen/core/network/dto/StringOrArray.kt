package id.instrumen.core.network.dto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Nilai polymorphic string|array pada kontrak (`prompt`, `input`).
 * Bentuk tunggal diserialisasi sebagai string, banyak sebagai array.
 */
@Serializable(with = StringOrArraySerializer::class)
sealed class StringOrArray {
    data class Single(val value: String) : StringOrArray()
    data class Multiple(val values: List<String>) : StringOrArray()
}

object StringOrArraySerializer : KSerializer<StringOrArray> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("StringOrArray")

    override fun serialize(
        encoder: Encoder,
        value: StringOrArray
    ) {
        val element = when (value) {
            is StringOrArray.Single -> JsonPrimitive(value.value)
            is StringOrArray.Multiple -> buildJsonArray { value.values.forEach { add(JsonPrimitive(it)) } }
        }
        (encoder as JsonEncoder).encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): StringOrArray {
        val element = (decoder as JsonDecoder).decodeJsonElement()
        return when (element) {
            is JsonPrimitive -> StringOrArray.Single(
                element.contentOrNull ?: throw SerializationException("expected string")
            )
            is JsonArray -> StringOrArray.Multiple(element.map { it.jsonPrimitive.content })
            else -> throw SerializationException("expected string or array of strings")
        }
    }
}
