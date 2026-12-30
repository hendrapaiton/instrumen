package id.instrumen.android.data

import id.instrumen.core.common.Clock
import id.instrumen.core.database.dao.QuotaSnapshotDao
import id.instrumen.core.database.entity.QuotaSnapshotEntity
import id.instrumen.core.network.QuotaSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Meneruskan header kuota dari `QuotaHeaderInterceptor` ke Room secara
 * non-blocking (`02` §5.2, §8): konteks profil/kredensial dipasang
 * coordinator sebelum request; snapshot yang gagal FK (kredensial tak
 * dikenal) diabaikan diam-diam agar tidak menggagalkan generasi.
 */
class QuotaRecorder(
    private val dao: QuotaSnapshotDao,
    private val clock: Clock,
    private val scope: CoroutineScope
) {
    @Volatile
    private var profileId: String? = null

    @Volatile
    private var credentialId: String? = null

    fun setContext(
        profileId: String,
        credentialId: String?
    ) {
        this.profileId = profileId
        this.credentialId = credentialId
    }

    fun onSnapshot(snapshot: QuotaSnapshot) {
        val profile = profileId ?: return
        val credential = credentialId ?: return
        scope.launch {
            runCatching {
                dao.upsert(
                    QuotaSnapshotEntity(
                        profileId = profile,
                        credentialId = credential,
                        remainingRequests = snapshot.remainingRequests,
                        resetAfterSecs = snapshot.resetSeconds,
                        retryAfterSecs = snapshot.retryAfterSeconds,
                        capturedAt = clock.nowMillis(),
                        estimated = false
                    )
                )
            }
        }
    }
}
