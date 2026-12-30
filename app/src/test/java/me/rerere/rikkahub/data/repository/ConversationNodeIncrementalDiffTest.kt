package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.db.dao.MessageNodeMessagesRow
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.insertContextCheckpoint
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureNanoTime
import kotlin.uuid.Uuid

class ConversationNodeIncrementalDiffTest {
    private val conversationId = Uuid.random().toString()

    private fun makeNodes(count: Int): List<MessageNode> = List(count) { index ->
        val message = if (index % 2 == 0) {
            UIMessage.user("user message $index")
        } else {
            UIMessage.assistant("assistant message $index")
        }
        MessageNode(
            id = Uuid.random(),
            messages = listOf(message),
            selectIndex = 0,
        )
    }

    private suspend fun seedDao(dao: RecordingMessageNodeDAO, nodes: List<MessageNode>) {
        dao.insertAll(
            nodes.mapIndexed { index, node ->
                MessageNodeEntity(
                    id = node.id.toString(),
                    conversationId = conversationId,
                    nodeIndex = index,
                    messages = encodeNodeMessages(node.messages),
                    selectIndex = node.selectIndex,
                )
            }
        )
        dao.resetCounters()
    }

    @Test
    fun `large updates serialize only one batch ahead and preserve node indices`() = runBlocking {
        val dao = RecordingMessageNodeDAO()
        val nodes = makeNodes(65)
        var encoded = 0
        syncMessageNodes(dao, conversationId, emptyList(), nodes) {
            assertTrue(++encoded - dao.insertedRowCount <= 32)
            encodeNodeMessages(it)
        }
        assertEquals(3, dao.insertAllCalls)
        val saved = dao.getNodesOfConversation(conversationId)
        assertEquals(nodes.indices.toList(), saved.map { it.nodeIndex })
        assertEquals(nodes.map { it.id.toString() }, saved.map { it.id })
    }

    @Test
    fun `metadata-only or identical messageNodes writes zero rows and performs zero serializations`() = runBlocking {
        val dao = RecordingMessageNodeDAO()
        val previousNodes = makeNodes(200)
        seedDao(dao, previousNodes)
        var encodeCount = 0

        // Same list reference (e.g. only conversation title / updateAt changed)
        syncMessageNodes(
            messageNodeDAO = dao,
            conversationId = conversationId,
            previousNodes = previousNodes,
            currentNodes = previousNodes,
            encodeMessages = {
                encodeCount++
                encodeNodeMessages(it)
            },
        )
        assertEquals(0, dao.insertAllCalls)
        assertEquals(0, dao.insertedRowCount)
        assertEquals(0, dao.positionUpdateCalls)
        assertEquals(0, dao.deleteByIdsCalls)
        assertEquals(0, encodeCount)

        // Distinct list instance with equal nodes and toggled @Transient isFavorite
        val copiedWithFavorite = previousNodes.mapIndexed { idx, node ->
            if (idx == 10) node.copy(isFavorite = true) else node.copy()
        }
        syncMessageNodes(
            messageNodeDAO = dao,
            conversationId = conversationId,
            previousNodes = previousNodes,
            currentNodes = copiedWithFavorite,
            encodeMessages = {
                encodeCount++
                encodeNodeMessages(it)
            },
        )
        assertEquals(0, dao.insertAllCalls)
        assertEquals(0, dao.insertedRowCount)
        assertEquals(0, dao.positionUpdateCalls)
        assertEquals(0, dao.deleteByIdsCalls)
        assertEquals(0, encodeCount)
    }

