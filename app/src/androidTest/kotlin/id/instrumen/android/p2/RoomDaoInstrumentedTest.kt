package id.instrumen.android.p2

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import id.instrumen.core.database.AppDatabase
import id.instrumen.core.database.entity.ConversationEntity
import id.instrumen.core.database.entity.MessageEntity
import id.instrumen.core.database.entity.ModelCacheEntity
import id.instrumen.core.database.entity.ServerProfileEntity
import id.instrumen.core.database.entity.ToolCallEntity
import id.instrumen.core.database.entity.UsageEventEntity
import id.instrumen.core.database.repository.FinalizeMessageParams
import id.instrumen.core.database.repository.MessageFinalizer
import id.instrumen.core.database.repository.ModelCacheRepository
import id.instrumen.core.model.LocalFinishReason
import id.instrumen.core.model.MessageRole
import id.instrumen.core.model.MessageStatus
import id.instrumen.core.model.RequestKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class RoomDaoInstrumentedTest {

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun profile(id: String = "prof-1") = ServerProfileEntity(
        id = id,
        name = "Studio",
        chatBaseUrl = "http://10.0.2.2:3000",
        createdAt = 1000L,
        updatedAt = 1000L
    )

    private fun conversation(id: String = "conv-1") = ConversationEntity(
        id = id,
        profileId = "prof-1",
        modelId = "pinned",
        title = "Halo",
        createdAt = 1000L,
        updatedAt = 1000L
    )

    private fun message(
        id: String,
        sequence: Int,
        status: MessageStatus = MessageStatus.COMPLETE
    ) = MessageEntity(
        id = id,
        conversationId = "conv-1",
        sequence = sequence,
        role = MessageRole.ASSISTANT,
        content = "isi-$id",
        status = status,
        createdAt = 1000L,
        updatedAt = 1000L
    )

    /**
     * Baseline v1 dari skema ekspor. CATATAN: file yang sama wajib ada di
     * `core/database/schemas/` (kanonis, hasil generate Room) dan salinannya
     * di assets androidTest + main (dengan dan tanpa prefix `schemas/`;
     * MigrationTestHelper 2.5.2 membuka `<class>/<version>.json` dari assets
     * test lalu app) — sinkronkan semuanya setiap skema Room berubah.
     */
    @Test
    fun migrationBaselineV1CreatesDatabaseFromExportedSchema() {
        val helper = MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            AppDatabase::class.java,
            emptyList(),
            FrameworkSQLiteOpenHelperFactory()
        )
        val created = helper.createDatabase("migration-test.db", 1)
        assertNotNull(created)
        created.close()
        ApplicationProvider.getApplicationContext<Context>().deleteDatabase("migration-test.db")
    }

    @Test
    fun cascadeDeleteConversationRemovesMessagesAndToolCalls() = runBlocking {
        db.serverProfileDao().upsert(profile())
        db.conversationDao().upsert(conversation())
        db.messageDao().insert(message("msg-1", 0))
        db.toolCallDao().upsert(
            ToolCallEntity(
                id = "call-1",
                messageId = "msg-1",
                toolName = "get_weather",
                argumentsJson = "{}",
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        db.conversationDao().deleteById("conv-1")
        assertTrue(db.messageDao().getByConversation("conv-1").isEmpty())
        assertTrue(db.toolCallDao().observeByMessage("msg-1").first().isEmpty())
    }

    @Test
    fun uniqueConversationSequenceIsEnforced() = runBlocking {
        db.serverProfileDao().upsert(profile())
        db.conversationDao().upsert(conversation())
        db.messageDao().insert(message("msg-1", 0))
        try {
            db.messageDao().insert(message("msg-2", 0))
            fail("seharusnya melanggar unique (conversation_id, sequence)")
        } catch (expected: SQLiteConstraintException) {
            assertTrue(true)
        }
    }

    @Test
    fun markInterruptedForStreamingOnlyTouchesStreaming() = runBlocking {
        db.serverProfileDao().upsert(profile())
        db.conversationDao().upsert(conversation())
        db.messageDao().insert(message("msg-done", 0, MessageStatus.COMPLETE))
        db.messageDao().insert(message("msg-live", 1, MessageStatus.STREAMING))
        assertEquals(1, db.messageDao().markInterruptedForStreaming(2000L))
        val messages = db.messageDao().getByConversation("conv-1").associateBy { it.id }
        assertEquals(MessageStatus.COMPLETE, messages["msg-done"]?.status)
        assertEquals(MessageStatus.INTERRUPTED, messages["msg-live"]?.status)
    }

    @Test
    fun replaceAllModelsIsAtomic() = runBlocking {
        db.serverProfileDao().upsert(profile())
        val repository = ModelCacheRepository(db, db.modelCacheDao())
        fun model(id: String) = ModelCacheEntity(
            profileId = "prof-1",
            modelId = id,
            objectType = "model",
            ownedBy = "orkestra",
            createdServer = 0L,
            fetchedAt = 1000L
        )
        repository.replaceAll("prof-1", listOf(model("pinned"), model("lama")))
        repository.replaceAll("prof-1", listOf(model("pinned")))
        assertEquals(listOf("pinned"), db.modelCacheDao().getModels("prof-1").map { it.modelId })
    }

    @Test
    fun finalizeMessageWritesUsageAndTouchesConversation() = runBlocking {
        db.serverProfileDao().upsert(profile())
        db.conversationDao().upsert(conversation())
        db.messageDao().insert(message("msg-1", 0, MessageStatus.STREAMING))
        val finalizer = MessageFinalizer(db, db.messageDao())
        finalizer.finalize(
            FinalizeMessageParams(
                messageId = "msg-1",
                conversationId = "conv-1",
                content = "jawaban final",
                status = MessageStatus.COMPLETE,
                finishReason = LocalFinishReason.STOP,
                remoteId = "chatcmpl-1",
                promptTokens = 8,
                completionTokens = 2,
                totalTokens = 10,
                usagePartial = false,
                errorCode = null,
                errorMessage = null,
                usageEvent = UsageEventEntity(
                    profileId = "prof-1",
                    conversationId = "conv-1",
                    messageId = "msg-1",
                    requestKind = RequestKind.CHAT_STREAM,
                    modelId = "pinned",
                    promptTokens = 8,
                    completionTokens = 2,
                    totalTokens = 10,
                    createdAt = 3000L
                ),
                completedAt = 3000L,
                updatedAt = 3000L
            )
        )
        val saved = db.messageDao().getByConversation("conv-1").single()
        assertEquals("jawaban final", saved.content)
        assertEquals(10, saved.totalTokens)
        assertEquals(3000L, db.conversationDao().getById("conv-1")?.updatedAt)
        assertEquals(10L, db.usageEventDao().sumTotalTokensSince(0L))
    }

    @Test
    fun usageRetentionDeletesOnlyOlderRows() = runBlocking {
        db.serverProfileDao().upsert(profile())
        db.usageEventDao().insert(
            UsageEventEntity(requestKind = RequestKind.CHAT_JSON, modelId = "pinned", createdAt = 100L)
        )
        db.usageEventDao().insert(
            UsageEventEntity(requestKind = RequestKind.CHAT_JSON, modelId = "pinned", createdAt = 5000L)
        )
        assertEquals(1, db.usageEventDao().deleteOlderThan(1000L))
        assertEquals(0L, db.usageEventDao().sumTotalTokensSince(0L))
        assertNull(db.conversationDao().getById("tidak-ada"))
    }
}
