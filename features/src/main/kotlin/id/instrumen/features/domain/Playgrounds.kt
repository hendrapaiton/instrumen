package id.instrumen.features.domain

import id.instrumen.core.model.AppResult

/** Satu baris metrik Prometheus hasil parse (`01` §6.3). */
data class MetricLine(
    val name: String,
    val labels: String?,
    val value: Double
)

/**
 * Parser sederhana format eksposisi Prometheus teks: baris
 * `nama{labels} nilai`, komentar `#` dan baris kosong dilewati, baris
 * rusak dilewati per baris (diagnostik tidak boleh gagal total).
 */
object MetricParser {

    private const val MAX_LINES = 500

    fun parse(text: String): List<MetricLine> {
        val result = mutableListOf<MetricLine>()
        for (rawLine in text.lineSequence()) {
            if (result.size >= MAX_LINES) break
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            parseLine(line)?.let { result += it }
        }
        return result
    }

    private fun parseLine(line: String): MetricLine? {
        val nameEnd = line.indexOfFirst { it == '{' || it.isWhitespace() }
        if (nameEnd <= 0) return null
        val name = line.substring(0, nameEnd)
        var index = nameEnd
        var labels: String? = null
        if (index < line.length && line[index] == '{') {
            val labelsEnd = line.indexOf('}', index)
            if (labelsEnd < 0) return null
            labels = line.substring(index + 1, labelsEnd)
            index = labelsEnd + 1
        }
        val valueText = line.substring(index).trim()
        val value = valueText.toDoubleOrNull() ?: return null
        return MetricLine(name = name, labels = labels, value = value)
    }
}

/**
 * Repository playground P6 (implementasi di app/data): menyelesaikan profil
 * aktif + kredensial + client per panggilan, lalu menjalankan operasi
 * completions/responses/embeddings/diagnostics.
 */
interface PlaygroundRepository {

    /** Muat `/metrics` dari profil aktif dan parse seperlunya (hanya developer mode). */
    suspend fun fetchMetrics(): AppResult<List<MetricLine>>
}
