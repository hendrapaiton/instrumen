package id.instrumen.android.p7

import id.instrumen.android.data.RetentionExecutor
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.features.domain.ChatRepository
import id.instrumen.features.domain.GenerationController
import id.instrumen.features.domain.PlaygroundRepository
import id.instrumen.features.domain.ProfileStore
import id.instrumen.features.domain.SettingsStore
import id.instrumen.features.presentation.ChatViewModel
import id.instrumen.features.presentation.ConnectionsViewModel
import id.instrumen.features.presentation.ModelsViewModel
import id.instrumen.features.presentation.PlaygroundViewModel
import id.instrumen.features.presentation.SettingsViewModel
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.koin.core.context.GlobalContext

/**
 * Bukti gerbang P7: seluruh graf Koin produksi ter-resolve (setiap binding
 * kunci dapat dibuat) — setara verify() untuk graf aplikasi nyata.
 */
class KoinGraphInstrumentedTest {

    @Test
    fun productionGraphResolves() {
        val koin = GlobalContext.get()
        assertNotNull(koin.get<AppDatabase>())
        assertNotNull(koin.get<CredentialProvider>())
        assertNotNull(koin.get<ChatRepository>())
        assertNotNull(koin.get<GenerationController>())
        assertNotNull(koin.get<PlaygroundRepository>())
        assertNotNull(koin.get<RetentionExecutor>())
        assertNotNull(koin.get<SettingsStore>())
        assertNotNull(koin.get<ProfileStore>())
        assertNotNull(koin.get<ChatViewModel>())
        assertNotNull(koin.get<ConnectionsViewModel>())
        assertNotNull(koin.get<ModelsViewModel>())
        assertNotNull(koin.get<SettingsViewModel>())
        assertNotNull(koin.get<PlaygroundViewModel>())
    }
}
