package me.rerere.rikkahub.enhancement.extensions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionRepositoryAndStorageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun separatesSessionKvAndClearsOnlyTheTargetConversation() = runBlocking {
        val storage = ExtensionStorage(folder.root.resolve("kv"))
        val id = "test-kit"
        val first = "../../first"
        storage.sessionTransaction(id, first) {
            it["note"] = JsonPrimitive("first")
            it["__proto__"] = JsonPrimitive("filtered")
        }
        storage.sessionTransaction(id, "second") { it["note"] = JsonPrimitive("second") }
        storage.sessionTransaction("other-kit", first) { it["note"] = JsonPrimitive("other") }
        storage.transaction(id) { it["note"] = JsonPrimitive("global") }

        assertEquals(mapOf("note" to JsonPrimitive("first")), storage.readSessionSnapshot(id, first))
        storage.clearConversation(first)
        assertTrue(storage.readSessionSnapshot(id, first).isEmpty())
        assertTrue(storage.readSessionSnapshot("other-kit", first).isEmpty())
        assertEquals(JsonPrimitive("second"), storage.readSessionSnapshot(id, "second")["note"])
        assertEquals(JsonPrimitive("global"), storage.readSnapshot(id)["note"])

        storage.clearExtension(id)
        assertTrue(storage.readSessionSnapshot(id, "second").isEmpty())
        assertTrue(storage.readSnapshot(id).isEmpty())
    }

    @Test fun rejectsNonHttpsAndPrivateDownloadUrls() {
        for (url in listOf(
            "http://example.com/extension.js",
            "https://127.0.0.1/extension.js",
            "https://192.168.1.1/extension.zip",
            "https://100.64.0.1/extension.zip",
            "https://[::1]/extension.js",
            "https://sub.localhost/extension.js",
            "https://user@example.com/extension.js",
        )) {
            assertTrue(url, runCatching { validateExtensionDownloadUrl(url) }.exceptionOrNull() is IllegalArgumentException)
        }
        val public = "https://raw.githubusercontent.com/org/repo/main/extension.js"
        assertEquals(public, validateExtensionDownloadUrl(public).toString())
    }

    @Test fun clearsGlobalAndSessionStorageIndependently() = runBlocking {
        val storage = ExtensionStorage(folder.newFolder())
        val id = "test-kit"
        val note = JsonPrimitive("saved")
        storage.transaction(id) { it["note"] = note }
        storage.sessionTransaction(id, "first") { it["note"] = note }
        storage.sessionTransaction(id, "second") { it["note"] = note }
        storage.sessionTransaction("other-kit", "first") { it["note"] = note }

        storage.clearGlobalStorage(id)
        assertTrue(storage.readSnapshot(id).isEmpty())
        assertEquals(2, storage.countSessionStorages(id))
        assertEquals(note, storage.readSessionSnapshot(id, "first")["note"])

        storage.transaction(id) { it["note"] = note }
        storage.clearSessionStorage(id)
        assertEquals(0, storage.countSessionStorages(id))
        assertTrue(storage.readSessionSnapshot(id, "first").isEmpty())
        assertTrue(storage.readSessionSnapshot(id, "second").isEmpty())
        assertEquals(note, storage.readSnapshot(id)["note"])
        assertEquals(note, storage.readSessionSnapshot("other-kit", "first")["note"])
    }

    @Test fun urlUpdateRejectsNewCapabilitiesAndAllowsRemovingExistingOnes() = runBlocking {
        val repo = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))
        val baseline = repo.createExtension(
            ExtensionManifest("update-kit", "Update kit", capabilities = setOf(ExtensionCapability.RENDER)),
            "const version = 1;",
        )
        suspend fun update(candidate: ExtensionManifest) = repo.checkAndUpdateFromUrl(candidate.id) {
            "update.js" to "// @rikka-ext ${Json.encodeToString(candidate)}\nconst version = 2;".encodeToByteArray()
        }

        val error = runCatching {
            update(baseline.manifest.copy(capabilities = setOf(ExtensionCapability.RENDER, ExtensionCapability.CARD_ACTIONS)))
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals("Extension update requests new capabilities: CARD_ACTIONS", error?.message)
        for (permissions in listOf(
            ExtensionPermissions(allowedImageDomains = listOf("*.example.org")),
            ExtensionPermissions(allowBackgroundHttp = true),
        )) {
            val result = runCatching { update(baseline.manifest.copy(permissions = permissions)) }
            assertEquals("更新包请求了额外权限，请先检查并授权", result.exceptionOrNull()?.message)
        }
        assertEquals(baseline, repo.listInstalled().single())
        assertEquals(UpdateExtensionResult.UPDATED, update(baseline.manifest.copy(capabilities = emptySet())))
    }

    @Test fun rendererIsolatesSessionKvAndAssistantContextInCache() = runBlocking {
        val storage = ExtensionStorage(folder.newFolder())
        val repo = ExtensionRepository(folder.newFolder(), storage)
        val id = "render-kit"
        repo.createExtension(
            ExtensionManifest(id, "Render kit", capabilities = setOf(ExtensionCapability.RENDER), permissions = ExtensionPermissions(kv = true)),
            """
                function renderMessage(input) {
                    return input.text + '|' + RikkaExt.sessionKv.get('note') + '|' + RikkaExt.context.assistantId;
                }
            """.trimIndent(),
        )
        storage.sessionTransaction(id, "first") { it["note"] = JsonPrimitive("A") }
        storage.sessionTransaction(id, "second") { it["note"] = JsonPrimitive("B") }

        suspend fun render(conversationId: String, assistantId: String) =
            ExtensionMessageRenderer.render(repo, setOf(id), "same", 0, "assistant", conversationId, assistantId).text

        assertEquals("same|A|one", render("first", "one"))
        assertEquals("same|B|one", render("second", "one"))
        assertEquals("same|B|two", render("second", "two"))
        assertEquals("same|A|one", render("first", "one"))
    }

    @Test fun debugPromptIncludesManifestSourceAndRecentLogs() {
        val source = "function renderMessage(input) { return input.text; }"
        val extension = InstalledExtension(ExtensionManifest("debug-kit", "Debug Kit", "2.0"), true, source, 0)
        val error = ExtensionLogEntry(1, ExtensionLogLevel.ERROR, "render", "Missing field")
        val info = ExtensionLogEntry(0, ExtensionLogLevel.INFO, "prompt", "Starting")
        val prompt = buildExtensionDebugPrompt(extension, listOf(error, info))
        assertTrue(prompt.contains("debug-kit") && prompt.contains("2.0"))
        assertTrue(prompt.contains(source))
        assertTrue(prompt.contains("[ERROR] render: Missing field"))
        assertTrue(prompt.indexOf("Missing field") < prompt.indexOf("[INFO] prompt: Starting"))
    }

    @Test fun debugPromptRedactsCredentialsInSourceAndLogs() {
        val source = """
            // Basic setup helper for Basic HTML
            const url = "https://demo-user:demo-pass@example.org";
            const api_key = 'private key with spaces';
            const access_token = "private-access-value";
            const client_secret = "private-client-value";
            const queryUrl = "https://example.org/api?key=query-api-key";
            fetch("/v1/chat?api_key=quoted-relative-key");
            const body = {"password": "escaped \"quote\" here", "secret": "my-secret-value"};
            const keys = ["sk-test_key", "ghp_test123", "AIzaTest123", "xoxb-test-123"];
        """.trimIndent()
        val extension = InstalledExtension(ExtensionManifest("debug-kit", "Debug Kit"), true, source, 0)
        val log = ExtensionLogEntry(
            1,
            ExtensionLogLevel.ERROR,
            "render",
            "Bearer opaque.value-1 https://example.org/?token=queryvalue&other=keep\n" +
                "Authorization: Basic dXNlcjpwYXNz\n" +
                "Basic YTpi\n" +
                """Digest username="alice", nonce="n-secret", response="abc123"""",
        )
        val truncatedLog = log.copy(message = """token="truncated credential""")

        val prompt = buildExtensionDebugPrompt(extension, listOf(log, truncatedLog))
        assertTrue(prompt.startsWith("隐私提醒"))
        for (credential in listOf(
            "demo-user", "demo-pass", "private key with spaces", "private-access-value",
            "private-client-value", "query-api-key", "quoted-relative-key", "dXNlcjpwYXNz",
            "YTpi", "alice", "n-secret", "abc123",
            "escaped", "my-secret-value",
            "sk-test_key", "ghp_test123", "AIzaTest123", "xoxb-test-123", "opaque.value-1", "queryvalue",
            "truncated credential",
        )) {
            assertFalse(credential, prompt.contains(credential))
        }
        assertTrue(prompt.contains("// Basic setup helper for Basic HTML"))
        assertTrue(prompt.contains("https://[REDACTED]@example.org"))
        assertTrue(prompt.contains("Bearer [REDACTED]"))
        assertTrue(prompt.contains("Basic [REDACTED]"))
        assertTrue(prompt.contains("Digest [REDACTED]"))
        assertTrue(prompt.contains("token=[REDACTED]&other=keep"))
        assertTrue(prompt.contains("https://example.org/api?key=[REDACTED]"))
        assertTrue(prompt.contains("""fetch("/v1/chat?api_key=[REDACTED]")"""))
    }

    @Test fun staleSourceEditCannotOverwriteAgentUpdate() = runBlocking {
        val repo = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))
        val manifest = ExtensionManifest("edit-kit", "Edit kit")
        val baseline = repo.createExtension(manifest, "const value = 1;")
        val concurrent = repo.upsertExtension(manifest, "const value = 2;")
        val rejected = runCatching {
            repo.updateSource(manifest.id, "const value = 3;", baseline.scriptSource)
        }
        assertTrue(rejected.exceptionOrNull() is IllegalArgumentException)
        assertEquals(concurrent, repo.listInstalled().single())
        val saved = repo.updateSource(manifest.id, "const value = 3;", concurrent.scriptSource)
        assertEquals("const value = 3;", saved.scriptSource)
    }

    @Test fun brokenSyntaxIsRejectedInBothImportFormats() = runBlocking {
        val repo = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))
        val manifest = """{"id":"broken-kit","name":"Broken"}"""
        assertTrue(runCatching {
            repo.importFromBytes("broken.js", "// @rikka-ext $manifest\nconst = ;".encodeToByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            repo.importFromBytes("broken.zip", zip("manifest.json" to manifest, "main.js" to "const = ;"))
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(repo.listInstalled().isEmpty())
    }

    @Test fun skipsOversizedOnDiskPackagesAndLoadsHealthyExtensions() = runBlocking {
        val root = folder.newFolder()
        val storage = ExtensionStorage(folder.newFolder())
        val healthy = ExtensionRepository(root, storage)
            .createExtension(ExtensionManifest("healthy-kit", "Healthy"), "const valid = true;")
        root.resolve("broken-kit/package.json").apply {
            parentFile.mkdirs()
            writeText(" ".repeat(MAX_EXTENSION_PACKAGE_BYTES + 1))
        }
        assertEquals(listOf(healthy), ExtensionRepository(root, storage).listInstalled())
    }

    @Test fun createsAndEditsSourceWithoutLosingSettingsOrKv() = runBlocking {
        val kv = folder.root.resolve("kv")
        val storage = ExtensionStorage(kv)
        val repo = ExtensionRepository(folder.root.resolve("extensions"), storage)
        val manifest = ExtensionManifest("edit-kit", "Edit kit", commands = listOf(ExtensionCommandSpec("test")))
        val original = repo.createExtension(manifest, "const value = 1;")
        assertTrue(runCatching { repo.createExtension(manifest, original.scriptSource) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { repo.updateSource(manifest.id, "const = ;") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(original, repo.listInstalled().single())
        assertTrue(runCatching {
            repo.createExtension(manifest.copy(id = "bad-kit"), "function missing(")
        }.exceptionOrNull() is IllegalArgumentException)
        for (names in listOf(listOf("test", "test"), listOf("Bad/name"))) {
            assertTrue(runCatching {
                repo.createExtension(manifest.copy(id = "bad-kit", commands = names.map { ExtensionCommandSpec(it) }), script)
            }.exceptionOrNull() is IllegalArgumentException)
        }
        repo.setEnabled(manifest.id, false)
        storage.transaction(manifest.id) {
            it["z"] = JsonPrimitive(2)
            it["a"] = JsonPrimitive(1)
        }
        val edited = repo.updateSource(manifest.id, "const value = 2;")
        assertEquals(original.copy(enabled = false, scriptSource = "const value = 2;"), edited)
        assertEquals(edited, repo.listInstalled().single())
        assertEquals(listOf("a", "z"), storage.listEntries(manifest.id).keys.toList())
        assertFalse(storage.removeKey(manifest.id, "missing"))
        assertTrue(storage.removeKey(manifest.id, "z"))
        assertEquals(mapOf("a" to JsonPrimitive(1)), storage.listEntries(manifest.id))
        assertTrue(storage.removeKey(manifest.id, "a"))
        assertFalse(kv.resolve("edit-kit.json").exists())
        storage.transaction(manifest.id) { it["a"] = JsonPrimitive(1) }
        storage.clearExtension(manifest.id)
        assertTrue(storage.listEntries(manifest.id).isEmpty())
    }

    @Test fun importsBothScriptHeadersAndZipAndPersistsEnablement() = runBlocking {
        val root = folder.root.resolve("extensions")
        val storage = ExtensionStorage(folder.root.resolve("kv"))
        val repository = ExtensionRepository(root, storage)
        assertEquals(emptyList<InstalledExtension>(), repository.listInstalled())
        repository.importFromBytes("single.js", "// @rikka-ext $manifest\n$script".encodeToByteArray())
        assertEquals(script, repository.extensionsFlow.value.single().scriptSource)
        repository.setEnabled("test-kit", false)
        val blockManifest = manifest.replace("test-kit", "block-kit")
        val zipManifest = manifest.replace("test-kit", "zip-kit")
        val block = repository.importFromBytes("block.js", "/* @rikka-ext\n$blockManifest\n*/\n$script".encodeToByteArray())
        assertTrue(block.enabled)
        val zipped = repository.importFromBytes("kit.zip", zip("manifest.json" to zipManifest, "main.js" to script))
        assertTrue(zipped.enabled)
        repository.delete(block.manifest.id)
        repository.delete(zipped.manifest.id)
        val reopened = ExtensionRepository(root, storage)
        assertFalse(reopened.listInstalled().single().enabled)
        reopened.setEnabled("test-kit", true)
        assertTrue(reopened.extensionsFlow.value.single().enabled)
        storage.transaction("test-kit") { it["note"] = JsonPrimitive("saved") }
        reopened.delete("test-kit")
        assertTrue(reopened.extensionsFlow.value.isEmpty())
        assertTrue(storage.transaction("test-kit") { it.isEmpty() })
    }

    @Test fun rejectsDuplicateIdOnReopenAndKeepsSampleInstallIdempotent() = runBlocking {
        val root = folder.root.resolve("extensions")
        val storage = ExtensionStorage(folder.root.resolve("kv"))
        val initial = ExtensionRepository(root, storage)
        val original = initial.importFromBytes("single.js", "// @rikka-ext $manifest\n$script".encodeToByteArray())
        val sample = initial.installSampleExtension()
        val repository = ExtensionRepository(root, storage)
        val replacement = manifest.replace("Test Kit", "Replacement")
        val failure = runCatching {
            repository.importFromBytes("duplicate.zip", zip("manifest.json" to replacement, "main.js" to script))
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("已存在同 ID 扩展「Test Kit」（test-kit），请先删除旧版本后再导入", failure?.message)
        assertEquals(original, repository.listInstalled().single { it.manifest.id == "test-kit" })
        assertEquals(sample, repository.installSampleExtension())
    }

    @Test fun deletionTombstoneDisablesReimportWithoutInheritingKv() = runBlocking {
        val root = folder.root.resolve("extensions")
        val storage = ExtensionStorage(folder.root.resolve("kv"))
        val repository = ExtensionRepository(root, storage)
        val bytes = "// @rikka-ext $manifest\n$script".encodeToByteArray()
        val original = repository.importFromBytes("original.js", bytes)
        val id = original.manifest.id
        storage.transaction(id) { it["private"] = JsonPrimitive("old value") }

        repository.delete(id)

        assertEquals(setOf(id), Json.decodeFromString<Set<String>>(root.resolve("disabled_extensions.json").readText()))
        val reopened = ExtensionRepository(root, storage)
        assertFalse(reopened.importFromBytes("replacement.js", bytes).enabled)
        assertTrue(reopened.selected(setOf(id), ExtensionCapability.RENDER).isEmpty())
        assertTrue(storage.listEntries(id).isEmpty())

        reopened.delete(id)
        assertFalse(reopened.createExtension(original.manifest, script).enabled)
        val sample = reopened.installSampleExtension()
        reopened.delete(sample.manifest.id)
        assertTrue(reopened.installSampleExtension().enabled)
    }

    @Test fun upsertReinstallKeepsTombstoneUnlessExplicitlyEnabled() = runBlocking {
        val repository = ExtensionRepository(folder.root.resolve("extensions"), ExtensionStorage(folder.root.resolve("kv")))
        val manifest = ExtensionManifest(id = "test-kit", name = "Test Kit")
        assertTrue(repository.upsertExtension(manifest, script).enabled)
        repository.delete(manifest.id)
        assertFalse(repository.upsertExtension(manifest, script, enabled = null).enabled)
        repository.delete(manifest.id)
        assertTrue(repository.upsertExtension(manifest, script, enabled = true).enabled)
    }

    @Test fun deletionFinishesKvAndLogCleanupAfterCallerCancellation() = runBlocking {
        val storage = ExtensionStorage(folder.root.resolve("kv"))
        val repository = ExtensionRepository(folder.root.resolve("extensions"), storage)
        val id = repository.importFromBytes("test.js", "// @rikka-ext $manifest\n$script".encodeToByteArray()).manifest.id
        ExtensionLogStore.append(id, ExtensionLogLevel.INFO, "test", "old log")
        val kvLocked = CompletableDeferred<Unit>()
        val releaseKv = CompletableDeferred<Unit>()
        val writer = launch {
            storage.transaction(id) {
                it["private"] = JsonPrimitive("old value")
                kvLocked.complete(Unit)
                releaseKv.await()
            }
        }
        try {
            withTimeout(5_000) { kvLocked.await() }
            val deletion = launch { repository.delete(id) }
            withTimeout(5_000) { repository.extensionsFlow.first { it.isEmpty() } }
            deletion.cancel()
            releaseKv.complete(Unit)
            deletion.join()
            assertTrue(deletion.isCancelled)
        } finally {
            releaseKv.complete(Unit)
            writer.join()
        }
        assertTrue(storage.listEntries(id).isEmpty())
        assertTrue(ExtensionLogStore.logsFor(id).isEmpty())
    }

    @Test fun rejectsUnsafeArchivesAndInvalidNames() = runBlocking {
        val repository = ExtensionRepository(folder.root.resolve("extensions"), ExtensionStorage(folder.root.resolve("kv")))
        val invalidArchives = listOf(
            zip("manifest.json" to manifest, "../main.js" to script),
            zip("manifest.json" to manifest, "/main.js" to script),
            zip("manifest.json" to manifest, "C:\\main.js" to script),
            zip("manifest.json" to manifest, "main.js" to "x".repeat(256 * 1024 + 1)),
            zip("manifest.json" to manifest, "main.js" to script, *Array(31) { "extra-$it" to "x" }),
            zip("manifest.json" to manifest, "main.js" to script, *Array(4) { "big-$it" to "x".repeat(256 * 1024) }),
            zip("manifest.json" to manifest, "main.js" to script).apply {
                val central = indices.first {
                    get(it) == 0x50.toByte() && get(it + 1) == 0x4b.toByte() &&
                        get(it + 2) == 0x01.toByte() && get(it + 3) == 0x02.toByte()
                }
                this[central + 41] = 0xa0.toByte()
            },
        )
        for (bytes in invalidArchives) assertTrue(runCatching { repository.importFromBytes("bad.zip", bytes) }.isFailure)
        for (badManifest in listOf(
            """{"id":"../bad","name":"Bad"}""",
            """{"id":"bad__kit","name":"Bad"}""",
            """{"id":"bad_","name":"Bad"}""",
            """{"id":"bad-kit","name":"Bad","tools":[{"name":"bad__name","description":"Bad"}]}""",
            """{"id":"bad-kit","name":"Bad","tools":[{"name":"bad-name","description":"Bad"}]}""",
            """{"id":"bad-kit","name":"Bad","entry":"../main.js"}""",
        )) {
            assertTrue(runCatching {
                repository.importFromBytes("bad.js", "// @rikka-ext $badManifest\n$script".encodeToByteArray())
            }.isFailure)
        }
        assertTrue(repository.listInstalled().isEmpty())
    }

    @Test fun serializesConcurrentKvChangesAndRollsBackFailedTransactions() = runBlocking {
        val storage = ExtensionStorage(folder.root)
        (1..32).map { index -> async {
            storage.transaction("test-kit") { it["key-$index"] = JsonPrimitive(index) }
        } }.awaitAll()
        assertEquals(32, storage.transaction("test-kit") { it.size })
        assertTrue(storage.transaction("other-kit") { it.isEmpty() })
        assertTrue(runCatching {
            storage.transaction("test-kit") { it["large"] = JsonPrimitive("x".repeat(256 * 1024)) }
        }.isFailure)
        assertEquals(32, storage.transaction("test-kit") { it.size })
    }

    @Test fun rejectsKvObjectDeeperThanSixteenBeforeCommitting() = runBlocking {
        val storage = ExtensionStorage(folder.root)
        var atLimit: JsonElement = JsonPrimitive("value")
        repeat(15) { atLimit = JsonObject(mapOf("nested" to atLimit)) }
        storage.transaction("test-kit") { it["note"] = atLimit }
        val failure = runCatching {
            storage.transaction("test-kit") { it["note"] = JsonObject(mapOf("too-deep" to atLimit)) }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals(atLimit, ExtensionStorage(folder.root).readSnapshot("test-kit")["note"])
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private companion object {
        const val manifest = """{"id":"test-kit","name":"Test Kit","capabilities":["render"]}"""
        const val script = "function renderMessage(input) { return input.text; }"
    }
}
