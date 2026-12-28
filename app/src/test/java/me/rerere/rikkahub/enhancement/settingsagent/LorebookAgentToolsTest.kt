package me.rerere.rikkahub.enhancement.settingsagent

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection.RegexInjection
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames.LOREBOOK_SEARCH
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LorebookAgentToolsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val river = RegexInjection(name = "River", keywords = listOf("Waterfall"), content = "Hidden cavern")
    private val tower = RegexInjection(name = "Tower", content = "Moonlit".repeat(150), constantActive = true, enabled = false)
    private val atlas = Lorebook(name = "World Atlas", entries = listOf(river, tower))
    private val archive = Lorebook(name = "Archive", enabled = false, entries = listOf(river.copy(name = "Map")))

    @Test
    fun searchesByBookNameEntryNameKeywordAndContent() = withTools {
        val byBook = call(LOREBOOK_SEARCH, """{"lorebook_id":"aTLaS"}""")
        assertEquals(listOf("World Atlas"), byBook["lorebooks"]!!.jsonArray.map { it.jsonObject.text("lorebookName") })
        assertEquals(listOf("River", "Tower"), byBook.entryNames())
        assertFalse("contentPreview" in byBook["entries"]!!.jsonArray.first().jsonObject)

        for (query in listOf("rIVER", "WATERFALL", "cAVERN")) {
            val result = call(LOREBOOK_SEARCH, """{"lorebook_id":"${atlas.id}","query":"$query","include_content":true,"max_content_chars":6}""")
            val entry = result["entries"]!!.jsonArray.single().jsonObject
            assertEquals(river.id.toString(), entry.text("entryId"))
            assertEquals("Hidden", entry.text("contentPreview"))
            assertEquals(13, entry["contentChars"]!!.jsonPrimitive.int)
        }

        val enabled = call(LOREBOOK_SEARCH, """{"enabled_only":true}""")
        assertEquals(listOf("River"), enabled.entryNames())
        val defaultPreview = call(LOREBOOK_SEARCH, """{"query":"tower","include_content":true}""")
        assertEquals(800, defaultPreview["entries"]!!.jsonArray.single().jsonObject.text("contentPreview").length)
        val limited = call(LOREBOOK_SEARCH, """{"lorebook_id":"Atlas","limit":0}""")
        assertEquals(listOf("River"), limited.entryNames())
        assertTrue(limited["hasMore"]!!.jsonPrimitive.boolean)
        val next = limited["nextOffset"]!!.jsonPrimitive.int
        val rest = call(LOREBOOK_SEARCH, """{"lorebook_id":"Atlas","offset":$next}""")
        assertEquals(listOf("Tower"), rest.entryNames())
        assertFalse("nextOffset" in rest)
    }

    @Test
    fun largeMultibytePreviewKeepsMatchingContextAndTarget() = withTools {
        val entry = river.copy(content = "林".repeat(9000) + "庭前落雨")
        store.update { it.copy(lorebooks = listOf(atlas.copy(entries = listOf(entry)))) }
        val result = call(LOREBOOK_SEARCH, """{"query":"落雨","include_content":true,"max_content_chars":8000}""")
        val hit = result["entries"]!!.jsonArray.single().jsonObject
        assertTrue(hit.text("editPath").contains(entry.id.toString()))
        assertTrue(hit["hits"]!!.jsonArray.single().jsonObject.text("text").contains("庭前落雨"))
    }

    @Test
    fun farEndSearchFeedsApprovedEditAndUndoWithoutRestoringOtherSettings() = withTools {
        val entry = river.copy(content = "x".repeat(12000) + " OLD village")
        store.update { it.copy(lorebooks = listOf(atlas.copy(entries = listOf(entry)))) }
        val summary = call(LOREBOOK_SEARCH, """{"query":"old"}""")["entries"]!!.jsonArray.single().jsonObject
        assertFalse("hits" in summary || "contentPreview" in summary)
        val result = call(LOREBOOK_SEARCH, """{"query":"old","include_content":true}""")
        val hit = result["entries"]!!.jsonArray.single().jsonObject
        assertTrue(hit["hits"]!!.jsonArray.single().jsonObject.text("text").contains("OLD village"))
        val path = hit.text("editPath")
        assertEquals("/lorebooks[id=${atlas.id}]/entries[id=${entry.id}]/content", path)
        val tool = createSettingsEditTool(store, SettingsAgentPolicyStore(), snapshots)
        val args = Json.parseToJsonElement(
            """{"path":"$path","revision":${hit["revision"]},"edits":[{"oldText":"OLD","newText":"NEW"}],"reason":"更新村落"}"""
        )
        assertTrue(tool.needsApproval(args))
        suspend fun edit(input: kotlinx.serialization.json.JsonElement): JsonObject =
            Json.parseToJsonElement((tool.execute(input).single() as UIMessagePart.Text).text).jsonObject
        val changed = edit(args)
        assertEquals("pre_patch", snapshots.listSnapshots().single().source)
        assertEquals("更新村落", changed.text("summary"))
        assertFalse(changed.toString().contains("x".repeat(1000)))
        assertTrue("error" in edit(args))
        assertEquals(1, snapshots.listSnapshots().size)
        store.update { it.copy(titlePrompt = "preserved") }
        val inverse = Json.parseToJsonElement(
            """{"path":"$path","revision":${changed["revision"]},"edits":${changed["inverseEdits"]}}"""
        )
        assertFalse("error" in edit(inverse))
        assertEquals("preserved", store.awaitLoaded().titlePrompt)
        assertEquals(entry, store.awaitLoaded().lorebooks.single().entries.single())
    }

    @Test
    fun settingsEditSelectsTheIntendedOccurrenceInLorebookContentAndPrompts() = withTools {
        val text = "北🙂村落\r\n南🌧村落"
        val entry = river.copy(content = text)
        store.update { it.copy(titlePrompt = text, lorebooks = listOf(atlas.copy(entries = listOf(entry)))) }
        val tool = createSettingsEditTool(store, SettingsAgentPolicyStore(), snapshots)
        val publishedEntry = call(LOREBOOK_SEARCH, """{"query":"村落","include_content":true}""")
            .getValue("entries").jsonArray.single().jsonObject
        val entryHits = publishedEntry.getValue("hits").jsonArray.single().jsonObject.getValue("matchOffsets").jsonArray
        assertEquals(listOf(JsonPrimitive(text.indexOf("村落")), JsonPrimitive(text.lastIndexOf("村落"))), entryHits)
        for ((index, path) in listOf(publishedEntry.text("editPath"), "/titlePrompt").withIndex()) {
            val page = SettingsPathEngine.readPath(store.awaitLoaded(), path, query = "村落")
            val hits = page.getValue("hits").jsonArray.single().jsonObject.getValue("matchOffsets").jsonArray
            assertEquals(entryHits, hits)
            suspend fun edit(offset: String): JsonObject {
                val args = Json.parseToJsonElement(
                    """{"path":"$path","revision":${page["revision"]},"edits":[{"oldText":"村落","newText":"港口"$offset}]}""",
                )
                return Json.parseToJsonElement((tool.execute(args).single() as UIMessagePart.Text).text).jsonObject
            }
            assertEquals("AMBIGUOUS_MATCH", edit("").text("errorCode"))
            // Position 2 splits the first emoji's surrogate pair.
            assertEquals("OFFSET_MISMATCH", edit(""","matchOffset":2""").text("errorCode"))
            assertEquals(index, snapshots.listSnapshots().size)
            assertEquals(JsonPrimitive(text), SettingsPathEngine.readPath(store.awaitLoaded(), path)["value"])
            assertFalse("error" in edit(""","matchOffset":${hits.last()}"""))
            assertEquals(JsonPrimitive("北🙂村落\r\n南🌧港口"), SettingsPathEngine.readPath(store.awaitLoaded(), path)["value"])
            assertEquals("STALE_REVISION", edit(""","matchOffset":${hits.first()}""").text("errorCode"))
            assertEquals(index + 1, snapshots.listSnapshots().size)
        }
    }

    @Test
    fun searchRedactsEmbeddedCredentialsBeforeMatchingAndTruncating() = withTools {
        val credentials = listOf(
            "embedded-user:embedded-pass",
            "bearer-value",
            "sk-abcdefghijklmnop",
            "ghp_abcdefghijklmnopqrst",
            "AIzaabcdefghijklmnopqrst",
            "xoxb-1234567890",
            "assigned-key",
            "assigned-password",
            "assigned-secret",
            "assigned-authorization",
            "quoted-relative-key",
            "bare-relative-token",
            "dXNlcjpwYXNz",
            "YTpi",
            "digest-alice",
            "digest-nonce",
            "digest-resp123",
        )
        val content = """
            Visit https://${credentials[0]}@example.test/path
            Send Bearer ${credentials[1]}
            Tokens ${credentials[2]} ${credentials[3]} ${credentials[4]} ${credentials[5]}
            environment: api_key=${credentials[6]}
            password: ${credentials[7]}
            secret=${credentials[8]}
            authorization: Basic ${credentials[9]}
            fetch("/v1/chat?api_key=${credentials[10]}")
            fetch('api/chat?token=${credentials[11]}&keep=1')
            header Basic ${credentials[12]}
            short Basic ${credentials[13]}
            Digest username="${credentials[14]}", nonce="${credentials[15]}", response="${credentials[16]}"
            Basic setup helper
        """.trimIndent()
        val entry = river.copy(content = content)
        store.update { it.copy(lorebooks = listOf(atlas.copy(entries = listOf(entry)))) }

        val result = call(LOREBOOK_SEARCH, """{"query":"example.test","include_content":true}""")
        val preview = result["entries"]!!.jsonArray.single().jsonObject.text("contentPreview")
        assertTrue(preview.startsWith("Visit https://[REDACTED]@example.test/path"))
        assertTrue(preview.contains("""fetch("/v1/chat?api_key=[REDACTED]")"""))
        assertTrue(preview.contains("""fetch('api/chat?token=[REDACTED]&keep=1')"""))
        assertTrue(preview.contains("short Basic [REDACTED]"))
        assertTrue(preview.contains("Digest [REDACTED]"))
        assertTrue(preview.contains("Basic setup helper"))
        for (credential in credentials) {
            assertFalse(credential, preview.contains(credential))
            assertTrue(credential, call(LOREBOOK_SEARCH, """{"query":"$credential"}""").entryNames().isEmpty())
        }
        val truncated = call(LOREBOOK_SEARCH, """{"include_content":true,"max_content_chars":19}""")
        assertEquals(
            "Visit https://[REDA",
            truncated["entries"]!!.jsonArray.single().jsonObject.text("contentPreview"),
        )
    }

    @Test
    fun createsAndUpdatesEntryAndRollsBackToPreviousState() = withTools {
        val invalid = call(LOREBOOK_UPSERT_ENTRY, """{"lorebook_id":"world atlas","name":"Village"}""")
        assertTrue("error" in invalid)
        assertTrue(snapshots.listSnapshots().isEmpty())
        val created = call(
            LOREBOOK_UPSERT_ENTRY,
            """{"lorebook_id":"world atlas","name":"Village","content":"Near the sea","keywords":["village"],"position":"AT_DEPTH","depth":3,"priority":5}""",
        )
        assertEquals("created", created.text("action"))
        assertEquals(atlas.id.toString(), created.text("lorebookId"))
        assertTrue(created.text("summary").contains("新增世界书「World Atlas」"))
        val previous = snapshots.readSnapshotSettings(created.text("snapshotId"))!!
        assertEquals("lorebook_upsert", previous.first.source)
        assertEquals(atlas, previous.second.lorebooks.first())
        val newEntry = store.awaitLoaded().lorebooks.first().entries.last()
        assertEquals(created.text("entryId"), newEntry.id.toString())
        assertEquals(InjectionPosition.AT_DEPTH, newEntry.position)
        assertEquals(3, newEntry.injectDepth)

        val updated = call(
            LOREBOOK_UPSERT_ENTRY,
            """{"lorebook_id":"${atlas.id}","entry_id":"${newEntry.id}","content":"Along the coast","priority":5,"reason":"修改村庄位置"}""",
        )
        assertEquals("updated", updated.text("action"))
        assertEquals("修改村庄位置", updated.text("summary"))
        assertEquals(listOf("content"), updated["changedFields"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(newEntry.copy(content = "Along the coast"), store.awaitLoaded().lorebooks.first().entries.last())
        snapshots.restore(updated.text("snapshotId"), store).getOrThrow()
        assertEquals(newEntry, store.awaitLoaded().lorebooks.first().entries.last())
        snapshots.restore(created.text("snapshotId"), store).getOrThrow()
        assertEquals(listOf(atlas, archive), store.awaitLoaded().lorebooks)
    }

    @Test
    fun upsertAcceptsSerializedInjectionPositionAndRejectsInvalidPosition() = withTools {
        val updated = call(
            LOREBOOK_UPSERT_ENTRY,
            """{"lorebook_id":"${atlas.id}","entry_id":"${river.id}","position":"at_depth","depth":2}""",
        )
        assertEquals("updated", updated.text("action"))
        val updatedEntry = river.copy(position = InjectionPosition.AT_DEPTH, injectDepth = 2)
        val expected = listOf(atlas.copy(entries = listOf(updatedEntry, tower)), archive)
        assertEquals(expected, store.awaitLoaded().lorebooks)

        val rejected = call(
            LOREBOOK_UPSERT_ENTRY,
            """{"lorebook_id":"${atlas.id}","entry_id":"${river.id}","position":"somewhere","depth":1}""",
        )
        assertEquals("Invalid position: somewhere", rejected.text("error"))
        assertEquals(expected, store.awaitLoaded().lorebooks)
        assertEquals(updated.text("snapshotId"), snapshots.listSnapshots().single().id)
    }

    @Test
    fun togglesMultipleEntriesAndRejectsInvalidRequestsAtomically() = withTools {
        val updated = call(
            LOREBOOK_TOGGLE_ENTRY,
            """{"lorebook_id":"World Atlas","entry_ids":["${river.id}","tower","River"],"enabled":false,"constant_active":true}""",
        )
        assertEquals(2, updated["updatedCount"]!!.jsonPrimitive.int)
        assertEquals(2, updated["updatedEntries"]!!.jsonArray.size)
        assertTrue(updated.text("summary").contains("停用、设为常驻"))
        assertEquals("lorebook_toggle", snapshots.listSnapshots().single().source)
        val after = store.awaitLoaded().lorebooks
        assertTrue(after.first().entries.all { !it.enabled && it.constantActive })

        for (args in listOf(
            """{"lorebook_id":"World Atlas","entry_ids":["River"]}""",
            """{"lorebook_id":"World Atlas","entry_ids":[],"enabled":true}""",
            """{"lorebook_id":"World Atlas","enabled":true}""",
            """{"lorebook_id":"World Atlas","entry_ids":["River","Missing"],"enabled":true}""",
            """{"lorebook_id":"World Atlas","entry_ids":["River","Tower"],"constant_active":false}""",
        )) {
            assertTrue("error" in call(LOREBOOK_TOGGLE_ENTRY, args))
        }
        assertEquals(after, store.awaitLoaded().lorebooks)
        assertEquals(1, snapshots.listSnapshots().size)

        val enabled = call(
            LOREBOOK_TOGGLE_ENTRY,
            """{"lorebook_id":"World Atlas","entry_ids":["River"],"enabled":true,"constant_active":false}""",
        )
        assertEquals(1, enabled["updatedCount"]!!.jsonPrimitive.int)
        assertEquals(river, store.awaitLoaded().lorebooks.first().entries.first())
    }

    @Test
    fun approvesOnlyWritesAndRegistersAllLorebookToolsForStructuredOutput() = withTools {
        val names = setOf(LOREBOOK_SEARCH, LOREBOOK_UPSERT_ENTRY, LOREBOOK_TOGGLE_ENTRY)
        assertTrue(SettingsAgentToolNames.ALL.containsAll(names))
        val args = JsonObject(emptyMap())
        assertFalse(tools.getValue(LOREBOOK_SEARCH).needsApproval(args))
        assertTrue(tools.getValue(LOREBOOK_UPSERT_ENTRY).needsApproval(args))
        assertTrue(tools.getValue(LOREBOOK_TOGGLE_ENTRY).needsApproval(args))
    }

    private fun withTools(block: suspend Fixture.() -> Unit) = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val disk = PreferenceDataStoreFactory.create(scope = scope) { folder.root.resolve("lorebooks.preferences_pb") }
            val store = SettingsStore(disk, scope)
            store.update { it.copy(lorebooks = listOf(atlas, archive)) }
            val snapshots = SettingsSnapshotStore(folder.newFolder())
            val tools = createLorebookAgentTools(store, SettingsAgentPolicyStore(), snapshots).associateBy { it.name }
            Fixture(store, snapshots, tools).block()
        } finally {
            scope.cancel()
        }
    }

    private class Fixture(
        val store: SettingsStore,
        val snapshots: SettingsSnapshotStore,
        val tools: Map<String, Tool>,
    ) {
        suspend fun call(name: String, args: String): JsonObject {
            val output = tools.getValue(name).execute(Json.parseToJsonElement(args)).single() as UIMessagePart.Text
            return Json.parseToJsonElement(output.text).jsonObject
        }
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.entryNames() = getValue("entries").jsonArray.map { it.jsonObject.text("name") }
}
