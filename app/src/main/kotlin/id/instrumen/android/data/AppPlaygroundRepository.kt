package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.CompletionRunEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CompletionRunStatus
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.core.network.ApiClientSet
import id.instrumen.core.network.AuthTokenProvider
import id.instrumen.core.network.OrkestraJson
import id.instrumen.core.network.dto.CompletionRequest
import id.instrumen.core.network.dto.FinishReason
import id.instrumen.core.network.dto.StringOrArray
import id.instrumen.core.network.runApi
import id.instrumen.features.domain.ChatRequestValidator
import id.instrumen.features.domain.CompletionParams
import id.instrumen.features.domain.CompletionProgress
import id.instrumen.features.domain.CompletionRunItem
import id.instrumen.features.domain.MetricLine
import id.instrumen.features.domain.MetricParser
import id.instrumen.features.domain.PlaygroundRepository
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
        if (validation is AppResult.Failure) return validation
        val resolved = when (val result = resolveClient()) {
            is AppResult.Failure -> return result
            is AppResult.Success -> result.value
        }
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
                        profile.id, params, request,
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
                val status = when {
                    cancelled -> CompletionRunStatus.CANCELLED
                    streamFailure != null -> CompletionRunStatus.ERROR
                    else -> CompletionRunStatus.COMPLETE
                }
                persistRun(
                    profile.id, params, request,
                    CompletionRunItem(
                        id = UUID.randomUUID().toString(),
                        promptText = params.promptLines.joinToString("\n"),
                        outputText = text.toString(),
                        finishReason = finishReason,
                        status = status,
                        promptTokens = null,
                        completionTokens = null,
                        createdAt = clock.nowMillis()
                    )
                )
            }
        }
        streamFailure?.let { emit(it) }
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
    protected suspend fun resolveClient(embed: Boolean = false): AppResult<Pair<ServerProfileEntity, ApiClientSet>> {
        val settings = settingsDataStore.settings.first()
        val profileId = settings.activeProfileId
            ?: return failure("Profil aktif tidak ditemukan", "no_active_profile")
        val profile = database.serverProfileDao().getById(profileId)
            ?: return failure("Profil aktif tidak ditemukan", "no_active_profile")
        val baseUrl = if (embed) profile.embedBaseUrl else profile.chatBaseUrl
        if (baseUrl.isNullOrBlank()) {
            return failure("Profil aktif tidak memiliki URL embedding", "embed_base_url")
        }
        val tokenResult = credentialProvider.tokenFor(profile.id, CredentialKind.API_KEY)
        if (tokenResult is AppResult.Failure) return tokenResult
        val token = (tokenResult as AppResult.Success).value.reveal()
        return factory.clientFor(
            baseUrl = baseUrl,
            credentialId = "profile-${profile.id}",
            authMode = profile.authMode.name,
            tokenProvider = AuthTokenProvider { token }
        ).mapSuccess { clients -> profile to clients }
    }

    protected fun <T, R> AppResult<T>.mapSuccess(transform: (T) -> R): AppResult<R> = when (this) {
        is AppResult.Success -> AppResult.Success(transform(value))
        is AppResult.Failure -> this
    }

    protected fun failure(message: String, code: String): AppResult.Failure = AppResult.Failure(
        AppError(kind = AppError.Kind.NOT_FOUND, message = message, errorCode = code)
    )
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

private fun FinishReason.toLocal(): LocalFinishReason = when (this) {
    FinishReason.STOP -> LocalFinishReason.STOP
    FinishReason.LENGTH -> LocalFinishReason.LENGTH
    FinishReason.TOOL_CALLS -> LocalFinishReason.TOOL_CALLS
    FinishReason.CANCELLED -> LocalFinishReason.CANCELLED
    FinishReason.UNKNOWN -> LocalFinishReason.UNKNOWN
}
