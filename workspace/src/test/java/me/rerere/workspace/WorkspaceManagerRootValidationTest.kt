package me.rerere.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class WorkspaceManagerRootValidationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createManager(baseDir: File = tempFolder.newFolder("workspaces")): WorkspaceManager =
        WorkspaceManager(
            baseDir = baseDir,
            config = WorkspaceConfig(),
            shellRunner = HostShellRunner(),
            bindMounts = emptyList(),
        )

    @Test
    fun rejectsDotAndDotDotWorkspaceRoots() {
        val parentDir = tempFolder.newFolder("app-files")
        val baseDir = File(parentDir, "workspaces")
        val canaryDir = File(parentDir, "files").apply { mkdirs() }
        val canaryFile = File(canaryDir, "canary.txt").apply { writeText("secret") }
        val manager = createManager(baseDir)

        assertThrows(IllegalArgumentException::class.java) {
            manager.workspaceDir(".")
        }
        assertThrows(IllegalArgumentException::class.java) {
            manager.workspaceDir("..")
        }
        assertThrows(IllegalArgumentException::class.java) {
            manager.filesDir("..")
        }
        assertThrows(IllegalArgumentException::class.java) {
            manager.deleteWorkspace("..")
        }
        assertThrows(IllegalArgumentException::class.java) {
            manager.readText("..", "canary.txt", StandardCharsets.UTF_8)
        }

        assertTrue(canaryFile.exists())
        assertEquals("secret", canaryFile.readText(StandardCharsets.UTF_8))
    }

    @Test
    fun rejectsDotOnlySymbolOnlyAndPathSeparatorRoots() {
        val manager = createManager()

        listOf("", ".", "..", "...", "---", "___", "._-", "a/b", "../escape", "ws\\1").forEach { root ->
            assertThrows("Expected root '$root' to be rejected", IllegalArgumentException::class.java) {
                manager.workspaceDir(root)
            }
        }
    }

    @Test
    fun allowsUuidAndAlphanumericRootsWithDotsHyphensAndUnderscores() {
        val baseDir = tempFolder.newFolder("workspaces")
        val manager = createManager(baseDir)

        val validRoots = listOf(
            "550e8400-e29b-41d4-a716-446655440000",
            "ws.v1",
            "my.workspace-1",
            "demo_ws",
        )

        for (root in validRoots) {
            val dir = manager.ensureWorkspace(root)
            assertEquals(File(baseDir, root).canonicalFile, dir.canonicalFile)
            manager.writeText(root, "hello.txt", "content-$root")
            assertEquals("content-$root", manager.readText(root, "hello.txt", StandardCharsets.UTF_8))
            assertTrue(manager.deleteWorkspace(root))
            assertFalse(dir.exists())
        }
    }

    @Test
    fun handlesNonCanonicalBaseDir() {
        val container = tempFolder.newFolder("container")
        File(container, "nested").mkdirs()
        val nonCanonicalBaseDir = File(container, "nested/../workspaces")
        val manager = createManager(nonCanonicalBaseDir)

        val dir = manager.ensureWorkspace("ws.v1")
        assertEquals(File(container, "workspaces/ws.v1").canonicalFile, dir.canonicalFile)

        assertThrows(IllegalArgumentException::class.java) {
            manager.workspaceDir("..")
        }
        assertThrows(IllegalArgumentException::class.java) {
            manager.workspaceDir(".")
        }
    }

    @Test
    fun rejectsSymlinkRootEscapingBaseDir() {
        val outsideDir = tempFolder.newFolder("outside")
        val baseDir = tempFolder.newFolder("workspaces")
        val symlinkRoot = File(baseDir, "linked-ws")
        Files.createSymbolicLink(symlinkRoot.toPath(), outsideDir.toPath())

        val manager = createManager(baseDir)
        assertThrows(IllegalArgumentException::class.java) {
            manager.workspaceDir("linked-ws")
        }
    }

    @Test
    fun cleanupAllTempDirsSkipsInvalidRootDirectories() {
        val baseDir = tempFolder.newFolder("workspaces")
        val manager = createManager(baseDir)

        val invalidDir = File(baseDir, "...").apply { mkdirs() }
        val markerInInvalid = File(invalidDir, "keep.txt").apply { writeText("keep") }

        manager.ensureWorkspace("ws.v1")
        val tempFile = File(manager.tempDir("ws.v1"), "scratch.tmp").apply { writeText("tmp") }

        manager.cleanupAllTempDirs()

        assertTrue(markerInInvalid.exists())
        assertFalse(tempFile.exists())
    }
}
