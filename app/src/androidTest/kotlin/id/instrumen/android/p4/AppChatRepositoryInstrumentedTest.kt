package id.instrumen.android.p4

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.instrumen.android.data.AppChatRepository
import id.instrumen.core.common.Clock
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.model.AppResult
import id.instrumen.features.domain.OutputMode
import id.instrumen.features.domain.ToolChoiceMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class RepoTestClock(var now: Long = 1_000_000L) : Clock {
    override fun nowMillis(): Long = now
}

class AppChatRepositoryInstrumentedTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: AppChatRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = AppChatRepository(
            db.conversationDao(),
            db.messageDao(),
            RepoTestClock(),
            db.toolDefinitionDao()
        )
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
    }

    @Test
    fun jsonSchemaModeSurvivesMappingAndToolChoiceUpdate() = runBlocking {
        val schemaJson = """{"type":"object","properties":{"x":{"type":"string"}},""" +
            """"required":["x"],"additionalProperties":false}"""
        db.conversationDao().upsert(
            ConversationEntity(
                id = "conv-repo",
                profileId = null,
                modelId = "pinned",
                title = "Schema",
                responseFormatJson = """{"type":"json_schema","json_schema":{"name":"jawaban",""" +
                    """"strict":true,"schema":$schemaJson}}""",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        val item = repository.observeConversations(null).first().single()
        val mode = item.outputMode as? OutputMode.JsonSchema
        assertTrue(item.outputMode.toString(), mode != null)
        assertEquals("jawaban", mode!!.name)

        val updated = repository.updateOutputConfig(
            id = "conv-repo",
            outputMode = item.outputMode,
            toolChoice = ToolChoiceMode.Auto,
            useTools = true
        )
        assertTrue(updated.toString(), updated is AppResult.Success)
        val stored = db.conversationDao().getById("conv-repo")!!
        assertTrue(stored.responseFormatJson.toString(), stored.responseFormatJson!!.contains("\"jawaban\""))
        assertTrue(stored.responseFormatJson.toString(), stored.responseFormatJson!!.contains("additionalProperties"))
        assertEquals("auto", stored.toolChoice)
    }
}
