package id.instrumen.core.common

/**
 * Pemetaan storageKey kredensial ke nama file entri — satu sumber kebenaran
 * yang dipakai penyimpanan Keystore (`core:datastore`) dan perhitungan file
 * yatim pada retensi (`core:domain`).
 */
object CredentialFileNames {

    private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")

    /** Nama file entri untuk [storageKey] (dengan ekstensi `.bin`). */
    fun fileNameFor(storageKey: String): String = sanitize(storageKey) + FILE_EXTENSION

    /** Sanitasi storageKey menjadi komponen nama file yang aman. */
    fun sanitize(storageKey: String): String = storageKey.replace(UNSAFE_CHARS, "_")

    const val FILE_EXTENSION = ".bin"
}
