package id.instrumen.core.datastore.security

import android.content.Context
import id.instrumen.core.common.CredentialFileNames
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * Implementasi [CredentialSecretStore] berbasis Android Keystore (`02` §7.2):
 * satu file privat per entri berisi `IV(12) || ciphertext` AES-256-GCM,
 * dengan AAD = `credentialId || profileId` (UTF-8) agar ciphertext tidak
 * dapat dipindah antar-entri/profil. Bukan Room, bukan DataStore biasa,
 * dan ikut ter-exclude dari backup aplikasi.
 */
class KeystoreCredentialStore(
    context: Context,
    private val keyMaterial: SecureKeyMaterial = SecureKeyMaterial()
) : CredentialSecretStore {

    private val directory: File = File(context.filesDir, DIRECTORY_NAME).apply { mkdirs() }

    override fun save(
        storageKey: String,
        credentialId: String,
        profileId: String,
        secret: String
    ) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyMaterial.secretKey())
        cipher.updateAAD(aad(credentialId, profileId))
        val combined = cipher.iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        entryFile(storageKey).writeBytes(combined)
    }

    override fun load(
        storageKey: String,
        credentialId: String,
        profileId: String
    ): String? {
        val file = entryFile(storageKey)
        if (!file.exists()) return null
        return try {
            val combined = file.readBytes()
            if (combined.size <= IV_LENGTH_BYTES) {
                null
            } else {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
                val ciphertext = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    keyMaterial.secretKey(),
                    GCMParameterSpec(GCM_TAG_BITS, iv)
                )
                cipher.updateAAD(aad(credentialId, profileId))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            }
        } catch (ignored: Exception) {
            // AAD salah / kunci hilang / ciphertext rusak -> dianggap tidak ada.
            null
        }
    }

    override fun delete(storageKey: String) {
        entryFile(storageKey).delete()
    }

    override fun deleteEntryFile(fileName: String): Boolean = runCatching {
        val target = File(directory, fileName)
        val canonicalDir = directory.canonicalFile
        val canonicalTarget = target.canonicalFile
        // Hanya entri anak langsung di dalam direktori kredensial yang boleh dihapus.
        // Hapus entri direktori asli (bukan hasil canonical) agar symlink tetap aman.
        canonicalTarget.parentFile == canonicalDir && target.isFile && target.delete()
    }.getOrDefault(false)

    override fun listEntryFiles(): List<String> =
        directory.listFiles()?.map { it.name } ?: emptyList()

    override fun deleteAllEntries() {
        directory.listFiles()?.forEach { it.delete() }
    }

    private fun entryFile(storageKey: String): File =
        File(directory, CredentialFileNames.fileNameFor(storageKey))

    private fun aad(
        credentialId: String,
        profileId: String
    ): ByteArray = (credentialId + profileId).toByteArray(Charsets.UTF_8)

    private companion object {
        const val DIRECTORY_NAME = "credentials"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH_BYTES = 12
        const val GCM_TAG_BITS = 128
    }
}
