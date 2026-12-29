package me.rerere.rikkahub.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.AppDatabaseFactory
import me.rerere.rikkahub.data.db.fts.MessageFtsManager
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ConversationRepositoryIncrementalDiffTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var directory: File
    private lateinit var database: AppDatabase
    private lateinit var repository: ConversationRepository

    @Before
    fun setUp() {
        directory = Files.createTempDirectory(context.cacheDir.toPath(), "incremental-diff-test-").toFile()
        database = AppDatabaseFactory.create(context, File(directory, "db").path)
        repository = ConversationRepository(
            conversationDAO = database.conversationDao(),
            messageNodeDAO = database.messageNodeDao(),
            favoriteDAO = database.favoriteDao(),
            database = database,
            messageFtsManager = MessageFtsManager(database),
            appScope = AppScope(),
        )
        installWriteAuditTriggers()
    }

    @After
    fun tearDown() {
        database.close()
        directory.deleteRecursively()
    }

    private fun installWriteAuditTriggers() {
        val db = database.openHelper.writableDatabase
        // WAL readers may use another connection. This database is private to one test.
        db.execSQL("CREATE TABLE node_write_audit (op TEXT NOT NULL)")
        db.execSQL(
            "CREATE TRIGGER audit_node_insert AFTER INSERT ON message_node " +
                "BEGIN INSERT INTO node_write_audit VALUES ('INSERT'); END"
        )
        db.execSQL(
            "CREATE TRIGGER audit_node_update AFTER UPDATE ON message_node " +
                "BEGIN INSERT INTO node_write_audit VALUES ('UPDATE'); END"
        )
        db.execSQL(
            "CREATE TRIGGER audit_node_delete AFTER DELETE ON message_node " +
                "BEGIN INSERT INTO node_write_audit VALUES ('DELETE'); END"
        )
    }

    private fun resetAudit() {
        database.openHelper.writableDatabase.execSQL("DELETE FROM node_write_audit")
    }

    private fun auditCounts(): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        database.openHelper.readableDatabase.query(
            "SELECT op, COUNT(*) FROM node_write_audit GROUP BY op"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                counts[cursor.getString(0)] = cursor.getInt(1)
            }
        }
        return counts
    }

    private fun makeNodes(count: Int): List<MessageNode> = List(count) { index ->
        MessageNode.of(
            if (index % 2 == 0) UIMessage.user("user $index") else UIMessage.assistant("assistant $index")
        )
    }

    @Test
    fun incrementalFlushOf200NodeConversationAcross50CheckpointsWritesOnly50Rows() = runBlocking {
        var current = Conversation.ofId(Uuid.random(), messages = makeNodes(200))
        repository.insertConversation(current)
        resetAudit()

        // Metadata-only update writes 0 message_node rows
        val titled = current.copy(title = "Updated title")
        repository.updateConversation(titled, current)
        assertEquals(emptyMap<String, Int>(), auditCounts())
        current = titled

        // 50 streaming checkpoints on the last node write only 50 rows (REPLACE = DELETE+INSERT or INSERT)
        repeat(50) { step ->
            val last = current.messageNodes.last()
            val updatedLast = last.copy(
                messages = listOf(
                    last.currentMessage.copy(parts = listOf(UIMessagePart.Text("checkpoint $step")))
                )
            )
            val next = current.copy(messageNodes = current.messageNodes.dropLast(1) + updatedLast)
            repository.updateConversation(next, current)
            current = next
        }

        val counts = auditCounts()
        assertEquals(50, counts["INSERT"] ?: 0)
        assertEquals(0, counts["UPDATE"] ?: 0)

        val loaded = repository.getConversationById(current.id)!!
        assertEquals(200, loaded.messageNodes.size)
        assertEquals(
            "checkpoint 49",
            (loaded.messageNodes.last().currentMessage.parts.single() as UIMessagePart.Text).text,
        )
        assertEquals(1, repository.searchMessages("checkpoint 49").size)
    }

    @Test
    fun branchSwitchAndNodeDeleteUseMetadataUpdateAndTargetedDelete() = runBlocking {
        val nodes = makeNodes(10).toMutableList()
        nodes[3] = MessageNode(
            id = Uuid.random(),
            messages = listOf(UIMessage.assistant("alt 0"), UIMessage.assistant("alt 1")),
            selectIndex = 0,
        )
        var current = Conversation.ofId(Uuid.random(), messages = nodes)
        repository.insertConversation(current)
        resetAudit()

        // Switch branch on node 3
        val switchedNodes = current.messageNodes.toMutableList().also {
            it[3] = it[3].copy(selectIndex = 1)
        }
        val afterSwitch = current.copy(messageNodes = switchedNodes)
        repository.updateConversation(afterSwitch, current)
        assertEquals(mapOf("UPDATE" to 1), auditCounts())
        current = afterSwitch

        // Delete node 2 -> 1 DELETE + 7 UPDATEs for nodes 3..9 shifted to 2..8
        resetAudit()
        val afterDelete = current.copy(
            messageNodes = current.messageNodes.filterIndexed { idx, _ -> idx != 2 }
        )
        repository.updateConversation(afterDelete, current)
        assertEquals(mapOf("DELETE" to 1, "UPDATE" to 7), auditCounts())

        val loaded = repository.getConversationById(current.id)!!
        assertEquals(afterDelete.messageNodes.map { it.id }, loaded.messageNodes.map { it.id })
        assertEquals(1, loaded.messageNodes[2].selectIndex)
    }

    @Test
    fun fullSyncRemovesNodesMissingFromThePreviousBaseline() = runBlocking {
        val original = Conversation.ofId(Uuid.random(), messages = makeNodes(1))
        repository.insertConversation(original)
        val committed = original.copy(messageNodes = original.messageNodes + makeNodes(1))
        repository.updateConversation(committed, original)

        repository.updateConversation(original, original, forceFullSync = true)

        val loaded = repository.getConversationById(original.id)!!
        assertEquals(original.messageNodes.map { it.id }, loaded.messageNodes.map { it.id })
        assertEquals(1, repository.searchMessages("user 0").size)
    }
}
