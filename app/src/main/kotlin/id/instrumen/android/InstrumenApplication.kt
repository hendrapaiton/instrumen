package id.instrumen.android

import android.app.Application
import id.instrumen.android.di.appModule
import id.instrumen.android.di.repositoryModule
import id.instrumen.core.common.di.coreCommonModule
import id.instrumen.core.database.di.databaseModule
import id.instrumen.core.datastore.di.storageModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

class InstrumenApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Idempotent: beberapa runner instrumented (apksim) memanggil
        // onCreate berulang dalam satu proses; Koin kedua akan throw.
        if (GlobalContext.getOrNull() == null) {
            startKoin {
                androidContext(this@InstrumenApplication)
                modules(coreCommonModule, databaseModule, storageModule, repositoryModule, appModule)
            }
            // Recovery startup: pesan STREAMING/PENDING tertinggal (process
            // death) menjadi INTERRUPTED tanpa resume/retry otomatis (02 §5.2).
            runCatching {
                GlobalContext.get().get<id.instrumen.features.domain.GenerationController>()
                    .recoverInterrupted()
            }
            // Retensi harian (02 §9.2): WorkManager periodic, tanpa jaringan.
            runCatching {
                id.instrumen.android.work.RetentionWorker.enqueue(this@InstrumenApplication)
            }
        }
    }
}
