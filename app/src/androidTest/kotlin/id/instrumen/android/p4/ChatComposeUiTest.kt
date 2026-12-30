package id.instrumen.android.p4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import id.instrumen.android.MainActivity
import id.instrumen.android.data.CredentialRepository
import id.instrumen.android.data.NewCredential
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.model.CredentialKind
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit

/**
 * UI test Compose P4 (gerbang): kirim → teks streaming terlihat → Stop →
 * status batal; riwayat tetap ada setelah activity dibuat ulang (restart).
 * Dijalankan di apksim CI sebagai app androidTest.
 */
@RunWith(AndroidJUnit4::class)
class ChatComposeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        seedProfileAndConversation()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun seedProfileAndConversation() = runBlocking {
        val koin = GlobalContext.get()
        val db = koin.get<AppDatabase>()
        val baseUrl = server.url("/").toString().trimEnd('/')
        db.serverProfileDao().upsert(
            ServerProfileEntity(
                id = "prof-ui",
                name = "UI Profile",
                chatBaseUrl = baseUrl,
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        val credentialRepository = koin.get<CredentialRepository>()
        credentialRepository.saveNew(
            NewCredential(
                profileId = "prof-ui",
                kind = CredentialKind.API_KEY,
                label = "API key",
                keyPrefix = "llm_test_a1b2c3d4",
                secret = "llm_test_a1b2c3d4." + "A".repeat(43)
            )
        )
        db.conversationDao().upsert(
            ConversationEntity(
                id = "conv-ui",
                profileId = "prof-ui",
                modelId = "pinned",
                title = "UI Chat",
                stream = true,
                includeUsage = true,
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        koin.get<SettingsDataStore>().setActiveProfileId("prof-ui")
    }

    private fun enqueueSlowStream() {
        val chunk = """data: {"id":"chatcmpl-ui","object":"chat.completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"delta":{"role":"assistant","content":"sebagian"},"finish_reason":null}]}""" + "\n\n"
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(chunk.repeat(30) + "data: [DONE]\n\n")
                .throttleBody(8, 40, TimeUnit.MILLISECONDS)
        )
    }

    @Test
    fun sendShowsStreamingThenStopCancelsAndHistorySurvivesRecreate() {
        enqueueSlowStream()
        composeRule.onNodeWithText("Chat").performClick()
        waitForNode("Halo") // tab chat termuat (judul percakapan "UI Chat" juga cocok sebagian)
        composeRule.onNodeWithText("Pesan").performTextInput("halo dari ui")
        composeRule.onNodeWithText("Kirim").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("sebagian", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Stop").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("CANCELLED", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.activityRule.scenario.recreate()
        composeRule.onNodeWithText("Chat").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("CANCELLED", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForNode(text: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(text, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}
