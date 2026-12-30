package id.instrumen.core.network

import id.instrumen.core.network.dto.ChatCompletionChunk
import id.instrumen.core.network.dto.ChatCompletionRequest
import id.instrumen.core.network.dto.ChatMessageDto
import id.instrumen.core.network.dto.CompletionRequest
import id.instrumen.core.network.dto.CreateResponseRequest
import id.instrumen.core.network.dto.EmbeddingVectors
import id.instrumen.core.network.dto.EmbeddingsRequest
import id.instrumen.core.network.dto.FinishReason
import id.instrumen.core.network.dto.FunctionToolDto
import id.instrumen.core.network.dto.ResponseFormatDto
import id.instrumen.core.network.dto.StreamOptionsDto
import id.instrumen.core.network.dto.StringOrArray
import id.instrumen.core.network.dto.ToolChoiceDto
import id.instrumen.core.network.dto.ToolDto
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DtoSerializationTest {

    @Test
    fun minimalChatRequestOmitsDefaultsAndNulls() {
        val request = ChatCompletionRequest(
            model = "pinned",
            messages = listOf(ChatMessageDto(role = "user", content = "hi"))
        )
        val json = OrkestraJson.encodeToString(request)
        assertEquals(
            """{"model":"pinned","messages":[{"role":"user","content":"hi"}]}""",
            json
        )
    }

    @Test
    fun chatRequestMessageNeverSerializesToolCallsField() {
        val request = ChatCompletionRequest(
            model = "pinned",
            messages = listOf(
                ChatMessageDto(role = "assistant", content = "ok"),
                ChatMessageDto(role = "tool", content = "sunny", toolCallId = "call_1")
            )
        )
        val json = OrkestraJson.encodeToString(request)
        assertFalse(json, json.contains("\"tool_calls\""))
        assertTrue(json.contains("\"tool_call_id\":\"call_1\""))
        assertFalse(json, json.contains("logprobs"))
        assertFalse(json, json.contains("\"n\":"))
    }

    @Test
    fun fullChatRequestSerializesToolsResponseFormatAndStopArray() {
        val request = ChatCompletionRequest(
            model = "pinned",
            messages = listOf(ChatMessageDto(role = "user", content = "weather?")),
            maxTokens = 64,
            stop = listOf("END"),
            stream = true,
            streamOptions = StreamOptionsDto(includeUsage = true),
            responseFormat = ResponseFormatDto.JsonSchema(
                name = "weather",
                schemaJson = """{"type":"object","properties":{"city":{"type":"string"}},""" +
                    """"required":["city"],"additionalProperties":false}"""
            ),
            tools = listOf(
                ToolDto(
                    function = FunctionToolDto(
                        name = "get_weather",
                        parametersJson = """{"type":"object"}"""
                    )
                )
            ),
            toolChoice = ToolChoiceDto.Function("get_weather")
        )
        val json = OrkestraJson.encodeToString(request)
        assertTrue(json.contains("\"stop\":[\"END\"]"))
        assertTrue(json.contains("\"stream\":true"))
        assertTrue(json.contains("\"include_usage\":true"))
        assertTrue(json.contains("\"type\":\"json_schema\""))
        assertTrue(json.contains("\"type\":\"function\",\"function\":{\"name\":\"get_weather\"}"))
        assertTrue(json.contains("\"tool_choice\":{\"type\":\"function\",\"function\":{\"name\":\"get_weather\"}}"))
    }

    @Test
    fun toolChoiceRequiredSerializesAsBareString() {
        val json = OrkestraJson.encodeToString<ToolChoiceDto>(ToolChoiceDto.Keyword("required"))
        assertEquals("\"required\"", json)
    }

    @Test
    fun decodesChatCompletionWithUsageAndFinishReason() {
        val json = """
            {"id":"chatcmpl-1","object":"chat.completion","created":1790000000,"model":"pinned",
             "choices":[{"index":0,"message":{"role":"assistant","content":"Halo!"},
             "finish_reason":"stop"}],
             "usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}
        """.trimIndent()
        val response = OrkestraJson.decodeFromString<id.instrumen.core.network.dto.ChatCompletionResponse>(json)
        assertEquals("Halo!", response.choices.single().message.content)
        assertEquals(FinishReason.STOP, response.choices.single().finishReason)
        assertEquals(10, response.usage?.totalTokens)
    }

    @Test
    fun decodesChatChunkToolCallDeltaAndUsageChunk() {
        val chunkJson = """
            {"id":"chatcmpl-1","object":"chat.completion.chunk","created":1790000000,"model":"pinned",
             "choices":[{"index":0,"delta":{"role":"assistant","tool_calls":[
             {"index":0,"id":"call_1","type":"function","function":{"name":"get_weather","arguments":""}}]},
             "finish_reason":null}]}
        """.trimIndent()
        val chunk = OrkestraJson.decodeFromString<ChatCompletionChunk>(chunkJson)
        val delta = chunk.choices.single().delta
        assertEquals("call_1", delta.toolCalls.single().id)
        assertEquals("get_weather", delta.toolCalls.single().function?.name)

        val usageJson = """
            {"id":"chatcmpl-1","object":"chat.completion.chunk","created":1790000000,"model":"pinned",
             "choices":[],"usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}
        """.trimIndent()
        val usageChunk = OrkestraJson.decodeFromString<ChatCompletionChunk>(usageJson)
        assertTrue(usageChunk.choices.isEmpty())
        assertEquals(10, usageChunk.usage?.totalTokens)
    }

    @Test
    fun unknownFinishReasonFallsBackToUnknown() {
        assertEquals(FinishReason.UNKNOWN, OrkestraJson.decodeFromString<FinishReason>("\"content_filter\""))
    }

    @Test
    fun completionsPromptStringVersusArray() {
        val single = CompletionRequest(model = "pinned", prompt = StringOrArray.Single("hello"))
        assertTrue(OrkestraJson.encodeToString(single).contains("\"prompt\":\"hello\""))
        val multiple = CompletionRequest(model = "pinned", prompt = StringOrArray.Multiple(listOf("a", "b")))
        assertTrue(OrkestraJson.encodeToString(multiple).contains("\"prompt\":[\"a\",\"b\"]"))
    }

    @Test
    fun embeddingsInputSingleSerializesAsString() {
        val request = EmbeddingsRequest(model = "pinned-embed", input = StringOrArray.Single("hello"))
        assertTrue(OrkestraJson.encodeToString(request).contains("\"input\":\"hello\""))
    }

    @Test
    fun embeddingFloatAndBase64DecodeToSameVector() {
        val floatJson = """{"object":"list","data":[{"object":"embedding","index":0,""" +
            """"embedding":[0.5,-0.25,1.0,0.0]}],"model":"pinned-embed",""" +
            """"usage":{"prompt_tokens":4,"completion_tokens":0,"total_tokens":4}}"""
        val base64Json = """{"object":"list","data":[{"object":"embedding","index":0,""" +
            """"embedding":"AAAAPwAAgL4AAIA/AAAAAA=="}],"model":"pinned-embed",""" +
            """"usage":{"prompt_tokens":4,"completion_tokens":0,"total_tokens":4}}"""
        val fromFloat = OrkestraJson.decodeFromString<id.instrumen.core.network.dto.EmbeddingsResponse>(floatJson)
        val fromBase64 = OrkestraJson.decodeFromString<id.instrumen.core.network.dto.EmbeddingsResponse>(base64Json)
        val floatVec = EmbeddingVectors.decode(fromFloat.data.single().embedding)
        val base64Vec = EmbeddingVectors.decode(fromBase64.data.single().embedding)
        assertArrayEquals(floatArrayOf(0.5f, -0.25f, 1.0f, 0.0f), floatVec, 0.0f)
        assertArrayEquals(floatVec, base64Vec, 0.0f)
    }

    @Test
    fun responsesRequestStringInputOmitsUnsupportedFields() {
        val request = CreateResponseRequest(input = "hello", maxOutputTokens = 16)
        val json = OrkestraJson.encodeToString(request)
        assertEquals("""{"input":"hello","max_output_tokens":16}""", json)
    }

    @Test
    fun decodesResponsesStreamEventDelta() {
        val json = """{"type":"response.output_text.delta","id":"resp_1","delta":"Ha",""" +
            """"created_at":1790000000,"model":"pinned"}"""
        val event = OrkestraJson.decodeFromString<id.instrumen.core.network.dto.ResponseStreamEvent>(json)
        assertEquals("resp_1", event.id)
        assertEquals("Ha", event.delta)
    }
}
