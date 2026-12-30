package id.instrumen.core.common

import id.instrumen.core.common.di.coreCommonModule
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.annotation.KoinInternalApi
import org.koin.test.KoinTest
import org.koin.test.check.checkModules

@OptIn(KoinInternalApi::class)
class CoreCommonModuleTest : KoinTest {
    @Test
    fun coreCommonModule_verifies() {
        checkModules {
            modules(coreCommonModule)
        }
        assertTrue(true)
    }

    @Test
    fun defaultDispatcherProvider_usesStandardDispatchers() {
        val provider = DefaultDispatcherProvider()

        assertTrue(provider.io === Dispatchers.IO)
        assertTrue(provider.default === Dispatchers.Default)
        assertTrue(provider.main === Dispatchers.Main)
    }

    @Test
    fun systemClock_returnsPositiveTime() {
        assertTrue(SystemClock.nowMillis() > 0)
    }
}
