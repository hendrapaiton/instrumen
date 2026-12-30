package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.dao.ServerProfileDao
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.AuthMode
import id.instrumen.core.model.HealthStatus
import id.instrumen.core.network.BaseUrlValidator
import id.instrumen.features.domain.ConnectionHealth
import id.instrumen.features.domain.CredentialItem
import id.instrumen.features.domain.ProfileItem
import id.instrumen.features.domain.ProfileStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * Implementasi [ProfileStore]: profil di Room, profil aktif di DataStore,
 * dan penghapusan profil selalu membersihkan entri Keystore lebih dulu
 * lewat [CredentialRepository] (`02` §7.4 poin 4).
 */
class AppProfileStore(
    private val profileDao: ServerProfileDao,
    private val credentialRepository: CredentialRepository,
    private val settingsDataStore: SettingsDataStore,
    private val clock: Clock
) : ProfileStore {

    override fun observeProfiles(): Flow<List<ProfileItem>> =
        profileDao.observeAll().map { list -> list.map { it.toItem() } }

    override fun observeActiveProfileId(): Flow<String?> =
        settingsDataStore.settings.map { it.activeProfileId }

    override fun observeCredentials(profileId: String): Flow<List<CredentialItem>> =
        credentialRepository.observeForProfile(profileId).map { list ->
            list.map { entity ->
                CredentialItem(
                    id = entity.id,
                    profileId = entity.profileId,
                    label = entity.label,
                    keyPrefix = entity.keyPrefix,
                    status = entity.status
                )
            }
        }

    override suspend fun createProfile(
        name: String,
        chatBaseUrl: String,
        embedBaseUrl: String?,
        authMode: AuthMode
    ): AppResult<ProfileItem> {
        if (name.isBlank()) return validation("Nama profil wajib diisi")
        val chat = when (val result = BaseUrlValidator.validate(chatBaseUrl)) {
            is AppResult.Success -> result.value.trimEnd('/')
            is AppResult.Failure -> return result
        }
        val embed = when {
            embedBaseUrl.isNullOrBlank() -> null
            else -> when (val result = BaseUrlValidator.validate(embedBaseUrl)) {
                is AppResult.Success -> result.value.trimEnd('/')
                is AppResult.Failure -> return result
            }
        }
        val now = clock.nowMillis()
        val entity = ServerProfileEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            chatBaseUrl = chat,
            embedBaseUrl = embed,
            authMode = authMode,
            createdAt = now,
            updatedAt = now
        )
        profileDao.upsert(entity)
        settingsDataStore.setActiveProfileId(entity.id)
        return AppResult.Success(entity.toItem())
    }

    override suspend fun deleteProfile(id: String): AppResult<Unit> {
        val existing = profileDao.getById(id)
            ?: return AppResult.Success(Unit)
        credentialRepository.deleteAllForProfile(id)
        profileDao.delete(existing)
        if (settingsDataStore.settings.first().activeProfileId == id) {
            settingsDataStore.setActiveProfileId(null)
        }
        return AppResult.Success(Unit)
    }

    override suspend fun setActiveProfile(id: String): AppResult<Unit> {
        if (profileDao.getById(id) == null) {
            return AppResult.Failure(
                AppError(kind = AppError.Kind.NOT_FOUND, message = "profil tidak ditemukan")
            )
        }
        settingsDataStore.setActiveProfileId(id)
        return AppResult.Success(Unit)
    }

    override suspend fun recordHealth(
        profileId: String,
        health: ConnectionHealth,
        connectedAt: Long?
    ): AppResult<Unit> {
        val status = when {
            !health.reachable -> HealthStatus.UNREACHABLE
            health.ready -> HealthStatus.OK
            else -> HealthStatus.DEGRADED
        }
        profileDao.updateHealth(
            id = profileId,
            health = status,
            readyModel = health.readyModel,
            connectedAt = if (health.reachable) connectedAt else null,
            updatedAt = clock.nowMillis()
        )
        return AppResult.Success(Unit)
    }

    private fun ServerProfileEntity.toItem(): ProfileItem = ProfileItem(
        id = id,
        name = name,
        chatBaseUrl = chatBaseUrl,
        embedBaseUrl = embedBaseUrl,
        authMode = authMode,
        defaultModel = defaultModel,
        defaultEmbedModel = defaultEmbedModel,
        lastHealth = lastHealth,
        lastReadyModel = lastReadyModel,
        lastConnectedAt = lastConnectedAt
    )

    private fun validation(message: String): AppResult.Failure = AppResult.Failure(
        AppError(kind = AppError.Kind.VALIDATION, message = message)
    )
}
