package id.instrumen.features.domain

import id.instrumen.core.common.CredentialFileNames

/** Rencana pembersihan satu run retensi (cutoff epoch millis; null = jenis itu dilewati). */
data class RetentionPlan(
    val responseCutoffMillis: Long,
    val usageCutoffMillis: Long,
    val embeddingCutoffMillis: Long?,
    val completionCutoffMillis: Long?
)

/** Kebijakan retensi murni (`02` §9.2): cutoff dihitung dari hari retensi Settings. */
object RetentionPolicy {

    private const val MILLIS_PER_DAY = 86_400_000L

    fun plan(
        nowMillis: Long,
        usageRetentionDays: Int,
        responseRetentionDays: Int,
        embeddingHistoryEnabled: Boolean,
        completionHistoryEnabled: Boolean
    ): RetentionPlan {
        val usageCutoff = nowMillis - usageRetentionDays * MILLIS_PER_DAY
        val responseCutoff = nowMillis - responseRetentionDays * MILLIS_PER_DAY
        return RetentionPlan(
            responseCutoffMillis = responseCutoff,
            usageCutoffMillis = usageCutoff,
            embeddingCutoffMillis = if (embeddingHistoryEnabled) usageCutoff else null,
            completionCutoffMillis = if (completionHistoryEnabled) usageCutoff else null
        )
    }
}

/**
 * File kredensial yatim: file `.bin` di direktori penyimpanan yang storageKey-nya
 * tidak ada di baris `credentials`. Perbandingan memakai nama file tersanitasi
 * yang persis sama dengan yang ditulis `KeystoreCredentialStore`.
 */
fun orphanCredentialFiles(
    fileNames: List<String>,
    storageKeys: Collection<String>
): List<String> {
    val known = storageKeys.map { CredentialFileNames.fileNameFor(it) }.toSet()
    return fileNames.filter { it.endsWith(CredentialFileNames.FILE_EXTENSION) && it !in known }
}