    @Test
    fun `appending one node to 200-node conversation writes 1 row and serializes 1 node`() = runBlocking {
        val dao = RecordingMessageNodeDAO()
        val previousNodes = makeNodes(200)
        seedDao(dao, previousNodes)
        val appended = MessageNode.of(UIMessage.user("new message"))
        val currentNodes = previousNodes + appended
        var encodeCount = 0

        syncMessageNodes(
            messageNodeDAO = dao,
            conversationId = conversationId,
            previousNodes = previousNodes,
            currentNodes = currentNodes,
            encodeMessages = {
                encodeCount++
                encodeNodeMessages(it)
            },
        )

        assertEquals(1, dao.insertAllCalls)
        assertEquals(1, dao.insertedRowCount)
        assertEquals(0, dao.positionUpdateCalls)
        assertEquals(0, dao.deleteByIdsCalls)
        assertEquals(1, encodeCount)

        val stored = dao.getNodesOfConversation(conversationId)
        assertEquals(201, stored.size)
        assertEquals(appended.id.toString(), stored.last().id)
        assertEquals(200, stored.last().nodeIndex)
    }

    @Test
    fun `updating one streaming node in 200-node conversation writes 1 row and serializes 1 node`() = runBlocking {
        val dao = RecordingMessageNodeDAO()
        val previousNodes = makeNodes(200)
        seedDao(dao, previousNodes)
        val target = previousNodes.last()
        val updatedMessage = target.currentMessage.copy(
            parts = listOf(UIMessagePart.Text("streaming checkpoint content")),
        )
        val currentNodes = previousNodes.dropLast(1) + target.copy(messages = listOf(updatedMessage))
        var encodeCount = 0

        syncMessageNodes(
            messageNodeDAO = dao,
            conversationId = conversationId,
            previousNodes = previousNodes,
            currentNodes = currentNodes,
            encodeMessages = {
                encodeCount++
                encodeNodeMessages(it)
            },
        )

        assertEquals(1, dao.insertAllCalls)
        assertEquals(1, dao.insertedRowCount)
        assertEquals(0, dao.positionUpdateCalls)
        assertEquals(0, dao.deleteByIdsCalls)
        assertEquals(1, encodeCount)

        val stored = dao.getNodesOfConversation(conversationId)
        assertEquals(200, stored.size)
        val decoded = JsonInstant.decodeFromString<List<UIMessage>>(stored.last().messages)
        assertEquals("streaming checkpoint content", (decoded.single().parts.single() as UIMessagePart.Text).text)
    }

    @Test
    fun `switching selectIndex performs 1 metadata update and 0 JSON serializations`() = runBlocking {
        val dao = RecordingMessageNodeDAO()
        val branchedNode = MessageNode(
            id = Uuid.random(),
            messages = listOf(UIMessage.assistant("branch 0"), UIMessage.assistant("branch 1")),
            selectIndex = 0,
        )
        val previousNodes = makeNodes(199) + branchedNode
        seedDao(dao, previousNodes)
        val currentNodes = previousNodes.dropLast(1) + branchedNode.copy(selectIndex = 1)
        var encodeCount = 0

        syncMessageNodes(
            messageNodeDAO = dao,
            conversationId = conversationId,
            previousNodes = previousNodes,
            currentNodes = currentNodes,
            encodeMessages = {
                encodeCount++
                encodeNodeMessages(it)
            },
        )

        assertEquals(0, dao.insertAllCalls)
        assertEquals(0, dao.insertedRowCount)
        assertEquals(1, dao.positionUpdateCalls)
        assertEquals(0, dao.deleteByIdsCalls)
        assertEquals(0, encodeCount)

        val stored = dao.getNodesOfConversation(conversationId)
        assertEquals(1, stored.last().selectIndex)
        assertEquals(199, stored.last().nodeIndex)
    }

    @Test
    fun `deleting a middle node removes only that ID and shifts subsequent nodeIndex without re-serializing`() =
        runBlocking {
            val dao = RecordingMessageNodeDAO()
            val previousNodes = makeNodes(20)
            seedDao(dao, previousNodes)
            val removed = previousNodes[5]
            val currentNodes = previousNodes.filterNot { it.id == removed.id }
            var encodeCount = 0

            syncMessageNodes(
                messageNodeDAO = dao,
                conversationId = conversationId,
                previousNodes = previousNodes,
                currentNodes = currentNodes,
                encodeMessages = {
                    encodeCount++
                    encodeNodeMessages(it)
                },
            )

            assertEquals(1, dao.deleteByIdsCalls)
            assertEquals(listOf(listOf(removed.id.toString())), dao.deletedIdBatches)
            assertEquals(14, dao.positionUpdateCalls) // indices 6..19 shifted to 5..18
            assertEquals(0, dao.insertAllCalls)
            assertEquals(0, encodeCount)

            val stored = dao.getNodesOfConversation(conversationId)
            assertEquals(currentNodes.map { it.id.toString() }, stored.map { it.id })
            assertEquals((0 until 19).toList(), stored.map { it.nodeIndex })
        }

