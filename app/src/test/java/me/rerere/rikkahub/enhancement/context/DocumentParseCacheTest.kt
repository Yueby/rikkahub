package me.rerere.rikkahub.enhancement.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class DocumentParseCacheTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun rejectsMissingAndOversizedFilesWithoutParsing() {
        val file = files.newFile("large.txt")
        RandomAccessFile(file, "rw").use { it.setLength(MAX_DOCUMENT_BYTES + 1) }
        assertTrue(readBoundedCached(file, "text/plain", file.name) { _, _ -> error("parsed") }.contains("5 MB"))
        val missing = files.root.resolve("missing.txt")
        assertEquals("[ERROR, file not found: missing.txt]", readBoundedCached(missing, "", missing.name) { _, _ ->
            error("parsed")
        })
    }

    @Test
    fun cachesByPathModificationTimeSizeAndMime() {
        val file = files.newFile().apply { writeText("first") }
        var calls = 0
        fun read(mime: String = "text/plain") = readBoundedCached(file, mime, file.name) { source, _ ->
            calls++
            source.readText()
        }
        assertEquals("first", read())
        assertEquals("first", read())
        assertEquals(1, calls)
        val oldTime = file.lastModified()
        file.writeText("other")
        assertTrue(file.setLastModified(oldTime + 5_000))
        assertEquals("other", read())
        assertEquals("other", read("text/markdown"))
        file.appendText("!")
        assertEquals("other!", read())
        assertEquals(4, calls)
    }

    @Test
    fun boundsParsedTextTo64k() {
        val file = files.newFile()
        val result = readBoundedCached(file, "text/plain", file.name) { _, _ ->
            "head" + "a".repeat(80_000) + "tail"
        }
        assertTrue(result.length <= 64_000)
        assertTrue(result.startsWith("head"))
        assertTrue(result.endsWith("tail"))
        assertTrue("已截断" in result)
    }
}
