package me.rerere.rikkahub.data.db.dao

import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageNodeReferenceScanTest {
    @Test
    fun paginatesByRowIdWithBoundedBatchesAndConstantQueryCount() = runBlocking {
        val rows = (1L..250L).map { rowId ->
            MessageNodeMessagesRow(
                rowId = rowId,
                messages = """[{"parts":[{"type":"text","text":"node-$rowId"}]}]""",
            )
        }.toMutableList()
        rows[249] = MessageNodeMessagesRow(
            rowId = 250L,
            messages = """[{"parts":[{"type":"image","url":"file:///upload/last-match.png"}]}]""",
        )

        val smallDao = RecordingMessageNodeDao(rows)
        val caller = Thread.currentThread()
        val smallCandidates = (1..10).associate { index ->
            "upload/f-$index.png" to setOf("f-$index.png", "upload/f-$index.png")
        } + ("upload/last-match.png" to setOf("last-match.png", "file:///upload/last-match.png"))
        val smallMatched = smallDao.findReferencedKeys(smallCandidates, batchSize = 50)

        val largeDao = RecordingMessageNodeDao(rows)
        val largeCandidates = (1..200).associate { index ->
            "upload/f-$index.png" to setOf("f-$index.png", "upload/f-$index.png")
        } + ("upload/last-match.png" to setOf("last-match.png", "file:///upload/last-match.png"))
        val largeMatched = largeDao.findReferencedKeys(largeCandidates, batchSize = 50)

        assertEquals(setOf("upload/last-match.png"), smallMatched)
        assertEquals(setOf("upload/last-match.png"), largeMatched)
        // 250 rows with batchSize=50 reads 5 full pages plus 1 terminating empty page = 6 queries,
        // completely independent of candidate count (11 vs 201).
        assertEquals(6, smallDao.queries.size)
        assertEquals(smallDao.queries.size, largeDao.queries.size)
        assertTrue(smallDao.queries.all { it.limit == 50 })
        assertTrue(smallDao.queries.none { it.thread === caller })
        assertEquals(
            listOf(Long.MIN_VALUE, 50L, 100L, 150L, 200L, 250L),
            smallDao.queries.map { it.afterRowId },
        )
    }

    @Test
    fun shortCircuitsImmediatelyOnceAllCandidateKeysMatch() = runBlocking {
        val rows = (1L..250L).map { rowId ->
            val extra = when (rowId) {
                3L -> "file:///upload/a.png"
                12L -> "upload/b%20file.png"
                else -> "plain-$rowId"
            }
            MessageNodeMessagesRow(
                rowId = rowId,
                messages = """[{"parts":[{"type":"text","text":"$extra"}]}]""",
            )
        }
        val dao = RecordingMessageNodeDao(rows)
        val candidates = mapOf(
            "upload/a.png" to setOf("a.png", "file:///upload/a.png", "unused-token-1"),
            "upload/b file.png" to setOf("b file.png", "upload/b%20file.png", "unused-token-2"),
        )

        val matched = dao.findReferencedKeys(candidates, batchSize = 50)

        assertEquals(setOf("upload/a.png", "upload/b file.png"), matched)
        assertEquals(1, dao.queries.size)
    }

    @Test
    fun returnsEmptyWithoutQueryingWhenCandidatesAreEmpty() = runBlocking {
        val dao = RecordingMessageNodeDao(
            listOf(MessageNodeMessagesRow(1L, """[{"parts":[]}]"""))
        )

        assertTrue(dao.findReferencedKeys(emptyMap()).isEmpty())
        assertTrue(dao.findReferencedKeys(mapOf("a" to emptySet())).isEmpty())
        assertTrue(dao.findReferencedTokens(emptyList()).isEmpty())
        assertEquals(0, dao.queries.size)
    }

    @Test
    fun batchEncodedUrlLookupMatchesQueuedAttachmentsInSinglePass() = runBlocking {
        val queuedUrls = (1..15).map { index -> "file:///data/user/0/app/files/upload/queued-$index.png" }
        val rows = (1L..120L).map { rowId ->
            val content = when (rowId) {
                10L -> """[{"parts":[{"type":"image","url":${JsonInstant.encodeToString(queuedUrls[0])}}]}]"""
                95L -> """[{"parts":[{"type":"image","url":${JsonInstant.encodeToString(queuedUrls[7])}}]}]"""
                else -> """[{"parts":[{"type":"text","text":"row-$rowId"}]}]"""
            }
            MessageNodeMessagesRow(rowId = rowId, messages = content)
        }
        val dao = RecordingMessageNodeDao(rows)
        val encodedByUrl = queuedUrls.associateWith { setOf(JsonInstant.encodeToString(it)) }

        val matched = dao.findReferencedKeys(encodedByUrl, batchSize = 50)

        assertEquals(setOf(queuedUrls[0], queuedUrls[7]), matched)
        // 120 rows / 50 = 3 bounded page queries (50, 50, 20), NOT 15 separate full-table scans.
        assertEquals(3, dao.queries.size)
    }

    private data class BatchQuery(val afterRowId: Long, val limit: Int, val thread: Thread)

    private class RecordingMessageNodeDao(
        private val rows: List<MessageNodeMessagesRow>,
    ) : MessageNodeDAO {
        val queries = mutableListOf<BatchQuery>()

        override suspend fun hasFileReference(encodedFileUrl: String): Boolean =
            error("Unexpected per-file hasFileReference call")

        override suspend fun getMessagesBatchAfterRowId(
            afterRowId: Long,
            limit: Int,
        ): List<MessageNodeMessagesRow> {
            queries += BatchQuery(afterRowId, limit, Thread.currentThread())
            return rows.asSequence().filter { it.rowId > afterRowId }.take(limit).toList()
        }

        override suspend fun getNodesOfConversation(conversationId: String): List<MessageNodeEntity> = emptyList()

        override suspend fun getNodesOfConversationPaged(
            conversationId: String,
            limit: Int,
            offset: Int,
        ): List<MessageNodeEntity> = emptyList()

        override suspend fun insertAll(nodes: List<MessageNodeEntity>) = Unit

        override suspend fun insert(node: MessageNodeEntity) = Unit

        override suspend fun update(node: MessageNodeEntity) = Unit

        override suspend fun deleteByConversation(conversationId: String) = Unit

        override suspend fun deleteById(nodeId: String) = Unit

        override suspend fun deleteByIds(nodeIds: List<String>) = Unit

        override suspend fun updateNodePosition(nodeId: String, nodeIndex: Int, selectIndex: Int) = Unit

        override suspend fun countAll(): Int = rows.size
    }
}
