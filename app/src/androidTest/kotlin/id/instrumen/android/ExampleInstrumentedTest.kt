package id.instrumen.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Smoke test instrumented minimal P0. Di Linux dijalankan di apksim (D12)
 * melalui `scripts/verify.sh`; di Windows dijalankan di AVD API 33 melalui
 * `scripts/verify.ps1` (apksim tidak dipakai di Windows).
 */
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext_hasExpectedPackageName() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("id.instrumen.android", context.packageName)
    }
}
