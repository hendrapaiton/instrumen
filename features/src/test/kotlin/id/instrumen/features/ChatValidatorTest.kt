package id.instrumen.features

import id.instrumen.core.model.AppResult
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.SamplingParams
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

    @Test
    fun outOfRangeSamplingFailsWithParam() {
        assertEquals(
            "temperature",
            (ChatRequestValidator.validateSampling(SamplingParams(temperature = -0.1f)) as AppResult.Failure).error.param
        )
        assertEquals(
            "top_p",
            (ChatRequestValidator.validateSampling(SamplingParams(topP = 0f)) as AppResult.Failure).error.param
        )
        assertEquals(
            "top_k",
            (ChatRequestValidator.validateSampling(SamplingParams(topK = 0)) as AppResult.Failure).error.param
        )
        assertEquals(
            "repetition_penalty",
            (ChatRequestValidator.validateSampling(
                SamplingParams(repetitionPenalty = Float.NaN)
            ) as AppResult.Failure).error.param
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
}
