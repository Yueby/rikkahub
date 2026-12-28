package me.rerere.rikkahub.enhancement.memory

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.rerere.rikkahub.data.db.dao.MemoryDAO
import me.rerere.rikkahub.data.export.MemorySerializer
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.FakeMemoryDAO
import me.rerere.rikkahub.data.repository.MemoryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTransferTest {
    private val repository = MemoryRepository(FakeMemoryDAO())

    @Test
    fun `export round trip preserves memory files and source metadata`() {
        for (scope in MemoryScope.entries) {
            val original = bundle(
                ExportedMemoryEntry("/profile.md", "---\ntitle: \"プロフィール\"\n---\n"),
                ExportedMemoryEntry("/topics/reading.md", "中\r\nA backslash: \\ and emoji: 🙂"),
            ).copy(sourceScope = scope)

            val encoded = encodeMemoryBundle(original)

            assertTrue(encoded.decodeToString().contains("\"schemaVersion\": 1"))
            assertTrue(encoded.decodeToString().contains("\"sourceScope\": \"${scope.name.lowercase()}\""))
            assertEquals(original, readMemoryBundle(encoded.inputStream()))
        }
    }

    @Test
    fun `upstream archives keep timestamps and use the preview before committing`() = runBlocking {
        val files = listOf(MemoryFile("/profile.md", "a".repeat(MemoryFile.MAX_BYTES + 1), updatedAt = 1234))
        val imported = readMemoryBundle(MemorySerializer.exportToJson(files).byteInputStream())
        val preview = previewImport(emptyList(), imported)
        assertEquals(1, preview.counts.added)
        assertTrue(repository.getFiles("target").isEmpty())
        importMemories(repository, "target", preview.plan)
        assertEquals(files, repository.getFiles("target"))
        assertEquals(files, MemorySerializer.decode(encodeMemoryBundle(imported).decodeToString()))
    }

    @Test
    fun `legacy Ex archives still load and unrelated or future envelopes are rejected`() {
        val old = """{"schemaVersion":1,"exportedAt":"2026-12-23T00:00:00Z","sourceScope":"global","sourceAssistantName":"","files":[{"path":"/a.md","content":"abc"}]}"""
        assertEquals("abc", readMemoryBundle(old.byteInputStream()).files.single().content)
        for (invalid in listOf(
            """{"type":"lorebook","data":$old}""",
            """{"type":"memory","version":2,"data":$old}""",
        )) {
            assertThrows(IllegalArgumentException::class.java) { readMemoryBundle(invalid.byteInputStream()) }
        }
    }

    @Test
    fun `preview and merge classify entries and preserve unrelated memories and libraries`() = runBlocking {
        val target = "assistant"
        val global = MemoryRepository.GLOBAL_MEMORY_ID
        repository.writeFile(target, "/profile.md", "old")
        repository.writeFile(target, "/same.md", "same")
        repository.writeFile(target, "/unrelated.md", "keep")
        repository.writeFile(global, "/profile.md", "other library")
        val unchanged = repository.getFile(target, "/same.md")
        val unrelated = repository.getFile(target, "/unrelated.md")
        val import = bundle(
            ExportedMemoryEntry(" topics/new.md ", "added"),
            ExportedMemoryEntry("profile.md", "updated"),
            ExportedMemoryEntry("/same.md", "same"),
            ExportedMemoryEntry("/topics/../invalid.md", "invalid"),
            ExportedMemoryEntry("/too-large.md", "界".repeat(MemoryRepository.MAX_IMPORT_BYTES / 3 + 1)),
            ExportedMemoryEntry("/topics/new.md", "duplicate"),
        ).copy(sourceScope = MemoryScope.GLOBAL)
        val expected = MemoryImportResult(added = 1, updated = 1, unchanged = 1, skipped = 3)

        val preview = previewImport(repository.getFiles(target), import)
        assertEquals(expected, preview.counts)
        assertEquals(listOf("/topics/new.md", "/profile.md"), preview.affectedPaths)
        assertEquals("old", repository.getFile(target, "/profile.md")?.content)
        assertNull(repository.getFile(target, "/topics/new.md"))

        assertEquals(expected, importMemories(repository, target, import))
        assertEquals("added", repository.getFile(target, "/topics/new.md")?.content)
        assertEquals("updated", repository.getFile(target, "/profile.md")?.content)
        assertEquals(unchanged, repository.getFile(target, "/same.md"))
        assertEquals(unrelated, repository.getFile(target, "/unrelated.md"))
        assertEquals("other library", repository.getFile(global, "/profile.md")?.content)
        assertNull(repository.getFile(target, "/too-large.md"))
        assertEquals(
            MemoryImportResult(added = 0, updated = 0, unchanged = 3, skipped = 3),
            importMemories(repository, target, import),
        )
    }

    @Test
    fun `an entry with the maximum UTF-8 size is accepted`() {
        val atLimit = "a".repeat(MemoryRepository.MAX_IMPORT_BYTES)
        val preview = previewImport(emptyList(), bundle(ExportedMemoryEntry("/limit.md", atLimit)))
        assertEquals(MemoryImportResult(added = 1, updated = 0, unchanged = 0, skipped = 0), preview.counts)
    }

    @Test
    fun `bundle reader rejects oversized streams`() {
        assertThrows(IllegalArgumentException::class.java) {
            readMemoryBundle(ByteArray(MAX_MEMORY_BUNDLE_BYTES + 1).inputStream())
        }
    }

    @Test
    fun `bundle reader rejects malformed JSON and missing or unsupported versions`() {
        for (invalid in listOf(
            """{"schemaVersion":1,"files":[""",
            """{"exportedAt":"2026-12-23T00:00:00Z","sourceScope":"assistant","sourceAssistantName":"A","files":[]}""",
            """{"schemaVersion":2,"exportedAt":"2026-12-23T00:00:00Z","sourceScope":"assistant","sourceAssistantName":"A","files":[]}""",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                readMemoryBundle(invalid.byteInputStream())
            }
        }
    }

    @Test
    fun `bundle reader rejects too many entries`() {
        val entries = List(MAX_MEMORY_BUNDLE_ENTRIES + 1) { """{"path":"/$it.md","content":""}""" }
            .joinToString(",")
        val json = """{"schemaVersion":1,"exportedAt":"2026-12-23T00:00:00Z","sourceScope":"assistant","sourceAssistantName":"A","files":[$entries]}"""

        assertThrows(IllegalArgumentException::class.java) {
            readMemoryBundle(json.byteInputStream())
        }
    }

    @Test
    fun `versioned import plan skips entries modified or created concurrently after preview`() = runBlocking {
        val target = "assistant-concurrent"
        repository.writeFile(target, "/existing.md", "v1")
        val import = bundle(
            ExportedMemoryEntry("/created-later.md", "from-bundle"),
            ExportedMemoryEntry("/existing.md", "bundle-update"),
            ExportedMemoryEntry("/clean.md", "clean-add"),
        )
        val preview = previewImport(repository.getFiles(target), import)
        assertEquals(MemoryImportResult(added = 2, updated = 1, unchanged = 0, skipped = 0), preview.counts)

        // Concurrent background consolidation creates one file and updates another before user confirms.
        repository.writeFile(target, "/created-later.md", "background-created")
        repository.writeFile(target, "/existing.md", "v2-concurrent")

        val result = importMemories(repository, target, preview.plan)
        assertEquals(MemoryImportResult(added = 1, updated = 0, unchanged = 0, skipped = 2), result)
        assertEquals("background-created", repository.getFile(target, "/created-later.md")?.content)
        assertEquals("v2-concurrent", repository.getFile(target, "/existing.md")?.content)
        assertEquals("clean-add", repository.getFile(target, "/clean.md")?.content)
    }

    @Test
    fun `import waits for whole library deletion and rechecks the target before writing`() = runTest {
        val target = "assistant-deleted"
        val deleting = CompletableDeferred<Unit>()
        val finishDelete = CompletableDeferred<Unit>()
        val dao = FakeMemoryDAO()
        val repository = MemoryRepository(object : MemoryDAO by dao {
            override suspend fun deleteFilesOfAssistant(assistantId: String) {
                deleting.complete(Unit)
                finishDelete.await()
                dao.deleteFilesOfAssistant(assistantId)
            }
        })
        repository.writeFile(target, "/old.md", "old")
        val importPlan = previewImport(
            repository.getFiles(target),
            bundle(ExportedMemoryEntry("/new.md", "new")),
        ).plan
        var targetExists = true

        val deletion = async { repository.deleteFilesOfAssistant(target) }
        deleting.await()
        val imported = async { importMemories(repository, target, importPlan) { targetExists } }
        runCurrent()
        assertFalse(imported.isCompleted)

        targetExists = false
        finishDelete.complete(Unit)
        deletion.await()
        assertEquals(MemoryImportResult(added = 0, updated = 0, unchanged = 0, skipped = 1), imported.await())
        assertTrue(repository.getFiles(target).isEmpty())
    }

    @Test
    fun `cancelled import writes nothing before atomic batch commit`() = runBlocking {
        val target = "assistant-cancel"
        val preview = previewImport(
            emptyList(),
            bundle(
                ExportedMemoryEntry("/a.md", "a"),
                ExportedMemoryEntry("/b.md", "b"),
            ),
        )
        val cancelledJob = kotlinx.coroutines.Job().apply { cancel() }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking(cancelledJob) {
                importMemories(repository, target, preview.plan)
            }
        }
        assertTrue(repository.getFiles(target).isEmpty())
    }

    private fun bundle(vararg entries: ExportedMemoryEntry) = MemoryExportBundle(
        exportedAt = "2026-12-23T00:00:00Z",
        sourceScope = MemoryScope.ASSISTANT,
        sourceAssistantName = "助手 / Test",
        files = entries.toList(),
    )
}