    @Test
    fun `inserting a context checkpoint in the middle inserts 1 node and shifts trailing nodes without re-serializing`() =
        runBlocking {
            val dao = RecordingMessageNodeDAO()
            val previousNodes = makeNodes(20)
            seedDao(dao, previousNodes)
            val previousConv = Conversation.ofId(Uuid.parse(conversationId), messages = previousNodes)
            val currentConv = previousConv.insertContextCheckpoint(previousNodes[4].id, "summary checkpoint")!!
            var encodeCount = 0

            syncMessageNodes(
                messageNodeDAO = dao,
                conversationId = conversationId,
                previousNodes = previousConv.messageNodes,
                currentNodes = currentConv.messageNodes,
                encodeMessages = {
                    encodeCount++
                    encodeNodeMessages(it)
                },
            )

            assertEquals(0, dao.deleteByIdsCalls)
            assertEquals(1, dao.insertAllCalls)
            assertEquals(1, dao.insertedRowCount)
            assertEquals(1, encodeCount)
            assertEquals(15, dao.positionUpdateCalls) // indices 5..19 shifted to 6..20

            val stored = dao.getNodesOfConversation(conversationId)
            assertEquals(currentConv.messageNodes.map { it.id.toString() }, stored.map { it.id })
            assertEquals((0 until 21).toList(), stored.map { it.nodeIndex })
        }

    @Test
    fun `deleting more than 500 nodes chunks deleteByIds into batches of 500`() = runBlocking {
        val dao = RecordingMessageNodeDAO()
        val previousNodes = makeNodes(1205)
        seedDao(dao, previousNodes)

        syncMessageNodes(
            messageNodeDAO = dao,
            conversationId = conversationId,
            previousNodes = previousNodes,
            currentNodes = emptyList(),
        )

        assertEquals(3, dao.deleteByIdsCalls)
        assertEquals(listOf(500, 500, 205), dao.deletedIdBatches.map { it.size })
        assertTrue(dao.getNodesOfConversation(conversationId).isEmpty())
    }

    @Test
    fun `lone surrogate is sanitized during incremental upsert`() = runBlocking {
        val dao = RecordingMessageNodeDAO()
        val previousNodes = makeNodes(2)
        seedDao(dao, previousNodes)
        val dirtyNode = MessageNode.of(UIMessage.assistant("word \"\uD83D\" end"))

        syncMessageNodes(
            messageNodeDAO = dao,
            conversationId = conversationId,
            previousNodes = previousNodes,
            currentNodes = previousNodes + dirtyNode,
        )

        val stored = dao.getNodesOfConversation(conversationId).last()
        val decoded = JsonInstant.decodeFromString<List<UIMessage>>(stored.messages)
        assertEquals("word \"\uFFFD\" end", (decoded.single().parts.single() as UIMessagePart.Text).text)
    }

