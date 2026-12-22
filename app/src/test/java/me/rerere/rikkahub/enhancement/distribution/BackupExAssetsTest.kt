package me.rerere.rikkahub.enhancement.distribution

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.sync.BackupManager
import me.rerere.rikkahub.data.sync.PendingRestore
import me.rerere.rikkahub.data.sync.disableRestoredExtensions
import me.rerere.rikkahub.data.sync.readRestoredExAsset
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.MAX_EXTENSION_PACKAGE_BYTES
import me.rerere.rikkahub.enhancement.extensions.PackageRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupExAssetsTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun kvOnlyRestoreDisablesTheExtension() {
        val staging = files.newFolder("staging")
        staging.resolve("extensions_kv/alpha.json").apply {
            parentFile.mkdirs()
            writeText("{}")
        }
        disableRestoredExtensions(staging, files.newFolder("live"))
        val disabled = staging.resolve("extensions/disabled_extensions.json").readText()
        assertEquals(setOf("alpha"), Json.decodeFromString<Set<String>>(disabled))
    }

    @Test
    fun rejectsUnexpectedExAssetPaths() {
        listOf(
            "extensions/foo/bar/baz.txt",
            "extensions/disabled_extensions.json/evil",
            "extensions/A/package.json",
            "extensions_kv/sub/a.json",
            "extensions_kv/Bad.json",
            "card_states/sub/a.json",
            "card_states/bad..name.json",
        ).forEach { name ->
            assertThrows(name, IllegalArgumentException::class.java) { BackupManager.isAttachment(name) }
        }
        listOf(
            "extensions/alpha/package.json",
            "extensions/disabled_extensions.json",
            "extensions_kv/alpha.json",
            "card_states/conversation.json",
        ).forEach { assertTrue(BackupManager.isAttachment(it)) }
    }

    @Test
    fun rejectsOversizedDisabledListsInStagingAndLiveFiles() {
        val staged = files.newFolder("staged")
        val live = files.newFolder("live")
        staged.resolve("extensions_kv/alpha.json").apply {
            parentFile.mkdirs()
            writeText("{}")
        }
        for (directory in listOf(staged, live)) {
            val disabled = directory.resolve("extensions/disabled_extensions.json").apply {
                parentFile.mkdirs()
                writeText("[]".padEnd(256 * 1024 + 1))
            }
            assertThrows(IllegalArgumentException::class.java) { disableRestoredExtensions(staged, live) }
            assertTrue(disabled.delete())
        }
    }

    @Test
    fun restoredExtensionsAreDisabledAndExistingDisabledIdsArePreserved() = runBlocking {
        val live = files.newFolder("live")
        val restore = PendingRestore(files.newFolder("restore"), files.root.resolve("database.db"), live)
        val staging = restore.createStagingDirectory()
        val stagedFiles = staging.resolve("payload/files")
        val extensions = stagedFiles.resolve(FileFolders.EXTENSIONS)
        listOf("alpha", "beta").forEach { id ->
            extensions.resolve("$id/package.json").apply {
                parentFile.mkdirs()
                val bytes = extensionPackage(id).byteInputStream().use { input ->
                    readRestoredExAsset("extensions/$id/package.json", input, MAX_EXTENSION_PACKAGE_BYTES)
                }
                writeBytes(requireNotNull(bytes))
            }
        }
        extensions.resolve("disabled_extensions.json").writeText("""["archived"]""")
        val liveDisabled = live.resolve("${FileFolders.EXTENSIONS}/disabled_extensions.json")
        liveDisabled.parentFile.mkdirs()
        liveDisabled.writeText("""["local"]""")

        disableRestoredExtensions(stagedFiles, live)
        restore.publish(staging)
        assertTrue(restore.apply { error("No settings were staged") })
        assertEquals(
            setOf("alpha", "beta", "archived", "local"),
            Json.decodeFromString<Set<String>>(liveDisabled.readText())
        )
        assertEquals(extensionPackage("beta"), live.resolve("${FileFolders.EXTENSIONS}/beta/package.json").readText())
    }

    @Test
    fun invalidPackagesAndStateCannotReplaceHealthyFiles() {
        val live = files.newFolder("live")
        val invalidAssets = listOf(
            Triple("extensions/alpha/package.json", extensionPackage("alpha"), "{}"),
            Triple("extensions/alpha/package.json", extensionPackage("alpha"), extensionPackage("beta")),
            Triple(
                "extensions/alpha/package.json",
                extensionPackage("alpha"),
                extensionPackage("alpha", "x".repeat(256 * 1024 + 1))
            ),
            Triple(
                "extensions/alpha/package.json",
                extensionPackage("alpha"),
                " ".repeat(MAX_EXTENSION_PACKAGE_BYTES + 1)
            ),
            Triple("extensions_kv/alpha.json", """{"count":1}""", "[]"),
            Triple("extensions_kv/alpha.json", """{"count":1}""", "{}".padEnd(256 * 1024 + 1)),
            Triple("card_states/conversation.json", """{"cards":{},"vars":{}}""", """{"cards":[],"vars":{}}"""),
            Triple(
                "card_states/conversation.json",
                """{"cards":{},"vars":{}}""",
                """{"cards":{},"vars":{}}""".padEnd(512 * 1024 + 1)
            ),
        )
        for ((path, healthy, invalid) in invalidAssets) {
            val target = live.resolve(path).apply {
                parentFile.mkdirs()
                writeText(healthy)
            }
            assertThrows(IllegalArgumentException::class.java) {
                invalid.byteInputStream().use { input ->
                    readRestoredExAsset(path, input, Int.MAX_VALUE)?.let(target::writeBytes)
                }
            }
            assertEquals(healthy, target.readText())
        }
    }

    @Test
    fun respectsRemainingRestoreBudget() {
        assertThrows(IllegalArgumentException::class.java) {
            "{}".byteInputStream().use { readRestoredExAsset("extensions_kv/alpha.json", it, 1) }
        }
    }

    private fun extensionPackage(id: String, source: String = "const valid = true;") =
        Json.encodeToString(PackageRecord(ExtensionManifest(id, "Example"), source, 1))
}
