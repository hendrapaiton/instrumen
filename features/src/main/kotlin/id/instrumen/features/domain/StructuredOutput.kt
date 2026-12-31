package id.instrumen.features.domain

/**
 * Mode output percakapan (`02` §3.4, `01` §6.5): teks biasa, JSON object longgar,
 * atau JSON Schema strict. Disimpan sebagai teks JSON `response_format` utuh di
 * `conversations.response_format_json` (keputusan desain D-P5-4 Fase 6).
 */
sealed interface OutputMode {

    data object Text : OutputMode

    data object JsonObject : OutputMode

    data class JsonSchema(
        val name: String,
        val schemaJson: String
    ) : OutputMode
}

/** JSON `response_format` pada wire, atau null untuk mode Text. */
fun OutputMode.toResponseFormatJson(): String? = when (this) {
    OutputMode.Text -> null
    OutputMode.JsonObject -> """{"type":"json_object"}"""
    is OutputMode.JsonSchema -> """{"type":"json_schema","json_schema":{"name":"${escapeJsonString(name)}",""" +
        """"strict":true,"schema":$schemaJson}}"""
}

/**
 * Baca balik mode dari `response_format_json`. Best-effort tanpa serializer:
 * nilai yang tidak dikenali/rusak diperlakukan sebagai Text; coordinator
 * memvalidasi ulang isi skema sebelum request (defense in depth).
 */
fun outputModeFromResponseFormatJson(json: String?): OutputMode = when {
    json.isNullOrBlank() -> OutputMode.Text
    json.contains("\"json_object\"") -> OutputMode.JsonObject
    json.contains("\"json_schema\"") -> OutputMode.Text
    else -> OutputMode.Text
}

private fun escapeJsonString(value: String): String = buildString {
    value.forEach { char ->
        when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char.code < 0x20) append("\\u%04x".format(char.code)) else append(char)
        }
    }
}

/** Pilihan tool calling per percakapan (`01` §6.5); kolom: `auto`/`none`/`required`/`function:<name>`. */
sealed interface ToolChoiceMode {

    data object Auto : ToolChoiceMode

    data object None : ToolChoiceMode

    data object Required : ToolChoiceMode

    data class Function(val name: String) : ToolChoiceMode

    /** Mode tool: server hanya memancarkan `tool_calls` pada streaming (D-P5-1). */
    val isToolMode: Boolean
        get() = this is Required || this is Function

    fun toColumn(): String = when (this) {
        Auto -> "auto"
        None -> "none"
        Required -> "required"
        is Function -> "function:$name"
    }
}

fun toolChoiceFromColumn(column: String?): ToolChoiceMode? = when {
    column == null -> null
    column == "auto" -> ToolChoiceMode.Auto
    column == "none" -> ToolChoiceMode.None
    column == "required" -> ToolChoiceMode.Required
    column.startsWith("function:") && column.length > "function:".length ->
        ToolChoiceMode.Function(column.removePrefix("function:"))
    else -> null
}

/** Definisi tool global untuk UI (`02` §3.6). */
data class ToolDefinitionItem(
    val id: String,
    val name: String,
    val description: String = "",
    val parametersJson: String,
    val strict: Boolean? = null,
    val enabled: Boolean = false
)
