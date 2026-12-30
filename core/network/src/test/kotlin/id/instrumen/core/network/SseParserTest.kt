package id.instrumen.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SseParserTest {

    private fun parseWhole(text: String): List<SseEvent> {
        val parser = SseParser()
        val bytes = text.toByteArray(Charsets.UTF_8)
        return parser.feed(bytes, 0, bytes.size) + parser.finish()
    }

    @Test
    fun parsesLfEventsIncludingDone() {
        val events = parseWhole("data: {\"a\":1}\n\ndata: [DONE]\n\n")
        assertEquals(
            listOf(SseEvent("message", "{\"a\":1}"), SseEvent("message", "[DONE]")),
            events
        )
    }

    @Test
    fun parsesCrlfAndIgnoresKeepAliveCommentsAndMetaFields() {
        val events = parseWhole(
            ": keep-alive\r\nid: 42\r\nretry: 1000\r\ndata: {\"x\":2}\r\n\r\n"
        )
        assertEquals(listOf(SseEvent("message", "{\"x\":2}")), events)
    }

    @Test
    fun joinsMultipleDataLinesWithNewline() {
        val events = parseWhole("data: line1\ndata:line2\ndata:  spaced\n\n")
        assertEquals(listOf(SseEvent("message", "line1\nline2\n spaced")), events)
    }

    @Test
    fun preservesNamedErrorEvent() {
        val events = parseWhole("event: error\ndata: {\"error\":{\"message\":\"boom\"}}\n\n")
        assertEquals(1, events.size)
        assertEquals("error", events[0].event)
        assertEquals("{\"error\":{\"message\":\"boom\"}}", events[0].data)
    }

    @Test
    fun byteByByteFeedEqualsWholeFeedForMultibyteContent() {
        val text = "data: {\"content\":\"héllo 😀 日本語\"}\n\ndata: [DONE]\n\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val parser = SseParser()
        val events = mutableListOf<SseEvent>()
        for (b in bytes) {
            events += parser.feed(byteArrayOf(b), 0, 1)
        }
        events += parser.finish()
        assertEquals(parseWhole(text), events)
        assertFalse(events.any { it.data.contains('\uFFFD') })
    }

    @Test
    fun splitAtEveryByteBoundaryDecodesCleanly() {
        val text = "data: {\"content\":\"a😀b\"}\r\n\r\ndata: [DONE]\r\n\r\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val expected = parseWhole(text)
        for (split in 0..bytes.size) {
            val parser = SseParser()
            val events = parser.feed(bytes, 0, split) + parser.feed(bytes, split, bytes.size - split) + parser.finish()
            assertEquals("split=$split", expected, events)
            assertFalse("split=$split", events.any { it.data.contains('\uFFFD') })
        }
    }

    @Test
    fun flushesPendingEventAtEofWithoutTrailingBlankLine() {
        val events = parseWhole("data: {\"partial\":true}")
        assertEquals(listOf(SseEvent("message", "{\"partial\":true}")), events)
    }

    @Test
    fun flushesPendingLineAndEventAtEof() {
        assertEquals(
            listOf(SseEvent("message", "{\"partial\":true}")),
            parseWhole("data: {\"partial\":true}\n")
        )
    }

    @Test
    fun commentOnlyStreamProducesNoEvents() {
        assertEquals(emptyList<SseEvent>(), parseWhole(": _\n: _\n\n"))
    }

    @Test
    fun streamErrorClassifierExtractsMessage() {
        val error = SseError.classify("{\"error\":{\"message\":\"generation failed\",\"code\":\"stream_error\"}}")
        assertEquals("generation failed", error.message)
        assertEquals("stream_error", error.errorCode)
    }
}
