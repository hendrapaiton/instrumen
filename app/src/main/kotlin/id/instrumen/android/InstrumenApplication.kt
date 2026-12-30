package id.instrumen.android

import android.app.Application
import id.instrumen.android.di.appModule
import id.instrumen.core.common.di.coreCommonModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class InstrumenApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@InstrumenApplication)
            modules(coreCommonModule, appModule)
        }
    }
}
