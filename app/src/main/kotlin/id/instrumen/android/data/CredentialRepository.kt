package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.dao.CredentialDao
import id.instrumen.core.database.entity.CredentialEntity
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.datastore.security.CredentialSecretStore
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.CredentialStatus
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Repository kredensial (`02` §4, §7.4): satu-satunya jalur tulis secret.
 * Metadata masuk Room TANPA secret; secret hanya masuk
 * [CredentialSecretStore]. Satu `ACTIVE` per (profil, kind) ditegakkan di
 * transaksi repository ini dengan menonaktifkan kandidat lama.
 */
class CredentialRepository(
    private val dao: CredentialDao,
    private val store: CredentialSecretStore,
    private val provider: CredentialProvider,
    private val clock: Clock
) {

    fun observeForProfile(profileId: String): Flow<List<CredentialEntity>> =
        dao.observeForProfile(profileId)

    suspend fun getById(id: String): CredentialEntity? = dao.getById(id)

    suspend fun saveNew(
        profileId: String,
        kind: CredentialKind,
        label: String,
        keyPrefix: String?,
        secret: String,
        tokenExpiresAt: Long? = null
    ): CredentialEntity {
        val now = clock.nowMillis()
        val id = UUID.randomUUID().toString()
        val entity = CredentialEntity(
            id = id,
            profileId = profileId,
            kind = kind,
            label = label,
            keyPrefix = keyPrefix,
            status = CredentialStatus.ACTIVE,
            storageKey = id,
            tokenExpiresAt = tokenExpiresAt,
            createdAt = now,
            updatedAt = now
        )
        dao.getForProfile(profileId)
            .filter { it.kind == kind && it.status == CredentialStatus.ACTIVE }
            .forEach { previous ->
                dao.updateStatus(previous.id, CredentialStatus.EXPIRED, now)
                provider.invalidate(previous.id)
            }
        store.save(storageKey = entity.storageKey, credentialId = id, profileId = profileId, secret = secret)
        dao.upsert(entity)
        provider.invalidate(id)
        return entity
    }

    /** Tandai INVALID (mis. 401/decrypt gagal) tanpa menghapus secret (§7.4). */
    suspend fun markInvalid(id: String) {
        dao.updateStatus(id, CredentialStatus.INVALID, clock.nowMillis())
        provider.invalidate(id)
    }

    /** Hapus entri Keystore DULU, lalu baris metadata (§7.2). */
    suspend fun delete(id: String) {
        val existing = dao.getById(id) ?: return
        store.delete(existing.storageKey)
        dao.deleteById(id)
        provider.invalidate(id)
    }

    /** Hapus semua kredensial milik profil beserta entri Keystore-nya. */
    suspend fun deleteAllForProfile(profileId: String) {
        dao.getForProfile(profileId).forEach { delete(it.id) }
    }
}
