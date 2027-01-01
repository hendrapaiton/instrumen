package id.instrumen.features

import id.instrumen.core.model.AppResult
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.OutputMode
import id.instrumen.features.domain.SamplingParams
import id.instrumen.features.domain.ToolChoiceMode
import id.instrumen.features.domain.ToolDefinitionItem
import id.instrumen.features.domain.outputModeFromResponseFormatJson
import id.instrumen.features.domain.toResponseFormatJson
import id.instrumen.features.domain.toolChoiceFromColumn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatValidatorTest {

    @Test
    fun validSamplingPasses() {
        val result = ChatRequestValidator.validateSampling(
            SamplingParams(temperature = 0f, topP = 1f, topK = 1, maxTokens = 1, repetitionPenalty = 1.1f)
        )
        assertTrue(result is AppResult.Success)
    }

    private fun paramOf(result: AppResult<Unit>): String? =
        (result as AppResult.Failure).error.param

    @Test
    fun outOfRangeSamplingFailsWithParam() {
        assertEquals(
            "temperature",
            paramOf(ChatRequestValidator.validateSampling(SamplingParams(temperature = -0.1f)))
        )
        assertEquals(
            "top_p",
            paramOf(ChatRequestValidator.validateSampling(SamplingParams(topP = 0f)))
        )
        assertEquals(
            "top_k",
            paramOf(ChatRequestValidator.validateSampling(SamplingParams(topK = 0)))
        )
        assertEquals(
            "repetition_penalty",
            paramOf(ChatRequestValidator.validateSampling(SamplingParams(repetitionPenalty = Float.NaN)))
        )
    }

    @Test
    fun stopLimitsCountEmptyAndMultibyteBytes() {
        val tooMany = ChatRequestValidator.validateSampling(
            SamplingParams(stop = List(17) { "s$it" })
        )
        assertEquals("stop", (tooMany as AppResult.Failure).error.param)

        val empty = ChatRequestValidator.validateSampling(SamplingParams(stop = listOf("")))
        assertEquals("stop", (empty as AppResult.Failure).error.param)

        // 100 emoji = 400 byte UTF-8 (> 256) meski hanya 100 karakter.
        val multibyte = ChatRequestValidator.validateSampling(
            SamplingParams(stop = listOf("😀".repeat(100)))
        )
        assertEquals("stop", (multibyte as AppResult.Failure).error.param)
    }

    @Test
    fun bodySizeLimit() {
        assertTrue(ChatRequestValidator.validateBodySize(ChatRequestValidator.MAX_BODY_BYTES) is AppResult.Success)
        val tooBig = ChatRequestValidator.validateBodySize(ChatRequestValidator.MAX_BODY_BYTES + 1)
        assertEquals("body", (tooBig as AppResult.Failure).error.param)
    }

    @Test
    fun promptEstimateAgainstContextHint() {
        val longText = "a".repeat(4000)
        assertEquals(1004, ChatRequestValidator.estimatePromptTokens(listOf(longText)))
        val result = ChatRequestValidator.validatePromptLength(listOf(longText), contextWindowHint = 1024)
        assertTrue(result is AppResult.Success)
        val over = ChatRequestValidator.validatePromptLength(listOf(longText), contextWindowHint = 512)
        assertEquals("prompt", (over as AppResult.Failure).error.param)
    }

    private fun tool(name: String): ToolDefinitionItem =
        ToolDefinitionItem(id = name, name = name, parametersJson = "{}", enabled = true)

    @Test
    fun outputConfigRejectsBlankSchemaNameAndOversizeSchema() {
        val blankName = ChatRequestValidator.validateOutputConfig(
            OutputMode.JsonSchema(name = " ", schemaJson = "{}"),
            toolChoice = null,
            enabledTools = emptyList()
        )
        assertEquals("response_format", paramOf(blankName))

        val oversize = ChatRequestValidator.validateOutputConfig(
            OutputMode.JsonSchema(name = "s", schemaJson = " ".repeat(65_537)),
            toolChoice = null,
            enabledTools = emptyList()
        )
        assertEquals("response_format", paramOf(oversize))
    }

    @Test
    fun outputConfigRejectsTooManyToolsUnknownFunctionAndToolModeWithoutTools() {
        val tooMany = ChatRequestValidator.validateOutputConfig(
            OutputMode.Text,
            toolChoice = null,
            enabledTools = List(17) { tool("t$it") }
        )
        assertEquals("tools", paramOf(tooMany))

        val unknownFn = ChatRequestValidator.validateOutputConfig(
            OutputMode.Text,
            toolChoice = ToolChoiceMode.Function("get_weather"),
            enabledTools = listOf(tool("other"))
        )
        assertEquals("tool_choice", paramOf(unknownFn))

        val requiredNoTools = ChatRequestValidator.validateOutputConfig(
            OutputMode.Text,
            toolChoice = ToolChoiceMode.Required,
            enabledTools = emptyList()
        )
        assertEquals("tool_choice", paramOf(requiredNoTools))
    }

    @Test
    fun outputConfigAcceptsValidCombinations() {
        val result = ChatRequestValidator.validateOutputConfig(
            OutputMode.JsonSchema(
                name = "jawaban",
                schemaJson = """{"type":"object","properties":{"x":{"type":"string"}},""" +
                    """"required":["x"],"additionalProperties":false}"""
            ),
            toolChoice = ToolChoiceMode.Function("get_weather"),
            enabledTools = listOf(tool("get_weather"))
        )
        assertTrue(result is AppResult.Success)
        assertTrue(
            ChatRequestValidator.validateOutputConfig(
                OutputMode.Text,
                toolChoice = ToolChoiceMode.Auto,
                enabledTools = emptyList()
            ) is AppResult.Success
        )
    }

    @Test
    fun responseFormatJsonRoundTripAndToolChoiceColumnRoundTrip() {
        assertEquals(null, OutputMode.Text.toResponseFormatJson())
        assertEquals("""{"type":"json_object"}""", OutputMode.JsonObject.toResponseFormatJson())
        val schemaJson = """{"type":"object"}"""
        val wire = OutputMode.JsonSchema(name = "a\"b", schemaJson = schemaJson).toResponseFormatJson()
        assertTrue(wire.toString(), wire!!.contains("\"strict\":true") && wire.contains(schemaJson))
        assertTrue(wire.contains("a\\\"b"))

        assertEquals(OutputMode.Text, outputModeFromResponseFormatJson(null))
        assertEquals(OutputMode.Text, outputModeFromResponseFormatJson("bukan json"))
        assertEquals(
            OutputMode.JsonObject,
            outputModeFromResponseFormatJson("""{"type":"json_object"}""")
        )

        assertEquals("auto", ToolChoiceMode.Auto.toColumn())
        assertEquals("none", ToolChoiceMode.None.toColumn())
        assertEquals("required", ToolChoiceMode.Required.toColumn())
        assertEquals("function:get_weather", ToolChoiceMode.Function("get_weather").toColumn())
        assertEquals(ToolChoiceMode.Auto, toolChoiceFromColumn("auto"))
        assertEquals(ToolChoiceMode.None, toolChoiceFromColumn("none"))
        assertEquals(ToolChoiceMode.Required, toolChoiceFromColumn("required"))
        assertEquals(ToolChoiceMode.Function("get_weather"), toolChoiceFromColumn("function:get_weather"))
        assertEquals(null, toolChoiceFromColumn("acak"))
        assertEquals(null, toolChoiceFromColumn(null))
        assertTrue(ToolChoiceMode.Required.isToolMode)
        assertTrue(ToolChoiceMode.Function("x").isToolMode)
        assertTrue(!ToolChoiceMode.Auto.isToolMode)
    }
}
