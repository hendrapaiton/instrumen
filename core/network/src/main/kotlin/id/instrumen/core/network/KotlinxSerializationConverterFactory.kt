package id.instrumen.core.network

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Converter
import retrofit2.Retrofit
import java.lang.reflect.Type

/**
 * Converter Retrofit ↔ kotlinx.serialization internal.
 *
 * Artifact resmi `converter-kotlinx-serialization` belum ada untuk
 * Retrofit 2.9.0 (matriks terkunci D2), jadi factory ini dibuat sendiri:
 * request diserialisasi dengan [json], respons JSON didecode dengannya,
 * [String] dibaca sebagai teks polos (`/healthz`, `/metrics`), dan
 * [ResponseBody] diteruskan mentah (jalur streaming tidak lewat Retrofit).
 */
class KotlinxSerializationConverterFactory(
    private val json: Json = OrkestraJson
) : Converter.Factory() {

    override fun responseBodyConverter(
        type: Type,
        annotations: Array<out Annotation>,
        retrofit: Retrofit
    ): Converter<ResponseBody, *>? = when (type) {
        String::class.java -> Converter<ResponseBody, String> { it.string() }
        ResponseBody::class.java -> Converter<ResponseBody, ResponseBody> { it }
        else -> Converter<ResponseBody, Any> { body ->
            val serializer = serializerFor(type)
            json.decodeFromString(serializer, body.string())
        }
    }

    override fun requestBodyConverter(
        type: Type,
        parameterAnnotations: Array<out Annotation>,
        methodAnnotations: Array<out Annotation>,
        retrofit: Retrofit
    ): Converter<*, RequestBody> = Converter<Any, RequestBody> { value ->
        val serializer = serializerFor(type)
        json.encodeToString<Any>(serializer, value as Any).toRequestBody(JSON_MEDIA_TYPE)
    }

    /**
     * Serializer untuk DTO `@Serializable` konkret via companion
     * `serializer()` hasil generate plugin — jalur refleksi yang sama
     * dengan `serializer<T>()` runtime kotlinx. Tipe generik/`List`
     * di level atas tidak dipakai API kontrak ini (semua dibungkus DTO).
     */
    @Suppress("UNCHECKED_CAST")
    private fun serializerFor(type: Type): KSerializer<Any> {
        val clazz = type as? Class<*>
            ?: throw IllegalArgumentException("tipe tidak didukung converter: $type")
        val companionField = clazz.getDeclaredField("Companion")
        val companion = companionField.get(null)
        val serializerMethod = companion.javaClass.getMethod("serializer")
        return serializerMethod.invoke(companion) as KSerializer<Any>
    }

    private companion object {
        val JSON_MEDIA_TYPE: MediaType = "application/json; charset=utf-8".toMediaType()
    }
}
