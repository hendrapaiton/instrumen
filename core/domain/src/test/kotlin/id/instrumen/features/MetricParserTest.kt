package id.instrumen.features

import id.instrumen.features.domain.MetricLine
import id.instrumen.features.domain.MetricParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetricParserTest {

    @Test
    fun parsesLabeledLine() {
        val lines = MetricParser.parse("""orkestra_requests_total{outcome="ok"} 42""")
        assertEquals(listOf(MetricLine("orkestra_requests_total", "outcome=\"ok\"", 42.0)), lines)
    }

    @Test
    fun parsesUnlabeledLine() {
        val lines = MetricParser.parse("go_goroutines 17")
        assertEquals(1, lines.size)
        assertEquals("go_goroutines", lines[0].name)
        assertNull(lines[0].labels)
        assertEquals(17.0, lines[0].value, 0.0)
    }

    @Test
    fun skipsCommentsBlanksAndMalformedLines() {
        val text = """
            # HELP orkestra_requests_total Total requests
            # TYPE orkestra_requests_total counter

            bukan metrik sama sekali
            orkestra_requests_total{outcome="ok"} 42
            baris_rusak{tanpa_nilai}
            sisa_sampah 12x
        """.trimIndent()
        val lines = MetricParser.parse(text)
        assertEquals(listOf("orkestra_requests_total"), lines.map { it.name })
    }

    @Test
    fun parsesScientificNotationValue() {
        val lines = MetricParser.parse("queue_depth 1.5e3")
        assertEquals(1500.0, lines.single().value, 0.0)
    }

    @Test
    fun capsAt500Lines() {
        val text = (1..600).joinToString("\n") { "metric_$it 1" }
        assertEquals(500, MetricParser.parse(text).size)
        assertTrue(MetricParser.parse(text).first().name == "metric_1")
    }
}
