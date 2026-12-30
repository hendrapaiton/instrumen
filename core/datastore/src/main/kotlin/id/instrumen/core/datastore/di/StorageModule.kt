package id.instrumen.core.datastore.di

import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.CredentialSecretStore
import id.instrumen.core.datastore.security.KeystoreCredentialStore
import id.instrumen.core.datastore.security.SecureKeyMaterial
import org.koin.dsl.module

/**
 * Binding storage (`02` §8 storageModule). `CredentialProvider` diikat di
 * composition root karena lookup metadata-nya berasal dari Room
 * (`CredentialDao` di core:database) — lihat repositoryModule di app.
 */
val storageModule = module {
    single { SecureKeyMaterial() }
    single<CredentialSecretStore> { KeystoreCredentialStore(get(), get()) }
    single { SettingsDataStore(get()) }
}
