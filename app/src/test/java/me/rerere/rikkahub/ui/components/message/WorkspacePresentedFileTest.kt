package me.rerere.rikkahub.ui.components.message

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.WORKSPACE_PRESENT_FILE_TOOL_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class WorkspacePresentedFileTest {
    @Test
    fun `parses valid file metadata`() {
        assertEquals(
            WorkspacePresentedFile("workspace-id", "out/report.csv", "report.csv", 1536L, "text/csv", "Report"),
            WorkspacePresentedFile.fromToolOutput(output()),
        )
        assertEquals(
            WorkspacePresentedFile(
                "workspace-id",
                "out/report.csv",
                "report.csv",
                1536L,
                "text/csv",
                "Report",
                sourceKey = "ssh:example.com:22:alice:/srv/app",
            ),
            WorkspacePresentedFile.fromToolOutput(output(sourceKey = "ssh:example.com:22:alice:/srv/app")),
        )
    }

    @Test
    fun `same relative path in a sandbox retains its own workspace and source`() {
        val file = checkNotNull(WorkspacePresentedFile.fromToolOutput(output(
            workspaceId = "sandbox-workspace",
            root = "/home/user",
            sourceKey = "sandbox:instance-key",
        )))
        assertEquals("sandbox-workspace", file.workspaceId)
        assertEquals("sandbox:instance-key", file.sourceKey)
        assertEquals("out/report.csv", file.relativePath)
    }

    @Test
    fun `rejects failed tool output traversal mismatched names and invalid sizes`() {
        assertNull(WorkspacePresentedFile.fromToolOutput(listOf(UIMessagePart.Text("""{"error":"File not found"}"""))))
        assertNull(WorkspacePresentedFile.fromToolOutput(output(relativePath = "../report.csv")))
        assertNull(WorkspacePresentedFile.fromToolOutput(output(name = "other.csv")))
        assertNull(WorkspacePresentedFile.fromToolOutput(output(size = -1)))
    }

    @Test
    fun `only a successful presentation becomes a file block`() {
        val tool = UIMessagePart.Tool("call", WORKSPACE_PRESENT_FILE_TOOL_NAME, "{}", output())
        assertEquals(MessagePartBlock.WorkspaceFileBlock(0, tool), listOf(tool).groupMessageParts().single())
        val pending = tool.copy(output = emptyList())
        assertTrue(listOf(pending).groupMessageParts().single() is MessagePartBlock.ThinkingBlock)
        val failed = tool.copy(output = listOf(UIMessagePart.Text("File not found")))
        assertTrue(listOf(failed).groupMessageParts().single() is MessagePartBlock.ThinkingBlock)
    }

    @Test
    fun `formats sizes in bytes kilobytes and megabytes using the locale`() {
        assertEquals("0 B", formatWorkspaceFileSize(0L, Locale.US))
        assertEquals("1023 B", formatWorkspaceFileSize(1023L, Locale.US))
        assertEquals("1.5 KB", formatWorkspaceFileSize(1536L, Locale.US))
        assertEquals("1,5 MB", formatWorkspaceFileSize(1536L * 1024L, Locale.GERMANY))
    }

    @Test
    fun `pending save retains the original branch file until the result is consumed`() {
        val original = checkNotNull(WorkspacePresentedFile.fromToolOutput(output(sourceKey = "local:workspace-id")))
        val other = checkNotNull(WorkspacePresentedFile.fromToolOutput(output(
            relativePath = "other/report.csv",
            sourceKey = "ssh:example.com:22:alice:/srv/app",
        )))
        val state = WorkspaceFileSaveState()

        assertTrue(state.start(WorkspaceFileSaveRequest(original) {}))
        assertFalse(state.start(WorkspaceFileSaveRequest(other) {}))
        assertEquals(original, state.consume()?.file)
        assertNull(state.consume())
        assertTrue(state.start(WorkspaceFileSaveRequest(other) {}))
        assertEquals(other, state.consume()?.file)
    }

    private fun output(
        relativePath: String = "out/report.csv",
        name: String = "report.csv",
        size: Long = 1536L,
        sourceKey: String? = null,
        workspaceId: String = "workspace-id",
        root: String = "/workspace",
    ) = listOf(UIMessagePart.Text(buildJsonObject {
        put("workspaceId", workspaceId)
        sourceKey?.let { put("sourceKey", it) }
        put("path", "$root/$relativePath")
        put("relativePath", relativePath)
        put("name", name)
        put("size", size)
        put("mimeType", "text/csv")
        put("description", "Report")
    }.toString()))
}
