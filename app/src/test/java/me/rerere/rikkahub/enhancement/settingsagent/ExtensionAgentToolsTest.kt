package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.enhancement.extensions.ExtensionCapability
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionPermissions
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionAgentToolsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val root by lazy { folder.newFolder() }
    private val repo by lazy { ExtensionRepository(root, ExtensionStorage(folder.newFolder())) }
    private val policy = SettingsAgentPolicyStore()
    private val getTool by lazy { createExtensionGetTool(repo) }
    private val editTool by lazy { createExtensionEditTool(repo, policy) }
    private val manifest = ExtensionManifest("edit-kit", "Edit kit")
    private val id = manifest.id

    @Test
    fun findsLiteralMatchesAndPreservesPaginationAndMetadata() = runBlocking {
        val source = "// " + "a".repeat(900) + " a.*b a.*b"
        repo.createExtension(manifest, source)
        val first = read(query = "a.*b")
        val page = first.getValue("source").jsonObject
        assertEquals(source.indexOf("a.*b"), page.getValue("matchOffset").jsonPrimitive.int)
        assertTrue(page.getValue("hasMore").jsonPrimitive.boolean)
        assertEquals(source.takeLast(600), page.getValue("text").jsonPrimitive.content)
        val next = page.getValue("nextOffset").jsonPrimitive.int
        assertEquals(source.lastIndexOf("a.*b"), next)
        val second = read("a.*b", offset = next, limit = 4).getValue("source").jsonObject
        assertEquals(next, second.getValue("matchOffset").jsonPrimitive.int)
        assertEquals("a.*b", second.getValue("text").jsonPrimitive.content)
        assertFalse(second.getValue("hasMore").jsonPrimitive.boolean)
        val absent = read("A.*b").getValue("source").jsonObject
        assertEquals(JsonNull, absent["matchOffset"])
        assertEquals("", absent.getValue("text").jsonPrimitive.content)
        val metadata = read(query = "a.*b", limit = 0)
        assertEquals(first.getValue("revision"), metadata.getValue("revision"))
        assertEquals("", metadata.getValue("source").jsonObject.getValue("text").jsonPrimitive.content)
        val plain = read(offset = 2, limit = 10).getValue("source").jsonObject
        assertEquals(source.substring(2, 12), plain.getValue("text").jsonPrimitive.content)
        assertEquals(12, plain.getValue("nextOffset").jsonPrimitive.int)
        assertTrue("error" in read(query = ""))
        assertTrue("error" in getTool.call(buildJsonObject { put("query", "a") }))
    }

    @Test
    fun nameLookupCoalescesNearbyHitsAndRejectsAmbiguousNames() = runBlocking {
        repo.createExtension(manifest, "// needle needle " + "z".repeat(1000) + " needle")
        val query = buildJsonObject { put("name", "EDIT KIT"); put("query", "needle") }
        val result = getTool.call(query)
        assertEquals(id, result.getValue("id").jsonPrimitive.content)
        val hits = result.getValue("source").jsonObject.getValue("hits").jsonArray
        assertEquals(2, hits.size)
        assertEquals(2, hits.first().jsonObject.getValue("matchOffsets").jsonArray.size)
        repo.createExtension(manifest.copy(id = "other-kit"), "// other")
        assertTrue("error" in getTool.call(query))
    }

    @Test
    fun redactedScriptPreviewCannotOverwriteOriginal() = runBlocking {
        val source = "// api_key=private-value"
        repo.createExtension(manifest, source)
        val page = read()
        assertEquals(JsonPrimitive(true), page["redacted"])
        val masked = page.getValue("source").jsonObject.getValue("text").jsonPrimitive.content
        assertFalse(masked.contains("private-value"))
        val result = runCatching { upsertAgentExtension(repo, policy, id, buildJsonObject {}, masked, null) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(source, repo.listInstalled().single().scriptSource)
    }

    @Test
    fun partialNameSearchSkipsAlreadyReturnedMatchesWhenContinuing() = runBlocking {
        val source = "// " + "needle ".repeat(9)
        repo.createExtension(manifest, source)
        val query = buildJsonObject { put("name", "kit"); put("query", "needle") }
        val page = getTool.call(query).getValue("source").jsonObject
        val next = page.getValue("nextHitsOffset").jsonPrimitive.int
        assertEquals(source.lastIndexOf("needle"), next)
        assertFalse("nextHitsOffset" in read("needle", offset = next).getValue("source").jsonObject)
        repo.createExtension(manifest.copy(id = "other-kit", name = "Other kit"), "// other")
        assertTrue("error" in getTool.call(query))
        assertEquals(id, getTool.call(buildJsonObject { put("name", "edit kit") }).getValue("id").jsonPrimitive.content)
    }

    @Test
    fun undoRequiresPostEditRevisionAndOriginalGrants() = runBlocking {
        val source = "const a = 'first', b = 'second'; // remove"
        repo.createExtension(manifest.copy(permissions = ExtensionPermissions(kv = true)), source)
        val initial = read()
        val grants = initial.getValue("manifest").jsonObject.filterKeys { it in setOf("capabilities", "permissions") }
        val args = request(initial.getValue("revision"), "first" to "second", "// remove" to "")
        val result = editTool.call(JsonObject(args + grants))
        val inverse = buildJsonObject {
            put("id", id)
            put("revision", result.getValue("revision"))
            put("edits", result.getValue("inverseEdits"))
        }
        assertTrue("error" in editTool.call(inverse))
        assertFalse("error" in editTool.call(JsonObject(inverse + grants)))
        assertEquals(source, repo.listInstalled().single().scriptSource)
        assertTrue("error" in editTool.call(JsonObject(inverse + grants)))
    }

    @Test
    fun searchKeepsEditContextWhenFullManifestExceedsToolBudget() = runBlocking {
        val large = manifest.copy(description = "x".repeat(25_000), permissions = ExtensionPermissions(kv = true))
        repo.createExtension(large, "const score = 42;")
        repo.storage.transaction(id) { it["player"] = JsonPrimitive("Ada") }
        val result = read(query = "score")
        assertTrue("kvKeys" !in result)
        assertEquals(large.name, result.getValue("name").jsonPrimitive.content)
        val editManifest = result.getValue("manifest").jsonObject
        assertEquals(setOf("id", "capabilities", "permissions"), editManifest.keys)
        assertTrue(editManifest.getValue("permissions").jsonObject.getValue("kv").jsonPrimitive.boolean)
        assertEquals("const score = 42;", result.getValue("source").jsonObject.getValue("text").jsonPrimitive.content)
        assertTrue(result.getValue("revision").jsonPrimitive.content.isNotEmpty())
    }

    @Test
    fun appliesUnorderedEditsToOriginalAndPreservesLatestStateAndKv() = runBlocking {
        val original = repo.createExtension(manifest, "const a = 'left'; const b = 'right'; // remove")
        val revision = read(limit = 0).getValue("revision")
        repo.setEnabled(id, false)
        repo.storage.transaction(id) { it["score"] = JsonPrimitive(9) }
        val args = request(revision, "// remove" to "", "right" to "left", "left" to "right")
        val result = editTool.call(args)
        assertEquals(3, result.getValue("editCount").jsonPrimitive.int)
        assertFalse("source" in result)
        assertNotEquals(revision, result.getValue("revision"))
        assertEquals(read().getValue("revision"), result.getValue("revision"))
        val expected = original.copy(enabled = false, scriptSource = "const a = 'right'; const b = 'left'; ")
        assertEquals(expected, ExtensionRepository(root, repo.storage).listInstalled().single())
        assertEquals(JsonPrimitive(9), repo.storage.listEntries(id)["score"])
    }

    @Test
    fun rejectsMalformedAmbiguousOverlappingAndInvalidEditsWithoutPartialWrites() = runBlocking {
        val original = repo.createExtension(manifest, "const value = 'aaa';")
        val revision = read().getValue("revision")
        val valid = request(revision, "value" to "other")
        val malformed = listOf(
            "null", "[]", "[1]", """[{"oldText":1,"newText":"x"}]""",
            """[{"oldText":"value","newText":false}]""", """[{"oldText":"value"}]""",
        ).map { JsonObject(valid + ("edits" to Json.parseToJsonElement(it))) }
        for (args in malformed + listOf(
            JsonObject(valid - "revision"),
            JsonObject(valid + ("enabled" to JsonPrimitive(false))),
            JsonObject(valid + ("manifest" to buildJsonObject {})),
            request(revision, "" to "x"),
            request(revision, "value" to "other", "missing" to "x"),
            request(revision, "value" to "other", "other" to "third"),
            request(revision, "aa" to "x"),
            request(revision, "value" to "x", "lue" to "y"),
            request(revision, "value" to "x", "value" to "y"),
            request(revision, "value" to ""),
            request(revision, "aaa" to "x".repeat(65536)),
        )) {
            assertTrue("error" in editTool.call(args))
            assertEquals(original, repo.listInstalled().single())
        }
        assertEquals(original, ExtensionRepository(root, repo.storage).listInstalled().single())
    }

    @Test
    fun repositoryRejectsOversizedUtf8Result() = runBlocking {
        val original = repo.createExtension(manifest, "// end " + "x".repeat(256 * 1024 - 7))
        val revision = read(limit = 0).getValue("revision")
        assertTrue("error" in editTool.call(request(revision, "end" to "中文")))
        assertEquals(original, repo.listInstalled().single())
    }

    @Test
    fun requiresApprovalMatchingExplicitGrantsAndSensitiveWritePolicy() = runBlocking {
        val original = repo.createExtension(
            manifest.copy(
                capabilities = setOf(ExtensionCapability.PROMPT),
                permissions = ExtensionPermissions(kv = true, allowedDomains = listOf("example.com")),
            ),
            "const value = 1;",
        )
        val metadata = read(limit = 0)
        val args = request(metadata.getValue("revision"), "1" to "2")
        assertTrue(editTool.name in SettingsAgentToolNames.ALL)
        assertTrue(editTool.needsApproval(args))
        assertFalse(getTool.needsApproval(args))
        val grants = metadata.getValue("manifest").jsonObject.filterKeys { it == "capabilities" || it == "permissions" }
        val declared = JsonObject(args + grants)
        assertTrue(editTool.call(declared).getValue("error").jsonPrimitive.content.contains("Sensitive writes"))
        policy.setAllowSensitiveWrites(true)
        for (invalid in listOf(
            args,
            JsonObject(declared - "permissions"),
            JsonObject(declared - "capabilities"),
            JsonObject(declared + ("capabilities" to JsonArray(emptyList()))),
            JsonObject(declared + ("permissions" to buildJsonObject { put("kv", true) })),
        )) {
            assertTrue("error" in editTool.call(invalid))
            assertEquals(original, repo.listInstalled().single())
        }
        assertFalse("error" in editTool.call(declared))
        assertEquals(original.copy(scriptSource = "const value = 2;"), repo.listInstalled().single())
    }

    @Test
    fun staleManifestOrDeletedExtensionCannotBeOverwritten() = runBlocking {
        val original = repo.createExtension(manifest, "const value = 1;")
        val args = request(read().getValue("revision"), "1" to "2")
        val updated = repo.upsertExtension(manifest.copy(name = "Renamed"), original.scriptSource)
        assertTrue("error" in editTool.call(args))
        assertEquals(updated, repo.listInstalled().single())
        repo.delete(id)
        assertTrue("error" in editTool.call(args))
        assertTrue(repo.listInstalled().isEmpty())
    }

    @Test
    fun onlyOneConcurrentEditCanUseTheSameRevision() = runBlocking {
        repo.createExtension(manifest, "const a = 1, b = 2;")
        val revision = read().getValue("revision")
        val results = listOf("1" to "3", "2" to "4").map { edit ->
            async { createExtensionEditTool(repo, policy).call(request(revision, edit)) }
        }.awaitAll()
        assertEquals(1, results.count { "error" in it })
        assertEquals(read().getValue("revision"), results.single { "revision" in it }.getValue("revision"))
        assertTrue(repo.listInstalled().single().scriptSource in setOf("const a = 3, b = 2;", "const a = 1, b = 4;"))
    }

    private suspend fun Tool.call(args: JsonObject): JsonObject {
        val output = execute(args).single() as UIMessagePart.Text
        return Json.parseToJsonElement(output.text).jsonObject
    }

    private suspend fun read(query: String? = null, offset: Int = 0, limit: Int? = null) = getTool.call(
        buildJsonObject {
            put("id", id)
            if (query != null) put("query", query)
            put("offset", offset)
            if (limit != null) put("limit", limit)
        }
    )

    private fun request(revision: JsonElement, vararg edits: Pair<String, String>) = buildJsonObject {
        put("id", id)
        put("revision", revision)
        putJsonArray("edits") {
            for ((old, new) in edits) {
                add(buildJsonObject {
                    put("oldText", old)
                    put("newText", new)
                })
            }
        }
    }
}
