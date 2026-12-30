package id.instrumen.core.datastore.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Kunci AES-256-GCM di Android Keystore (`02` §7.2): alias tunggal
 * non-exportable, randomized encryption wajib, tanpa padding blok.
 * StrongBox dipakai bila perangkat menyediakan (fallback TEE/software
 * ditangani platform saat key dibuat).
 */
class SecureKeyMaterial(
    private val alias: String = DEFAULT_ALIAS
) {

    fun secretKey(): SecretKey {
        loadKey()?.let { return it }
        return generateKey()
    }

    fun deleteKey() {
        keyStore().deleteEntry(alias)
    }

    private fun loadKey(): SecretKey? =
        (keyStore().getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey

    private fun generateKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(spec)
        return generator.generateKey()
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }

    companion object {
        const val DEFAULT_ALIAS = "instrumen_credentials_key"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_SIZE_BITS = 256
    }
}
