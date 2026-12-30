package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.dao.ModelCacheDao
import id.instrumen.core.database.dao.ServerProfileDao
import id.instrumen.core.database.entity.ModelCacheEntity
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.core.network.AuthTokenProvider
import id.instrumen.core.network.runApi
import id.instrumen.core.database.repository.ModelCacheRepository
import id.instrumen.features.domain.ModelItem
import id.instrumen.features.domain.ModelsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Cache model Room dengan refresh hemat kuota (`01` §3 poin 6, `02` §3.3):
 * tanpa `force`, refresh jaringan dilewati bila cache lebih baru dari
 * 5 menit. Token dibaca dari [CredentialProvider] (sudah ter-cache memori).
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
        val profile = profileDao.getById(profileId)
            ?: return AppResult.Failure(
                AppError(kind = AppError.Kind.NOT_FOUND, message = "profil tidak ditemukan")
            )
        val now = clock.nowMillis()
        val cached = modelCacheDao.getModels(profileId)
        val lastFetchedAt = cached.maxOfOrNull { it.fetchedAt }
        if (!force && cached.isNotEmpty() && lastFetchedAt != null && now - lastFetchedAt < REFRESH_MIN_INTERVAL_MS) {
            return AppResult.Success(cached.map { it.toItem() })
        }

        val tokenResult = credentialProvider.tokenFor(profileId, CredentialKind.API_KEY)
        val token = when (tokenResult) {
            is AppResult.Success -> tokenResult.value.reveal()
            is AppResult.Failure -> return if (cached.isNotEmpty()) {
                AppResult.Success(cached.map { it.toItem() })
            } else {
                tokenResult
            }
        }

        val credentialId = "profile-$profileId"
        val clients = when (
            val created = factory.clientFor(
                baseUrl = profile.chatBaseUrl,
                credentialId = credentialId,
                authMode = profile.authMode.name,
                tokenProvider = AuthTokenProvider { token }
            )
        ) {
            is AppResult.Success -> created.value
            is AppResult.Failure -> return created
        }
        return when (val fetched = runApi { clients.models.list() }) {
            is AppResult.Failure -> if (cached.isNotEmpty()) {
                AppResult.Success(cached.map { it.toItem() })
            } else {
                fetched
            }
            is AppResult.Success -> {
                val defaultModelId = profile.defaultModel ?: fetched.value.data.firstOrNull()?.id
                if (profile.defaultModel == null && defaultModelId != null) {
                    profileDao.upsert(profile.copy(defaultModel = defaultModelId, updatedAt = now))
                }
                val entities = fetched.value.data.map { model ->
                    ModelCacheEntity(
                        profileId = profileId,
                        modelId = model.id,
                        objectType = model.objectType,
                        ownedBy = model.ownedBy,
                        createdServer = model.created,
                        fetchedAt = now,
                        isDefault = model.id == defaultModelId
                    )
                }
                modelCacheRepository.replaceAll(profileId, entities)
                AppResult.Success(entities.map { it.toItem() })
            }
        }
    }

    override suspend fun selectDefault(
        profileId: String,
        modelId: String
    ): AppResult<Unit> {
        val profile = profileDao.getById(profileId)
            ?: return AppResult.Failure(
                AppError(kind = AppError.Kind.NOT_FOUND, message = "profil tidak ditemukan")
            )
        profileDao.upsert(profile.copy(defaultModel = modelId, updatedAt = clock.nowMillis()))
        modelCacheDao.setDefault(profileId, modelId)
        return AppResult.Success(Unit)
    }

    private fun ModelCacheEntity.toItem(): ModelItem = ModelItem(
        modelId = modelId,
        objectType = objectType,
        ownedBy = ownedBy,
        createdServer = createdServer,
        fetchedAt = fetchedAt,
        isDefault = isDefault
    )

    private companion object {
        const val REFRESH_MIN_INTERVAL_MS = 5 * 60 * 1000L
    }
}
