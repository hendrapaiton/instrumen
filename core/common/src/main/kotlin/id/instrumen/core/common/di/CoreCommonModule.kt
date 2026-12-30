package id.instrumen.core.common.di

import id.instrumen.core.common.Clock
import id.instrumen.core.common.DefaultDispatcherProvider
import id.instrumen.core.common.DispatcherProvider
import id.instrumen.core.common.SystemClock
import org.koin.dsl.module

val coreCommonModule = module {
    single<DispatcherProvider> { DefaultDispatcherProvider() }
    single<Clock> { SystemClock }
}
