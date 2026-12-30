package id.instrumen.android.data

import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.features.domain.CredentialItem
import id.instrumen.features.domain.CredentialSaver

/** Simpan API key teruji ke Keystore via [CredentialRepository]. */
class AppCredentialSaver(
    private val credentialRepository: CredentialRepository
) : CredentialSaver {

    override suspend fun saveApiKey(
        profileId: String,
        secret: String
    ): AppResult<CredentialItem> {
        val saved = credentialRepository.saveNew(
            NewCredential(
                profileId = profileId,
                kind = CredentialKind.API_KEY,
                label = "API key",
                keyPrefix = secret.substringBefore("."),
                secret = secret
            )
        )
        return AppResult.Success(saved.toItem())
    }

    override suspend fun deleteCredential(id: String): AppResult<Unit> {
        credentialRepository.delete(id)
        return AppResult.Success(Unit)
    }

    private fun id.instrumen.core.database.entity.CredentialEntity.toItem() = CredentialItem(
        id = id,
        profileId = profileId,
        label = label,
        keyPrefix = keyPrefix,
        status = status
    )
}
