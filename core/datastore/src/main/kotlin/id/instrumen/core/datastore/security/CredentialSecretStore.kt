package id.instrumen.core.datastore.security

/**
 * Penyimpanan ciphertext kredensial per entri (`02` §7.2). Plaintext hanya
 * berada di memori sesaat; yang tersimpan di disk selalu ciphertext AES-GCM.
 * [CredentialProvider] bergantung pada interface ini agar logikanya dapat
 * diuji unit tanpa Android Keystore.
 */
interface CredentialSecretStore {

    fun save(
        storageKey: String,
        credentialId: String,
        profileId: String,
        secret: String
    )

    /** Null bila entri hilang atau dekripsi/AAD gagal. */
    fun load(
        storageKey: String,
        credentialId: String,
        profileId: String
    ): String?

    fun delete(storageKey: String)

    /** Nama file entri yang ada di direktori penyimpanan (untuk pembersihan yatim). */
    fun listEntryFiles(): List<String>

    /**
     * Hapus satu file berdasarkan [fileName] persis seperti yang dikembalikan
     * [listEntryFiles] (tanpa sanitasi ulang). Mengembalikan true bila file
     * benar-benar ada dan terhapus. Implementasi wajib menolak nama yang
     * merujuk ke luar direktori penyimpanan (path traversal).
     */
    fun deleteEntryFile(fileName: String): Boolean

    /** Hapus semua entri (untuk hapus-semua-data). */
    fun deleteAllEntries()
}

/**
 * Secret yang tidak pernah bocor lewat representasi teks:
 * `toString()` selalu `"***"`. Akses plaintext hanya via [reveal] pada
 * titik konsumsi sesaat (mis. header Authorization).
 */
class RedactedSecret(private val value: String) {

    fun reveal(): String = value

    override fun toString(): String = "***"
}
