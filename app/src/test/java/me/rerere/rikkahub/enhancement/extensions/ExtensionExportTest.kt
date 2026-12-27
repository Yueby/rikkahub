package me.rerere.rikkahub.enhancement.extensions

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipInputStream

class ExtensionExportTest {
    @get:Rule val folder = TemporaryFolder()

    private fun repository() = ExtensionRepository(folder.newFolder(), ExtensionStorage(folder.newFolder()))

    private val manifest = ExtensionManifest(
        id = "export-kit",
        name = "测试 / \"🌟\"",
        description = "换行\r\n*/\u2028分隔\u2029\\u2028",
        entry = "脚本/自定义 入口.js",
        capabilities = setOf(ExtensionCapability.COMMANDS),
        permissions = ExtensionPermissions(kv = true, allowedDomains = listOf("example.com")),
        commands = listOf(ExtensionCommandSpec("greet", "你好")),
    )
    private val source = "\r\n// @rikka-ext keep this comment\nconst text = '🌟你好';\r\n\n"

    @Test fun roundTripsBothFormatsWithoutExportingRuntimeData() = runBlocking {
        val repo = repository()
        repo.upsertExtension(manifest, source, enabled = false)
        repo.storage.transaction(manifest.id) { it["key"] = JsonPrimitive("global secret") }
        repo.storage.sessionTransaction(manifest.id, "session") { it["key"] = JsonPrimitive("session secret") }
        val saved = repo.listInstalled().single()
        assertFalse(saved.enabled)

        for (format in ExtensionExportFormat.entries) {
            val fileName = extensionExportFileName(saved, format)
            val bytes = exportExtensionBytes(saved, format)
            when (format) {
                ExtensionExportFormat.JS -> {
                    assertEquals("export-kit.js", fileName)
                    val script = bytes.decodeToString()
                    val header = script.substringBefore('\n')
                    assertTrue(header.startsWith("// @rikka-ext "))
                    assertFalse(header.any { it == '\r' || it == '\u2028' || it == '\u2029' })
                    assertEquals(
                        Json.encodeToJsonElement(manifest),
                        Json.parseToJsonElement(header.removePrefix("// @rikka-ext ")),
                    )
                    assertEquals(source, script.substringAfter('\n'))
                }

                ExtensionExportFormat.ZIP -> {
                    assertEquals("export-kit.zip", fileName)
                    val entries = mutableMapOf<String, String>()
                    ZipInputStream(bytes.inputStream()).use { zip ->
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            entries[entry.name] = zip.readBytes().decodeToString()
                        }
                    }
                    assertEquals(setOf("manifest.json", manifest.entry), entries.keys)
                    assertEquals(Json.encodeToString(manifest), entries["manifest.json"])
                    assertEquals(source, entries[manifest.entry])
                }
            }

            val destination = repository()
            val imported = destination.importFromBytes(fileName, bytes)
            assertEquals(manifest, imported.manifest)
            assertEquals(source, imported.scriptSource)
            assertTrue(imported.enabled)
            assertTrue(destination.storage.readSnapshot(manifest.id).isEmpty())
            assertTrue(destination.storage.readSessionSnapshot(manifest.id, "session").isEmpty())
        }
    }

    @Test fun countsTheHeaderAndUtf8BytesAgainstTheScriptLimit() = runBlocking {
        val format = ExtensionExportFormat.JS
        val saved = repository().createExtension(manifest, source)
        val padding = MAX_ENTRY_BYTES - exportExtensionBytes(saved, format).size
        val exact = saved.copy(scriptSource = source + " ".repeat(padding))
        val bytes = exportExtensionBytes(exact, format)
        assertEquals(MAX_ENTRY_BYTES, bytes.size)
        assertEquals(exact.scriptSource, repository().importFromBytes("test.js", bytes).scriptSource)
        val error = assertThrows(IllegalArgumentException::class.java) {
            exportExtensionBytes(exact.copy(scriptSource = exact.scriptSource + " "), format)
        }
        assertTrue(error.message.orEmpty().contains("ZIP"))
    }

    @Test fun zipAllowsFullSizeSourceButRejectsOversizedEntries() = runBlocking {
        val fullSource = "//" + "x".repeat(MAX_ENTRY_BYTES - 2)
        val saved = repository().createExtension(manifest, fullSource)
        val bytes = exportExtensionBytes(saved, ExtensionExportFormat.ZIP)
        assertEquals(fullSource, repository().importFromBytes("test.zip", bytes).scriptSource)
        assertThrows(IllegalArgumentException::class.java) {
            exportExtensionBytes(saved.copy(scriptSource = fullSource + "x"), ExtensionExportFormat.ZIP)
        }
        val large = manifest.copy(description = "x".repeat(MAX_ENTRY_BYTES))
        val largeManifest = repository().createExtension(large, source)
        assertThrows(IllegalArgumentException::class.java) {
            exportExtensionBytes(largeManifest, ExtensionExportFormat.ZIP)
        }
        Unit
    }

    @Test fun rejectsInvalidIdsAndUnsafeEntryPaths() {
        val saved = InstalledExtension(manifest, true, source, 0)
        for (format in ExtensionExportFormat.entries) {
            assertThrows(IllegalArgumentException::class.java) {
                extensionExportFileName(saved.copy(manifest = manifest.copy(id = "../escape")), format)
            }
            assertThrows(IllegalArgumentException::class.java) {
                exportExtensionBytes(saved.copy(manifest = manifest.copy(entry = "../escape.js")), format)
            }
        }
    }
}
