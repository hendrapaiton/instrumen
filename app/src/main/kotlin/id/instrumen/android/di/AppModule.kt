package id.instrumen.android.di

import id.instrumen.android.data.ApiConnectionTester
import id.instrumen.android.data.AppChatRepository
import id.instrumen.android.data.AppCredentialSaver
import id.instrumen.android.data.AppModelsStore
import id.instrumen.android.data.AppPlaygroundRepository
import id.instrumen.android.data.AppProfileStore
import id.instrumen.android.data.AppSettingsStore
import id.instrumen.android.data.CredentialRepository
import id.instrumen.android.data.GenerationCoordinator
import id.instrumen.android.data.GenerationDeps
import id.instrumen.android.data.QuotaRecorder
import id.instrumen.android.data.RetentionExecutor
import id.instrumen.core.common.Clock
import id.instrumen.core.datastore.security.CredentialMetadataLookup
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.datastore.security.CredentialRef
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.features.domain.AddApiKeyUseCase
import id.instrumen.features.domain.ChatRepository
import id.instrumen.features.domain.ConnectionTester
import id.instrumen.features.domain.CredentialSaver
import id.instrumen.features.domain.DeleteProfileUseCase
import id.instrumen.features.domain.GenerationController
import id.instrumen.features.domain.LoadModelsUseCase
import id.instrumen.features.domain.ModelsStore
import id.instrumen.features.domain.PlaygroundRepository
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.SettingsStore
import id.instrumen.features.domain.TestConnectionUseCase
import id.instrumen.features.presentation.ChatViewModel
import id.instrumen.features.presentation.ConnectionsViewModel
import id.instrumen.features.presentation.ModelsViewModel
import id.instrumen.features.presentation.PlaygroundViewModel
import id.instrumen.features.presentation.SettingsViewModel
import org.koin.androidx.viewmodel.dsl.viewModel
import org.koin.dsl.module

/**
 * Modul komposisi root aplikasi. `repositoryModule` mengikat repository
 * lintas modul (metadata Room + secret Keystore) dan lookup kredensial
 * untuk [CredentialProvider] (`02` §8).
 */
val appModule = module {
    // Scope aplikasi untuk GenerationCoordinator: stream tetap berjalan
    // melewati rotasi/navigasi (02 §5.2); hidup mengikuti proses aplikasi.
    single<kotlinx.coroutines.CoroutineScope> {
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
        )
    }
}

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
    single { QuotaRecorder(get(), get(), get()) }
    single {
        val recorder = get<QuotaRecorder>()
        ApiClientFactory(onQuotaSnapshot = recorder::onSnapshot)
    }
    single<ChatRepository> {
        AppChatRepository(get(), get(), get(), get())
    }
    single {
        GenerationDeps(
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get()
        )
    }
    single<GenerationController> {
        GenerationCoordinator(get())
    }
    single<ProfileStore> { AppProfileStore(get(), get(), get(), get()) }
    single<ConnectionTester> { ApiConnectionTester(get()) }
    single<CredentialSaver> { AppCredentialSaver(get()) }
    single<ModelsStore> { AppModelsStore(get(), get(), get(), get(), get(), get()) }
    single<RetentionExecutor> {
        RetentionExecutor(get(), get(), get(), get(), get())
    }
    single<SettingsStore> { AppSettingsStore(get(), get()) }
    single<PlaygroundRepository> {
        AppPlaygroundRepository(get(), get(), get(), get(), get())
    }
    single { TestConnectionUseCase(get(), get(), get()) }
    single { LoadModelsUseCase(get()) }
    single { AddApiKeyUseCase(get(), get()) }
    single { DeleteProfileUseCase(get()) }
    viewModel { ConnectionsViewModel(get(), get(), get(), get(), get()) }
    viewModel { ChatViewModel(get(), get(), get()) }
    viewModel { ModelsViewModel(get(), get(), get()) }
    viewModel { SettingsViewModel(get(), get()) }
    viewModel { PlaygroundViewModel(get(), get(), get()) }
}
