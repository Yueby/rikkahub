package me.rerere.rikkahub.data.db.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity

data class MessageNodeMessagesRow(
    @ColumnInfo(name = "rowid")
    val rowId: Long,
    @ColumnInfo(name = "messages")
    val messages: String,
)

@Dao
interface MessageNodeDAO {
    // 使用与 messages 相同的 JSON 编码，保守保留所有分支中出现的 URL。
    @Query("SELECT EXISTS(SELECT 1 FROM message_node WHERE instr(messages, :encodedFileUrl) > 0)")
    suspend fun hasFileReference(encodedFileUrl: String): Boolean

    @Query("SELECT rowid, messages FROM message_node WHERE rowid > :afterRowId ORDER BY rowid ASC LIMIT :limit")
    suspend fun getMessagesBatchAfterRowId(afterRowId: Long, limit: Int): List<MessageNodeMessagesRow>

    suspend fun findReferencedKeys(
        candidateTokensByKey: Map<String, Set<String>>,
        batchSize: Int = DEFAULT_REFERENCE_SCAN_BATCH_SIZE,
    ): Set<String> = withContext(Dispatchers.Default) {
        require(batchSize > 0) { "batchSize must be positive" }
        if (candidateTokensByKey.isEmpty()) return@withContext emptySet()
        val remaining = candidateTokensByKey
            .filterValues { it.isNotEmpty() }
            .toMutableMap()
        if (remaining.isEmpty()) return@withContext emptySet()
        val matched = mutableSetOf<String>()
        var afterRowId = Long.MIN_VALUE
        while (remaining.isNotEmpty()) {
            val batch = getMessagesBatchAfterRowId(afterRowId, batchSize)
            if (batch.isEmpty()) break
            for (row in batch) {
                ensureActive()
                val messages = row.messages
                val iterator = remaining.entries.iterator()
                while (iterator.hasNext()) {
                    val (key, tokens) = iterator.next()
                    if (tokens.any { it in messages }) {
                        matched += key
                        iterator.remove()
                    }
                }
                if (remaining.isEmpty()) return@withContext matched
            }
            afterRowId = batch.last().rowId
            if (batch.size < batchSize) break
        }
        matched
    }

    suspend fun findReferencedTokens(
        tokens: Collection<String>,
        batchSize: Int = DEFAULT_REFERENCE_SCAN_BATCH_SIZE,
    ): Set<String> {
        if (tokens.isEmpty()) return emptySet()
        val candidateTokensByKey = tokens.distinct().associateWith { setOf(it) }
        return findReferencedKeys(candidateTokensByKey, batchSize)
    }

    companion object {
        const val DEFAULT_REFERENCE_SCAN_BATCH_SIZE = 50
    }

    @Query("SELECT * FROM message_node WHERE conversation_id = :conversationId ORDER BY node_index ASC")
    suspend fun getNodesOfConversation(conversationId: String): List<MessageNodeEntity>

    @Query(
        "SELECT * FROM message_node WHERE conversation_id = :conversationId " +
            "ORDER BY node_index ASC LIMIT :limit OFFSET :offset"
    )
    suspend fun getNodesOfConversationPaged(
        conversationId: String,
        limit: Int,
        offset: Int
    ): List<MessageNodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(nodes: List<MessageNodeEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(node: MessageNodeEntity)

    @Update
    suspend fun update(node: MessageNodeEntity)

    @Query("DELETE FROM message_node WHERE conversation_id = :conversationId")
    suspend fun deleteByConversation(conversationId: String)

    @Query("DELETE FROM message_node WHERE id = :nodeId")
    suspend fun deleteById(nodeId: String)

    @Query("DELETE FROM message_node WHERE id IN (:nodeIds)")
    suspend fun deleteByIds(nodeIds: List<String>)

    @Query("UPDATE message_node SET node_index = :nodeIndex, select_index = :selectIndex WHERE id = :nodeId")
    suspend fun updateNodePosition(nodeId: String, nodeIndex: Int, selectIndex: Int)

    // 消息节点数（重新生成的分支不另算）
    @Query("SELECT COUNT(*) FROM message_node")
    suspend fun countAll(): Int
}
