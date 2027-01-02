@file:Suppress("TooManyFunctions")

package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.CompletionRunEntity
import id.instrumen.core.database.entity.EmbeddingRecordEntity
import id.instrumen.core.database.entity.ResponseRecordEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CompletionRunStatus
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.ResponseRecordStatus
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.core.network.ApiClientSet
import id.instrumen.core.network.AuthTokenProvider
import id.instrumen.core.network.OrkestraJson
import id.instrumen.core.network.dto.CompletionRequest
import id.instrumen.core.network.dto.CreateResponseRequest
import id.instrumen.core.network.dto.EmbeddingVectors
import id.instrumen.core.network.dto.EmbeddingsRequest
import id.instrumen.core.network.dto.EncodingFormat
import id.instrumen.core.network.dto.FinishReason
import id.instrumen.core.network.dto.ResponseDto
import id.instrumen.core.network.dto.ResponseInput
import id.instrumen.core.network.dto.StringOrArray
import id.instrumen.core.network.dto.UsageDto
import id.instrumen.core.network.runApi
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.CompletionParams
import id.instrumen.features.domain.CompletionProgress
import id.instrumen.features.domain.CompletionRunItem
import id.instrumen.features.domain.EmbeddingEncoding
import id.instrumen.features.domain.EmbeddingHistoryItem
import id.instrumen.features.domain.EmbeddingVectorResult
import id.instrumen.features.domain.MetricLine
import id.instrumen.features.domain.MetricParser
import id.instrumen.features.domain.PlaygroundRepository
import id.instrumen.features.domain.ResponseProgress
import id.instrumen.features.domain.ResponseRecordItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.util.UUID

/**
 * Implementasi [PlaygroundRepository]: resolusi profil aktif + kredensial +
 * client mengikuti pola `GenerationCoordinator` (token dari Keystore,
 * client per profil+baseUrl dari factory, kuota dicatat callback factory).
 */
