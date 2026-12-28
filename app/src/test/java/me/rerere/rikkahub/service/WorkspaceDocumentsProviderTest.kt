package me.rerere.rikkahub.service

import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.workspace.HostShellRunner
import me.rerere.workspace.WorkspaceConfig
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceDocumentsProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun workspaceEntity(
        root: String,
        name: String = root,
        type: WorkspaceType = WorkspaceType.LOCAL,
    ): WorkspaceEntity = WorkspaceEntity(
        id = root,
        name = name,
        root = root,
        createdAt = 1L,
        updatedAt = 1L,
        type = type.name,
    )

    private fun createFixture(
        workspaces: List<WorkspaceEntity>,
    ): Pair<WorkspaceDocumentPaths, File> {
        val parentDir = tempFolder.newFolder("app-files")
        val baseDir = File(parentDir, "workspaces")
        val manager = WorkspaceManager(
            baseDir = baseDir,
            config = WorkspaceConfig(),
            shellRunner = HostShellRunner(),
            bindMounts = emptyList(),
        )
        val paths = WorkspaceDocumentPaths(
            manager = { manager },
            allWorkspaces = { workspaces },
        )
        return paths to baseDir
    }

    @Test
    fun allowsRegisteredLocalWorkspaceRoot() {
        val registeredRoot = "550e8400-e29b-41d4-a716-446655440000"
        val (paths, baseDir) = createFixture(listOf(workspaceEntity(registeredRoot, name = "My Workspace")))

        val wsDir = paths.ensureRegisteredWorkspace(registeredRoot)
        assertEquals(File(baseDir, registeredRoot).canonicalFile, wsDir.canonicalFile)

        val file = paths.resolveFile(registeredRoot, "notes/hello.txt")
        file.parentFile?.mkdirs()
        file.writeText("hello")

        assertEquals("notes/hello.txt", paths.relPathOf(registeredRoot, file))
        assertEquals("My Workspace", paths.workspaceName(registeredRoot))
        assertTrue(paths.isChildDocument("root", "ws/$registeredRoot"))
        assertTrue(paths.isChildDocument("ws/$registeredRoot", "ws/$registeredRoot/notes/hello.txt"))
    }

    @Test
    fun rejectsUnregisteredAndDotRootsWithoutCreatingDirectories() {
        val registeredRoot = "ws.v1"
        val (paths, baseDir) = createFixture(listOf(workspaceEntity(registeredRoot)))

        listOf("unregistered-root", ".", "..").forEach { badRoot ->
            assertThrows("Expected resolveFile to reject '$badRoot'", IllegalArgumentException::class.java) {
                paths.resolveFile(badRoot, "")
            }
            assertThrows("Expected relPathOf to reject '$badRoot'", IllegalArgumentException::class.java) {
                paths.relPathOf(badRoot, File(baseDir, "anything"))
            }
            assertThrows(
                "Expected ensureRegisteredWorkspace to reject '$badRoot'",
                IllegalArgumentException::class.java,
            ) {
                paths.ensureRegisteredWorkspace(badRoot)
            }
            assertFalse(paths.isChildDocument("root", "ws/$badRoot"))
        }

        assertFalse(File(baseDir, "unregistered-root").exists())
        assertFalse(File(baseDir.parentFile, "files").exists())
    }

    @Test
    fun rejectsRemoteWorkspaceRoots() {
        val sshRoot = "ssh-workspace-1"
        val sandboxRoot = "sandbox-workspace-1"
        val (paths, baseDir) = createFixture(
            listOf(
                workspaceEntity(sshRoot, type = WorkspaceType.SSH),
                workspaceEntity(sandboxRoot, type = WorkspaceType.SANDBOX),
            ),
        )

        listOf(sshRoot, sandboxRoot).forEach { remoteRoot ->
            assertThrows(IllegalArgumentException::class.java) {
                paths.resolveFile(remoteRoot, "")
            }
            assertThrows(IllegalArgumentException::class.java) {
                paths.ensureRegisteredWorkspace(remoteRoot)
            }
            assertThrows(IllegalArgumentException::class.java) {
                paths.relPathOf(remoteRoot, File(baseDir, "$remoteRoot/files/a.txt"))
            }
            assertFalse(paths.isChildDocument("root", "ws/$remoteRoot"))
        }

        assertFalse(File(baseDir, sshRoot).exists())
        assertFalse(File(baseDir, sandboxRoot).exists())
    }

    @Test
    fun rejectsPathTraversalInsideRegisteredWorkspace() {
        val registeredRoot = "my.workspace-1"
        val (paths, _) = createFixture(listOf(workspaceEntity(registeredRoot)))

        assertThrows(IllegalArgumentException::class.java) {
            paths.resolveFile(registeredRoot, "../outside.txt")
        }
        assertThrows(IllegalArgumentException::class.java) {
            paths.resolveFile(registeredRoot, "sub/../../outside.txt")
        }
    }
}
