package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.dao.ModelCacheDao
import id.instrumen.core.database.dao.ServerProfileDao
import id.instrumen.core.database.entity.ModelCacheEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.database.repository.ModelCacheRepository
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.core.network.AuthTokenProvider
import id.instrumen.core.network.runApi
import id.instrumen.features.domain.ModelItem
import id.instrumen.features.domain.ModelsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Cache model Room dengan refresh hemat kuota (`01` §3 poin 6, `02` §3.3):
 * tanpa `force`, refresh jaringan dilewati bila cache lebih baru dari
 * 5 menit. Token dibaca dari [CredentialProvider] (sudah ter-cache memori).
 * Bila jaringan/token gagal tetapi cache ada, cache tetap dikembalikan.
 */
class AppModelsStore(
    private val profileDao: ServerProfileDao,
    private val modelCacheDao: ModelCacheDao,
    private val modelCacheRepository: ModelCacheRepository,
    private val factory: ApiClientFactory,
    private val credentialProvider: CredentialProvider,
    private val clock: Clock
) : ModelsStore {

    override fun observeModels(profileId: String): Flow<List<ModelItem>> =
        modelCacheDao.observeModels(profileId).map { list -> list.map { it.toItem() } }

    override suspend fun refreshModels(
        profileId: String,
        force: Boolean
    ): AppResult<List<ModelItem>> {
        val profile = profileDao.getById(profileId) ?: return notFound()
        val now = clock.nowMillis()
        val cached = modelCacheDao.getModels(profileId)
        val freshResult: AppResult<List<ModelItem>>? =
            if (isCacheFresh(cached, force, now)) AppResult.Success(cached.map { it.toItem() }) else null
        return freshResult ?: fetchWithToken(profile, cached, now)
    }

    private fun isCacheFresh(
        cached: List<ModelCacheEntity>,
        force: Boolean,
        now: Long
    ): Boolean {
        val lastFetchedAt = cached.maxOfOrNull { it.fetchedAt }
        return !force && cached.isNotEmpty() && isWithinInterval(lastFetchedAt, now)
    }

    private suspend fun fetchWithToken(
        profile: ServerProfileEntity,
        cached: List<ModelCacheEntity>,
        now: Long
    ): AppResult<List<ModelItem>> {
        val tokenResult = credentialProvider.tokenFor(profile.id, CredentialKind.API_KEY)
        return when (tokenResult) {
            is AppResult.Success -> fetchModels(profile, cached, now, tokenResult.value.reveal())
            is AppResult.Failure -> cachedOrFailure(cached, tokenResult)
        }
    }

    private suspend fun fetchModels(
        profile: ServerProfileEntity,
        cached: List<ModelCacheEntity>,
        now: Long,
        token: String
    ): AppResult<List<ModelItem>> {
        val credentialId = "profile-${profile.id}"
        return when (
            val created = factory.clientFor(
                baseUrl = profile.chatBaseUrl,
                credentialId = credentialId,
                authMode = profile.authMode.name,
                tokenProvider = AuthTokenProvider { token }
            )
        ) {
            is AppResult.Failure -> cachedOrFailure(cached, created)
            is AppResult.Success -> when (val fetched = runApi { created.value.models.list() }) {
                is AppResult.Failure -> cachedOrFailure(cached, fetched)
                is AppResult.Success -> persistFetched(profile, fetched.value.data, now)
            }
        }
    }

    private suspend fun persistFetched(
        profile: ServerProfileEntity,
        models: List<id.instrumen.core.network.dto.ModelDto>,
        now: Long
    ): AppResult<List<ModelItem>> {
        val defaultModelId = profile.defaultModel ?: models.firstOrNull()?.id
        if (profile.defaultModel == null && defaultModelId != null) {
            profileDao.upsert(profile.copy(defaultModel = defaultModelId, updatedAt = now))
        }
        val entities = models.map { model ->
            ModelCacheEntity(
                profileId = profile.id,
                modelId = model.id,
                objectType = model.objectType,
                ownedBy = model.ownedBy,
                createdServer = model.created,
                fetchedAt = now,
                isDefault = model.id == defaultModelId
            )
        }
        modelCacheRepository.replaceAll(profile.id, entities)
        return AppResult.Success(entities.map { it.toItem() })
    }

    override suspend fun selectDefault(
        profileId: String,
        modelId: String
    ): AppResult<Unit> {
        val profile = profileDao.getById(profileId) ?: return notFound()
        profileDao.upsert(profile.copy(defaultModel = modelId, updatedAt = clock.nowMillis()))
        modelCacheDao.setDefault(profileId, modelId)
        return AppResult.Success(Unit)
    }
}

private const val REFRESH_MIN_INTERVAL_MS = 5 * 60 * 1000L

private fun isWithinInterval(
    lastFetchedAt: Long?,
    now: Long
): Boolean = lastFetchedAt != null && now - lastFetchedAt < REFRESH_MIN_INTERVAL_MS

private fun cachedOrFailure(
    cached: List<ModelCacheEntity>,
    failure: AppResult.Failure
): AppResult<List<ModelItem>> =
    if (cached.isNotEmpty()) AppResult.Success(cached.map { it.toItem() }) else failure

private fun notFound(): AppResult.Failure = AppResult.Failure(
    AppError(kind = AppError.Kind.NOT_FOUND, message = "profil tidak ditemukan")
)

private fun ModelCacheEntity.toItem(): ModelItem = ModelItem(
    modelId = modelId,
    objectType = objectType,
    ownedBy = ownedBy,
    createdServer = createdServer,
    fetchedAt = fetchedAt,
    isDefault = isDefault
)
