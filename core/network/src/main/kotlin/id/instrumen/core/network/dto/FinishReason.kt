package id.instrumen.core.network.dto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** Alasan selesai generik dengan fallback [UNKNOWN] untuk nilai masa depan (`01` §10). */
@Serializable(with = FinishReasonSerializer::class)
enum class FinishReason(val wire: String) {
    STOP("stop"),
    LENGTH("length"),
    TOOL_CALLS("tool_calls"),
    CANCELLED("cancelled"),
    UNKNOWN("unknown");

    companion object {
        fun fromWire(value: String?): FinishReason =
            entries.firstOrNull { it.wire == value } ?: UNKNOWN
    }
}

object FinishReasonSerializer : KSerializer<FinishReason> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("FinishReason")

    override fun serialize(
        encoder: Encoder,
        value: FinishReason
    ) = encoder.encodeString(value.wire)

    override fun deserialize(decoder: Decoder): FinishReason {
        val element = (decoder as JsonDecoder).decodeJsonElement()
        val primitive = element as? JsonPrimitive ?: throw SerializationException("expected string")
        if (primitive.isString.not()) throw SerializationException("expected string")
        return FinishReason.fromWire(primitive.jsonPrimitive.content)
    }
}
