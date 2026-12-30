package id.instrumen.android.di

import id.instrumen.android.data.CredentialRepository
import id.instrumen.core.common.Clock
import id.instrumen.core.datastore.security.CredentialMetadataLookup
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.datastore.security.CredentialRef
import org.koin.dsl.module

/**
 * Modul komposisi root aplikasi. `repositoryModule` mengikat repository
 * lintas modul (metadata Room + secret Keystore) dan lookup kredensial
 * untuk [CredentialProvider] (`02` §8).
 */
val appModule = module { }

val repositoryModule = module {
    single<CredentialMetadataLookup> {
        CredentialMetadataLookup { profileId, kind ->
            get<id.instrumen.core.database.dao.CredentialDao>()
                .getLatestForProfileKind(profileId, kind)
                ?.let { entity ->
                    CredentialRef(
                        id = entity.id,
                        profileId = entity.profileId,
                        storageKey = entity.storageKey,
                        kind = entity.kind,
                        status = entity.status
                    )
                }
        }
    }
    single { CredentialProvider(store = get(), lookup = get()) }
    single {
        CredentialRepository(
            dao = get(),
            store = get(),
            provider = get(),
            clock = get<Clock>()
        )
    }
}
