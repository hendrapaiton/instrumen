package id.instrumen.core.network

import id.instrumen.core.model.AppError
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayOutputStream

/** Satu event SSE hasil parsing: nama event (default `"message"`) + data tergabung. */
data class SseEvent(
    val event: String,
    val data: String
)

/**
 * Parser SSE incremental berbasis buffer byte mentah (`01` §7 poin 1–3).
 *
 * Byte hanya didecode UTF-8 setelah baris lengkap (dibatasi `\n`), sehingga
 * karakter multi-byte yang terpecah antar-chunk jaringan tidak pernah
 * menghasilkan `U+FFFD`. CRLF dinormalkan, baris komentar keep-alive
 * diawali `:` diabaikan, field `id:`/`retry:` diabaikan, beberapa baris
 * `data:` digabung dengan `\n`, dan event dikirim pada baris kosong.
 * [finish] me-flush event yang menggantung saat EOF tanpa baris kosong.
 */
class SseParser {

    private val lineBuffer = ByteArrayOutputStream()
    private val dataLines = mutableListOf<String>()
    private var eventName: String? = null

    fun feed(
        bytes: ByteArray,
        offset: Int,
        length: Int
    ): List<SseEvent> {
        val events = mutableListOf<SseEvent>()
        for (i in offset until offset + length) {
            val byte = bytes[i]
            if (byte == LF) {
                processLine(decodeLine())?.let(events::add)
            } else {
                lineBuffer.write(byte.toInt())
            }
        }
        return events
    }

    fun finish(): List<SseEvent> {
        if (lineBuffer.size() > 0) {
            processLine(decodeLine())?.let { return listOf(it) }
        }
        return dispatch()?.let { listOf(it) } ?: emptyList()
    }

    private fun decodeLine(): String {
        val raw = lineBuffer.toByteArray()
        lineBuffer.reset()
        val withoutCr = if (raw.isNotEmpty() && raw.last() == CR) raw.copyOf(raw.size - 1) else raw
        return String(withoutCr, Charsets.UTF_8)
    }

    private fun processLine(line: String): SseEvent? = when {
        line.isEmpty() -> dispatch()
        line.startsWith(":") -> null
        else -> {
            collectField(line)
            null
        }
    }

    private fun collectField(line: String) {
        val colon = line.indexOf(':')
        val field = if (colon >= 0) line.substring(0, colon) else line
        var value = if (colon >= 0) line.substring(colon + 1) else ""
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "data" -> dataLines.add(value)
            "event" -> eventName = value
            else -> Unit
        }
    }

    private fun dispatch(): SseEvent? {
        if (dataLines.isEmpty() && eventName == null) return null
        val event = SseEvent(eventName ?: "message", dataLines.joinToString("\n"))
        dataLines.clear()
        eventName = null
        return event
    }

    private companion object {
        const val LF: Byte = 10
        const val CR: Byte = 13
    }
}

/** Klasifikasi frame `event: error` menjadi [AppError] stream (`01` §7 poin 4). */
object SseError {

    fun classify(data: String): AppError {
        val root = runCatching { OrkestraJson.parseToJsonElement(data) }.getOrNull() as? JsonObject
        val error = root?.get("error") as? JsonObject
        val message = (error?.get("message") as? JsonPrimitive)?.contentOrNull
        val code = (error?.get("code") as? JsonPrimitive)?.contentOrNull
        return AppError(
            kind = AppError.Kind.STREAM,
            message = message ?: "stream error",
            errorCode = code ?: "stream_error"
        )
    }
}