@Suppress("TooManyFunctions")
class AppPlaygroundRepository(
    private val database: AppDatabase,
    private val credentialProvider: CredentialProvider,
    private val factory: ApiClientFactory,
    private val settingsDataStore: SettingsDataStore,
    private val clock: Clock
) : PlaygroundRepository {

    override suspend fun fetchMetrics(): AppResult<List<MetricLine>> =
        when (val resolved = resolveClient()) {
            is AppResult.Failure -> resolved
            is AppResult.Success -> runApi { resolved.value.second.health.metrics() }
                .mapSuccess { text -> MetricParser.parse(text) }
        }

    override fun observeCompletionRuns(): Flow<List<CompletionRunItem>> =
        database.completionRunDao().observeRecent().map { runs -> runs.map { it.toItem() } }

    override suspend fun createCompletion(params: CompletionParams): AppResult<CompletionRunItem> {
        val validation = ChatRequestValidator.validateCompletionParams(params)
        val resolvedResult = resolveClient()
        return when {
            validation is AppResult.Failure -> validation
            resolvedResult is AppResult.Failure -> resolvedResult
            else -> executeCompletion(params, (resolvedResult as AppResult.Success).value)
        }
    }

    private suspend fun executeCompletion(
        params: CompletionParams,
        resolved: Pair<ServerProfileEntity, ApiClientSet>
    ): AppResult<CompletionRunItem> {
        val (profile, clients) = resolved
        val request = params.toRequest(profile.defaultModel ?: "pinned", stream = false)
        return when (val result = runApi { clients.completions.create(request) }) {
            is AppResult.Success -> {
                val choice = result.value.choices.firstOrNull()
                val item = CompletionRunItem(
                    id = UUID.randomUUID().toString(),
                    promptText = params.promptLines.joinToString("\n"),
                    outputText = choice?.text.orEmpty(),
                    finishReason = choice?.finishReason?.toLocal(),
                    status = CompletionRunStatus.COMPLETE,
                    promptTokens = result.value.usage?.promptTokens,
                    completionTokens = result.value.usage?.completionTokens,
                    createdAt = clock.nowMillis()
                )
                if (params.saveHistory) persistRun(profile.id, params, request, item)
                AppResult.Success(item)
            }
            is AppResult.Failure -> {
                if (params.saveHistory) {
                    persistRun(
                        profile.id,
                        params,
                        request,
                        CompletionRunItem(
                            id = UUID.randomUUID().toString(),
                            promptText = params.promptLines.joinToString("\n"),
                            outputText = "",
                            finishReason = null,
                            status = CompletionRunStatus.ERROR,
                            promptTokens = null,
                            completionTokens = null,
                            createdAt = clock.nowMillis()
                        )
                    )
                }
                result
            }
        }
    }

    override fun streamCompletion(params: CompletionParams): Flow<AppResult<CompletionProgress>> = flow {
        val validation = ChatRequestValidator.validateCompletionParams(params)
        if (validation is AppResult.Failure) {
            emit(validation)
            return@flow
        }
        val resolved = when (val result = resolveClient()) {
            is AppResult.Failure -> {
                emit(result)
                return@flow
            }
            is AppResult.Success -> result.value
        }
        val (profile, clients) = resolved
        val request = params.toRequest(profile.defaultModel ?: "pinned", stream = true)
        val text = StringBuilder()
        var finishReason: LocalFinishReason? = null
        var streamFailure: AppResult.Failure? = null
        var cancelled = false
        try {
            clients.streams.completionStream(clients.baseUrl, request).collect { update ->
                when (update) {
                    is AppResult.Failure -> streamFailure = update
                    is AppResult.Success -> {
                        val choice = update.value.choices.firstOrNull()
                        choice?.text?.let { text.append(it) }
                        choice?.finishReason?.let { finishReason = it.toLocal() }
                        emit(AppResult.Success(CompletionProgress(text.toString(), finishReason != null)))
                    }
                }
            }
        } catch (cancelledException: CancellationException) {
            cancelled = true
            throw cancelledException
        } finally {
            if (params.saveHistory) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    persistStreamRun(
                        profile.id,
                        params,
                        request,
                        StreamRunOutcome(
                            outputText = text.toString(),
                            finishReason = finishReason,
                            cancelled = cancelled,
                            failed = streamFailure != null
                        )
                    )
                }
            }
        }
        streamFailure?.let { emit(it) }
    }

    private data class StreamRunOutcome(
        val outputText: String,
        val finishReason: LocalFinishReason?,
        val cancelled: Boolean,
        val failed: Boolean
    )

    private suspend fun persistStreamRun(
        profileId: String,
        params: CompletionParams,
        request: CompletionRequest,
        outcome: StreamRunOutcome
    ) {
        val status = when {
            outcome.cancelled -> CompletionRunStatus.CANCELLED
            outcome.failed -> CompletionRunStatus.ERROR
            else -> CompletionRunStatus.COMPLETE
        }
        persistRun(
            profileId,
            params,
            request,
            CompletionRunItem(
                id = UUID.randomUUID().toString(),
                promptText = params.promptLines.joinToString("\n"),
                outputText = outcome.outputText,
                finishReason = outcome.finishReason,
                status = status,
                promptTokens = null,
                completionTokens = null,
                createdAt = clock.nowMillis()
            )
        )
    }

    override fun observeResponses(): Flow<List<ResponseRecordItem>> =
        database.responseRecordDao().observeAll(null).map { records ->
            records.map { it.toItem(clock.nowMillis() / MILLIS_PER_SECOND) }
        }

    override suspend fun createResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?
    ): AppResult<ResponseRecordItem> {
        if (input.isBlank()) return invalidParam("Input tidak boleh kosong", "input")
        val resolvedResult = resolveClient()
        return when (resolvedResult) {
            is AppResult.Failure -> resolvedResult
            is AppResult.Success -> executeCreateResponse(
                input,
                store,
                maxOutputTokens,
                temperature,
                resolvedResult.value
            )
        }
    }

    private suspend fun executeCreateResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?,
        resolved: Pair<ServerProfileEntity, ApiClientSet>
    ): AppResult<ResponseRecordItem> {
        val (profile, clients) = resolved
        val request = CreateResponseRequest(
            input = ResponseInput.Text(input),
            model = null,
            stream = false,
            store = store,
            maxOutputTokens = maxOutputTokens,
            temperature = temperature
        )
        return when (val result = runApi { clients.responses.create(request) }) {
            is AppResult.Failure -> result
            is AppResult.Success -> {
                val entity = result.value.toEntity(
                    profileId = profile.id,
                    inputText = input,
                    store = store,
                    fallback = null,
                    nowMillis = clock.nowMillis()
                )
                database.responseRecordDao().upsert(entity)
                AppResult.Success(entity.toItem(clock.nowMillis() / MILLIS_PER_SECOND))
            }
        }
    }

    override fun streamResponse(
        input: String,
        store: Boolean,
        maxOutputTokens: Int?,
        temperature: Float?,
        onRecordId: (String) -> Unit
    ): Flow<AppResult<ResponseProgress>> = flow {
        if (input.isBlank()) {
            emit(invalidParam("Input tidak boleh kosong", "input"))
            return@flow
        }
        val resolved = when (val result = resolveClient()) {
            is AppResult.Failure -> {
                emit(result)
                return@flow
            }
            is AppResult.Success -> result.value
        }
        val (profile, clients) = resolved
        val request = CreateResponseRequest(
            input = ResponseInput.Text(input),
            model = null,
            stream = true,
            store = store,
            maxOutputTokens = maxOutputTokens,
            temperature = temperature
        )
        val session = ResponseStreamSession(
            database = database,
            profileId = profile.id,
            input = input,
            store = store,
            clock = clock,
            onRecordId = onRecordId
        )
        var failure: AppResult.Failure? = null
        var cancelled = false
        try {
            clients.streams.responseStream(clients.baseUrl, request).collect { update ->
                when (update) {
                    is AppResult.Failure -> failure = update
                    is AppResult.Success -> emit(AppResult.Success(session.apply(update.value)))
                }
            }
        } catch (cancelledException: CancellationException) {
            cancelled = true
            throw cancelledException
        } finally {
            if (cancelled || failure != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    session.finalizeInterrupted(cancelled = cancelled, error = failure?.error)
                }
            }
        }
        failure?.let { emit(it) }
    }

    /**
     * Guard lokal sebelum sync/cancel: cegah menembak profil yang salah dan
     * menimpa cermin lokal yang benar. Cancel tetap diizinkan untuk record
     * `store=false` yang masih berjalan (kontrak: masih bisa di-cancel).
     */
    private suspend fun recordActionFailure(
        local: ResponseRecordEntity,
        forCancel: Boolean
    ): AppResult.Failure? {
        val activeProfileId = settingsDataStore.settings.first().activeProfileId
        val otherProfile = local.profileId != null && activeProfileId != null &&
            local.profileId != activeProfileId
        return when {
            otherProfile -> AppResult.Failure(
                AppError(
                    kind = AppError.Kind.VALIDATION,
                    message = "Record milik profil lain",
                    param = "profile",
                    errorCode = "invalid_value"
                )
            )
            forCancel && local.status == ResponseRecordStatus.EXPIRED -> storedFailure()
            forCancel && !local.storedOnServer &&
                local.status != ResponseRecordStatus.IN_PROGRESS -> storedFailure()
            !forCancel && (
                !local.storedOnServer || local.status == ResponseRecordStatus.EXPIRED ||
                    local.isLocallyExpired(clock.nowMillis() / MILLIS_PER_SECOND)
                ) -> storedFailure()
            else -> null
        }
    }

    override suspend fun cancelResponse(serverId: String): AppResult<Unit> {
        val local = database.responseRecordDao().getById(serverId)
        val guard = local?.let { recordActionFailure(it, forCancel = true) }
        return when {
            local == null -> failure("Record lokal tidak ditemukan", "not_found")
            guard != null -> guard
            else -> executeCancel(serverId, local)
        }
    }

    private suspend fun executeCancel(serverId: String, local: ResponseRecordEntity): AppResult<Unit> {
        val resolvedResult = resolveClient()
        return when (resolvedResult) {
            is AppResult.Failure -> resolvedResult
            is AppResult.Success -> when (
                val result = runApi { resolvedResult.value.second.responses.cancel(serverId) }
            ) {
                is AppResult.Success -> {
                    val entity = result.value.toEntity(
                        profileId = local.profileId.orEmpty(),
                        inputText = decodeInputText(local.inputJson),
                        store = local.storedOnServer,
                        fallback = local,
                        nowMillis = clock.nowMillis()
                    )
                    database.responseRecordDao().upsert(entity)
                    AppResult.Success(Unit)
                }
                is AppResult.Failure -> when (result.error.errorCode) {
                    "not_found" -> {
                        database.responseRecordDao().upsert(local.expiredCopy(clock.nowMillis()))
                        AppResult.Success(Unit)
                    }
                    else -> result
                }
            }
        }
    }

    override suspend fun syncResponse(serverId: String): AppResult<ResponseRecordItem> {
        val local = database.responseRecordDao().getById(serverId)
        val guard = local?.let { recordActionFailure(it, forCancel = false) }
        return when {
            local == null -> failure("Record lokal tidak ditemukan", "not_found")
            guard != null -> guard
            else -> executeSync(serverId, local)
        }
    }

    private suspend fun executeSync(serverId: String, local: ResponseRecordEntity): AppResult<ResponseRecordItem> {
        val resolvedResult = resolveClient()
        return when (resolvedResult) {
            is AppResult.Failure -> resolvedResult
            is AppResult.Success -> when (val result = runApi { resolvedResult.value.second.responses.get(serverId) }) {
                is AppResult.Success -> {
                    val entity = result.value.toEntity(
                        profileId = local.profileId.orEmpty(),
                        inputText = decodeInputText(local.inputJson),
                        store = local.storedOnServer,
                        fallback = local,
                        nowMillis = clock.nowMillis()
                    )
                    database.responseRecordDao().upsert(entity)
                    AppResult.Success(entity.toItem(clock.nowMillis() / MILLIS_PER_SECOND))
                }
                is AppResult.Failure -> when (result.error.errorCode) {
                    "not_found" -> {
                        val expired = local.expiredCopy(clock.nowMillis())
                        database.responseRecordDao().upsert(expired)
                        AppResult.Success(expired.toItem(clock.nowMillis() / MILLIS_PER_SECOND))
                    }
                    else -> result
                }
            }
        }
    }

    private fun storedFailure(): AppResult.Failure = AppResult.Failure(
        AppError(
            kind = AppError.Kind.VALIDATION,
            message = "Record tidak (lagi) disimpan di server",
            param = "stored",
            errorCode = "invalid_value"
        )
    )

    private fun invalidParam(message: String, param: String): AppResult.Failure = AppResult.Failure(
        AppError(
            kind = AppError.Kind.VALIDATION,
            message = message,
            param = param,
            errorCode = "invalid_value"
        )
    )

    override fun observeEmbeddingHistory(): Flow<List<EmbeddingHistoryItem>> =
        database.embeddingRecordDao().observeRecent().map { records ->
            records.map { record ->
                val vector = decodeBlob(record.vectorBlob)
                EmbeddingHistoryItem(
                    id = record.id,
                    inputText = record.inputText,
                    dimensions = record.dimensions,
                    norm = vector?.let { v -> kotlin.math.sqrt(v.sumOf { (it * it).toDouble() }) } ?: 0.0,
                    createdAt = record.createdAt
                )
            }
        }

    override suspend fun embeddingVector(id: String): FloatArray? =
        database.embeddingRecordDao().getById(id)?.let { decodeBlob(it.vectorBlob) }

    override suspend fun createEmbeddings(
        inputs: List<String>,
        format: EmbeddingEncoding,
        dimensions: Int?,
        saveHistory: Boolean
    ): AppResult<List<EmbeddingVectorResult>> {
        val validation = ChatRequestValidator.validateEmbeddingInputs(inputs)
        val resolvedResult = resolveClient(embed = true)
        return when {
            validation is AppResult.Failure -> validation
            resolvedResult is AppResult.Failure -> resolvedResult
            else -> executeEmbeddings(
                inputs = inputs,
                format = format,
                dimensions = dimensions,
                saveHistory = saveHistory,
                resolved = (resolvedResult as AppResult.Success).value
            )
        }
    }

    private suspend fun executeEmbeddings(
        inputs: List<String>,
        format: EmbeddingEncoding,
        dimensions: Int?,
        saveHistory: Boolean,
        resolved: Pair<ServerProfileEntity, ApiClientSet>
    ): AppResult<List<EmbeddingVectorResult>> {
        val (profile, clients) = resolved
        val request = EmbeddingsRequest(
            model = profile.defaultEmbedModel ?: "pinned-embed",
            input = if (inputs.size == 1) StringOrArray.Single(inputs.first()) else StringOrArray.Multiple(inputs),
            encodingFormat = if (format == EmbeddingEncoding.BASE64) EncodingFormat.BASE64 else EncodingFormat.FLOAT,
            dimensions = dimensions
        )
        return when (val result = runApi { clients.embeddings.create(request) }) {
            is AppResult.Failure -> result
            is AppResult.Success -> {
                val vectors = result.value.data.sortedBy { it.index }.map { item ->
                    runCatching { EmbeddingVectors.decode(item.embedding) }
                        .getOrElse { floatArrayOf() }
                }
                val uniformDim = vectors.firstOrNull()?.size
                if (uniformDim == null || vectors.any { it.size != uniformDim }) {
                    AppResult.Failure(dimensionMismatchError())
                } else {
                    val results = inputs.zip(vectors) { input, vector ->
                        EmbeddingVectorResult(inputText = input, vector = vector, dimensions = vector.size)
                    }
                    if (saveHistory) {
                        persistEmbeddingHistory(profile.id, request, format, results, result.value.usage?.promptTokens)
                    }
                    AppResult.Success(results)
                }
            }
        }
    }

    private fun dimensionMismatchError(): AppError = AppError(
        kind = AppError.Kind.STREAM,
        message = "Dimensi vektor respons tidak seragam",
        param = "input",
        errorCode = "dimension_mismatch"
    )

    private suspend fun persistEmbeddingHistory(
        profileId: String,
        request: EmbeddingsRequest,
        format: EmbeddingEncoding,
        results: List<EmbeddingVectorResult>,
        promptTokens: Int?
    ) {
        val now = clock.nowMillis()
        results.forEach { vectorResult ->
            database.embeddingRecordDao().insert(
                EmbeddingRecordEntity(
                    id = UUID.randomUUID().toString(),
                    profileId = profileId,
                    credentialId = null,
                    modelId = request.model,
                    inputText = vectorResult.inputText,
                    encodingFormat = if (format == EmbeddingEncoding.BASE64) "base64" else "float",
                    dimensions = vectorResult.dimensions,
                    vectorBlob = encodeBlob(vectorResult.vector),
                    promptTokens = promptTokens,
                    createdAt = now
                )
            )
        }
    }

    private suspend fun persistRun(
        profileId: String,
        params: CompletionParams,
        request: CompletionRequest,
        item: CompletionRunItem
    ) {
        database.completionRunDao().insert(
            CompletionRunEntity(
                id = item.id,
                profileId = profileId,
                credentialId = null,
                modelId = request.model,
                promptJson = OrkestraJson.encodeToString(params.promptLines),
                paramsJson = OrkestraJson.encodeToString(request),
                outputText = item.outputText,
                finishReason = item.finishReason,
                promptTokens = item.promptTokens,
                completionTokens = item.completionTokens,
                status = item.status,
                createdAt = item.createdAt,
                updatedAt = item.createdAt
            )
        )
    }

    /** Pasangan profil aktif + client untuk baseUrl yang dipilih. */
    private suspend fun resolveClient(embed: Boolean = false): AppResult<Pair<ServerProfileEntity, ApiClientSet>> {
        val settings = settingsDataStore.settings.first()
        val profile = settings.activeProfileId?.let { database.serverProfileDao().getById(it) }
        val baseUrl = profile?.let { if (embed) it.embedBaseUrl else it.chatBaseUrl }
        val tokenResult = profile?.let { credentialProvider.tokenFor(it.id, CredentialKind.API_KEY) }
        return when {
            profile == null -> failure("Profil aktif tidak ditemukan", "no_active_profile")
            baseUrl.isNullOrBlank() -> AppResult.Failure(
                AppError(
                    kind = AppError.Kind.VALIDATION,
                    message = "Profil aktif tidak memiliki URL embedding",
                    param = "embed_base_url",
                    errorCode = "invalid_value"
                )
            )
            tokenResult is AppResult.Failure -> tokenResult
            else -> {
                val token = (tokenResult as AppResult.Success).value.reveal()
                factory.clientFor(
                    baseUrl = baseUrl,
                    credentialId = "profile-${profile.id}",
                    authMode = profile.authMode.name,
                    tokenProvider = AuthTokenProvider { token }
                ).mapSuccess { clients -> profile to clients }
            }
        }
    }

    private fun <T, R> AppResult<T>.mapSuccess(transform: (T) -> R): AppResult<R> = when (this) {
        is AppResult.Success -> AppResult.Success(transform(value))
        is AppResult.Failure -> this
    }

    private fun failure(message: String, code: String): AppResult.Failure = AppResult.Failure(
        AppError(kind = AppError.Kind.NOT_FOUND, message = message, errorCode = code)
    )
}

