package id.instrumen.features.domain

import id.instrumen.core.model.AppResult
import id.instrumen.core.model.AuthMode
import id.instrumen.core.model.CredentialStatus
import id.instrumen.core.model.HealthStatus
import kotlinx.coroutines.flow.Flow

/** Item profil untuk UI (`02` §3.1 dipetakan ke domain presentation). */
data class ProfileItem(
    val id: String,
    val name: String,
    val chatBaseUrl: String,
    val embedBaseUrl: String?,
    val authMode: AuthMode,
    val defaultModel: String?,
    val defaultEmbedModel: String?,
    val lastHealth: HealthStatus,
    val lastReadyModel: String?,
    val lastConnectedAt: Long?
)

/** Metadata kredensial untuk UI — tidak pernah membawa secret (`02` §3.2). */
data class CredentialItem(
    val id: String,
    val profileId: String,
    val label: String,
    val keyPrefix: String?,
    val status: CredentialStatus
)

/** Hasil tes koneksi publik (`/healthz` + `/readyz`). */
data class ConnectionHealth(
    val reachable: Boolean,
    val ready: Boolean,
    val readyModel: String? = null
)

/** Hasil uji key terhadap `GET /v1/models` (`01` §2.1). */
enum class KeyTestResult {
    /** 200 — key valid dan punya `models:read`. */
    OK,

    /** 403 — key valid tetapi hanya scope chat; tetap disimpan dengan peringatan. */
    CHAT_ONLY_SCOPE
}

/** Penyimpanan profil + metadata kredensial (implementasi di app/data). */
interface ProfileStore {
    fun observeProfiles(): Flow<List<ProfileItem>>
    fun observeActiveProfileId(): Flow<String?>
    fun observeCredentials(profileId: String): Flow<List<CredentialItem>>
    suspend fun createProfile(
        name: String,
        chatBaseUrl: String,
        embedBaseUrl: String?,
        authMode: AuthMode
    ): AppResult<ProfileItem>
    suspend fun deleteProfile(id: String): AppResult<Unit>
    suspend fun setActiveProfile(id: String): AppResult<Unit>
    suspend fun recordHealth(
        profileId: String,
        health: ConnectionHealth,
        connectedAt: Long?
    ): AppResult<Unit>
}

/** Uji jaringan mentah tanpa menyimpan apa pun (implementasi di app/data). */
interface ConnectionTester {
    suspend fun testConnection(chatBaseUrl: String): AppResult<ConnectionHealth>
    suspend fun testKey(
        chatBaseUrl: String,
        token: String
    ): AppResult<KeyTestResult>
}

/** Penyimpanan secret setelah uji key lolos (implementasi di app/data). */
interface CredentialSaver {
    suspend fun saveApiKey(
        profileId: String,
        secret: String
    ): AppResult<CredentialItem>

    suspend fun deleteCredential(id: String): AppResult<Unit>
}
