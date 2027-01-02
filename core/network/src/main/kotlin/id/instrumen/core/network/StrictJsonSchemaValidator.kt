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
        val walker = Walker()
        walker.walk(schema, depth = 1, isRoot = true)
        walker.finish()
        return walker.violations
    }

    private class Walker {
        val violations: MutableList<String> = mutableListOf()
        private var nodes: Int = 0
        private var properties: Int = 0
        private var depthViolationReported: Boolean = false

        fun finish() {
            if (nodes > MAX_NODES) violations += "jumlah node skema melebihi $MAX_NODES"
            if (properties > MAX_PROPERTIES) violations += "jumlah properti skema melebihi $MAX_PROPERTIES"
        }

        fun walk(
            element: JsonElement,
            depth: Int,
            isRoot: Boolean
        ) {
            nodes++
            reportDepth(depth)
            if (element !is JsonObject) {
                if (element is JsonArray) element.forEach { walk(it, depth + 1, isRoot = false) }
                return
            }
            if (isRoot) checkRoot(element)
            checkObjectSchema(element)
            checkEnum(element)
            element.values.forEach { walk(it, depth + 1, isRoot = false) }
        }

        private fun reportDepth(depth: Int) {
            if (depth > MAX_DEPTH && !depthViolationReported) {
                depthViolationReported = true
                violations += "kedalaman (depth) skema melebihi $MAX_DEPTH"
            }
        }

        private fun checkRoot(element: JsonObject) {
            if ("anyOf" in element || "oneOf" in element) {
                violations += "root skema tidak boleh memakai anyOf/oneOf"
            }
        }

        private fun checkObjectSchema(element: JsonObject) {
            val props = element["properties"] as? JsonObject
            val isObjectSchema = (element["type"] as? JsonPrimitive)?.contentOrNull == "object" || props != null
            if (!isObjectSchema) return
            properties += props?.size ?: 0
            checkAdditionalProperties(element)
            if (props != null) checkRequired(props, element)
        }

        private fun checkAdditionalProperties(element: JsonObject) {
            val additional = element["additionalProperties"] as? JsonPrimitive
            val isFalseLiteral = additional != null && !additional.isString && additional.contentOrNull == "false"
            if (!isFalseLiteral) violations += "skema objek wajib additionalProperties:false"
        }

        private fun checkRequired(
            props: JsonObject,
            element: JsonObject
        ) {
            val required = (element["required"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.toSet()
                .orEmpty()
            for (name in props.keys) {
                if (name !in required) violations += "properti '$name' wajib tercantum di required"
            }
        }

        private fun checkEnum(element: JsonObject) {
            val enumElement = element["enum"] as? JsonArray
            if (enumElement != null && enumElement.size > MAX_ENUM_VALUES) {
                violations += "enum melebihi $MAX_ENUM_VALUES nilai"
            }
        }
    }
}