/** Sesi satu stream Responses: akumulasi teks + cermin Room (throttle 200 ms). */
private class ResponseStreamSession(
    private val database: AppDatabase,
    private val profileId: String,
    private val input: String,
    private val store: Boolean,
    private val clock: Clock,
    private val onRecordId: (String) -> Unit
) {

    private var serverId: String? = null
    private val text = StringBuilder()
    private var modelId: String? = null
    private var serverCreatedAt: Long? = null
    private var createdAtLocal: Long = clock.nowMillis()
    private var lastPersistAt = 0L
    private var finished = false

    suspend fun apply(event: id.instrumen.core.network.dto.ResponseStreamEvent): ResponseProgress {
        event.model?.let { modelId = it }
        event.createdAt?.let { serverCreatedAt = it }
        val newId = event.id?.takeIf { serverId == null }
        if (newId != null) {
            serverId = newId
            persistNow(ResponseRecordStatus.IN_PROGRESS, usage = null, errorMessage = null)
            onRecordId(newId)
        }
        return when (event.type) {
            "response.output_text.delta" -> {
                event.delta?.let { text.append(it) }
                persistThrottled(ResponseRecordStatus.IN_PROGRESS)
                progress(ResponseRecordStatus.IN_PROGRESS)
            }
            "response.completed" -> {
                finished = true
                persistNow(ResponseRecordStatus.COMPLETED, event.usage, errorMessage = null)
                progress(ResponseRecordStatus.COMPLETED)
            }
            "response.cancelled" -> {
                finished = true
                persistNow(ResponseRecordStatus.CANCELLED, event.usage, errorMessage = null)
                progress(ResponseRecordStatus.CANCELLED)
            }
            else -> progress(if (serverId == null) null else ResponseRecordStatus.IN_PROGRESS)
        }
    }

    suspend fun finalizeInterrupted(cancelled: Boolean, error: AppError?) {
        if (serverId == null || finished) return
        val status = if (cancelled) ResponseRecordStatus.CANCELLED else ResponseRecordStatus.FAILED
        persistNow(status, usage = null, errorMessage = error?.message)
    }

    private fun progress(status: ResponseRecordStatus?): ResponseProgress =
        ResponseProgress(serverId = serverId, text = text.toString(), status = status)

    private suspend fun persistThrottled(status: ResponseRecordStatus) {
        val now = clock.nowMillis()
        if (now - lastPersistAt >= PERSIST_THROTTLE_MS) {
            persistNow(status, usage = null, errorMessage = null, now = now)
        }
    }

    private suspend fun persistNow(
        status: ResponseRecordStatus,
        usage: UsageDto?,
        errorMessage: String?,
        now: Long = clock.nowMillis()
    ) {
        val id = serverId ?: return
        lastPersistAt = now
        val (promptTokens, completionTokens, totalTokens) = normalizedUsage(status, usage)
        database.responseRecordDao().upsert(
            ResponseRecordEntity(
                id = id,
                profileId = profileId,
                credentialId = null,
                modelId = modelId ?: "pinned",
                status = status,
                inputJson = OrkestraJson.encodeToString(input),
                outputText = text.toString(),
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                totalTokens = totalTokens,
                storedOnServer = store,
                serverCreatedAt = serverCreatedAt,
                expiresAt = serverCreatedAt?.plus(RESPONSE_TTL_SECONDS),
                lastSyncedAt = now / MILLIS_PER_SECOND,
                errorMessage = errorMessage,
                createdAt = createdAtLocal,
                updatedAt = now
            )
        )
    }

    private companion object {
        const val PERSIST_THROTTLE_MS = 200L
        const val RESPONSE_TTL_SECONDS = 3600L
    }
}

