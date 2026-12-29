package id.otodidak.android

import android.app.Application
import id.otodidak.android.di.appModule
import id.otodidak.core.common.di.coreCommonModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class OtodidakApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@OtodidakApplication)
            modules(coreCommonModule, appModule)
        }
    }
}
