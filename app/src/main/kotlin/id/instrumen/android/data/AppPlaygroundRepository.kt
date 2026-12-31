package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.core.network.ApiClientSet
import id.instrumen.core.network.AuthTokenProvider
import id.instrumen.core.network.runApi
import id.instrumen.features.domain.MetricLine
import id.instrumen.features.domain.MetricParser
import id.instrumen.features.domain.PlaygroundRepository
import kotlinx.coroutines.flow.first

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
    @Suppress("unused") private val clock: Clock
) : PlaygroundRepository {

    override suspend fun fetchMetrics(): AppResult<List<MetricLine>> =
        when (val resolved = resolveClient()) {
            is AppResult.Failure -> resolved
            is AppResult.Success -> runApi { resolved.value.second.health.metrics() }
                .mapSuccess { text -> MetricParser.parse(text) }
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
        id.instrumen.core.model.AppError(
            kind = id.instrumen.core.model.AppError.Kind.NOT_FOUND,
            message = message,
            errorCode = code
        )
    )
}