private fun CompletionParams.toRequest(model: String, stream: Boolean): CompletionRequest {
    val prompt = if (promptLines.size == 1) {
        StringOrArray.Single(promptLines.first())
    } else {
        StringOrArray.Multiple(promptLines)
    }
    return CompletionRequest(
        model = model,
        prompt = prompt,
        maxTokens = sampling.maxTokens,
        temperature = sampling.temperature,
        topP = sampling.topP,
        topK = sampling.topK,
        repetitionPenalty = sampling.repetitionPenalty,
        seed = sampling.seed,
        stop = sampling.stop.ifEmpty { null },
        stream = stream,
        echo = if (echo) true else null
    )
}

private fun CompletionRunEntity.toItem(): CompletionRunItem = CompletionRunItem(
    id = id,
    promptText = decodePromptLines(promptJson).joinToString("\n"),
    outputText = outputText,
    finishReason = finishReason,
    status = status,
    promptTokens = promptTokens,
    completionTokens = completionTokens,
    createdAt = createdAt
)

private fun decodePromptLines(promptJson: String): List<String> =
    runCatching { OrkestraJson.decodeFromString<List<String>>(promptJson) }
        .getOrDefault(listOf(promptJson))

private fun encodeBlob(vector: FloatArray): ByteArray {
    val buffer = java.nio.ByteBuffer.allocate(vector.size * java.lang.Float.BYTES)
        .order(java.nio.ByteOrder.LITTLE_ENDIAN)
    buffer.asFloatBuffer().put(vector)
    return buffer.array()
}

