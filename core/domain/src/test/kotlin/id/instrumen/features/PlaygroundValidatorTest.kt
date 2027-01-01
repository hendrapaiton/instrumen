package id.instrumen.features

import id.instrumen.core.model.AppResult
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.CompletionParams
import id.instrumen.features.domain.SamplingParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaygroundValidatorTest {

    private fun paramOf(result: AppResult<Unit>): String? =
        (result as AppResult.Failure).error.param

    @Test
    fun echoRejectedLocally() {
        val result = ChatRequestValidator.validateCompletionParams(
            CompletionParams(
                promptLines = listOf("halo"),
                sampling = SamplingParams(),
                stream = false,
                saveHistory = false,
                echo = true
            )
        )
        assertEquals("echo", paramOf(result))
    }

    @Test
    fun blankPromptRejected() {
        val result = ChatRequestValidator.validateCompletionParams(
            CompletionParams(
                promptLines = listOf(" ", ""),
                sampling = SamplingParams(),
                stream = false,
                saveHistory = false
            )
        )
        assertEquals("prompt", paramOf(result))
    }

    @Test
    fun tooManyPromptLinesRejected() {
        val result = ChatRequestValidator.validateCompletionParams(
            CompletionParams(
                promptLines = List(257) { "baris $it" },
                sampling = SamplingParams(),
                stream = false,
                saveHistory = false
            )
        )
        assertEquals("prompt", paramOf(result))
    }

    @Test
    fun invalidSamplingRejected() {
        val result = ChatRequestValidator.validateCompletionParams(
            CompletionParams(
                promptLines = listOf("halo"),
                sampling = SamplingParams(temperature = -1f),
                stream = false,
                saveHistory = false
            )
        )
        assertEquals("temperature", paramOf(result))
    }

    @Test
    fun validParamsPass() {
        val result = ChatRequestValidator.validateCompletionParams(
            CompletionParams(
                promptLines = listOf("halo", "dunia"),
                sampling = SamplingParams(),
                stream = true,
                saveHistory = true
            )
        )
        assertTrue(result is AppResult.Success)
    }
}
