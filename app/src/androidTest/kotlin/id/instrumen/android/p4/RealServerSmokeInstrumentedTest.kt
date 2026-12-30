package id.instrumen.android.p4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import id.instrumen.android.MainActivity
import id.instrumen.android.data.CredentialRepository
import id.instrumen.android.data.NewCredential
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.model.CredentialKind
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.model.FrameworkMethod
import org.koin.core.context.GlobalContext

/**
 * Konfigurasi smoke dibaca dari file `smoke-config.properties` di
 * app-specific external files dir (baseUrl=..., key=...), BUKAN dari
 * instrumentation arguments — runner AndroidJUnit mencatat arguments ke
 * logcat sehingga key akan bocor di sana. File dibuat manual oleh host
 * sebelum run AVD; ketiadaannya membuat test ignored.
 */
private fun smokeConfigFile(): java.io.File? {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val candidates = listOf(
        java.io.File(context.filesDir, "smoke-config.properties"),
        java.io.File("/sdcard/Android/data/id.instrumen.android/files/smoke-config.properties"),
        context.getExternalFilesDir(null)?.let { java.io.File(it, "smoke-config.properties") }
    )
    return candidates.firstOrNull { it?.exists() == true }
}

/**
 * Runner smoke: ignored bila file konfigurasi smoke tidak ada (CI apksim &
 * run biasa), berjalan penuh hanya pada run manual di AVD/perangkat dengan
 * server orkestra nyata terjangkau.
 */
class RealServerSmokeRunner(testClass: Class<*>) : ApksimAwareComposeRunner(testClass) {
    override fun isIgnored(child: FrameworkMethod): Boolean =
        super.isIgnored(child) || smokeConfigFile()?.exists() != true
}

/**
 * Smoke E2E ke server orkestra nyata (gerbang P3 tertunda + bukti UI P4):
 * profil+key nyata → tab Model menampilkan model server → kirim pesan di
 * Chat → balasan server tampil COMPLETE → recreate activity → riwayat awet.
 * Jalankan manual: `adb reverse tcp:3000 tcp:3000`, push file
 * smoke-config.properties (baseUrl + key dari orkestra-admin) ke
 * `/sdcard/Android/data/id.instrumen.android/files/`, lalu
 * connectedDebugAndroidTest dengan filter class test ini.
 */
@RunWith(RealServerSmokeRunner::class)
class RealServerSmokeInstrumentedTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val config: Map<String, String> by lazy {
        val file = smokeConfigFile()
        Assume.assumeTrue(file?.exists() == true)
        java.util.Properties().run {
            file!!.inputStream().use { load(it) }
            entries.associate { (key, value) -> key.toString() to value.toString() }
        }
    }

    private val baseUrl: String get() = config["baseUrl"].orEmpty()
    private val realKey: String get() = config["key"].orEmpty()

    @Before
    fun setUp() {
        Assume.assumeTrue(baseUrl.isNotBlank() && realKey.isNotBlank())
        seedRealProfile()
    }

    private fun seedRealProfile() = runBlocking {
        val koin = GlobalContext.get()
        val db = koin.get<AppDatabase>()
        db.serverProfileDao().upsert(
            ServerProfileEntity(
                id = "prof-smoke",
                name = "Smoke Real",
                chatBaseUrl = baseUrl.trimEnd('/'),
                embedBaseUrl = null,
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        koin.get<CredentialRepository>().saveNew(
            NewCredential(
                profileId = "prof-smoke",
                kind = CredentialKind.API_KEY,
                label = "Smoke key",
                keyPrefix = realKey.substringBefore("."),
                secret = realKey
            )
        )
        db.conversationDao().upsert(
            ConversationEntity(
                id = "conv-smoke",
                profileId = "prof-smoke",
                modelId = "pinned",
                title = "Smoke Chat",
                stream = true,
                includeUsage = true,
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        koin.get<SettingsDataStore>().setActiveProfileId("prof-smoke")
    }

    @Test
    fun realServerModelsAndChatRoundtripSurvivesRecreate() {
        // Models tab: daftar model dari server nyata (setelah refresh UI otomatis? tidak —
        // ModelsViewModel memuat dari cache; tekan Refresh agar mengambil dari server).
        composeRule.onNodeWithText("Model").performClick()
        composeRule.onNodeWithText("Paksa refresh").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithText("pinned", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("pinned", substring = true).assertIsDisplayed()

        // Chat tab: kirim pesan ke server nyata, tunggu balasan COMPLETE.
        composeRule.onNodeWithText("Chat").performClick()
        waitForText("Smoke Chat")
        composeRule.onNodeWithText("Pesan").performTextInput("hello smoke")
        composeRule.onNodeWithText("Kirim").performClick()
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithText("COMPLETE", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Restart/recreate activity: riwayat tetap dari Room.
        composeRule.activityRule.scenario.recreate()
        composeRule.onNodeWithText("Chat").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithText("hello smoke", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithText(text, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}