private fun decodeBlob(blob: ByteArray): FloatArray? {
    if (blob.size % java.lang.Float.BYTES != 0) return null
    val buffer = java.nio.ByteBuffer.wrap(blob).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    return FloatArray(buffer.remaining()).also { buffer.get(it) }
}

private fun String?.toRecordStatus(): ResponseRecordStatus = when (this) {
    "in_progress" -> ResponseRecordStatus.IN_PROGRESS
    "completed" -> ResponseRecordStatus.COMPLETED
    "cancelled" -> ResponseRecordStatus.CANCELLED
    else -> ResponseRecordStatus.FAILED
}

/** Usage semua-nol pada record gagal/cancel diperlakukan tidak tersedia (koreksi M1). */
private fun normalizedUsage(
    status: ResponseRecordStatus,
    usage: UsageDto?
): Triple<Int?, Int?, Int?> {
    val unavailable = usage == null ||
        (
            (status == ResponseRecordStatus.FAILED || status == ResponseRecordStatus.CANCELLED) &&
                usage.promptTokens == 0 && usage.completionTokens == 0 && usage.totalTokens == 0
            )
    return if (unavailable) {
        Triple(null, null, null)
    } else {
        Triple(usage!!.promptTokens, usage.completionTokens, usage.totalTokens)
    }
}

