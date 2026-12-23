package me.rerere.rikkahub.data.ai.tools

import me.rerere.workspace.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkspacePresentFileTest {
    @Test
    fun `converts absolute paths in local and remote workspace roots`() {
        for (root in listOf("/workspace", "/home/team/project", "/")) {
            val layout = WorkspaceLayout(workspaceDir = root, writableRoots = listOf(root))
            assertEquals(
                "out/report.csv",
                layout.presentedFileRelativePath("${root.trimEnd('/')}/out/report.csv"),
            )
        }
    }

    @Test
    fun `rejects paths outside the root and ambiguous relative paths`() {
        val layout = WorkspaceLayout(workspaceDir = "/workspace", writableRoots = listOf("/workspace"))
        for (path in listOf(
            "out/report.csv",
            "/workspace",
            "/workspace/",
            "/workspace-other/report.csv",
            "/workspace/../report.csv",
            "/workspace/./report.csv",
            "/workspace//workspace-report.csv",
            "/workspace/out\\report.csv",
        )) {
            assertThrows(path, IllegalArgumentException::class.java) { layout.presentedFileRelativePath(path) }
        }
    }
}
