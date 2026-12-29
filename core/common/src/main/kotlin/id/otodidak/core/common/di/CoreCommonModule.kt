package id.otodidak.core.common.di

import id.otodidak.core.common.Clock
import id.otodidak.core.common.DefaultDispatcherProvider
import id.otodidak.core.common.DispatcherProvider
import id.otodidak.core.common.SystemClock
import org.koin.dsl.module

val coreCommonModule = module {
    single<DispatcherProvider> { DefaultDispatcherProvider() }
    single<Clock> { SystemClock }
}