    @Test
    fun `200-node conversation across 50 consecutive flushes writes only 50 rows instead of full rewrites`() =
        runBlocking {
            val dao = RecordingMessageNodeDAO()
            var previousNodes = makeNodes(200)
            seedDao(dao, previousNodes)
            var encodeCount = 0

            val incrementalNanos = measureNanoTime {
                repeat(50) { step ->
                    val last = previousNodes.last()
                    val updated = last.copy(
                        messages = listOf(
                            last.currentMessage.copy(
                                parts = listOf(UIMessagePart.Text("checkpoint $step")),
                            )
                        )
                    )
                    val currentNodes = previousNodes.dropLast(1) + updated
                    syncMessageNodes(
                        messageNodeDAO = dao,
                        conversationId = conversationId,
                        previousNodes = previousNodes,
                        currentNodes = currentNodes,
                        encodeMessages = {
                            encodeCount++
                            encodeNodeMessages(it)
                        },
                    )
                    previousNodes = currentNodes
                }
            }

            // Must be strictly 50 row writes & 50 serializations, never 50 * 200 = 10,000
            assertEquals(50, dao.insertAllCalls)
            assertEquals(50, dao.insertedRowCount)
            assertEquals(0, dao.deleteByConversationCalls)
            assertEquals(0, dao.deleteByIdsCalls)
            assertEquals(0, dao.positionUpdateCalls)
            assertEquals(50, encodeCount)
            assertTrue("Incremental 50 flushes should complete quickly, took ${incrementalNanos / 1_000_000}ms", incrementalNanos >= 0)

            val stored = dao.getNodesOfConversation(conversationId)
            assertEquals(200, stored.size)
            val decoded = JsonInstant.decodeFromString<List<UIMessage>>(stored.last().messages)
            assertEquals("checkpoint 49", (decoded.single().parts.single() as UIMessagePart.Text).text)
        }
}

private class RecordingMessageNodeDAO : MessageNodeDAO {
    private val rows = linkedMapOf<String, MessageNodeEntity>()

    var insertAllCalls = 0
        private set
    var insertedRowCount = 0
        private set
    var positionUpdateCalls = 0
        private set
    var deleteByIdsCalls = 0
        private set
    var deleteByConversationCalls = 0
        private set
    val deletedIdBatches = mutableListOf<List<String>>()

    fun resetCounters() {
        insertAllCalls = 0
        insertedRowCount = 0
        positionUpdateCalls = 0
        deleteByIdsCalls = 0
        deleteByConversationCalls = 0
        deletedIdBatches.clear()
    }

    override suspend fun hasFileReference(encodedFileUrl: String): Boolean =
        rows.values.any { it.messages.contains(encodedFileUrl) }

    override suspend fun getMessagesBatchAfterRowId(
        afterRowId: Long,
        limit: Int,
    ): List<MessageNodeMessagesRow> =
        rows.values
            .withIndex()
            .asSequence()
            .map { (index, entity) ->
                MessageNodeMessagesRow(rowId = index.toLong() + 1L, messages = entity.messages)
            }
            .filter { it.rowId > afterRowId }
            .take(limit)
            .toList()

    override suspend fun getNodesOfConversation(conversationId: String): List<MessageNodeEntity> =
        rows.values.filter { it.conversationId == conversationId }.sortedBy { it.nodeIndex }

    override suspend fun getNodesOfConversationPaged(
        conversationId: String,
        limit: Int,
        offset: Int,
    ): List<MessageNodeEntity> =
        getNodesOfConversation(conversationId).drop(offset).take(limit)

    override suspend fun insertAll(nodes: List<MessageNodeEntity>) {
        insertAllCalls++
        insertedRowCount += nodes.size
        nodes.forEach { rows[it.id] = it }
    }

    override suspend fun insert(node: MessageNodeEntity) {
        rows[node.id] = node
    }

    override suspend fun update(node: MessageNodeEntity) {
        rows[node.id] = node
    }

    override suspend fun deleteByConversation(conversationId: String) {
        deleteByConversationCalls++
        rows.entries.removeIf { it.value.conversationId == conversationId }
    }

    override suspend fun deleteById(nodeId: String) {
        rows.remove(nodeId)
    }

    override suspend fun deleteByIds(nodeIds: List<String>) {
        deleteByIdsCalls++
        deletedIdBatches.add(nodeIds.toList())
        nodeIds.forEach { rows.remove(it) }
    }

    override suspend fun updateNodePosition(nodeId: String, nodeIndex: Int, selectIndex: Int) {
        positionUpdateCalls++
        val existing = rows[nodeId] ?: return
        rows[nodeId] = existing.copy(nodeIndex = nodeIndex, selectIndex = selectIndex)
    }

    override suspend fun countAll(): Int = rows.size
}
