package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.enhancement.extensions.ExtensionCapability
import me.rerere.rikkahub.enhancement.extensions.ExtensionCommandSpec
import me.rerere.rikkahub.enhancement.extensions.ExtensionKind
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionModuleMode
import me.rerere.rikkahub.enhancement.extensions.ExtensionPermissions
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage
import me.rerere.rikkahub.enhancement.extensions.ExtensionToolSpec
import me.rerere.rikkahub.enhancement.extensions.InstalledExtension
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.ui.floating.floatingExtensionToolPermissions
import me.rerere.rikkahub.ui.floating.floatingExtensionUpsertPermissions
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
    private val filesTool by lazy { createExtensionFilesTool(repo, policy) }
    private val manifest = ExtensionManifest("edit-kit", "Edit kit")
    private val id = manifest.id

    @Test
    fun floatingUpsertSummarizesDeclaredPermissionsAboveTheSourcePreview() {
        fun summary(arguments: String) =
            floatingExtensionUpsertPermissions(parseExtensionUpsert(Json.decodeFromString<JsonObject>(arguments)))

        assertEquals(
            "扩展权限：KV 存储 · 网络域名：api.example.org · 卡片图片域名：images.example.org · 允许回复后 HTTP",
            summary("""
                {"source":"// script","manifest":{"id":"edit-kit","permissions":{
                "kv":true,"allowedDomains":["api.example.org"],"allowedImageDomains":["images.example.org"],"allowBackgroundHttp":true}}}
            """.trimIndent()),
        )
        assertEquals(
            "扩展权限：关闭 KV 存储 · 清空网络域名 · 清空卡片图片域名 · 关闭回复后 HTTP",
            summary("""{"id":"edit-kit","permissions":{"kv":false,"allowedDomains":[],"allowedImageDomains":[],"allowBackgroundHttp":false}}"""),
        )
        assertNull(summary("""{"id":"edit-kit","source":"// script"}"""))
    }

    @Test
    fun floatingExtensionToolSummarizesInstalledPermissions() {
        val extension = InstalledExtension(
            manifest.copy(
                permissions = ExtensionPermissions(
                    kv = true,
                    allowedDomains = listOf("api.example.org"),
                    allowedImageDomains = listOf("images.example.org"),
                    allowBackgroundHttp = true,
                ),
            ),
            enabled = true,
            scriptSource = "// script",
            installedAt = 0L,
        )

        assertEquals(
            "扩展权限：Classic · KV 存储 · 网络：api.example.org · 卡片图片域名：images.example.org · 允许回复后 HTTP",
            floatingExtensionToolPermissions(extension),
        )
    }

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
    fun longScriptUsesOnlyTheExactSelectedUtf16OffsetAndDoesNotPartiallyWrite() = runBlocking {
        val anchor = "面板🙂"
        val source = "// 你好🙂${"x".repeat(103_360)}\r\n// north $anchor\r\n// ${"a".repeat(7_000)}\r\n// south $anchor\r\n"
        val original = repo.createExtension(manifest, source)
        val read = read(query = anchor)
        val revision = read.getValue("revision")
        val hits = read.getValue("source").jsonObject.getValue("hits").jsonArray
        val offsets = hits.flatMap { hit -> hit.jsonObject.getValue("matchOffsets").jsonArray.map { it.jsonPrimitive.int } }
        assertEquals(listOf(source.indexOf(anchor), source.lastIndexOf(anchor)), offsets)
        val base = request(revision, anchor to "新的🌧")
        val oldEdit = base.getValue("edits").jsonArray.single().jsonObject
        fun at(offset: JsonElement) = JsonObject(oldEdit + ("matchOffset" to offset))
        fun withEdits(vararg edits: JsonObject) = JsonObject(base + ("edits" to JsonArray(edits.toList())))

        val ambiguous = editTool.call(base)
        assertEquals(JsonPrimitive("AMBIGUOUS_MATCH"), ambiguous["errorCode"])
        assertEquals(JsonPrimitive(0), ambiguous["editIndex"])
        val candidates = ambiguous.getValue("candidates").jsonArray.map { it.jsonObject }
        assertEquals(offsets, candidates.map { it.getValue("matchOffset").jsonPrimitive.int })
        assertTrue(candidates.last().getValue("context").jsonPrimitive.content.contains("south $anchor"))
        assertTrue(ambiguous.getValue("retry").jsonPrimitive.content.contains("extension_get"))

        val selected = offsets.last()
        val invalid = editTool.call(withEdits(at(JsonPrimitive(selected + 1))))
        assertEquals(JsonPrimitive("OFFSET_MISMATCH"), invalid["errorCode"])
        assertEquals(candidates, invalid.getValue("candidates").jsonArray.map { it.jsonObject })
        for (offset in listOf(JsonPrimitive(-1), JsonPrimitive("0"), JsonPrimitive(0.0), JsonNull, JsonPrimitive(Long.MAX_VALUE))) {
            assertEquals(JsonPrimitive("INVALID_MATCH_OFFSET"), editTool.call(withEdits(at(offset)))["errorCode"])
        }
        val exact = at(JsonPrimitive(selected))
        val overlap = JsonObject(exact + ("oldText" to JsonPrimitive("面板")))
        assertTrue("error" in editTool.call(withEdits(exact, overlap)))
        val missing = editTool.call(JsonObject(base + ("edits" to buildJsonArray {
            add(exact)
            add(buildJsonObject {
                put("oldText", "api_key=secret-old-input")
                put("newText", "password=secret-new-input")
            })
        })))
        assertEquals(JsonPrimitive("NO_MATCH"), missing["errorCode"])
        assertEquals(JsonPrimitive(1), missing["editIndex"])
        assertTrue(missing.getValue("candidates").jsonArray.isEmpty())
        assertFalse("secret-" in missing.toString())
        assertEquals(original, repo.listInstalled().single())

        val args = withEdits(exact)
        val result = editTool.call(args)
        assertEquals(source.replaceRange(selected, selected + anchor.length, "新的🌧"), repo.listInstalled().single().scriptSource)
        assertEquals(JsonPrimitive("STALE_REVISION"), editTool.call(args)["errorCode"])
        val inverse = JsonObject(base + mapOf("revision" to result.getValue("revision"), "edits" to result.getValue("inverseEdits")))
        assertFalse("error" in editTool.call(inverse))
        assertEquals(original, ExtensionRepository(root, repo.storage).listInstalled().single())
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
        val failedEdit = editTool.call(request(page.getValue("revision"), "private-value" to "clean"))
        assertTrue("error" in failedEdit)
        assertFalse("candidates" in failedEdit || "private-value" in failedEdit.toString())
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
        val before = original.scriptSource
        val offsets = JsonArray(listOf("// remove", "right", "left").map { JsonPrimitive(before.indexOf(it)) })
        val editPreview = previewExtensionEdit(repo, policy, args)
        val previewDiff = editPreview.getValue("operations").jsonArray.single().jsonObject.getValue("diff").jsonObject
        assertEquals(offsets, previewDiff["matchOffsets"])
        assertEquals(
            listOf(0, 1, 2),
            previewDiff.getValue("changes").jsonArray.map { it.jsonObject.getValue("editIndex").jsonPrimitive.int },
        )
        val result = editTool.call(args)
        assertEquals(previewDiff, result["diff"])
        assertEquals(3, result.getValue("editCount").jsonPrimitive.int)
        assertFalse("source" in result)
        assertNotEquals(revision, result.getValue("revision"))
        assertEquals(read().getValue("revision"), result.getValue("revision"))
        val expected = original.copy(enabled = false, scriptSource = "const a = 'right'; const b = 'left'; ")
        assertEquals(expected, ExtensionRepository(root, repo.storage).listInstalled().single())
        assertEquals(JsonPrimitive(9), repo.storage.listEntries(id)["score"])
    }

    @Test
    fun projectFileEditsReportOriginalOffsetsInRequestOrder() = runBlocking {
        val content = "left then right"
        val original = repo.createProject(manifest, "const entry = true;") {
            createFile("words.txt", content)
        }
        val args = batch(original, buildJsonObject {
            put("op", "edit_file")
            put("relativePath", "words.txt")
            putJsonArray("edits") {
                add(textEdit("right", "R", content.indexOf("right")))
                add(textEdit("left", "LEFT"))
            }
        })
        val offsets = JsonArray(listOf(JsonPrimitive(content.indexOf("right")), JsonPrimitive(0)))
        for (report in listOf(previewExtensionFiles(repo, policy, args), filesTool.call(args))) {
            val operation = report.getValue("operations").jsonArray.single().jsonObject
            assertEquals(offsets, operation["matchOffsets"])
            assertEquals(offsets, operation.getValue("diff").jsonObject["matchOffsets"])
        }
        assertEquals("LEFT then R", repo.project(id).readFile("words.txt"))
    }

    @Test
    fun singleFileLibrariesAndEsmScriptsRequireCurrentRevisionForUpsertAndDelete() = runBlocking {
        val upsert = createExtensionUpsertTool(repo, policy)
        val delete = createExtensionDeleteTool(repo, policy)
        val source = "export const value = 1;"
        for (kind in ExtensionKind.entries) {
            val projectManifest = manifest.copy(kind = kind, moduleMode = ExtensionModuleMode.ESM)
            val original = repo.createExtension(projectManifest, source)
            assertFalse(original.requiresZip)
            val target = buildJsonObject { put("id", id) }
            val updateArgs = JsonObject(target + ("source" to JsonPrimitive("export const value = 2;")))
            assertEquals(JsonPrimitive("Read the project and supply its revision"), upsert.call(updateArgs)["error"])
            assertEquals(JsonPrimitive("Read the project and supply its revision"), delete.call(target)["error"])
            repo.delete(id)
            val replacement = repo.createExtension(projectManifest, source)
            assertEquals(original.contentDigest, replacement.contentDigest)
            assertNotEquals(original.revision, replacement.revision)
            val stale = "revision" to JsonPrimitive(original.revision)
            assertEquals(JsonPrimitive("STALE_REVISION"), upsert.call(JsonObject(updateArgs + stale))["errorCode"])
            assertEquals(JsonPrimitive("STALE_REVISION"), delete.call(JsonObject(target + stale))["errorCode"])
            assertEquals(replacement, repo.project(id))

            val updated = upsert.call(JsonObject(updateArgs + ("revision" to JsonPrimitive(replacement.revision))))
            assertFalse(updated.toString(), "error" in updated)
            assertEquals(JsonPrimitive(true), delete.call(JsonObject(target + ("revision" to updated.getValue("revision"))))["success"])
        }
        repo.createExtension(manifest, "const value = 1;")
        val classic = buildJsonObject {
            put("id", id)
            put("source", "const value = 2;")
        }
        assertFalse("error" in upsert.call(classic))
        assertEquals(JsonPrimitive(true), delete.call(buildJsonObject { put("id", id) })["success"])
    }

    @Test
    fun upsertRejectsConflictingManifestFieldsAndUsesTheParsedLibraryKind() = runBlocking {
        val upsert = createExtensionUpsertTool(repo, policy)
        val args = buildJsonObject {
            put("kind", "library")
            put("moduleMode", "esm")
            put("source", "export const value = 1;")
            putJsonObject("manifest") {
                put("id", id)
                put("name", manifest.name)
                put("kind", "script")
            }
        }
        val error = "Top-level extension fields conflict with manifest"
        assertEquals(error, runCatching { parseExtensionUpsert(args) }.exceptionOrNull()?.message)
        assertEquals(JsonPrimitive(error), upsert.call(args)["error"])
        assertTrue(repo.listInstalled().isEmpty())

        val nested = args.getValue("manifest").jsonObject
        val merged = JsonObject(args + ("manifest" to JsonObject(nested - "kind")))
        val parsed = parseExtensionUpsert(merged)
        assertEquals(ExtensionKind.LIBRARY, effectiveExtensionManifest(parsed.id, parsed.manifest, null).kind)
        val result = upsert.call(merged)
        assertEquals(JsonPrimitive("library"), result["kind"])
        assertEquals(JsonPrimitive(false), result["enabled"])
    }

    @Test
    fun metadataUpsertKeepsFilesPinnedLibrariesAndStoredValues() = runBlocking {
        val library = repo.createExtension(
            ExtensionManifest("format-kit", "Format kit", kind = ExtensionKind.LIBRARY, moduleMode = ExtensionModuleMode.ESM),
            "export const format = value => String(value);",
        )
        val original = repo.createProject(
            manifest.copy(
                author = "Original author",
                moduleMode = ExtensionModuleMode.ESM,
                capabilities = setOf(ExtensionCapability.TOOLS, ExtensionCapability.COMMANDS),
                permissions = ExtensionPermissions(kv = true),
            ),
            "import { format } from '@lib/format-kit';\nexport const display = format(1);\n// api_key=private-value",
        ) {
            createFile("data/settings.json", "{}")
            createDirectory("assets")
            lockLibrary(library.manifest.id, library.contentDigest)
        }
        repo.storage.transaction(id) { it["score"] = JsonPrimitive(5) }
        val current = read(limit = 0)
        val toolSpec = ExtensionToolSpec(
            "find_score", "Find a score",
            buildJsonObject { putJsonObject("player") { put("type", "string") } },
            listOf("player"),
        )
        val command = ExtensionCommandSpec("score", "Show score", "<player>")
        val update = buildJsonObject {
            put("id", id)
            put("revision", current.getValue("revision"))
            put("enabled", false)
            putJsonObject("manifest") {
                put("name", "Score kit")
                put("description", "Updated description")
                put("version", "2.0.0")
                put("homepage", "https://example.com/score")
                put("updateUrl", "https://example.com/score.zip")
                put("tools", Json.encodeToJsonElement(listOf(toolSpec)))
                put("commands", Json.encodeToJsonElement(listOf(command)))
                put("capabilities", current.getValue("manifest").jsonObject.getValue("capabilities"))
                putJsonObject("permissions") {}
            }
        }
        val upsert = createExtensionUpsertTool(repo, policy)
        assertNull(parseExtensionUpsert(update).source)
        assertTrue(upsert.needsApproval(update))
        assertFalse(getTool.needsApproval(update))
        val result = upsert.call(update)
        assertFalse(result.toString(), "error" in result)
        val expected = original.copy(
            manifest = original.manifest.copy(
                name = "Score kit",
                description = "Updated description",
                version = "2.0.0",
                homepage = "https://example.com/score",
                updateUrl = "https://example.com/score.zip",
                tools = listOf(toolSpec),
                commands = listOf(command),
            ),
            enabled = false,
        )
        assertEquals(expected, ExtensionRepository(root, repo.storage).project(id))
        assertEquals(JsonPrimitive(5), repo.storage.listEntries(id)["score"])
        assertEquals(JsonPrimitive("STALE_REVISION"), upsert.call(update)["errorCode"])

        val metadata = read(limit = 0)
        assertEquals(JsonInstant.encodeToJsonElement(expected.manifest), metadata["manifest"])
        assertEquals(JsonPrimitive(false), metadata["enabled"])
        assertEquals(JsonPrimitive(""), metadata.getValue("source").jsonObject["text"])
        assertFalse("private-value" in metadata.toString())

        val enable = buildJsonObject {
            put("id", id)
            put("revision", metadata.getValue("revision"))
            put("enabled", true)
        }
        assertTrue("error" in upsert.call(enable))
        val grants = metadata.getValue("manifest").jsonObject.filterKeys { it in extensionGrantProperties }
        assertEquals(JsonPrimitive(true), upsert.call(JsonObject(enable + grants))["enabled"])
        assertEquals(expected.copy(enabled = true), repo.project(id))
    }

    @Test
    fun fullAccessAndDefaultBindingsAreScopedToOneAssistant() = runBlocking {
        val local = repo.createExtension(manifest, "const label = 'demo';")
        val network = local.copy(manifest = manifest.copy(permissions = ExtensionPermissions(allowedDomains = listOf("example.com"))))
        val assistant = Assistant()
        val before = Settings(assistants = listOf(assistant))
        val after = before.copy(assistants = listOf(assistant.copy(enabledExtensionIds = setOf(id))))
        var full = true
        val scoped = policy.forAssistant { full }
        checkNewExtensionBindings(before, after, listOf(network), scoped.isAllowSensitiveWrites())
        assertFalse(policy.isAllowSensitiveWrites())
        full = false
        assertFalse(scoped.isAllowSensitiveWrites())
        assertThrows(IllegalArgumentException::class.java) {
            checkNewExtensionBindings(before, after, listOf(network), scoped.isAllowSensitiveWrites())
        }
        checkNewExtensionBindings(before, after, listOf(local), false)
        checkNewExtensionBindings(after, before, listOf(network), false)
        assertNotNull(extensionStructureError(local, manifest.copy(kind = ExtensionKind.LIBRARY), false))
    }

    @Test
    fun localGrantsAndConversationBindingRoundTripWithoutSourceOrSensitiveWrites() = runBlocking {
        val original = repo.createExtension(manifest, "const label = 'demo';")
        val grants = buildJsonObject {
            put("id", id)
            put("revision", original.revision)
            put("capabilities", Json.encodeToJsonElement(ExtensionCapability.entries.toList()))
            putJsonObject("permissions") { put("kv", true) }
        }
        val upsert = createExtensionUpsertTool(repo, policy)
        assertTrue(upsert.needsApproval(grants))
        val changed = upsert.call(grants)
        assertFalse(changed.toString(), "error" in changed)
        val reread = read(limit = 0)
        assertEquals(changed["revision"], reread["revision"])
        assertEquals(grants["capabilities"], reread.getValue("manifest").jsonObject["capabilities"])
        assertEquals(JsonPrimitive(true), reread.getValue("manifest").jsonObject.getValue("permissions").jsonObject["kv"])
        assertEquals(original.scriptSource, repo.project(id).scriptSource)
        val bindings = mutableListOf<Pair<String, Boolean>>()
        val bind = createExtensionBindTool(repo, policy, Mutex()) { key, bound -> bindings.add(key to bound) }
        val stale = JsonObject(grants + ("bound" to JsonPrimitive(true)))
        assertTrue(bind.needsApproval(stale))
        assertTrue("error" in bind.call(stale))
        val args = JsonObject(stale + ("revision" to reread.getValue("revision")))
        assertTrue("error" in bind.call(JsonObject(args - "permissions")))
        assertEquals(JsonPrimitive(true), bind.call(args)["bound"])
        repo.setEnabled(id, false)
        assertTrue("error" in bind.call(args))
        assertEquals(JsonPrimitive(false), bind.call(JsonObject(args + ("bound" to JsonPrimitive(false))))["bound"])
        assertEquals(listOf(id to true, id to false), bindings)
        assertFalse(repo.project(id).enabled)
    }

    @Test
    fun addingGrantsRequiresARevisionExplicitDeclarationsAndSensitiveWritePermission() = runBlocking {
        val original = repo.createExtension(manifest, "const ready = true;")
        val candidate = manifest.copy(
            capabilities = setOf(ExtensionCapability.PROMPT, ExtensionCapability.TOOLS),
            permissions = ExtensionPermissions(
                kv = true,
                allowedDomains = listOf("example.com"),
                allowedImageDomains = listOf("*.images.example.com"),
                allowBackgroundHttp = true,
            ),
        )
        assertTrue(runCatching { repo.upsertExtension(candidate, original.scriptSource) }.isFailure)
        val upsert = createExtensionUpsertTool(repo, policy)
        val request = buildJsonObject {
            put("id", id)
            put("revision", original.revision)
            put("capabilities", JsonInstant.encodeToJsonElement(candidate.capabilities))
            put("permissions", JsonInstant.encodeToJsonElement(candidate.permissions))
        }
        val replace = JsonObject(request + ("source" to JsonPrimitive("const ready = false;")))
        assertTrue(upsert.call(request).getValue("error").jsonPrimitive.content.contains("Sensitive writes"))
        policy.setAllowSensitiveWrites(true)
        for (grant in listOf(
            manifest.copy(capabilities = candidate.capabilities),
            manifest.copy(permissions = ExtensionPermissions(kv = true)),
            manifest.copy(permissions = ExtensionPermissions(allowedDomains = listOf("example.com"))),
            manifest.copy(permissions = ExtensionPermissions(allowedImageDomains = listOf("*.images.example.com"))),
            manifest.copy(permissions = ExtensionPermissions(allowBackgroundHttp = true)),
        )) {
            val unversioned = JsonObject((replace - "revision") + mapOf(
                "capabilities" to JsonInstant.encodeToJsonElement(grant.capabilities),
                "permissions" to JsonInstant.encodeToJsonElement(grant.permissions),
            ))
            assertEquals(
                JsonPrimitive("Read the project and supply its revision"),
                upsert.call(unversioned)["error"],
            )
        }
        for (args in listOf(request, replace)) {
            assertEquals(JsonPrimitive("Read the project and supply its revision"), upsert.call(JsonObject(args - "revision"))["error"])
            assertEquals(JsonPrimitive("STALE_REVISION"), upsert.call(JsonObject(args + ("revision" to JsonPrimitive("stale"))))["errorCode"])
            assertTrue("error" in upsert.call(JsonObject(args - "capabilities")))
            assertTrue("error" in upsert.call(JsonObject(args - "permissions")))
        }
        assertEquals(original, repo.project(id))
        val result = upsert.call(request)
        assertFalse(result.toString(), "error" in result)
        assertEquals(original.copy(manifest = candidate), repo.project(id))
    }

    @Test
    fun extensionGetAndApprovalPreserveNewPermissionFields() = runBlocking {
        val permissions = ExtensionPermissions(allowedImageDomains = listOf("*.images.example.org"), allowBackgroundHttp = true)
        val installed = repo.createExtension(manifest.copy(permissions = permissions), "const avatar = true;")
        val shown = read().getValue("manifest").jsonObject.getValue("permissions").jsonObject
        assertEquals(listOf("*.images.example.org"), shown.previewExtensionDomains("allowedImageDomains"))
        assertEquals(JsonPrimitive(true), shown["allowBackgroundHttp"])
        val args = batch(installed, operation("create_file", "relativePath" to "assets/avatar.txt", "content" to "ready"))
        assertTrue(filesTool.call(args).getValue("error").jsonPrimitive.content.contains("Sensitive writes"))
        policy.setAllowSensitiveWrites(true)
        for (key in listOf("allowedImageDomains", "allowBackgroundHttp")) {
            val withoutGrant = JsonObject(shown - key)
            assertTrue("error" in filesTool.call(JsonObject(args + ("permissions" to withoutGrant))))
        }
        val result = filesTool.call(args)
        assertEquals(JsonInstant.encodeToJsonElement(permissions), result["permissions"])
    }

    @Test
    fun upsertRejectsMissingCreationSourceAndUnknownFieldsAtEachLevel() = runBlocking {
        val upsert = createExtensionUpsertTool(repo, policy)
        val create = buildJsonObject { put("id", id); put("name", manifest.name) }
        assertTrue("error" in upsert.call(create))
        assertTrue(repo.listInstalled().isEmpty())
        val original = repo.createExtension(manifest, "const ready = true;")
        val update = buildJsonObject {
            put("id", id)
            put("revision", original.revision)
        }
        assertTrue("error" in upsert.call(JsonObject(update - "revision")))
        val invalidFields = listOf(
            """"updateURL":"https://example.com/score.zip"""",
            """"manifest":{"updateURL":"https://example.com/score.zip"}""",
            """"permissions":{"network":true}""",
            """"tools":[{"name":"find","description":"Find a score","parameter":{}}]""",
            """"commands":[{"name":"score","arguments":"player"}]""",
            """"updateUrl":"https://example.com/score.zip?token=[REDACTED]"""",
        )
        for (field in invalidFields) {
            val args = JsonObject(update + Json.parseToJsonElement("{$field}").jsonObject)
            assertTrue(field, "error" in upsert.call(args))
            assertEquals(original, repo.project(id))
        }
    }

    @Test
    fun upsertSchemaDescribesNestedManifestGrantsToolsAndCommands() {
        val schema = createExtensionUpsertTool(repo, policy).parameters() as InputSchema.Obj
        assertFalse(schema.required.orEmpty().contains("source"))
        val manifestFields = schema.properties.getValue("manifest").jsonObject.getValue("properties").jsonObject
        for (field in listOf("homepage", "updateUrl", "capabilities", "permissions", "tools", "commands")) {
            assertEquals(manifestFields.getValue(field), schema.properties.getValue(field))
        }
        val capabilities = manifestFields.getValue("capabilities").jsonObject.getValue("items").jsonObject
        assertEquals(JsonInstant.encodeToJsonElement(ExtensionCapability.entries.toList()), capabilities["enum"])
        val tools = manifestFields.getValue("tools").jsonObject.getValue("items").jsonObject
        assertEquals(setOf("name", "description", "parameters", "required"), tools.getValue("properties").jsonObject.keys)
        val commands = manifestFields.getValue("commands").jsonObject.getValue("items").jsonObject
        assertEquals(setOf("name", "description", "usage"), commands.getValue("properties").jsonObject.keys)
    }

    @Test
    fun metadataReadPaginatesLargeRedactedManifestsWithDefaultsAndGrants() = runBlocking {
        val large = manifest.copy(
            description = "名字🙂".repeat(10_000),
            updateUrl = "https://example.com/score.zip?token=private-value",
            permissions = ExtensionPermissions(allowedDomains = (1..300).map { "host$it.example.com" }),
        )
        val original = repo.createExtension(large, "const ready = true;")
        val initial = read(limit = 0)
        assertEquals(JsonPrimitive(true), initial["manifestTruncated"])
        assertEquals(JsonPrimitive(original.revision), initial["revision"])
        assertEquals(JsonPrimitive(""), initial.getValue("source").jsonObject["text"])
        var page = initial.getValue("manifestPage").jsonObject
        val text = StringBuilder()
        while (true) {
            assertEquals(text.length, page.getValue("offset").jsonPrimitive.int)
            text.append(page.getValue("text").jsonPrimitive.content)
            if (!page.getValue("hasMore").jsonPrimitive.boolean) break
            val response = getTool.call(buildJsonObject {
                put("id", id)
                put("manifestOffset", page.getValue("nextOffset"))
            })
            assertEquals(initial["revision"], response["revision"])
            assertFalse("source" in response)
            page = response.getValue("manifestPage").jsonObject
        }
        assertFalse("private-value" in text)
        val config = Json.parseToJsonElement(text.toString()).jsonObject
        assertEquals(JsonPrimitive(large.description), config["description"])
        assertEquals(JsonPrimitive(""), config["homepage"])
        assertEquals(JsonPrimitive(false), config.getValue("permissions").jsonObject["kv"])
        assertEquals(JsonInstant.encodeToJsonElement(large.permissions), config["permissions"])
        assertEquals(JsonArray(emptyList()), config["capabilities"])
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

    @Test
    fun projectSearchUsesFileLocalUtf16OffsetsAndRedactsCredentialFiles() = runBlocking {
        val path = "src/nested/util.js"
        val source = "// 🙂 tokenless needle needle"
        val original = repo.createProject(manifest, "const ready = true;") {
            createFile(path, source)
            createFile("src/private.txt", "api_key=private-value needle")
        }
        val page = read(query = "needle")
        assertEquals(JsonPrimitive(original.revision), page["revision"])
        assertEquals(JsonPrimitive(original.contentDigest), page["contentDigest"])
        val match = page.getValue("searchResults").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(path), match["relativePath"])
        val offsets = match.getValue("hits").jsonArray.single().jsonObject.getValue("matchOffsets").jsonArray
        assertEquals(listOf(JsonPrimitive(source.indexOf("needle")), JsonPrimitive(source.lastIndexOf("needle"))), offsets)
        assertFalse("private-value" in page.toString())
        val privatePage = getTool.call(buildJsonObject {
            put("id", id)
            put("relativePath", "src/private.txt")
            put("query", "private-value")
        })
        assertEquals(JsonPrimitive(true), privatePage["redacted"])
        assertFalse("private-value" in privatePage.toString())
        assertNull(privatePage.getValue("source").jsonObject["hits"])
        val args = buildJsonObject {
            put("id", id)
            put("revision", original.revision)
            put("relativePath", path)
            putJsonArray("edits") { add(textEdit("needle", "hit", offsets.last().jsonPrimitive.int)) }
        }
        val preview = previewExtensionEdit(repo, policy, args)
        assertEquals(JsonPrimitive(path), preview.getValue("operations").jsonArray.single().jsonObject["relativePath"])
        val result = editTool.call(args)
        assertFalse(result.toString(), "error" in result)
        assertEquals(JsonPrimitive(path), result["relativePath"])
        assertEquals("// 🙂 tokenless needle hit", repo.project(id).readFile(path))
        assertEquals(original.scriptSource, repo.project(id).scriptSource)
        assertEquals(JsonPrimitive("STALE_REVISION"), editTool.call(args)["errorCode"])
    }

    @Test
    fun projectOperationsSimulateAndCommitTogetherWithExactPathsAndRollback() = runBlocking {
        val original = repo.createProject(manifest, "const oldEntry = true;") {
            createFile("old/config.txt", "mode = short")
            createFile("old/discard/notes.txt", "remove")
        }
        val move = operation("move", "from" to "old", "to" to "src/nested")
        val bad = batch(original, move, operation("delete", "relativePath" to "missing"))
        assertTrue(filesTool.needsApproval(bad))
        assertEquals(JsonPrimitive(1), filesTool.call(bad)["operationIndex"])
        assertEquals(original, repo.project(id))

        val args = batch(
            original,
            move,
            operation("create_directory", "relativePath" to "generated"),
            operation("create_file", "relativePath" to "src/start.js", "content" to "export const start = true"),
            operation("convert_to_esm"),
            operation("set_entry", "relativePath" to "src/start.js"),
            operation("delete", "relativePath" to "src/nested/discard"),
            buildJsonObject {
                put("op", "edit_file")
                put("relativePath", "src/nested/config.txt")
                putJsonArray("edits") { add(textEdit("short", "long")) }
            },
        )
        val preview = previewExtensionFiles(repo, policy, args)
        assertFalse(preview.toString(), "error" in preview)
        assertEquals(original, repo.project(id))
        val result = filesTool.call(args)
        assertEquals(preview["operations"], result["operations"])
        assertEquals(preview["contentDigest"], result["contentDigest"])
        assertEquals(JsonPrimitive("src/nested"), result.getValue("operations").jsonArray.first().jsonObject["to"])
        assertEquals(JsonPrimitive(1), result.getValue("operations").jsonArray[5].jsonObject["fileCount"])
        val updated = repo.project(id)
        assertEquals("src/start.js", updated.manifest.entry)
        assertEquals(ExtensionModuleMode.ESM, updated.manifest.moduleMode)
        assertEquals("mode = long", updated.readFile("src/nested/config.txt"))
        assertNull(updated.readFile("old/config.txt"))
        assertNull(updated.readFile("src/nested/discard/notes.txt"))
        assertEquals(updated, ExtensionRepository(root, repo.storage).project(id))
        assertEquals(JsonPrimitive("STALE_REVISION"), filesTool.call(args)["errorCode"])
        assertTrue(runCatching { upsertAgentExtension(repo, policy, id, buildJsonObject {}, updated.scriptSource, null) }.isFailure)
        assertTrue(runCatching {
            upsertAgentExtension(repo, policy, id, buildJsonObject {}, "export const start = false", null, updated.revision)
        }.isFailure)
        assertEquals(updated, repo.project(id))
    }

    @Test
    fun fileBatchesRequireGrantsEvenForNonJavaScriptAndRecheckSensitivePolicy() = runBlocking {
        val original = repo.createProject(
            manifest.copy(permissions = ExtensionPermissions(allowedDomains = listOf("example.com"))),
            "const ready = true;",
        )
        val args = batch(original, operation("create_file", "relativePath" to "assets/page.html", "content" to "<b>hi</b>"))
        assertTrue(filesTool.call(args).getValue("error").jsonPrimitive.content.contains("Sensitive writes"))
        policy.setAllowSensitiveWrites(true)
        assertTrue("error" in filesTool.call(JsonObject(args - "permissions")))
        assertTrue("error" in filesTool.call(JsonObject(args + ("permissions" to buildJsonObject {}))))
        val secret = batch(original, operation("create_file", "relativePath" to "data.txt", "content" to "password=private-value"))
        val rejected = filesTool.call(secret)
        assertTrue("error" in rejected)
        assertFalse("private-value" in rejected.toString())
        assertEquals(original, repo.project(id))
        assertFalse("error" in filesTool.call(args))
    }

    @Test
    fun createsLibraryAndPinsOnlyTheReviewedDigestInTheSameAtomicBatch() = runBlocking {
        val library = ExtensionManifest("library-kit", "Library", kind = ExtensionKind.LIBRARY, moduleMode = ExtensionModuleMode.ESM)
        val create = buildJsonObject {
            put("id", library.id)
            put("manifest", Json.encodeToJsonElement(library))
            put("source", "export {value} from './nested/module.js'")
            putJsonArray("operations") {
                add(operation("create_file", "relativePath" to "nested/module.js", "content" to "export const value = 1"))
            }
        }
        val created = filesTool.call(create)
        assertFalse(created.toString(), "error" in created)
        val firstLibrary = repo.project(library.id)
        assertFalse(firstLibrary.enabled)
        val original = repo.createProject(manifest.copy(moduleMode = ExtensionModuleMode.ESM), "export const local = 1")
        fun pin(library: InstalledExtension, op: String) = operation(
            op, "libraryId" to library.manifest.id, "version" to library.manifest.version, "digest" to library.contentDigest,
        )
        val add = batch(original, operation("create_directory", "relativePath" to "assets"), pin(firstLibrary, "add_dependency"))
        assertFalse("error" in previewExtensionFiles(repo, policy, add))
        val secondLibrary = repo.mutateProject(library.id, firstLibrary.revision) {
            writeFile("nested/module.js", "export const value = 2")
        }
        val outdated = filesTool.call(add)
        assertTrue(outdated.toString(), "error" in outdated)
        assertEquals(JsonPrimitive(1), outdated["operationIndex"])
        assertEquals(original, repo.project(id))
        val added = filesTool.call(batch(original, pin(secondLibrary, "add_dependency")))
        assertFalse(added.toString(), "error" in added)
        val pinned = repo.project(id)
        assertEquals(secondLibrary.contentDigest, pinned.lockedLibraries.getValue(library.id).digest)
        val read = read(limit = 0)
        assertEquals(
            JsonPrimitive(secondLibrary.contentDigest),
            read.getValue("lockedLibraries").jsonArray.single().jsonObject["digest"],
        )
        val thirdLibrary = repo.mutateProject(library.id, secondLibrary.revision) {
            writeFile("nested/module.js", "export const value = 3")
        }
        assertFalse("error" in filesTool.call(batch(pinned, pin(thirdLibrary, "update_dependency"))))
        val upgraded = repo.project(id)
        assertTrue("error" in filesTool.call(batch(upgraded, pin(secondLibrary, "remove_dependency"))))
        assertFalse("error" in filesTool.call(batch(upgraded, pin(thirdLibrary, "remove_dependency"))))
        assertTrue(repo.project(id).lockedLibraries.isEmpty())
    }

    @Test
    fun reviewedRuntimeToolRejectsReplacementAndSameContentReinstall() = runBlocking {
        val toolManifest = manifest.copy(
            capabilities = setOf(ExtensionCapability.TOOLS),
            tools = listOf(ExtensionToolSpec("read_value", "Read a value")),
        )
        val source = "function runTool() { return {value: 1}; }"
        val original = repo.createProject(toolManifest, source)
        suspend fun run(ext: InstalledExtension) = Json.parseToJsonElement(
            repo.runReviewedTool(ext, "read_value", buildJsonObject {}, null, null)
        ).jsonObject
        assertEquals(JsonPrimitive(1), run(original)["value"])
        repo.updateSource(id, "function runTool() { return {value: 2}; }")
        assertEquals(JsonPrimitive("stale_tool_approval"), run(original)["code"])
        repo.delete(id)
        val reinstalled = repo.createProject(toolManifest, source)
        assertEquals(original.contentDigest, reinstalled.contentDigest)
        assertNotEquals(original.revision, reinstalled.revision)
        assertEquals(JsonPrimitive("stale_tool_approval"), run(original)["code"])
        repo.setEnabled(id, true)
        assertEquals(JsonPrimitive(1), run(repo.project(id))["value"])
    }

    private fun operation(op: String, vararg fields: Pair<String, String>) = buildJsonObject {
        put("op", op)
        fields.forEach { (key, value) -> put(key, value) }
    }

    private fun textEdit(old: String, new: String, offset: Int? = null) = buildJsonObject {
        put("oldText", old)
        put("newText", new)
        if (offset != null) put("matchOffset", offset)
    }

    private fun batch(project: InstalledExtension, vararg operations: JsonObject) = buildJsonObject {
        put("id", project.manifest.id)
        put("revision", project.revision)
        put("capabilities", Json.encodeToJsonElement(project.manifest.capabilities))
        put("permissions", Json.encodeToJsonElement(project.manifest.permissions))
        put("operations", JsonArray(operations.toList()))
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
