package id.instrumen.android.p2

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import id.instrumen.android.data.CredentialRepository
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.datastore.security.CredentialProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.koin.core.context.GlobalContext

class SettingsAndKoinInstrumentedTest {

    @Test
    fun settingsDataStoreRoundtripDefaultsAndWrites() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsDataStore(context)
        val initial = settings.settings.first()
        assertEquals(true, initial.defaultStream)
        assertEquals(90, initial.usageRetentionDays)
        assertEquals("system", initial.themeMode)

        settings.setActiveProfileId("prof-test")
        settings.setThemeMode("dark")
        settings.setSaveEmbeddingHistory(true)
        settings.setUsageRetentionDays(30)
        val updated = settings.settings.first()
        assertEquals("prof-test", updated.activeProfileId)
        assertEquals("dark", updated.themeMode)
        assertEquals(true, updated.saveEmbeddingHistory)
        assertEquals(30, updated.usageRetentionDays)

        settings.setActiveProfileId(null)
        settings.setThemeMode("system")
        settings.setSaveEmbeddingHistory(false)
        settings.setUsageRetentionDays(90)
    }

    /**
     * Graf Koin produksi (dijalankan InstrumenApplication.onCreate pada
     * proses test) ter-resolve: database, storage, provider, repository.
     */
    @Test
    fun koinGraphResolvesDatabaseStorageAndRepositories() {
        val koin = GlobalContext.get()
        assertNotNull(koin.get<AppDatabase>())
        assertNotNull(koin.get<SettingsDataStore>())
        assertNotNull(koin.get<CredentialProvider>())
        assertNotNull(koin.get<CredentialRepository>())
        assertNotNull(koin.get<id.instrumen.core.database.repository.ModelCacheRepository>())
        assertNotNull(koin.get<id.instrumen.core.database.repository.MessageFinalizer>())
    }
}
