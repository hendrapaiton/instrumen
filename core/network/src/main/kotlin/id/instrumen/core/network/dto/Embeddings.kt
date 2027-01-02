package id.instrumen.core.network.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

@Serializable
enum class EncodingFormat {
    @SerialName("float")
    FLOAT,

    @SerialName("base64")
    BASE64
}

@Serializable
data class EmbeddingsRequest(
    val model: String,
    val input: StringOrArray,
    @SerialName("encoding_format") val encodingFormat: EncodingFormat = EncodingFormat.FLOAT,
    val dimensions: Int? = null
)

@Serializable
data class EmbeddingItemDto(
    @SerialName("object") val objectType: String,
    val index: Int,
    val embedding: JsonElement
)

@Serializable
data class EmbeddingsResponse(
    @SerialName("object") val objectType: String,
    val data: List<EmbeddingItemDto>,
    val model: String,
    val usage: UsageDto? = null
)

/** Decode vektor embedding: array float JSON atau string base64 float32 little-endian. */
object EmbeddingVectors {

    fun decode(element: JsonElement): FloatArray = when (element) {
        is JsonArray -> FloatArray(element.size) { (element[it] as JsonPrimitive).float }
        is JsonPrimitive -> {
            val text = element.contentOrNull ?: error("embedding primitive bukan string")
            val bytes = Base64.getDecoder().decode(text)
            require(bytes.size % BYTES_PER_FLOAT == 0) { "ukuran base64 embedding bukan kelipatan 4" }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            FloatArray(buffer.remaining()).also { buffer.get(it) }
        }
        else -> error("bentuk embedding tidak dikenal")
    }

    private const val BYTES_PER_FLOAT = 4
}
