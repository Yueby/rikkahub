package me.rerere.rikkahub.enhancement.settingsagent

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class AssistantDeleteAgentToolTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun deletesAssistantByUuidAndByNameWithSnapshotAndCleanup() = runBlocking {
        val host = Assistant(name = "Host Helper")
        val alpha = Assistant(name = "Alpha Writer")
        val beta = Assistant(name = "Beta Coder")
        val cleaned = mutableListOf<Pair<Uuid, List<Uuid>>>()

        withDeleteTool(
            assistants = listOf(host, alpha, beta),
            selectedAssistantId = alpha.id,
            currentAssistantId = host.id,
            cleaner = AssistantDeletionCleaner { deleted, remaining ->
                cleaned += deleted.id to remaining.map { it.id }
                AssistantCleanupResult(deletedConversations = 3, deletedMemories = 2)
            },
        ) { store, snapshots, tool ->
            val byUuid = tool.call("""{"assistant_id":"${alpha.id}","reason":"清理测试助手 Alpha"}""")
            assertNullError(byUuid)
            assertEquals(alpha.id.toString(), byUuid.str("assistantId"))
            assertEquals("Alpha Writer", byUuid.str("assistantName"))
            assertEquals(3, byUuid["deletedConversations"]!!.jsonPrimitive.int)
            assertEquals(2, byUuid["deletedMemories"]!!.jsonPrimitive.int)
            assertEquals(listOf(host.id, beta.id), store.awaitLoaded().assistants.map { it.id })
            assertEquals(host.id, store.awaitLoaded().assistantId)
            assertEquals(listOf(alpha.id to listOf(host.id, beta.id)), cleaned)

            val snapAfterAlpha = snapshots.listSnapshots().first()
            assertEquals("assistant_delete", snapAfterAlpha.source)
            assertEquals("清理测试助手 Alpha", snapAfterAlpha.summary)
            assertEquals(listOf("/assistants[id=${alpha.id}]"), snapAfterAlpha.changedPaths)
            assertEquals(snapAfterAlpha.id, byUuid.str("snapshotId"))

            val byName = tool.call("""{"assistant_id":"bEtA cOdEr"}""")
            assertNullError(byName)
            assertEquals(beta.id.toString(), byName.str("assistantId"))
            assertEquals(listOf(host.id), store.awaitLoaded().assistants.map { it.id })

            // Restoring the snapshot brings back beta's config without removing any current assistant.
            val betaSnapshotId = byName.str("snapshotId")!!
            assertTrue(snapshots.restore(betaSnapshotId, store, isAgentRollback = true) { true }.isSuccess)
            assertEquals(listOf(host.id, beta.id), store.awaitLoaded().assistants.map { it.id })
        }
    }

    @Test
    fun rejectsDeletingCurrentChatAssistantAndLastRemainingAssistant() = runBlocking {
        val host = Assistant(name = "Host Helper")
        val other = Assistant(name = "Other Assistant")
        var cleanupCalls = 0

        withDeleteTool(
            assistants = listOf(host, other),
            selectedAssistantId = host.id,
            currentAssistantId = host.id,
            cleaner = AssistantDeletionCleaner { _, _ ->
                cleanupCalls++
                AssistantCleanupResult()
            },
        ) { store, snapshots, tool ->
            val selfDelete = tool.call("""{"assistant_id":"${host.id}"}""")
            assertTrue(selfDelete.str("error").orEmpty().contains("currently hosting this chat"))
            assertEquals(2, store.awaitLoaded().assistants.size)
            assertEquals(0, cleanupCalls)
            assertTrue(snapshots.listSnapshots().isEmpty())
        }

        val sole = Assistant(name = "Only Assistant")
        withDeleteTool(
            assistants = listOf(sole),
            selectedAssistantId = sole.id,
            currentAssistantId = null,
            cleaner = AssistantDeletionCleaner { _, _ ->
                cleanupCalls++
                AssistantCleanupResult()
            },
        ) { store, snapshots, tool ->
            val lastDelete = tool.call("""{"assistant_id":"${sole.id}"}""")
            assertTrue(lastDelete.str("error").orEmpty().contains("last remaining assistant"))
            assertEquals(listOf(sole.id), store.awaitLoaded().assistants.map { it.id })
            assertEquals(0, cleanupCalls)
            assertTrue(snapshots.listSnapshots().isEmpty())
        }
    }

    @Test
    fun rejectsAmbiguousAndMissingAssistants() = runBlocking {
        val host = Assistant(name = "Host")
        val twin1 = Assistant(name = "Twin")
        val twin2 = Assistant(name = "Twin")

        withDeleteTool(
            assistants = listOf(host, twin1, twin2),
            selectedAssistantId = host.id,
            currentAssistantId = host.id,
        ) { store, _, tool ->
            val ambiguous = tool.call("""{"assistant_id":"twin"}""")
            assertTrue(ambiguous.str("error").orEmpty().contains("Ambiguous"))
            assertEquals(3, store.awaitLoaded().assistants.size)

            val missing = tool.call("""{"assistant_id":"NonExistent"}""")
            assertTrue(missing.str("error").orEmpty().contains("does not exist"))

            val exact = tool.call("""{"assistant_id":"${twin2.id}"}""")
            assertNullError(exact)
            assertEquals(listOf(host.id, twin1.id), store.awaitLoaded().assistants.map { it.id })
        }
    }

    @Test
    fun requiresApprovalAndRedactsSecretsInNameAndReason() = runBlocking {
        assertTrue(SettingsAgentToolNames.ASSISTANT_DELETE in SettingsAgentToolNames.ALL)
        assertTrue(settingsAgentToolNeedsApproval(SettingsAgentToolNames.ASSISTANT_DELETE))

        val host = Assistant(name = "Host")
        val leaky = Assistant(name = "Helper sk-1234567890abcd")

        withDeleteTool(
            assistants = listOf(host, leaky),
            selectedAssistantId = host.id,
            currentAssistantId = host.id,
        ) { _, snapshots, tool ->
            assertTrue(tool.needsApproval(JsonObject(emptyMap())))
            val result = tool.call(
                """{"assistant_id":"${leaky.id}","reason":"Remove token Bearer super-secret-token"}""",
            )
            assertNullError(result)
            val resultText = result.toString()
            assertFalse(resultText.contains("sk-1234567890abcd"))
            assertFalse(resultText.contains("super-secret-token"))
            assertTrue(result.str("assistantName").orEmpty().contains("[REDACTED]"))
            assertFalse(snapshots.listSnapshots().first().summary.contains("super-secret-token"))
        }
    }

    @Test
    fun settingsPatchStillRejectsDirectRemovalAndGuidesToAssistantDelete() {
        val a1 = Assistant(name = "One")
        val a2 = Assistant(name = "Two")
        val settings = Settings(assistants = listOf(a1, a2)).normalized()
        val error = assertThrows(IllegalArgumentException::class.java) {
            SettingsPathEngine.applyPatch(
                settings,
                listOf(SettingsPatchOperation("remove", "/assistants/1")),
                allowSensitiveWrites = true,
            )
        }
        assertTrue(error.message.orEmpty().contains("删除助手"))
        assertTrue(error.message.orEmpty().contains(SettingsAgentToolNames.ASSISTANT_DELETE))
    }

    private suspend fun withDeleteTool(
        assistants: List<Assistant>,
        selectedAssistantId: Uuid,
        currentAssistantId: Uuid?,
        cleaner: AssistantDeletionCleaner = AssistantDeletionCleaner { _, _ -> AssistantCleanupResult() },
        block: suspend (SettingsStore, SettingsSnapshotStore, Tool) -> Unit,
    ) {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val disk = PreferenceDataStoreFactory.create(scope = scope) {
                folder.newFile("${Uuid.random()}.preferences_pb")
            }
            val store = SettingsStore(disk, scope)
            store.update {
                it.copy(
                    assistants = assistants,
                    assistantId = selectedAssistantId,
                ).normalized()
            }
            val snapshots = SettingsSnapshotStore(folder.newFolder())
            val tool = createAssistantDeleteTool(
                settingsStore = store,
                snapshots = snapshots,
                currentAssistantId = currentAssistantId,
                assistantCleaner = cleaner,
            )
            block(store, snapshots, tool)
        } finally {
            scope.cancel()
        }
    }

    private suspend fun Tool.call(json: String): JsonObject {
        val output = execute(Json.parseToJsonElement(json))
        val text = output.filterIsInstance<UIMessagePart.Text>().single().text
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun JsonObject.str(key: String): String? = get(key)?.jsonPrimitive?.content

    private fun assertNullError(result: JsonObject) {
        assertFalse("Unexpected error: ${result["error"]}", "error" in result)
        assertNotNull(result["snapshotId"])
    }
}
