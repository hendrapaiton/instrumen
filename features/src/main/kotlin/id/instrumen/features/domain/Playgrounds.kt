package id.instrumen.features.domain

import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CompletionRunStatus
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.ResponseRecordStatus
import kotlinx.coroutines.flow.Flow
import kotlin.math.sqrt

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

    fun parse(text: String): List<MetricLine> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .mapNotNull { parseLine(it) }
        .take(MAX_LINES)
        .toList()

    private fun parseLine(line: String): MetricLine? {
        val nameEnd = line.indexOfFirst { it == '{' || it.isWhitespace() }
        val labelsEnd = if (nameEnd > 0 && line.getOrNull(nameEnd) == '{') line.indexOf('}', nameEnd) else -1
        val valueStart = when {
            nameEnd <= 0 -> -1
            line.getOrNull(nameEnd) == '{' && labelsEnd < 0 -> -1
            line.getOrNull(nameEnd) == '{' -> labelsEnd + 1
            else -> nameEnd
        }
        val value = if (valueStart >= 0) line.substring(valueStart).trim().toDoubleOrNull() else null
        return when {
            nameEnd <= 0 || value == null -> null
            else -> MetricLine(
                name = line.substring(0, nameEnd),
                labels = if (labelsEnd > nameEnd) line.substring(nameEnd + 1, labelsEnd) else null,
                value = value
            )
        }
    }
}

/**
 * Repository playground P6 (implementasi di app/data): menyelesaikan profil
 * aktif + kredensial + client per panggilan, lalu menjalankan operasi
 * completions/responses/embeddings/diagnostics.
 */
@Suppress("TooManyFunctions")
interface PlaygroundRepository {

    /** Muat `/metrics` dari profil aktif dan parse seperlunya (hanya developer mode). */
    suspend fun fetchMetrics(): AppResult<List<MetricLine>>

    // --- Completions legacy (7a) ---

    fun observeCompletionRuns(): Flow<List<CompletionRunItem>>

    suspend fun createCompletion(params: CompletionParams): AppResult<CompletionRunItem>

    /** Emisi terakhir selalu `finished=true` pada sukses; kegagalan jaringan/stream menjadi Failure. */
    fun streamCompletion(params: CompletionParams): Flow<AppResult<CompletionProgress>>

    // --- Embeddings (7c) ---

    suspend fun createEmbeddings(
        inputs: List<String>,
        format: EmbeddingEncoding,
        dimensions: Int?,
        saveHistory: Boolean
    ): AppResult<List<EmbeddingVectorResult>>

    // --- Responses (7b) ---

    fun observeResponses(): Flow<List<ResponseRecordItem>>

    suspend fun createResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?
    ): AppResult<ResponseRecordItem>

    fun streamResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?,
        onRecordId: (String) -> Unit = {}
    ): Flow<AppResult<ResponseProgress>>

    suspend fun cancelResponse(serverId: String): AppResult<Unit>

    suspend fun syncResponse(serverId: String): AppResult<ResponseRecordItem>

    fun observeEmbeddingHistory(): Flow<List<EmbeddingHistoryItem>>

    suspend fun embeddingVector(id: String): FloatArray?
}

/** Format encoding embeddings (`01` §6.7); dipetakan ke DTO jaringan di lapisan data. */
enum class EmbeddingEncoding { FLOAT, BASE64 }

/** Cosine similarity lokal; null bila tidak terdefinisi (dimensi beda, vektor nol, non-finite). */
fun cosineSimilarity(a: FloatArray, b: FloatArray): Double? {
    val invalid = a.size != b.size || a.isEmpty() ||
        a.any { !it.isFinite() } || b.any { !it.isFinite() }
    if (invalid) return null
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in a.indices) {
        dot += a[i] * b[i]
        normA += a[i] * a[i]
        normB += b[i] * b[i]
    }
    val denominator = sqrt(normA) * sqrt(normB)
    return when {
        invalid -> null
        denominator == 0.0 || !denominator.isFinite() -> null
        else -> (dot / denominator).takeIf { it.isFinite() }
    }
}

/** Hasil satu vektor embedding (transien, dapat disimpan sebagai riwayat bila opt-in). */
data class EmbeddingVectorResult(
    val inputText: String,
    val vector: FloatArray,
    val dimensions: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmbeddingVectorResult) return false
        return inputText == other.inputText &&
            dimensions == other.dimensions &&
            vector.contentEquals(other.vector)
    }

    override fun hashCode(): Int {
        var result = inputText.hashCode()
        result = 31 * result + dimensions
        result = 31 * result + vector.contentHashCode()
        return result
    }
}

/** Ringkasan satu record riwayat embedding untuk UI/pemilih cosine. */
data class EmbeddingHistoryItem(
    val id: String,
    val inputText: String,
    val dimensions: Int,
    val norm: Double,
    val createdAt: Long
)

/** Cermin lokal satu record Responses (`02` §3.10) untuk UI. */
data class ResponseRecordItem(
    val id: String,
    val status: ResponseRecordStatus,
    val inputText: String,
    val outputText: String,
    val modelId: String?,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val totalTokens: Int?,
    val storedOnServer: Boolean,
    val expiresAt: Long?,
    val lastSyncedAt: Long?,
    val isLocallyExpired: Boolean
)

/** Kemajuan stream Responses; status null sebelum event pertama ber-id. */
data class ResponseProgress(
    val serverId: String?,
    val text: String,
    val status: ResponseRecordStatus?
)

/** Parameter satu run completions legacy (`01` §6.6). */
data class CompletionParams(
    val promptLines: List<String>,
    val sampling: SamplingParams,
    val stream: Boolean,
    val saveHistory: Boolean,
    val echo: Boolean = false
)

/** Item riwayat completions untuk UI (`02` §3.12). */
data class CompletionRunItem(
    val id: String,
    val promptText: String,
    val outputText: String,
    val finishReason: LocalFinishReason?,
    val status: CompletionRunStatus,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val createdAt: Long
)

/** Kemajuan stream completions (teks kumulatif; usage tidak pernah ada di streaming). */
data class CompletionProgress(
    val text: String,
    val finished: Boolean
)
