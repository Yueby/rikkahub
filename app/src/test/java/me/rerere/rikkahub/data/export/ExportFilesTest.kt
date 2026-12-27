package me.rerere.rikkahub.data.export

import me.rerere.rikkahub.data.model.Lorebook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExportFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun displayNameKeepsUnicodeAndRemovesUnsafeCharacters() {
        assertEquals("世界 书🌟.json", jsonExportDisplayName("世界 书🌟.json"))
        assertEquals("甲_乙_丙_丁_.json", jsonExportDisplayName("甲/乙\\丙:丁\n.json"))
        assertEquals("export.json", jsonExportDisplayName(" ... .json"))
        val longName = "字".repeat(79)
        assertEquals("$longName.json", jsonExportDisplayName("$longName🌟.json"))
    }

    @Test
    fun sameNameExportsUseIndependentSnapshotsOutsideUserPaths() {
        val first = Lorebook(name = "../世界书", description = "原版")
        val second = first.copy(description = "新版")
        val original = prepareJsonExport(folder.root, LorebookSerializer, first)
        val updated = prepareJsonExport(folder.root, LorebookSerializer, second)

        assertEquals(original.displayName, updated.displayName)
        assertNotEquals(original.file, updated.file)
        assertEquals(folder.root.resolve("json_exports").canonicalFile, original.file.canonicalFile.parentFile)
        assertFalse(original.file.name.contains("世界书"))
        assertEquals(LorebookSerializer.exportToJson(first), original.file.readText())
        assertEquals(LorebookSerializer.exportToJson(second), updated.file.readText())
    }

    @Test
    fun removesOnlyExpiredSnapshots() {
        val book = Lorebook(name = "世界书")
        val expired = prepareJsonExport(folder.root, LorebookSerializer, book).file
        val unrelated = expired.resolveSibling("other.json").apply { writeText("keep") }
        val recent = prepareJsonExport(folder.root, LorebookSerializer, book).file
        assertTrue(expired.setLastModified(1L))
        assertTrue(unrelated.setLastModified(1L))

        prepareJsonExport(folder.root, LorebookSerializer, book)

        assertFalse(expired.exists())
        assertTrue(recent.exists())
        assertEquals("keep", unrelated.readText())
    }
}
