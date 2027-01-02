package id.instrumen.features.domain

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.MessageRole
import id.instrumen.core.model.MessageStatus
import id.instrumen.core.model.ToolCallStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Parameter sampling per percakapan (`02` §3.4, `01` §6.5). */
data class SamplingParams(
    val temperature: Float = 1.0f,
    val topP: Float = 1.0f,
    val topK: Int? = null,
    val maxTokens: Int = 256,
    val repetitionPenalty: Float = 1.0f,
    val seed: Long? = null,
    val stop: List<String> = emptyList()
)

/** Item percakapan untuk UI. */
data class ConversationItem(
    val id: String,
    val profileId: String?,
    val modelId: String,
    val title: String,
    val systemPrompt: String?,
    val sampling: SamplingParams,
    val stream: Boolean,
    val includeUsage: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val archivedAt: Long?,
    val outputMode: OutputMode = OutputMode.Text,
    val toolChoice: ToolChoiceMode? = null,
    val useTools: Boolean = false
)

/** Ringkasan tool call pada pesan (`02` §3.7); eksekusi adalah Fase P5. */
data class ToolCallItem(
    val id: String,
    val toolName: String,
    val argumentsJson: String,
    val status: ToolCallStatus,
    val resultJson: String? = null,
    val errorMessage: String? = null
)

/** Item pesan untuk UI beserta tool call-nya. */
data class ChatMessageItem(
    val id: String,
    val sequence: Int,
    val role: MessageRole,
    val content: String,
    val status: MessageStatus,
    val finishReason: LocalFinishReason?,
    val totalTokens: Int?,
    val usagePartial: Boolean,
    val errorMessage: String?,
    val toolCalls: List<ToolCallItem> = emptyList()
)

/** Fase generasi berjalan (`02` §5.2). */
enum class GenerationPhase { IDLE, CONNECTING, STREAMING, FINALIZING, DONE, CANCELLED, ERROR }

/** Snapshot in-memory generasi aktif per percakapan. */
data class GenerationSnapshot(
    val conversationId: String,
    val assistantMessageId: String? = null,
    val phase: GenerationPhase = GenerationPhase.IDLE,
    val streamText: String = "",
    val usageTotalTokens: Int? = null,
    val error: AppError? = null
)

/** Repository percakapan/pesan berbasis Room (implementasi di app/data). */
@Suppress("TooManyFunctions")
interface ChatRepository {
    fun observeConversations(profileId: String?): Flow<List<ConversationItem>>
    fun observeMessages(conversationId: String): Flow<List<ChatMessageItem>>
    suspend fun createConversation(
        profileId: String,
        modelId: String,
        title: String
    ): AppResult<ConversationItem>
    suspend fun archiveConversation(
        id: String,
        archived: Boolean
    ): AppResult<Unit>
    suspend fun deleteConversation(id: String): AppResult<Unit>
    suspend fun updateSampling(
        id: String,
        sampling: SamplingParams,
        stream: Boolean,
        includeUsage: Boolean
    ): AppResult<Unit>
    suspend fun updateOutputConfig(
        id: String,
        outputMode: OutputMode,
        toolChoice: ToolChoiceMode?,
        useTools: Boolean
    ): AppResult<Unit>
    fun observeToolDefinitions(): Flow<List<ToolDefinitionItem>>
    suspend fun upsertToolDefinition(definition: ToolDefinitionItem): AppResult<Unit>
    suspend fun deleteToolDefinition(id: String): AppResult<Unit>
    suspend fun setToolEnabled(id: String, enabled: Boolean): AppResult<Unit>
}

/**
 * Kontrol generasi application-scoped (`02` §5.2). `send` menyimpan pesan
 * user + placeholder assistant lalu menjalankan generasi di background;
 * rotasi/navigasi keluar tidak membatalkannya.
 */
interface GenerationController {
    fun snapshot(conversationId: String): StateFlow<GenerationSnapshot>
    suspend fun send(
        conversationId: String,
        profileId: String,
        userText: String
    ): AppResult<Unit>
    fun stop(conversationId: String)
    fun recoverInterrupted()

    /** Kirim hasil tool call yang disetujui pengguna sebagai pesan `role=tool` (Fase P5). */
    suspend fun submitToolResult(
        conversationId: String,
        profileId: String,
        toolCallId: String,
        resultJson: String
    ): AppResult<Unit>
}

/** Validasi lokal murni sebelum request apa pun dikirim (`02` §5.3). */
object ChatRequestValidator {

    const val MAX_BODY_BYTES = 256 * 1024

    /** Batas lokal klien untuk skema `response_format` (kebijakan lebih ketat dari server). */
    const val MAX_SCHEMA_BYTES = 64 * 1024
    const val MAX_PROMPT_LINES = 256
    const val MAX_EMBEDDING_INPUTS = 64
    const val MAX_ENABLED_TOOLS = 16
    const val MAX_STOP_COUNT = 16
    const val MAX_STOP_BYTES = 256
    const val CHARS_PER_TOKEN = 4
    const val TOKEN_ROUNDING = 3
    const val MESSAGE_OVERHEAD_TOKENS = 4

    fun validateSampling(sampling: SamplingParams): AppResult<Unit> {
        val failure = validateNumericRanges(sampling) ?: validateStops(sampling.stop)
        return failure ?: AppResult.Success(Unit)
    }

