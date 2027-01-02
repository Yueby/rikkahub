package me.rerere.rikkahub.enhancement.extensions

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.sync.disableRestoredExtensions
import me.rerere.rikkahub.data.sync.readRestoredExAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionProjectTest {
    @get:Rule val folder = TemporaryFolder()
    private val host = ExtensionManifest(
        id = "host-kit",
        name = "Host",
        entry = "脚本/入口.js",
        moduleMode = ExtensionModuleMode.ESM,
        capabilities = setOf(ExtensionCapability.RENDER),
    )
    private val library = ExtensionManifest(
        id = "text-kit",
        name = "Library",
        moduleMode = ExtensionModuleMode.ESM,
        kind = ExtensionKind.LIBRARY,
    )
    private val entry = "export const renderMessage = ({text}) => text + '!'"
    private val useLibrary = "import {format} from '@lib/text-kit'; export const renderMessage = () => format()"
    private fun repository() = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))
    private suspend fun ExtensionRepository.renderText() =
        ExtensionMessageRenderer.render(this, setOf(host.id), "message", 0, "assistant").text

    @Test fun resolvesNestedModulesAndResourcesWithoutRunningTopLevelDuringValidation() = runBlocking {
        val repo = repository()
        val snapshot = repo.createProject(host, """
            import {format} from '../src/util.js'
            export const renderMessage = ({text}) => format(text)
        """.trimIndent()) {
            createFile("src/util.js", """
                import style from './page.css' with { type: 'text' }
                import data from '../data.json' with { type: 'json' }
                import html from '../template.html' with { type: 'text' }
                let count = 0
                export const format = text => [style, data.name, html, text, ++count, typeof __extLog].join('|')
            """.trimIndent())
            createFile("src/page.css", "body{}")
            createFile("template.html", "<b>")
            createFile("data.json", """{"name":"示例"}""")
            createDirectory("empty")
        }
        assertEquals("body{}|示例|<b>|message|1|undefined", repo.renderText())
        assertEquals(repo.renderText(), repo.runtime.runRender(snapshot, "message", 0, "assistant"))
        val updated = repo.mutateProject(host.id, snapshot.revision) { writeFile("src/page.css", "new") }
        assertNotEquals(snapshot.revision, updated.revision)
        assertEquals("new|示例|<b>|message|1|undefined", repo.renderText())
        val throwing = repo.mutateProject(host.id, updated.revision) {
            writeFile("src/util.js", "throw Error('executed'); export const format = () => 'never'")
        }
        assertEquals("message", repo.runtime.runRender(throwing, "message", 0, "assistant"))
    }

    @Test fun staleOrInvalidBatchesDoNotTouchPackageStateOrKv() = runBlocking {
        val root = folder.newFolder()
        val repo = ExtensionRepository(root, ExtensionStorage(folder.newFolder()))
        val original = repo.createProject(host, entry) {
            createDirectory("src/empty")
            createFile("src/lib.js", "export const message = 'old'")
        }
        val packageFile = root.resolve("${host.id}/package.json")
        val saved = packageFile.readText()
        repo.storage.transaction(host.id) { it["n"] = JsonPrimitive(1) }
        val before = ExtensionMessageRenderer.revisionFlow.value
        suspend fun rejected(edit: ExtensionProjectEditor.() -> Unit) {
            val result = runCatching { repo.mutateProject(host.id, original.revision, edit = edit) }
            assertTrue(result.toString(), result.exceptionOrNull() is IllegalArgumentException)
        }
        for (bad in listOf("", "../x", "/x", "x//y", "x/./y", "x\\y", "D:/x", ".rikka/x", "package.json",
            "@lib/text-kit", "manifest.json", "src", "src/lib.js/child", "src/lib.js", host.entry)) {
            rejected { createFile(bad) }
        }
        rejected { move("src", "src/empty/nested") }
        rejected { move(host.entry, "src/lib.js") }
        rejected { delete("脚本") }
        rejected {
            createFile("temp")
            writeFile(host.entry, "import '../missing.js'")
        }
        rejected { manifest = manifest.copy(permissions = ExtensionPermissions(kv = true)) }
        rejected { createFile("huge", "字".repeat(MAX_ENTRY_BYTES / 2)) }
        assertEquals(saved, packageFile.readText())
        assertEquals(original, repo.project(host.id))
        assertEquals(JsonPrimitive(1), repo.storage.listEntries(host.id)["n"])
        assertEquals(before, ExtensionMessageRenderer.revisionFlow.value)
        repo.setEnabled(host.id, false)
        val changed = repo.mutateProject(host.id, original.revision) {
            move("脚本", "src/nested")
            delete("src/empty")
            createFile("start.js", entry)
            setEntry("start.js")
        }
        assertFalse(changed.enabled)
        assertTrue(changed.fileTree().contains(ExtensionProjectPath("src/nested", true)))
        assertEquals(entry, changed.readFile("src/nested/入口.js"))
        assertNull(changed.readFile(host.entry))
        rejected { writeFile("start.js", entry) }
        val edited = repo.updateSource(host.id, entry + ";")
        assertEquals(changed.files, edited.files)
        assertEquals(edited, ExtensionRepository(root, repo.storage).project(host.id))
        repo.delete(host.id)
        val reinstalled = repo.createProject(host, entry) {
            createFile("src/lib.js", "export const message = 'old'")
            createDirectory("src/empty")
        }
        assertEquals(original.contentDigest, reinstalled.contentDigest)
        assertNotEquals(original.revision, reinstalled.revision)
        rejected { delete("src") }
    }

    @Test fun libraryIsPinnedAndOnlyExplicitUpgradesChangeTheHost() = runBlocking {
        val repo = repository()
        val first = repo.createProject(library, "export {format} from './internal.js'") {
            createFile("internal.js", "export const format = () => RikkaExt.extension.id + ' v1'")
            createDirectory("assets/empty")
        }
        assertFalse(first.enabled)
        assertTrue(runCatching { repo.setEnabled(library.id, true) }.isFailure)
        val script = repo.createProject(host, useLibrary) {
            lockLibrary(library.id, first.contentDigest)
            createDirectory("empty")
        }
        assertEquals(listOf(script), repo.dependents(library.id))
        assertEquals("host-kit v1", repo.renderText())
        val second = repo.mutateProject(library.id, first.revision) {
            writeFile("internal.js", "export const format = () => 'v2'")
        }
        assertEquals("host-kit v1", repo.renderText())
        assertTrue(runCatching {
            repo.mutateProject(host.id, script.revision) { lockLibrary(library.id, first.contentDigest) }
        }.isFailure)
        val upgraded = repo.mutateProject(host.id, script.revision) { lockLibrary(library.id, second.contentDigest) }
        assertNotEquals(script.contentDigest, upgraded.contentDigest)
        assertEquals("v2", repo.renderText())
        repo.delete(library.id)
        assertEquals("v2", repo.renderText())
        assertEquals(upgraded.lockedLibraries, repo.updateSource(host.id, useLibrary).lockedLibraries)
        assertTrue(
            runCatching { repo.mutateProject(host.id, upgraded.revision) { removeLibrary(library.id) } }.isFailure
        )
        repo.mutateProject(host.id, upgraded.revision) {
            removeLibrary(library.id)
            writeFile(host.entry, entry)
        }
        assertTrue(repo.dependents(library.id).isEmpty())
    }

    @Test fun zipAndBackupKeepPrivateLibrariesOfflineAndDetectTampering() = runBlocking {
        val root = folder.newFolder()
        val repo = ExtensionRepository(root, ExtensionStorage(folder.newFolder()))
        val lib = repo.createProject(library, "export const format = () => 'offline'") { createDirectory("empty") }
        val project = repo.createProject(host, useLibrary) {
            lockLibrary(library.id, lib.contentDigest)
            createFile("extra.js", "const unused = 1")
            createDirectory("nested/empty")
        }
        assertTrue(runCatching { exportExtensionBytes(project, ExtensionExportFormat.JS) }.isFailure)
        val zip = exportExtensionBytes(project, ExtensionExportFormat.ZIP)
        val destination = repository()
        assertTrue(runCatching { destination.importFromBytes("copy.zip", zip) }.isFailure)
        val preview = destination.previewImport("copy.zip", zip)
        assertTrue(runCatching { destination.installReviewed(preview, "wrong") }.isFailure)
        val copy = destination.installReviewed(preview, project.contentDigest)
        assertEquals(project.contentDigest, copy.contentDigest)
        assertEquals(listOf(copy), destination.listInstalled())
        assertEquals("offline", destination.renderText())
        val tampered =
            project.archiveEntries() + (".rikka/libs/text-kit/main.js" to "export const format = () => 'modified'")
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { output ->
            for ((name, text) in tampered) {
                output.putNextEntry(ZipEntry(name))
                output.write(text.encodeToByteArray())
                output.closeEntry()
            }
        }
        assertTrue(runCatching { destination.previewImport("bad.zip", bytes.toByteArray()) }.isFailure)
        val staged = folder.newFolder()
        val relative = "${host.id}/package.json"
        val path = "extensions/$relative"
        val target = staged.resolve(path)
        checkNotNull(target.parentFile).mkdirs()
        root.resolve(relative).inputStream().use {
            target.writeBytes(requireNotNull(readRestoredExAsset(path, it, MAX_EXTENSION_PACKAGE_BYTES)))
        }
        disableRestoredExtensions(staged, folder.newFolder())
        val restored = ExtensionRepository(staged.resolve("extensions"), ExtensionStorage(folder.newFolder()))
        assertFalse(restored.listInstalled().single().enabled)
        assertEquals(copy.contentDigest, restored.project(host.id).contentDigest)
        restored.setEnabled(host.id, true)
        assertEquals("offline", restored.renderText())
    }

    @Test fun restoredPackagesLoseImageAndBackgroundHttpGrants() = runBlocking {
        val staging = folder.newFolder()
        val root = staging.resolve("extensions")
        val repository = ExtensionRepository(root, ExtensionStorage(folder.newFolder()))
        val manifest = ExtensionManifest(
            "restored-kit",
            "Restored kit",
            capabilities = setOf(ExtensionCapability.RENDER, ExtensionCapability.AFTER_RESPONSE),
            permissions = ExtensionPermissions(
                kv = true,
                allowedDomains = listOf("api.example.org"),
                allowedImageDomains = listOf("images.example.org"),
                allowBackgroundHttp = true,
            ),
        )
        val source = "function renderMessage(input) { return input.text; }"
        repository.createExtension(manifest, source)
        disableRestoredExtensions(staging, folder.newFolder())

        val restored = ExtensionRepository(root, ExtensionStorage(folder.newFolder()))
        assertFalse(restored.project(manifest.id).enabled)
        restored.setEnabled(manifest.id, true)
        val enabled = restored.project(manifest.id)
        assertEquals(
            manifest.permissions.copy(allowedImageDomains = emptyList(), allowBackgroundHttp = false),
            enabled.manifest.permissions,
        )
        assertEquals(source, enabled.scriptSource)
    }

    @Test fun rejectsEscapesAndPrivateImportsAndKeepsClassicConstHooks() = runBlocking {
        val repo = repository()
        val lib = repo.createProject(library, "export const value = 1") { createFile("private.js", "export default 1") }
        for (name in listOf(
            "../../escape.js",
            "@lib/text-kit/private.js",
            "../@lib/text-kit/private.js",
            "file:///tmp/input.js",
            "https://example.org/x.js",
            "/etc/passwd",
            "@lib/other"
        )) {
            assertTrue(name, runCatching {
                repo.createProject(host, "import '$name'; $entry") { lockLibrary(library.id, lib.contentDigest) }
            }.isFailure)
        }
        assertTrue(runCatching {
            repo.createProject(library.copy(id = "other", permissions = ExtensionPermissions(kv = true)), entry)
        }.isFailure)
        val dynamic = repo.createProject(host, """
            let status = 'allowed'
            try { await import('@lib/text-kit/private.js') } catch { status = 'denied' }
            export const renderMessage = () => status
        """.trimIndent()) { lockLibrary(library.id, lib.contentDigest) }
        assertEquals("denied", repo.runtime.runRender(dynamic, "", 0, "assistant"))
        val classic = Json.decodeFromString<PackageRecord>(
            """{"manifest":{"id":"old","name":"Legacy","capabilities":["render"]},"source":"const renderMessage = () => 'classic'","installedAt":1}"""
        ).installed(true)
        assertEquals("classic", ExtensionJsRuntime(repo.storage).runRender(classic, "", 0, "assistant"))
    }

    @Test fun libraryDynamicImportsStayInTheirOwnRoot() = runBlocking {
        val repo = repository()
        val other = repo.createExtension(library.copy(id = "other-kit"), "export const other = 1")
        val lib = repo.createExtension(library, """
            const denied = []
            for (const name of ['@lib/other-kit', '../host.js', './host.js', ':project/host.js', 'file:///a.js']) {
                try { await import(name) } catch { denied.push(name) }
            }
            export const format = () => String(denied.length)
        """.trimIndent())
        repo.createProject(host, useLibrary) {
            lockLibrary(lib.manifest.id, lib.contentDigest)
            lockLibrary(other.manifest.id, other.contentDigest)
            createFile("host.js", "export const value = 1")
        }
        assertEquals("5", repo.renderText())
    }

    @Test fun updateWithDifferentLibraryNeedsReviewEvenForSameVersion() = runBlocking {
        val repo = repository()
        val origin = repository()
        suspend fun install(target: ExtensionRepository, value: String): InstalledExtension {
            val lib = target.createExtension(library, "export const format = () => '$value'")
            return target.createProject(host, useLibrary) { lockLibrary(library.id, lib.contentDigest) }
        }
        val before = install(repo, "local")
        val incoming = install(origin, "remote")
        val bytes = exportExtensionBytes(incoming, ExtensionExportFormat.ZIP)
        assertTrue(runCatching { repo.checkAndUpdateFromUrl(host.id) { "update.zip" to bytes } }.isFailure)
        assertEquals("local", repo.renderText())
        val preview = repo.previewImport("update.zip", bytes)
        val updated = repo.updateReviewed(host.id, before.revision, preview, preview.contentDigest)
        assertEquals(before.installationId, updated.installationId)
        assertEquals("remote", repo.renderText())
        assertTrue(
            runCatching { repo.updateReviewed(host.id, before.revision, preview, preview.contentDigest) }.isFailure
        )
    }

    @Test fun reviewedJsUpdateCannotDropProjectFiles() = runBlocking {
        val repo = repository()
        val before = repo.createProject(host, entry) {
            createFile("theme.css", "body{}")
            createDirectory("assets")
        }
        val remote = repository().createExtension(host.copy(version = "2"), entry)
        val bytes = exportExtensionBytes(remote, ExtensionExportFormat.JS)
        val preview = repo.previewImport("update.js", bytes)
        assertFalse(preview.requiresZip)
        assertTrue(
            runCatching { repo.updateReviewed(host.id, before.revision, preview, preview.contentDigest) }.isFailure
        )
        assertEquals(before, repo.project(host.id))
    }

    @Test fun loadsAndRestoresLegacyClassicRecordsWithoutRelaxingNewProjectValidation() = runBlocking {
        val live = folder.newFolder()
        val staged = folder.newFolder()
        val repo = ExtensionRepository(live.resolve("extensions"), ExtensionStorage(folder.newFolder()))
        val source = "const renderMessage = () => 'classic';"
        val oldManifests = listOf(
            ExtensionManifest("reserved-path", "Reserved", entry = ".rikka/main.js"),
            ExtensionManifest("long-path", "Long path", entry = "${"x".repeat(MAX_PROJECT_PATH_LENGTH)}/main.js"),
            ExtensionManifest("large-manifest", "Large manifest", description = "x".repeat(MAX_TOTAL_BYTES)),
        )
        for (manifest in oldManifests) {
            val path = "extensions/${manifest.id}/package.json"
            val record = buildJsonObject {
                put("manifest", Json.encodeToJsonElement(manifest))
                put("source", source)
                put("installedAt", 123L)
            }
            val backup = record.toString().encodeToByteArray()
            fun java.io.File.writePackage(bytes: ByteArray) = resolve(path).apply {
                parentFile!!.mkdirs()
                writeBytes(bytes)
            }
            live.writePackage(backup)
            backup.inputStream().use {
                staged.writePackage(requireNotNull(readRestoredExAsset(path, it, MAX_EXTENSION_PACKAGE_BYTES)))
            }
            assertTrue(runCatching { repository().createExtension(manifest, source) }.isFailure)
            val modernRecord = Json.encodeToString(PackageRecord(manifest, source, 123, installationId = "modern"))
            assertTrue(runCatching { decodeExtensionPackage(manifest.id, modernRecord) }.isFailure)
        }
        disableRestoredExtensions(staged, folder.newFolder())
        val restored = ExtensionRepository(staged.resolve("extensions"), ExtensionStorage(folder.newFolder()))
        for (manifest in oldManifests) {
            val saved = repo.project(manifest.id)
            assertEquals(manifest.copy(entry = "main.js"), saved.manifest)
            assertEquals(source, saved.scriptSource)
            assertEquals(123L, saved.installedAt)
            assertEquals(saved.copy(enabled = false), restored.project(manifest.id))
        }
        val unsafe = oldManifests.first().copy(entry = "../main.js")
        val unsafeRecord = Json.encodeToString(PackageRecord(unsafe, source, 123))
        assertTrue(runCatching { decodeExtensionPackage(unsafe.id, unsafeRecord) }.isFailure)
    }

    @Test fun missingExportCannotRunAnUndeclaredGlobalHook() = runBlocking {
        val repo = repository()
        val source = "globalThis.renderMessage = () => 'wrong'"
        repo.createExtension(host, source)
        ExtensionLogStore.clear(host.id)
        assertEquals("message", repo.renderText())
        assertEquals(ExtensionLogLevel.ERROR, ExtensionLogStore.logsFor(host.id).single().level)
    }

    @Test fun snapshotIsImmutableAndDigestIsCanonicalAcrossFileAndManifestOrder() = runBlocking {
        val repo = repository()
        val grants = mutableListOf("example.org", "example.com")
        val project = repo.createProject(
            host.copy(permissions = ExtensionPermissions(allowedDomains = grants)),
            entry
        ) {
            createFile("a.css", "a")
            createFile("b.css", "b")
            createDirectory("empty")
        }
        grants.clear()
        assertEquals(2, project.manifest.permissions.allowedDomains.size)
        assertTrue(runCatching { (project.files as MutableMap).clear() }.isFailure)
        val reversed = project.copy(
            manifest = project.manifest.copy(
                permissions = ExtensionPermissions(allowedDomains = listOf("example.com", "example.org"))
            ),
            files = project.files.toList().reversed().toMap(),
        )
        assertEquals(project.revision, reversed.revision)
        assertNotEquals(project.revision, project.copy(directories = emptySet()).revision)
        assertNotEquals(project.revision, project.copy(files = project.files + ("a.css" to "new")).revision)
        assertEquals(project.revision, project.copy(enabled = false).revision)
    }

    @Test fun malformedResourcesAndNonUtf8ArchivesAreRejected() = runBlocking {
        val repo = repository()
        assertTrue(runCatching {
            repo.createProject(host, "import data from './data.json' with { type: 'json' }; $entry") {
                createFile("脚本/data.json", "{broken")
            }
        }.isFailure)
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in mapOf(
                "manifest.json" to Json.encodeToString(host).encodeToByteArray(),
                host.entry to entry.encodeToByteArray(),
                "data.txt" to byteArrayOf(0xff.toByte()),
            )) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        assertTrue(runCatching { repo.previewImport("invalid.zip", bytes.toByteArray()) }.isFailure)
    }
}
