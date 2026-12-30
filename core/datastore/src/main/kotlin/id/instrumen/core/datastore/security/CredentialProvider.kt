package id.instrumen.core.datastore.security

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.CredentialStatus
import java.util.concurrent.ConcurrentHashMap

/** Referensi metadata kredensial non-rahasia untuk [CredentialProvider]. */
data class CredentialRef(
    val id: String,
    val profileId: String,
    val storageKey: String,
    val kind: CredentialKind,
    val status: CredentialStatus
)

/**
 * Lookup metadata dari Room (diimplementasikan composition root dari
 * `CredentialDao`). Mengembalikan kandidat terbaru untuk (profil, kind);
 * keputusan ACTIVE dilakukan provider.
 */
fun interface CredentialMetadataLookup {
    suspend fun lookup(
        profileId: String,
        kind: CredentialKind
    ): CredentialRef?
}

/**
 * Membaca kredensial aktif untuk request (`02` §7.1/§8): menolak status
 * non-`ACTIVE`, me-decode lewat [CredentialSecretStore] dengan AAD
 * (credentialId, profileId), dan meng-cache secret di memori per
 * credentialId agar interceptor tidak memanggil DB/Keystore per request.
 * Kegagalan dekripsi dilaporkan sebagai `decrypt_failed` — pemanggil
 * menandai credential `INVALID` dan meminta input ulang.
 */
class CredentialProvider(
    private val store: CredentialSecretStore,
    private val lookup: CredentialMetadataLookup
) {
    private val cache = ConcurrentHashMap<String, RedactedSecret>()

    suspend fun tokenFor(
        profileId: String,
        kind: CredentialKind
    ): AppResult<RedactedSecret> {
        val ref = lookup.lookup(profileId, kind)
            ?: return failure("missing_credential", "credential tidak ditemukan")
        if (ref.status != CredentialStatus.ACTIVE) {
            return failure("credential_not_active", "credential tidak aktif")
        }
        cache[ref.id]?.let { return AppResult.Success(it) }
        val secret = store.load(ref.storageKey, ref.id, ref.profileId)
            ?: return failure("decrypt_failed", "credential tidak dapat dibaca")
        val redacted = RedactedSecret(secret)
        cache[ref.id] = redacted
        return AppResult.Success(redacted)
    }

    /** Baca cache sinkron untuk interceptor OkHttp (tanpa IO/DB). */
    fun cachedToken(credentialId: String): RedactedSecret? = cache[credentialId]

    fun invalidate(credentialId: String) {
        cache.remove(credentialId)
    }

    fun clearCache() {
        cache.clear()
    }

    private fun failure(
        code: String,
        message: String
    ): AppResult.Failure = AppResult.Failure(
        AppError(kind = AppError.Kind.CREDENTIALS, message = message, errorCode = code)
    )
}