private fun ResponseRecordEntity.isLocallyExpired(nowSeconds: Long): Boolean {
    val expires = expiresAt
    return expires != null && nowSeconds > expires && status == ResponseRecordStatus.IN_PROGRESS
}

private fun ResponseRecordEntity.expiredCopy(nowMillis: Long): ResponseRecordEntity = copy(
    status = ResponseRecordStatus.EXPIRED,
    lastSyncedAt = nowMillis / MILLIS_PER_SECOND,
    updatedAt = nowMillis
)

private fun decodeInputText(inputJson: String): String =
    runCatching { OrkestraJson.decodeFromString<String>(inputJson) }.getOrDefault(inputJson)

private fun ResponseDto.toEntity(
    profileId: String,
    inputText: String,
    store: Boolean,
    fallback: ResponseRecordEntity?,
    nowMillis: Long
): ResponseRecordEntity {
    val status = status.toRecordStatus()
    val (promptTokens, completionTokens, totalTokens) = normalizedUsage(status, usage)
    return ResponseRecordEntity(
        id = id,
        profileId = profileId,
        credentialId = fallback?.credentialId,
        modelId = model ?: fallback?.modelId ?: "pinned",
        status = status,
        inputJson = fallback?.inputJson ?: OrkestraJson.encodeToString(inputText),
        outputText = outputText?.takeIf { it.isNotEmpty() } ?: fallback?.outputText.orEmpty(),
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        totalTokens = totalTokens,
        storedOnServer = store,
        serverCreatedAt = createdAt ?: fallback?.serverCreatedAt,
        expiresAt = createdAt?.plus(RESPONSE_TTL_SECONDS) ?: fallback?.expiresAt,
        lastSyncedAt = nowMillis / MILLIS_PER_SECOND,
        errorMessage = fallback?.errorMessage,
        createdAt = fallback?.createdAt ?: nowMillis,
        updatedAt = nowMillis
    )
}

private const val RESPONSE_TTL_SECONDS = 3600L

private const val MILLIS_PER_SECOND = 1000L

private fun ResponseRecordEntity.toItem(nowSeconds: Long): ResponseRecordItem = ResponseRecordItem(
    id = id,
    status = status,
    inputText = decodeInputText(inputJson),
    outputText = outputText,
    modelId = modelId,
    promptTokens = promptTokens,
    completionTokens = completionTokens,
    totalTokens = totalTokens,
    storedOnServer = storedOnServer,
    expiresAt = expiresAt,
    lastSyncedAt = lastSyncedAt,
    isLocallyExpired = isLocallyExpired(nowSeconds)
)

private fun FinishReason.toLocal(): LocalFinishReason = when (this) {
    FinishReason.STOP -> LocalFinishReason.STOP
    FinishReason.LENGTH -> LocalFinishReason.LENGTH
    FinishReason.TOOL_CALLS -> LocalFinishReason.TOOL_CALLS
    FinishReason.CANCELLED -> LocalFinishReason.CANCELLED
    FinishReason.UNKNOWN -> LocalFinishReason.UNKNOWN
}
