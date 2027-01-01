package id.instrumen.android.p6

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.rules.ActivityScenarioRule
import id.instrumen.android.MainActivity
import id.instrumen.android.data.CredentialRepository
import id.instrumen.android.data.NewCredential
import id.instrumen.android.p4.ApksimAwareComposeRunner
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.datastore.SettingsDataStore
import id.instrumen.core.model.CredentialKind
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit

/**
 * UI test Compose P6: alur utama playground di AVD (di-ignore terprogram di
 * apksim oleh ApksimAwareComposeRunner, pola yang sama dengan ChatComposeUiTest).
 */
@RunWith(ApksimAwareComposeRunner::class)
class PlaygroundComposeUiTest {

    @get:Rule
    val composeRule: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity> =
        createAndroidComposeRule<MainActivity>()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        seedProfile()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun seedProfile() = runBlocking {
        val koin = GlobalContext.get()
        val db = koin.get<AppDatabase>()
        db.serverProfileDao().upsert(
            ServerProfileEntity(
                id = "prof-ui6",
                name = "UI6 Profile",
                chatBaseUrl = server.url("/").toString().trimEnd('/'),
                embedBaseUrl = null,
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        koin.get<CredentialRepository>().saveNew(
            NewCredential(
                profileId = "prof-ui6",
                kind = CredentialKind.API_KEY,
                label = "API key",
                keyPrefix = "llm_test_a1b2c3d4",
                secret = "llm_test_a1b2c3d4." + "A".repeat(43)
            )
        )
        koin.get<SettingsDataStore>().setActiveProfileId("prof-ui6")
    }

    private fun guardInputManager(block: () -> Unit) {
        try {
            block()
        } catch (throwable: Throwable) {
            if (throwable.hasCause("InputManager")) {
                Assume.assumeTrue("apksim: InputManager tidak tersedia untuk Compose test", false)
            }
            throw throwable
        }
    }

    private fun Throwable.hasCause(marker: String): Boolean {
        var current: Throwable? = this
        while (current != null) {
            if (current.message?.contains(marker) == true) return true
            current = current.cause
        }
        return false
    }

    private fun swipeUpOnScreen() {
        composeRule.onNode(androidx.compose.ui.test.hasScrollAction())
            .performTouchInput { swipeUp() }
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 30_000) {
            composeRule.onAllNodesWithText(text, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun completionsSegmentVisibleEmbeddingsHiddenWithoutEmbedUrl() {
        guardInputManager {
            composeRule.onNodeWithText("Playground").performClick()
            waitForText("Prompt completions")
            composeRule.onAllNodesWithText("Embeddings").assertCountEquals(0)
            composeRule.onAllNodesWithText("Muat metrik").assertCountEquals(0)
        }
    }

    @Test
    fun completionsStreamOutputAppears() {
        guardInputManager {
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                    .setBody(
                        """data: {"id":"chatcmpl-ui6","object":"text_completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"text":"Halo","finish_reason":null}]}""" +
                            "\n\n" +
                            """data: {"id":"chatcmpl-ui6","object":"text_completion.chunk","created":1,"model":"pinned","choices":[{"index":0,"text":"!","finish_reason":"stop"}]}""" +
                            "\n\n" +
                            "data: [DONE]\n\n"
                    )
            )
            composeRule.onNodeWithText("Playground").performClick()
            waitForText("Prompt completions")
            composeRule.onNodeWithText("Prompt completions").performTextInput("halo")
            composeRule.onNodeWithText("Jalankan completions").performClick()
            waitForText("Halo!")
        }
    }

    @Test
    fun responsesStopCallsCancelEndpoint() {
        guardInputManager {
            val slowDelta =
                """data: {"type":"response.output_text.delta","id":"resp_ui_1","delta":"x","created_at":1790000000,"model":"pinned"}""" + "\n\n"
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                    .setBody(slowDelta.repeat(60) + "data: [DONE]\n\n")
                    .throttleBody(8, 40, TimeUnit.MILLISECONDS)
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"id":"resp_ui_1","object":"response","created_at":1790000000,"status":"cancelled","model":"pinned","output":[{"type":"message","role":"assistant","status":"in_progress","content":[{"type":"output_text","text":"x"}]}],"usage":null}"""
                    )
            )
            composeRule.onNodeWithText("Playground").performClick()
            waitForText("Prompt completions")
            composeRule.onNodeWithText("Responses").performClick()
            waitForText("Input responses")
            composeRule.onNodeWithText("Input responses").performTextInput("halo")
            swipeUpOnScreen()
            composeRule.onNodeWithText("Kirim responses").performClick()
            waitForText("resp_ui_1")
            swipeUpOnScreen()
            composeRule.onNodeWithText("Stop responses").performClick()
            val first = server.takeRequest(10, TimeUnit.SECONDS)!!
            assert(first.path!!.contains("/v1/responses"))
            val cancel = server.takeRequest(10, TimeUnit.SECONDS)!!
            assert(cancel.path!!.contains("/v1/responses/resp_ui_1/cancel")) {
                "path cancel tidak sesuai: ${cancel.path}"
            }
        }
    }
}
