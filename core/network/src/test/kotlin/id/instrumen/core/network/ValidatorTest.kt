package id.instrumen.core.network

import id.instrumen.core.model.AppResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidatorTest {

    // --- BaseUrlValidator ---

    @Test
    fun normalizesTrailingSlash() {
        val result = BaseUrlValidator.validate("http://10.0.2.2:3000")
        assertEquals(AppResult.Success("http://10.0.2.2:3000/"), result)
    }

    @Test
    fun keepsExistingTrailingSlashAndPath() {
        val result = BaseUrlValidator.validate("https://example.com/api/")
        assertEquals(AppResult.Success("https://example.com/api/"), result)
    }

    @Test
    fun rejectsNonHttpScheme() {
        assertTrue(BaseUrlValidator.validate("ftp://example.com") is AppResult.Failure)
        assertTrue(BaseUrlValidator.validate("example.com:3000") is AppResult.Failure)
    }

    @Test
    fun rejectsUserInfoFragmentAndQuery() {
        assertTrue(BaseUrlValidator.validate("http://user:pass@example.com") is AppResult.Failure)
        assertTrue(BaseUrlValidator.validate("http://example.com/#frag") is AppResult.Failure)
        assertTrue(BaseUrlValidator.validate("http://example.com/?key=x") is AppResult.Failure)
    }

    @Test
    fun requireHttpsRejectsPlainHttp() {
        assertTrue(BaseUrlValidator.validate("http://127.0.0.1:3000", requireHttps = true) is AppResult.Failure)
        assertTrue(BaseUrlValidator.validate("https://127.0.0.1:3000", requireHttps = true) is AppResult.Success)
    }

    @Test
    fun rejectsBlankAndGarbage() {
        assertTrue(BaseUrlValidator.validate("") is AppResult.Failure)
        assertTrue(BaseUrlValidator.validate("   ") is AppResult.Failure)
        assertTrue(BaseUrlValidator.validate("http://") is AppResult.Failure)
    }

    // --- StrictJsonSchemaValidator ---

    private fun violations(schemaJson: String): List<String> =
        StrictJsonSchemaValidator.validate(OrkestraJson.parseToJsonElement(schemaJson))

    @Test
    fun acceptsValidStrictSchema() {
        val violations = violations(
            """{"type":"object","properties":{"city":{"type":"string"},""" +
                """"temp":{"type":"number"}},"required":["city","temp"],"additionalProperties":false}"""
        )
        assertTrue(violations.toString(), violations.isEmpty())
    }

    @Test
    fun rejectsRootAnyOfAndOneOf() {
        assertTrue(violations("""{"anyOf":[{"type":"string"}]}""").isNotEmpty())
        assertTrue(violations("""{"oneOf":[{"type":"string"}]}""").isNotEmpty())
    }

    @Test
    fun rejectsObjectWithoutAdditionalPropertiesFalse() {
        val missing = """{"type":"object","properties":{"a":{"type":"string"}},"required":["a"]}"""
        assertTrue(violations(missing).isNotEmpty())
        val explicitTrue = """{"type":"object","properties":{"a":{"type":"string"}},""" +
            """"required":["a"],"additionalProperties":true}"""
        assertTrue(violations(explicitTrue).isNotEmpty())
    }

    @Test
    fun rejectsPropertyMissingFromRequired() {
        val violations = violations(
            """{"type":"object","properties":{"a":{"type":"string"},"b":{"type":"string"}},""" +
                """"required":["a"],"additionalProperties":false}"""
        )
        assertTrue(violations.any { it.contains("b") })
    }

    @Test
    fun rejectsNestedObjectViolations() {
        val violations = violations(
            """{"type":"object","properties":{"inner":{"type":"object","properties":{"x":{"type":"string"}},""" +
                """"required":["x"]}},"required":["inner"],"additionalProperties":false}"""
        )
        assertTrue(violations.isNotEmpty())
    }

    @Test
    fun rejectsEnumOver1000AndExcessiveDepth() {
        val bigEnum = (0..1000).joinToString(",") { it.toString() }
        assertTrue(violations("""{"type":"integer","enum":[$bigEnum]}""").any { it.contains("enum") })

        var deep = """{"type":"string"}"""
        repeat(11) {
            deep = """{"type":"object","properties":{"n":$deep},"required":["n"],"additionalProperties":false}"""
        }
        assertTrue(violations(deep).any { it.contains("depth", ignoreCase = true) })
    }

    @Test
    fun rejectsObjectTypeWithoutPropertiesOrAdditionalProperties() {
        val violations = violations("""{"type":"object","additionalProperties":true}""")
        assertTrue(violations.toString(), violations.any { it.contains("additionalProperties") })
        val withoutAdditional = violations("""{"type":"object"}""")
        assertTrue(withoutAdditional.toString(), withoutAdditional.any { it.contains("additionalProperties") })
    }

    @Test
    fun acceptsNonObjectRootScalarSchema() {
        assertTrue(violations("""{"type":"string","enum":["a","b"]}""").isEmpty())
        assertEquals(emptyList<String>(), violations("""{"type":"boolean"}"""))
    }
}
