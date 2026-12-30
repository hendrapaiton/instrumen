package id.instrumen.features.domain

import id.instrumen.core.common.Clock
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult

/** Hasil tambah key yang berhasil disimpan. */
data class AddKeyOutcome(
    val credential: CredentialItem,
    val chatOnlyScope: Boolean
)

/**
 * Tes koneksi profil: `/healthz` + `/readyz` (`01` §6.1–6.2), lalu catat
 * kesehatan terakhir ke profil. Kegagalan jaringan dicatat `UNREACHABLE`
 * dan tetap dikembalikan sebagai Failure untuk ditampilkan UI.
 */
class TestConnectionUseCase(
    private val tester: ConnectionTester,
    private val profileStore: ProfileStore,
    private val clock: Clock
) {
    suspend operator fun invoke(profile: ProfileItem): AppResult<ConnectionHealth> {
        val result = tester.testConnection(profile.chatBaseUrl)
        val health = when (result) {
            is AppResult.Success -> result.value
            is AppResult.Failure -> ConnectionHealth(reachable = false, ready = false)
        }
        profileStore.recordHealth(profile.id, health, clock.nowMillis())
        return result
    }
}

/** Muat model dari cache Room; refresh jaringan hanya bila diizinkan store. */
class LoadModelsUseCase(private val modelsStore: ModelsStore) {
    suspend operator fun invoke(
        profileId: String,
        force: Boolean = false
    ): AppResult<List<ModelItem>> = modelsStore.refreshModels(profileId, force)
}

/**
 * Tambah API key (`02` §7.4): trim → validasi regex lokal → uji
 * `GET /v1/models` TANPA menyimpan → simpan hanya bila 200 atau 403
 * (scope chat saja, dengan peringatan). 401 tidak pernah menyimpan.
 */
class AddApiKeyUseCase(
    private val tester: ConnectionTester,
    private val saver: CredentialSaver
) {
    suspend operator fun invoke(
        profile: ProfileItem,
        rawKey: String
    ): AppResult<AddKeyOutcome> {
        val key = rawKey.trim()
        if (!KEY_REGEX.matches(key)) {
            return AppResult.Failure(
                AppError(
                    kind = AppError.Kind.VALIDATION,
                    message = "Format API key tidak valid",
                    errorCode = "invalid_key_format"
                )
            )
        }
        return when (val test = tester.testKey(profile.chatBaseUrl, key)) {
            is AppResult.Failure -> test
            is AppResult.Success -> when (val saved = saver.saveApiKey(profile.id, key)) {
                is AppResult.Failure -> saved
                is AppResult.Success -> AppResult.Success(
                    AddKeyOutcome(
                        credential = saved.value,
                        chatOnlyScope = test.value == KeyTestResult.CHAT_ONLY_SCOPE
                    )
                )
            }
        }
    }

    companion object {
        val KEY_REGEX = Regex("^llm_(dev|test|live)_[0-9a-f]{8}\\.[A-Za-z0-9]{43}$")
    }
}

/** Hapus profil beserta kredensial/Keystore-nya (urutan di implementasi store). */
class DeleteProfileUseCase(private val profileStore: ProfileStore) {
    suspend operator fun invoke(profileId: String): AppResult<Unit> =
        profileStore.deleteProfile(profileId)
}
