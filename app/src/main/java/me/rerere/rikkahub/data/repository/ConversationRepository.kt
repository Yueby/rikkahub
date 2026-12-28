package me.rerere.rikkahub.data.repository

import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.map
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.FavoriteDAO
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity
import me.rerere.rikkahub.data.db.fts.MessageFtsManager
import me.rerere.rikkahub.data.db.fts.MessageSearchSort
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.computePreview
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.replaceLoneSurrogates
import me.rerere.rikkahub.utils.splitSqliteMergedSurrogates
import java.time.Instant
import kotlin.uuid.Uuid

private const val TAG = "ConversationRepository"

class ConversationRepository(
    private val conversationDAO: ConversationDAO,
    private val messageNodeDAO: MessageNodeDAO,
    private val favoriteDAO: FavoriteDAO,
    private val database: AppDatabase,
    private val filesManager: FilesManager,
    private val messageFtsManager: MessageFtsManager,
    private val appScope: AppScope,
) {
    companion object {
        private const val PAGE_SIZE = 20
        private const val INITIAL_LOAD_SIZE = 40
    }

    private val rebuildIndexMutex = Mutex()

    suspend fun hasFileReference(fileUrl: String): Boolean =
        messageNodeDAO.hasFileReference(JsonInstant.encodeToString(fileUrl))

    suspend fun findReferencedFileUrls(fileUrls: Collection<String>): Set<String> {
        if (fileUrls.isEmpty()) return emptySet()
        val candidateTokensByUrl = fileUrls.distinct().associateWith { setOf(JsonInstant.encodeToString(it)) }
        return messageNodeDAO.findReferencedKeys(candidateTokensByUrl)
    }

    suspend fun findReferencedMessageTokens(
        candidateTokensByKey: Map<String, Set<String>>,
    ): Set<String> = messageNodeDAO.findReferencedKeys(candidateTokensByKey)

    suspend fun getRecentConversations(assistantId: Uuid, limit: Int = 10): List<Conversation> {
        return conversationDAO.getRecentConversationsOfAssistant(
            assistantId = assistantId.toString(),
            limit = limit
        ).map { entity ->
            val nodes = loadMessageNodes(entity.id)
            conversationEntityToConversation(entity, nodes)
        }
    }

    fun getConversationsOfAssistant(assistantId: Uuid): Flow<List<Conversation>> {
        return conversationDAO
            .getConversationsOfAssistant(assistantId.toString())
            .map { flow ->
                flow.map { entity ->
                    // 列表视图不需要完整的 nodes，使用空列表
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    fun getConversationInvalidationMetaOfAssistant(assistantId: Uuid): Flow<List<ConversationInvalidationMeta>> {
        return conversationDAO
            .getInvalidationMetaOfAssistant(assistantId.toString())
            .map { entities ->
                entities.map { entity ->
                    ConversationInvalidationMeta(
                        id = Uuid.parse(entity.id),
                        updateAt = entity.updateAt,
                        folderId = entity.folderId.ifEmpty { null }?.let(Uuid::parse),
                    )
                }
            }
    }

    suspend fun getLatestConversationIdOfAssistant(assistantId: Uuid): Uuid? =
        conversationDAO.getLatestConversationIdOfAssistant(assistantId.toString())?.let(Uuid::parse)

    suspend fun getConversationIdsOfAssistant(assistantId: Uuid): List<Uuid> =
        conversationDAO.getIdsOfAssistant(assistantId.toString()).map(Uuid::parse)

    suspend fun countConversationsOfAssistant(assistantId: Uuid): Int =
        conversationDAO.countOfAssistant(assistantId.toString())

    suspend fun getTitlesOfAssistant(assistantId: Uuid): Set<String> =
        conversationDAO.getTitlesOfAssistant(assistantId.toString()).toSet()

    fun getConversationsOfAssistantPaging(assistantId: Uuid): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.getConversationsOfAssistantPaging(assistantId.toString()) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    /** 不分助手、不分文件夹的全部会话，IM 模式的会话列表用 */
    fun getAllConversationsPaging(
        sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = {
            if (sortOrder == ConversationSortOrder.CREATE_TIME) {
                conversationDAO.getAllPagingByCreateTime()
            } else {
                conversationDAO.getAllPaging()
            }
        }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun getUnfiledConversationsOfAssistantPaging(
        assistantId: Uuid,
        sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = {
            if (sortOrder == ConversationSortOrder.CREATE_TIME) {
                conversationDAO.getUnfiledConversationsOfAssistantPagingByCreateTime(assistantId.toString())
            } else {
                conversationDAO.getUnfiledConversationsOfAssistantPaging(assistantId.toString())
            }
        }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun getConversationsOfFolderPaging(
        folderId: Uuid,
        sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = {
            if (sortOrder == ConversationSortOrder.CREATE_TIME) {
                conversationDAO.getConversationsOfFolderPagingByCreateTime(folderId.toString())
            } else {
                conversationDAO.getConversationsOfFolderPaging(folderId.toString())
            }
        }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    suspend fun getConversationsOfAssistantPage(
        assistantId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        val pagingSource = conversationDAO.getConversationsOfAssistantPaging(assistantId.toString())
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    suspend fun searchConversationsOfAssistantPage(
        assistantId: Uuid,
        titleKeyword: String,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        val pagingSource = conversationDAO.searchConversationsOfAssistantPaging(
            assistantId = assistantId.toString(),
            searchText = titleKeyword
        )
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    suspend fun getUnfiledConversationsOfAssistantPage(
        assistantId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult = loadConversationPage(
        conversationDAO.getUnfiledConversationsOfAssistantPaging(assistantId.toString()),
        offset,
        limit,
    )

    suspend fun getConversationsOfFolderPage(
        folderId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult = loadConversationPage(
        conversationDAO.getConversationsOfFolderPaging(folderId.toString()),
        offset,
        limit,
    )

    private suspend fun loadConversationPage(
        pagingSource: PagingSource<Int, LightConversationEntity>,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    fun searchConversations(titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversations(titleKeyword)
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    fun searchConversationsPaging(titleKeyword: String): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.searchConversationsPaging(titleKeyword) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun searchConversationsOfAssistant(assistantId: Uuid, titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversationsOfAssistant(assistantId.toString(), titleKeyword)
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    fun searchConversationsOfAssistantPaging(assistantId: Uuid, titleKeyword: String): Flow<PagingData<Conversation>> =
        Pager(
            config = PagingConfig(
                pageSize = PAGE_SIZE,
                initialLoadSize = INITIAL_LOAD_SIZE,
                enablePlaceholders = false
            ),
            pagingSourceFactory = {
                conversationDAO.searchConversationsOfAssistantPaging(
                    assistantId.toString(),
                    titleKeyword
                )
            }
        ).flow.map { pagingData ->
            pagingData.map { entity ->
                conversationSummaryToConversation(entity)
            }
        }

    suspend fun getConversationById(uuid: Uuid): Conversation? {
        val entity = conversationDAO.getConversationById(uuid.toString())
        return if (entity != null) {
            val nodes = loadMessageNodes(entity.id)
            conversationEntityToConversation(entity, nodes)
        } else {
            null
        }
    }

    suspend fun existsConversationById(uuid: Uuid): Boolean {
        return conversationDAO.existsById(uuid.toString())
    }

    suspend fun countConversations(): Int {
        return conversationDAO.countAll()
    }

    suspend fun countConversationsByAssistant(): Map<Uuid, Int> {
        return conversationDAO.countByAssistant().mapNotNull { row ->
            runCatching { Uuid.parse(row.assistantId) }.getOrNull()?.let { it to row.count }
        }.toMap()
    }

    suspend fun insertConversation(conversation: Conversation) {
        database.withTransaction {
            conversationDAO.insert(
                conversationToConversationEntity(conversation)
            )
            saveMessageNodes(conversation.id.toString(), conversation.messageNodes)
        }
        withIndexRecovery(Unit) { messageFtsManager.indexConversation(conversation) }
    }

    suspend fun updateConversation(conversation: Conversation, previous: Conversation? = null) {
        val conversationId = conversation.id.toString()
        database.withTransaction {
            conversationDAO.update(
                conversationToConversationEntity(conversation)
            )
            if (previous != null && previous.id == conversation.id) {
                syncMessageNodes(
                    messageNodeDAO = messageNodeDAO,
                    conversationId = conversationId,
                    previousNodes = previous.messageNodes,
                    currentNodes = conversation.messageNodes,
                )
            } else {
                // 删除旧的节点，插入新的节点
                messageNodeDAO.deleteByConversation(conversationId)
                saveMessageNodes(conversationId, conversation.messageNodes)
            }
        }
        withIndexRecovery(Unit) { messageFtsManager.indexConversation(conversation) }
    }

    suspend fun deleteConversation(conversation: Conversation) {
        // 获取完整的 Conversation（包含 messageNodes）以正确清理文件
        val fullConversation = if (conversation.messageNodes.isEmpty()) {
            getConversationById(conversation.id) ?: conversation
        } else {
            conversation
        }
        val conversationId = conversation.id.toString()
        withIndexRecovery(Unit) { messageFtsManager.deleteConversation(conversationId) }
        database.withTransaction {
            // 收藏表和会话没有外键，要单独删
            favoriteDAO.deleteNodeFavoritesOfConversation(conversationId)
            // message_node 会通过 CASCADE 自动删除
            conversationDAO.delete(
                conversationToConversationEntity(conversation)
            )
        }
        filesManager.deleteChatFiles(fullConversation.files)
    }

    /** 删除这些节点的收藏，节点从会话里移除后调用 */
    suspend fun deleteNodeFavorites(conversationId: Uuid, nodeIds: Collection<Uuid>) {
        nodeIds
            .map { NodeFavoriteAdapter.buildRefKey(conversationId.toString(), it.toString()) }
            .chunked(500)
            .forEach { favoriteDAO.deleteByRefKeys(it) }
    }

    suspend fun searchMessages(
        keyword: String,
        sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
        assistantId: Uuid? = null,
    ) = withIndexRecovery(emptyList()) {
        messageFtsManager.search(keyword, sort, assistantId?.let { listOf(it.toString()) })
    }

    /** 只在 [assistantIds] 这些助手的对话里搜索 */
    suspend fun searchMessagesOfAssistants(keyword: String, assistantIds: Set<Uuid>) =
        withIndexRecovery(emptyList()) {
            messageFtsManager.search(keyword, MessageSearchSort.RELEVANCE, assistantIds.map { it.toString() })
        }

    /**
     * 消息索引只是搜索用的派生数据，出错不能连累会话的保存和删除。
     * 索引报 SQLITE_CORRUPT 且主库完好时，重置索引表、在后台重建全部索引，本次操作返回 [fallback]；
     * 主库本身损坏则原样抛出。
     */
    private suspend fun <T> withIndexRecovery(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: SQLiteDatabaseCorruptException) {
        Log.e(TAG, "withIndexRecovery: message index operation hit corruption", e)
        // 删表和安排重建要一起做完：调用方（比如被 collectLatest 取消的搜索）若在两者之间被取消，
        // 索引表已经清空又不会再报错，搜索就一直是空的
        val recovered = withContext(NonCancellable) {
            messageFtsManager.resetIfOnlyIndexCorrupt().also { reset ->
                if (reset) {
                    appScope.launch {
                        runCatching { rebuildAllIndexes() }.onFailure {
                            if (it is CancellationException) throw it
                            Log.e(TAG, "withIndexRecovery: rebuilding message index failed", it)
                        }
                    }
                }
            }
        }
        if (!recovered) throw e
        fallback
    }

    suspend fun rebuildAllIndexes(onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }) =
        rebuildIndexMutex.withLock {
            messageFtsManager.deleteAll()
            val allIds = conversationDAO.getAllIds()
            val total = allIds.size
            allIds.forEachIndexed { index, id ->
                // 读会话和写索引放进同一个事务：事务持有写锁，并发的保存只能整个排在它之前或之后，
                // 不会在读出旧消息之后、写索引之前插进来，被这里用旧内容覆盖掉新索引
                database.withTransaction {
                    val entity = conversationDAO.getConversationById(id) ?: return@withTransaction
                    val nodes = loadMessageNodes(entity.id)
                    messageFtsManager.indexConversation(conversationEntityToConversation(entity, nodes))
                }
                onProgress(index + 1, total)
            }
        }

    fun conversationToConversationEntity(conversation: Conversation): ConversationEntity {
        require(conversation.messageNodes.none { it.messages.any { message -> message.hasBase64Part() } })
        return ConversationEntity(
            id = conversation.id.toString(),
            title = conversation.title,
            nodes = "[]", // nodes 现在存储在单独的表中
            createAt = conversation.createAt.toEpochMilli(),
            updateAt = conversation.updateAt.toEpochMilli(),
            assistantId = conversation.assistantId.toString(),
            chatSuggestions = JsonInstant.encodeToString(conversation.chatSuggestions).replaceLoneSurrogates(),
            isPinned = conversation.isPinned,
            customSystemPrompt = conversation.customSystemPrompt ?: "",
            modeInjectionIds = JsonInstant.encodeToString(conversation.modeInjectionIds),
            lorebookIds = JsonInstant.encodeToString(conversation.lorebookIds),
            workspaceCwd = conversation.workspaceCwd ?: "",
            folderId = conversation.folderId?.toString() ?: "",
            config = conversation.config?.let { JsonInstant.encodeToString(it).replaceLoneSurrogates() } ?: "",
            preview = conversation.computePreview().replaceLoneSurrogates(),
        )
    }

    fun conversationEntityToConversation(
        conversationEntity: ConversationEntity,
        messageNodes: List<MessageNode>
    ): Conversation {
        return Conversation(
            id = Uuid.parse(conversationEntity.id),
            title = conversationEntity.title,
            messageNodes = messageNodes.filter { it.messages.isNotEmpty() },
            createAt = Instant.ofEpochMilli(conversationEntity.createAt),
            updateAt = Instant.ofEpochMilli(conversationEntity.updateAt),
            assistantId = Uuid.parse(conversationEntity.assistantId),
            chatSuggestions = JsonInstant.decodeFromString(conversationEntity.chatSuggestions),
            isPinned = conversationEntity.isPinned,
            customSystemPrompt = conversationEntity.customSystemPrompt.ifEmpty { null },
            modeInjectionIds = JsonInstant.decodeFromString(conversationEntity.modeInjectionIds),
            lorebookIds = JsonInstant.decodeFromString(conversationEntity.lorebookIds),
            workspaceCwd = conversationEntity.workspaceCwd.ifEmpty { null },
            folderId = conversationEntity.folderId.ifEmpty { null }?.let { Uuid.parse(it) },
            config = conversationEntity.config.ifEmpty { null }?.let { JsonInstant.decodeFromString(it) },
            preview = conversationEntity.preview,
        )
    }

    fun getPinnedConversations(): Flow<List<Conversation>> {
        return conversationDAO
            .getPinnedConversations()
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    suspend fun updatePinStatus(conversationId: Uuid, isPinned: Boolean) {
        conversationDAO.updatePinStatus(
            id = conversationId.toString(),
            isPinned = isPinned,
        )
    }

    suspend fun updateConversationAssistant(conversationId: Uuid, assistantId: Uuid) {
        conversationDAO.updateAssistantId(conversationId.toString(), assistantId.toString())
    }

    /**
     * 只更新会话持有的配置（含注入绑定和工作目录），不重写消息节点。
     */
    suspend fun updateConversationConfig(conversation: Conversation) {
        conversationDAO.updateConfig(
            id = conversation.id.toString(),
            config = conversation.config?.let { JsonInstant.encodeToString(it).replaceLoneSurrogates() } ?: "",
            modeInjectionIds = JsonInstant.encodeToString(conversation.modeInjectionIds),
            lorebookIds = JsonInstant.encodeToString(conversation.lorebookIds),
            workspaceCwd = conversation.workspaceCwd ?: "",
        )
    }

    suspend fun updateTitle(conversationId: Uuid, title: String) {
        conversationDAO.updateTitle(conversationId.toString(), title)
    }

    suspend fun updateCustomSystemPrompt(conversationId: Uuid, customSystemPrompt: String?) {
        conversationDAO.updateCustomSystemPrompt(conversationId.toString(), customSystemPrompt ?: "")
    }

    suspend fun updateChatSuggestions(conversationId: Uuid, chatSuggestions: List<String>) {
        conversationDAO.updateChatSuggestions(
            id = conversationId.toString(),
            chatSuggestions = JsonInstant.encodeToString(chatSuggestions).replaceLoneSurrogates(),
        )
    }

    /**
     * 单列更新会话的文件夹归属，folderId 为 null 表示移出文件夹（未归类）。
     */
    suspend fun updateConversationFolderId(conversationId: Uuid, folderId: Uuid?) {
        conversationDAO.updateFolderId(
            id = conversationId.toString(),
            folderId = folderId?.toString() ?: ""
        )
    }

    private fun conversationSummaryToConversation(entity: LightConversationEntity): Conversation {
        return Conversation(
            id = Uuid.parse(entity.id),
            assistantId = Uuid.parse(entity.assistantId),
            title = entity.title,
            isPinned = entity.isPinned,
            createAt = Instant.ofEpochMilli(entity.createAt),
            updateAt = Instant.ofEpochMilli(entity.updateAt),
            messageNodes = emptyList(),
            folderId = entity.folderId.ifEmpty { null }?.let { Uuid.parse(it) },
            preview = entity.preview,
        )
    }

    private suspend fun loadMessageNodes(conversationId: String): List<MessageNode> {
        val favoriteNodeIds = favoriteDAO
            .getFavoriteNodeIdsOfConversation(conversationId)
            .mapNotNull { runCatching { Uuid.parse(it) }.getOrNull() }
            .toSet()

        return database.withTransaction {
            val nodes = mutableListOf<MessageNode>()
            var offset = 0
            val pageSize = 64
            while (true) {
                val page = try {
                    messageNodeDAO.getNodesOfConversationPaged(conversationId, pageSize, offset)
                } catch (e: SQLiteBlobTooBigException) {
                    e.printStackTrace()
                    offset += pageSize
                    continue
                } catch (e: CancellationException) {
                    // CancellationException 是 IllegalStateException 的子类，必须先重新抛出，否则取消后会在事务内无限循环
                    throw e
                } catch (e: IllegalStateException) {
                    e.printStackTrace()
                    offset += pageSize
                    continue
                }
                if (page.isEmpty()) break
                page.forEach { entity ->
                    val messages = decodeNodeMessages(entity) ?: return@forEach
                    val nodeId = Uuid.parse(entity.id)
                    nodes.add(
                        MessageNode(
                            id = nodeId,
                            messages = messages,
                            selectIndex = entity.selectIndex,
                            isFavorite = favoriteNodeIds.contains(nodeId)
                        )
                    )
                }
                offset += page.size
            }
            nodes
        }
    }

    private fun decodeNodeMessages(entity: MessageNodeEntity): List<UIMessage>? {
        try {
            return JsonInstant.decodeFromString<List<UIMessage>>(entity.messages)
        } catch (e: SerializationException) {
            // 旧版本写入的落单代理字符可能吞掉了 JSON 里的引号或反斜杠，先尝试还原
            val repaired = entity.messages.splitSqliteMergedSurrogates()
            if (repaired != entity.messages) {
                try {
                    return JsonInstant.decodeFromString<List<UIMessage>>(repaired).also {
                        Log.w(TAG, "decodeNodeMessages: repaired node ${entity.id}", e)
                    }
                } catch (_: SerializationException) {
                }
            }
            Log.e(TAG, "decodeNodeMessages: skip broken node ${entity.id}", e)
            return null
        }
    }

    private suspend fun saveMessageNodes(conversationId: String, nodes: List<MessageNode>) {
        val entities = nodes.mapIndexed { index, node ->
            MessageNodeEntity(
                id = node.id.toString(),
                conversationId = conversationId,
                nodeIndex = index,
                messages = encodeNodeMessages(node.messages),
                selectIndex = node.selectIndex
            )
        }
        messageNodeDAO.insertAll(entities)
    }
}

data class ConversationInvalidationMeta(
    val id: Uuid,
    val updateAt: Long,
    val folderId: Uuid?,
)

private const val NODE_DELETE_CHUNK_SIZE = 500

private data class MessageNodePositionUpdate(
    val nodeId: String,
    val nodeIndex: Int,
    val selectIndex: Int,
)

internal fun encodeNodeMessages(messages: List<UIMessage>): String =
    JsonInstant.encodeToString(messages).replaceLoneSurrogates()

internal suspend fun syncMessageNodes(
    messageNodeDAO: MessageNodeDAO,
    conversationId: String,
    previousNodes: List<MessageNode>,
    currentNodes: List<MessageNode>,
    encodeMessages: (List<UIMessage>) -> String = ::encodeNodeMessages,
) {
    if (previousNodes === currentNodes) return

    val previousById = HashMap<Uuid, IndexedValue<MessageNode>>(previousNodes.size)
    previousNodes.forEachIndexed { index, node ->
        previousById[node.id] = IndexedValue(index, node)
    }

    val nodesToUpsert = mutableListOf<MessageNodeEntity>()
    val positionUpdates = mutableListOf<MessageNodePositionUpdate>()

    currentNodes.forEachIndexed { index, node ->
        val previous = previousById.remove(node.id)
        if (previous == null) {
            nodesToUpsert.add(
                MessageNodeEntity(
                    id = node.id.toString(),
                    conversationId = conversationId,
                    nodeIndex = index,
                    messages = encodeMessages(node.messages),
                    selectIndex = node.selectIndex,
                )
            )
        } else {
            val prevNode = previous.value
            val messagesUnchanged = prevNode.messages === node.messages || prevNode.messages == node.messages
            if (messagesUnchanged) {
                if (previous.index != index || prevNode.selectIndex != node.selectIndex) {
                    positionUpdates.add(
                        MessageNodePositionUpdate(
                            nodeId = node.id.toString(),
                            nodeIndex = index,
                            selectIndex = node.selectIndex,
                        )
                    )
                }
            } else {
                nodesToUpsert.add(
                    MessageNodeEntity(
                        id = node.id.toString(),
                        conversationId = conversationId,
                        nodeIndex = index,
                        messages = encodeMessages(node.messages),
                        selectIndex = node.selectIndex,
                    )
                )
            }
        }
    }

    if (previousById.isNotEmpty()) {
        previousById.keys
            .map { it.toString() }
            .chunked(NODE_DELETE_CHUNK_SIZE)
            .forEach { messageNodeDAO.deleteByIds(it) }
    }

    positionUpdates.forEach { update ->
        messageNodeDAO.updateNodePosition(
            nodeId = update.nodeId,
            nodeIndex = update.nodeIndex,
            selectIndex = update.selectIndex,
        )
    }

    if (nodesToUpsert.isNotEmpty()) {
        messageNodeDAO.insertAll(nodesToUpsert)
    }
}

/**
 * 轻量级的会话查询结果，不包含 nodes 和 suggestions 字段
 */
data class LightConversationEntity(
    val id: String,
    val assistantId: String,
    val title: String,
    val isPinned: Boolean,
    val createAt: Long,
    val updateAt: Long,
    val folderId: String = "",
    val preview: String = "",
)

data class ConversationPageResult(
    val items: List<Conversation>,
    val nextOffset: Int?,
)
