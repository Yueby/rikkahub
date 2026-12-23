package me.rerere.rikkahub.ui.pages.extensions.workspace

import me.rerere.rikkahub.data.repository.writeWorkspaceCacheExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class WorkspaceCacheExportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `files with the same name get independent paths and contents`() {
        val first = export("image.png", "first")
        val second = export("image.png", "second")

        assertNotEquals(first.parentFile, second.parentFile)
        assertEquals("image.png", first.name)
        assertEquals("image.png", second.name)
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
    }

    @Test
    fun `only a safe leaf name is used for the exported file`() {
        listOf("../sub/image.png", "..\\sub\\image.png").forEach { name ->
            assertEquals("image.png", export(name, "image").name)
        }
        listOf("..", ".", " ", "bad\u0000.txt").forEach { name ->
            val file = export(name, "fallback")
            assertEquals("file", file.name)
            assertEquals("workspace_share", file.toPath().parent.parent.fileName.toString())
        }
        assertEquals("report-12_30.pdf", export("report-12:30.pdf", "pdf").name)
    }

    @Test
    fun `pruning removes stale exports and leaves recent exports readable`() {
        val stale = export("stale.txt", "stale")
        val staleDir = checkNotNull(stale.parentFile)
        val legacy = File(staleDir.parentFile, "legacy.txt").apply { writeText("legacy") }
        val staleTime = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)
        assertTrue(staleDir.setLastModified(staleTime))
        assertTrue(legacy.setLastModified(staleTime))
        val recent = export("recent.txt", "recent")
        val current = export("current.txt", "current")

        assertFalse(staleDir.exists())
        assertFalse(legacy.exists())
        assertEquals("recent", recent.readText())
        assertEquals("current", current.readText())
    }

    @Test
    fun `a failed export removes its partial output`() {
        assertThrows(IOException::class.java) {
            writeWorkspaceCacheExport(tempFolder.root, "partial.pdf") {
                it.write(1)
                throw IOException("Write failed")
            }
        }
        assertTrue(File(tempFolder.root, "workspace_share").listFiles().orEmpty().isEmpty())
    }

    private fun export(name: String, content: String): File =
        writeWorkspaceCacheExport(tempFolder.root, name) { it.write(content.toByteArray()) }
}