    private fun validateNumericRanges(sampling: SamplingParams): AppResult.Failure? = when {
        !sampling.temperature.isFinite() || sampling.temperature < 0f ->
            invalid("temperature", "Temperature harus bilangan >= 0")
        !sampling.topP.isFinite() || sampling.topP <= 0f || sampling.topP > 1f ->
            invalid("top_p", "Top P harus di (0, 1]")
        sampling.topK != null && sampling.topK < 1 ->
            invalid("top_k", "Top K harus >= 1")
        sampling.maxTokens < 1 ->
            invalid("max_tokens", "Max tokens harus >= 1")
        !sampling.repetitionPenalty.isFinite() || sampling.repetitionPenalty <= 0f ->
            invalid("repetition_penalty", "Repetition penalty harus > 0")
        else -> null
    }

    private fun validateStops(stop: List<String>): AppResult.Failure? = when {
        stop.size > MAX_STOP_COUNT ->
            invalid("stop", "Stop sequence maksimal 16")
        stop.any { it.isEmpty() || it.toByteArray(Charsets.UTF_8).size > MAX_STOP_BYTES } ->
            invalid("stop", "Stop sequence tidak boleh kosong dan maksimal 256 byte")
        else -> null
    }

    /** Estimasi token konservatif: ±4 karakter/token + overhead per pesan. */
    fun estimatePromptTokens(texts: List<String>): Int =
        texts.sumOf { text -> (text.length + TOKEN_ROUNDING) / CHARS_PER_TOKEN + MESSAGE_OVERHEAD_TOKENS }

    fun validatePromptLength(
        texts: List<String>,
        contextWindowHint: Int
    ): AppResult<Unit> =
        if (estimatePromptTokens(texts) >= contextWindowHint) {
            invalid("prompt", "Prompt diperkirakan melewati context window profil")
        } else {
            AppResult.Success(Unit)
        }

    /**
     * Validasi struktural konfigurasi output/tools sebelum request (`01` §6.5).
     * Isi skema JSON (parse + aturan strict) divalidasi repository/coordinator
     * memakai `StrictJsonSchemaValidator` — modul ini tidak bergantung ke jaringan.
     */
    fun validateOutputConfig(
        outputMode: OutputMode,
        toolChoice: ToolChoiceMode?,
        enabledTools: List<ToolDefinitionItem>
    ): AppResult<Unit> {
        val failure = when {
            outputMode is OutputMode.JsonSchema && outputMode.name.isBlank() ->
                invalid("response_format", "Nama skema JSON tidak boleh kosong")
            outputMode is OutputMode.JsonSchema &&
                outputMode.schemaJson.toByteArray(Charsets.UTF_8).size > MAX_SCHEMA_BYTES ->
                invalid("response_format", "Skema JSON melebihi batas lokal 64 KiB")
            enabledTools.size > MAX_ENABLED_TOOLS ->
                invalid("tools", "Tool yang diaktifkan maksimal 16")
            toolChoice is ToolChoiceMode.Function &&
                enabledTools.none { it.name == toolChoice.name } ->
                invalid("tool_choice", "Fungsi tool_choice tidak ditemukan pada tool yang diaktifkan")
            toolChoice?.isToolMode == true && enabledTools.isEmpty() ->
                invalid("tool_choice", "Mode tool membutuhkan minimal satu tool enabled")
            else -> null
        }
        return failure ?: AppResult.Success(Unit)
    }

    /**
     * Validasi lokal completions legacy (`01` §6.6): `echo=true` ditolak sebelum
     * request apa pun karena server selalu menjawab `400 param=echo`.
     */
    fun validateCompletionParams(params: CompletionParams): AppResult<Unit> {
        val samplingFailure = validateSampling(params.sampling)
        val failure = when {
            params.echo -> invalid("echo", "Echo tidak didukung server orkestra")
            params.promptLines.isEmpty() || params.promptLines.all { it.isBlank() } ->
                invalid("prompt", "Prompt tidak boleh kosong")
            params.promptLines.size > MAX_PROMPT_LINES ->
                invalid("prompt", "Prompt maksimal $MAX_PROMPT_LINES baris")
            samplingFailure is AppResult.Failure -> samplingFailure
            else -> null
        }
        return failure ?: AppResult.Success(Unit)
    }

    /** Validasi lokal input embeddings (`01` §6.7): 1..64 item, tidak ada yang blank. */
    fun validateEmbeddingInputs(inputs: List<String>): AppResult<Unit> = when {
        inputs.isEmpty() -> invalid("input", "Input embedding tidak boleh kosong")
        inputs.size > MAX_EMBEDDING_INPUTS ->
            invalid("input", "Input embedding maksimal $MAX_EMBEDDING_INPUTS")
        inputs.any { it.isBlank() } -> invalid("input", "Input embedding tidak boleh blank")
        else -> AppResult.Success(Unit)
    }

    fun validateBodySize(bodyBytes: Int): AppResult<Unit> =
        if (bodyBytes > MAX_BODY_BYTES) {
            invalid("body", "Request melebihi batas body 256 KiB")
        } else {
            AppResult.Success(Unit)
        }

    private fun invalid(
        param: String,
        message: String
    ): AppResult.Failure = AppResult.Failure(
        AppError(kind = AppError.Kind.VALIDATION, message = message, param = param, errorCode = "invalid_value")
    )
}
