package id.instrumen.core.network

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Validator subset strict internal (`04` §5, `01` §6.5) untuk
 * `response_format.type = "json_schema"` dengan `strict = true`:
 * root tanpa `anyOf`/`oneOf`; setiap skema objek wajib
 * `additionalProperties: false` dan semua properti tercantum di
 * `required`; node/properti ≤ 5.000, kedalaman ≤ 10, `enum` ≤ 1.000.
 * Mengembalikan daftar pelanggaran (kosong = valid).
 */
object StrictJsonSchemaValidator {

    private const val MAX_NODES = 5000
    private const val MAX_PROPERTIES = 5000
    private const val MAX_DEPTH = 10
    private const val MAX_ENUM_VALUES = 1000

    fun validate(schema: JsonElement): List<String> {
        val violations = mutableListOf<String>()
        var nodes = 0
        var properties = 0

        fun walk(
            element: JsonElement,
            depth: Int,
            isRoot: Boolean
        ) {
            nodes++
            if (depth > MAX_DEPTH && violations.none { it.contains("depth", ignoreCase = true) }) {
                violations += "kedalaman (depth) skema melebihi $MAX_DEPTH"
            }
            if (element !is JsonObject) {
                when (element) {
                    is JsonArray -> element.forEach { walk(it, depth + 1, false) }
                    else -> Unit
                }
                return
            }

            if (isRoot && ("anyOf" in element || "oneOf" in element)) {
                violations += "root skema tidak boleh memakai anyOf/oneOf"
            }

            val propsElement = element["properties"] as? JsonObject
            val isObjectSchema = (element["type"] as? JsonPrimitive)?.contentOrNull == "object" ||
                propsElement != null
            if (isObjectSchema && propsElement != null) {
                properties += propsElement.size
                val additional = element["additionalProperties"] as? JsonPrimitive
                if (additional?.isString != false || additional.contentOrNull != "false") {
                    violations += "skema objek wajib additionalProperties:false"
                }
                val required = (element["required"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    ?.toSet()
                    .orEmpty()
                for (name in propsElement.keys) {
                    if (name !in required) {
                        violations += "properti '$name' wajib tercantum di required"
                    }
                }
            }

            val enumElement = element["enum"] as? JsonArray
            if (enumElement != null && enumElement.size > MAX_ENUM_VALUES) {
                violations += "enum melebihi $MAX_ENUM_VALUES nilai"
            }

            element.values.forEach { walk(it, depth + 1, false) }
        }

        walk(schema, depth = 1, isRoot = true)
        if (nodes > MAX_NODES) violations += "jumlah node skema melebihi $MAX_NODES"
        if (properties > MAX_PROPERTIES) violations += "jumlah properti skema melebihi $MAX_PROPERTIES"
        return violations
    }
}
