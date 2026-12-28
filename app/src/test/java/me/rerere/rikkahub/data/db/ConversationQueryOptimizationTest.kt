package me.rerere.rikkahub.data.db

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.db.dao.AssistantConversationCount
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.ConversationDayCount
import me.rerere.rikkahub.data.db.dao.ConversationInvalidationMetaEntity
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.repository.ConversationInvalidationMeta
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.LightConversationEntity
import me.rerere.rikkahub.web.routes.buildConversationInvalidationKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.uuid.Uuid

class ConversationQueryOptimizationTest {

    @Test
    fun schema37DefinesAllFourCompositeIndexes() {
        val schemaFile = resolveSchemaFile("37.json")
        val root = Json.parseToJsonElement(schemaFile.readText()).jsonObject
        val database = root["database"]!!.jsonObject
        assertEquals(37, database["version"]!!.jsonPrimitive.content.toInt())

        val conversationEntity = database["entities"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tableName"]!!.jsonPrimitive.content == "ConversationEntity" }

        val actualIndexes = conversationEntity["indices"]!!.jsonArray
            .map { it.jsonObject }
            .associate { indexObj ->
                indexObj["name"]!!.jsonPrimitive.content to
                    indexObj["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }
            }

        assertEquals(
            mapOf(
                "index_ConversationEntity_assistant_id_is_pinned_update_at" to
                    listOf("assistant_id", "is_pinned", "update_at"),
                "index_ConversationEntity_assistant_id_folder_id_is_pinned_update_at" to
                    listOf("assistant_id", "folder_id", "is_pinned", "update_at"),
                "index_ConversationEntity_folder_id_is_pinned_update_at" to
                    listOf("folder_id", "is_pinned", "update_at"),
                "index_ConversationEntity_is_pinned_update_at" to
                    listOf("is_pinned", "update_at"),
            ),
            actualIndexes,
        )
    }

    @Test
    fun invalidationMetaProjectionAvoidsFullEntityDecodeAndPreservesKeyFormat() = runTest {
        val assistantId = Uuid.random()
        val folderId = Uuid.random()
        val c1 = Uuid.random()
        val c2 = Uuid.random()

        val dao = NarrowOnlyConversationDAO(
            invalidationMeta = listOf(
                ConversationInvalidationMetaEntity(id = c1.toString(), updateAt = 2000L, folderId = folderId.toString()),
                ConversationInvalidationMetaEntity(id = c2.toString(), updateAt = 1000L, folderId = ""),
            ),
        )
        val repo = newRepository(dao)

        val meta = repo.getConversationInvalidationMetaOfAssistant(assistantId).first()
        assertEquals(
            listOf(
                ConversationInvalidationMeta(id = c1, updateAt = 2000L, folderId = folderId),
                ConversationInvalidationMeta(id = c2, updateAt = 1000L, folderId = null),
            ),
            meta,
        )

        val activeJob = Job()
        val keys = buildConversationInvalidationKeys(
            conversations = meta,
            generationJobs = mapOf(c1 to activeJob, c2 to null),
        )
        assertEquals(
            listOf(
                "$c1|2000|true|$folderId",
                "$c2|1000|false|",
            ),
            keys,
        )
        assertEquals(0, dao.fullSelectCalls)
    }

    @Test
    fun latestIdIdsAndCountQueriesAvoidFullEntityDecode() = runTest {
        val assistantId = Uuid.random()
        val c1 = Uuid.random()
        val c2 = Uuid.random()

        val dao = NarrowOnlyConversationDAO(
            latestId = c1.toString(),
            assistantIds = listOf(c1.toString(), c2.toString()),
            assistantCount = 2,
        )
        val repo = newRepository(dao)

        assertEquals(c1, repo.getLatestConversationIdOfAssistant(assistantId))
        assertEquals(listOf(c1, c2), repo.getConversationIdsOfAssistant(assistantId))
        assertEquals(2, repo.countConversationsOfAssistant(assistantId))
        assertEquals(0, dao.fullSelectCalls)

        val emptyRepo = newRepository(NarrowOnlyConversationDAO(latestId = null))
        assertNull(emptyRepo.getLatestConversationIdOfAssistant(assistantId))
    }

    @Test
    fun assistantPagingUsesLightProjectionWithoutJsonDecoding() = runTest {
        val assistantId = Uuid.random()
        val folderId = Uuid.random()
        val c1 = Uuid.random()
        val dao = NarrowOnlyConversationDAO(
            lightItems = listOf(
                LightConversationEntity(
                    id = c1.toString(),
                    assistantId = assistantId.toString(),
                    title = "History Item",
                    isPinned = true,
                    createAt = 1000L,
                    updateAt = 2000L,
                    folderId = folderId.toString(),
                    preview = "hello",
                ),
            ),
        )
        val repo = newRepository(dao)

        val page = repo.getConversationsOfAssistantPage(assistantId, offset = 0, limit = 20)
        assertEquals(1, page.items.size)
        assertEquals(c1, page.items[0].id)
        assertEquals("History Item", page.items[0].title)
        assertTrue(page.items[0].isPinned)
        assertEquals(folderId, page.items[0].folderId)
        assertEquals(0, dao.fullSelectCalls)
    }

    @Test
    fun pagingDispatchesToDirectUpdateAtQueriesByDefault() = runTest {
        val assistantId = Uuid.random()
        val folderId = Uuid.random()
        val dao = NarrowOnlyConversationDAO()
        val repo = newRepository(dao)

        repo.getUnfiledConversationsOfAssistantPage(assistantId, offset = 0, limit = 20)
        repo.getConversationsOfFolderPage(folderId, offset = 0, limit = 20)

        assertEquals(1, dao.unfiledUpdateAtCalls)
        assertEquals(0, dao.unfiledCreateAtCalls)
        assertEquals(1, dao.folderUpdateAtCalls)
        assertEquals(0, dao.folderCreateAtCalls)

        // Ensure CREATE_TIME dispatch does not throw
        repo.getUnfiledConversationsOfAssistantPaging(assistantId, ConversationSortOrder.CREATE_TIME)
        repo.getConversationsOfFolderPaging(folderId, ConversationSortOrder.CREATE_TIME)
        assertFalse(dao.fullSelectCalls > 0)
    }

    private fun resolveSchemaFile(name: String): File {
        val candidates = listOf(
            File("schemas/me.rerere.rikkahub.data.db.AppDatabase/$name"),
            File("app/schemas/me.rerere.rikkahub.data.db.AppDatabase/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate schema file $name in ${candidates.map { it.absolutePath }}")
    }

    private fun newRepository(dao: ConversationDAO): ConversationRepository {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val repo = allocateInstance.invoke(theUnsafe, ConversationRepository::class.java) as ConversationRepository
        ConversationRepository::class.java.getDeclaredField("conversationDAO").apply {
            isAccessible = true
            set(repo, dao)
        }
        return repo
    }

    private class NarrowOnlyConversationDAO(
        private val invalidationMeta: List<ConversationInvalidationMetaEntity> = emptyList(),
        private val latestId: String? = null,
        private val assistantIds: List<String> = emptyList(),
        private val assistantCount: Int = 0,
        private val lightItems: List<LightConversationEntity> = emptyList(),
    ) : ConversationDAO {
        var fullSelectCalls = 0
        var unfiledUpdateAtCalls = 0
        var unfiledCreateAtCalls = 0
        var folderUpdateAtCalls = 0
        var folderCreateAtCalls = 0

        override fun getConversationsOfAssistant(assistantId: String): Flow<List<ConversationEntity>> {
            fullSelectCalls++
            throw AssertionError("getConversationsOfAssistant (SELECT *) must not be called by metadata callers")
        }

        override fun getInvalidationMetaOfAssistant(assistantId: String): Flow<List<ConversationInvalidationMetaEntity>> =
            flowOf(invalidationMeta)

        override suspend fun getLatestConversationIdOfAssistant(assistantId: String): String? = latestId

        override suspend fun getIdsOfAssistant(assistantId: String): List<String> = assistantIds

        override suspend fun countOfAssistant(assistantId: String): Int = assistantCount

        override fun getConversationsOfAssistantPaging(assistantId: String): PagingSource<Int, LightConversationEntity> =
            ListPagingSource(lightItems)

        override fun getUnfiledConversationsOfAssistantPaging(assistantId: String): PagingSource<Int, LightConversationEntity> {
            unfiledUpdateAtCalls++
            return ListPagingSource(lightItems)
        }

        override fun getUnfiledConversationsOfAssistantPagingByCreateTime(
            assistantId: String,
        ): PagingSource<Int, LightConversationEntity> {
            unfiledCreateAtCalls++
            return ListPagingSource(lightItems)
        }

        override fun getConversationsOfFolderPaging(folderId: String): PagingSource<Int, LightConversationEntity> {
            folderUpdateAtCalls++
            return ListPagingSource(lightItems)
        }

        override fun getConversationsOfFolderPagingByCreateTime(
            folderId: String,
        ): PagingSource<Int, LightConversationEntity> {
            folderCreateAtCalls++
            return ListPagingSource(lightItems)
        }

        override fun getAllPaging(): PagingSource<Int, LightConversationEntity> = ListPagingSource(lightItems)
        override fun getAllPagingByCreateTime(): PagingSource<Int, LightConversationEntity> = ListPagingSource(lightItems)
        override fun getAll(): Flow<List<ConversationEntity>> = error("unused")
        override suspend fun getTitlesOfAssistant(assistantId: String): List<String> = error("unused")
        override suspend fun getRecentConversationsOfAssistant(assistantId: String, limit: Int): List<ConversationEntity> = error("unused")
        override fun searchConversations(searchText: String): Flow<List<ConversationEntity>> = error("unused")
        override fun searchConversationsPaging(searchText: String): PagingSource<Int, LightConversationEntity> = error("unused")
        override fun searchConversationsOfAssistant(assistantId: String, searchText: String): Flow<List<ConversationEntity>> = error("unused")
        override fun searchConversationsOfAssistantPaging(assistantId: String, searchText: String): PagingSource<Int, LightConversationEntity> = error("unused")
        override fun getConversationFlowById(id: String): Flow<ConversationEntity?> = error("unused")
        override suspend fun getAllIds(): List<String> = error("unused")
        override suspend fun getConversationById(id: String): ConversationEntity? = error("unused")
        override suspend fun existsById(id: String): Boolean = error("unused")
        override suspend fun insert(conversation: ConversationEntity) = error("unused")
        override suspend fun update(conversation: ConversationEntity) = error("unused")
        override suspend fun delete(conversation: ConversationEntity) = error("unused")
        override suspend fun resetConversationNodes(id: String) = error("unused")
        override suspend fun deleteById(id: String) = error("unused")
        override suspend fun deleteAll() = error("unused")
        override fun getPinnedConversations(): Flow<List<ConversationEntity>> = error("unused")
        override suspend fun updatePinStatus(id: String, isPinned: Boolean) = error("unused")
        override suspend fun updateAssistantId(id: String, assistantId: String) = error("unused")
        override suspend fun updateFolderId(id: String, folderId: String) = error("unused")
        override suspend fun updateTitle(id: String, title: String) = error("unused")
        override suspend fun updateCustomSystemPrompt(id: String, customSystemPrompt: String) = error("unused")
        override suspend fun updateChatSuggestions(id: String, chatSuggestions: String) = error("unused")
        override suspend fun updateConfig(id: String, config: String, modeInjectionIds: String, lorebookIds: String, workspaceCwd: String) = error("unused")
        override suspend fun clearFolder(folderId: String) = error("unused")
        override suspend fun countAll(): Int = error("unused")
        override suspend fun countByAssistant(): List<AssistantConversationCount> = error("unused")
        override suspend fun getConversationCountPerDay(startMillis: Long): List<ConversationDayCount> = error("unused")
    }

    private class ListPagingSource(
        private val items: List<LightConversationEntity>,
    ) : PagingSource<Int, LightConversationEntity>() {
        override fun getRefreshKey(state: PagingState<Int, LightConversationEntity>): Int? = null
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, LightConversationEntity> =
            LoadResult.Page(data = items, prevKey = null, nextKey = null)
    }
}
