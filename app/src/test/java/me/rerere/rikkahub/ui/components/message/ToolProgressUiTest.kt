package me.rerere.rikkahub.ui.components.message

import kotlinx.serialization.json.Json
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.components.message.tools.formatToolInputCharCount
import me.rerere.rikkahub.ui.components.message.tools.shellSucceeded
import me.rerere.rikkahub.ui.components.message.tools.truncateToolProgressLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale
import kotlin.time.Instant

class ToolProgressUiTest {
    private val startedAt = Instant.parse("2026-08-20T00:00:00Z")
    private val finishedAt = Instant.parse("2026-08-20T00:00:02Z")

    @Test
    fun `active thinking step picks streaming tool immediately at zero chars`() {
        val streaming = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-1",
                toolName = "workspace_write_file",
                input = "",
                streamingInputChars = 0,
            )
        )
        val steps = listOf(
            ThinkingStep.ReasoningStep(UIMessagePart.Reasoning(reasoning = "plan", finishedAt = finishedAt)),
            streaming,
        )
        assertEquals(streaming, selectActiveThinkingStep(steps, loading = true))
        assertNull(selectActiveThinkingStep(steps, loading = false))
    }

    @Test
    fun `active thinking step follows latest input unless a tool is executing`() {
        val first = ThinkingStep.ToolStep(
            UIMessagePart.Tool("a", "first", "", streamingInputChars = 8, streamingInputOrder = 3L)
        )
        val second = ThinkingStep.ToolStep(
            UIMessagePart.Tool("b", "second", "{}", streamingInputChars = 2, streamingInputOrder = 2L)
        )
        val executing = ThinkingStep.ToolStep(UIMessagePart.Tool("c", "third", "{}", startedAt = startedAt))

        assertEquals(first, selectActiveThinkingStep(listOf(first, second), loading = true))
        assertEquals(executing, selectActiveThinkingStep(listOf(executing, first, second), loading = true))
    }

    @Test
    fun `active thinking step prefers executing tool over trailing queued tool`() {
        val executing = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-1",
                toolName = "workspace_write_file",
                input = "{\"path\":\"a.kt\"}",
                startedAt = startedAt,
            )
        )
        val queued = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-2",
                toolName = "workspace_shell",
                input = "{\"command\":\"echo hi\"}",
                startedAt = null,
            )
        )
        assertEquals(executing, selectActiveThinkingStep(listOf(executing, queued), loading = true))
    }

    @Test
    fun `active thinking step prefers streaming tool over earlier queued tool`() {
        val queued = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-1",
                toolName = "workspace_read_file",
                input = "{\"path\":\"a.kt\"}",
            )
        )
        val streaming = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-2",
                toolName = "workspace_write_file",
                input = "{\"path\":\"b.kt",
                streamingInputChars = 8326,
            )
        )
        assertEquals(streaming, selectActiveThinkingStep(listOf(queued, streaming), loading = true))
    }

    @Test
    fun `active thinking step does not report queued or pending tools as executing`() {
        val pending = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-1",
                toolName = "workspace_shell",
                input = "{\"command\":\"ls\"}",
                approvalState = ToolApprovalState.Pending(),
            )
        )
        val queued = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-2",
                toolName = "workspace_write_file",
                input = "{\"path\":\"a.kt\",\"text\":\"hi\"}",
                startedAt = null,
                streamingInputChars = null,
            )
        )
        assertNull(selectActiveThinkingStep(listOf(queued), loading = true))
        assertNull(selectActiveThinkingStep(listOf(pending, queued), loading = true))
    }

    @Test
    fun `active thinking step falls back to active server tool or unfinished reasoning`() {
        val completedTool = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-1",
                toolName = "search_web",
                input = "{\"query\":\"kotlin\"}",
                output = listOf(UIMessagePart.Text("{}")),
                startedAt = startedAt,
                finishedAt = finishedAt,
            )
        )
        val serverTool = ThinkingStep.ServerToolStep(
            UIMessagePart.ServerTool(
                toolCallId = "srv-1",
                toolName = "web_search",
                status = ServerToolStatus.IN_PROGRESS,
            )
        )
        val reasoning = ThinkingStep.ReasoningStep(
            UIMessagePart.Reasoning(reasoning = "analyzing", finishedAt = null)
        )
        assertEquals(serverTool, selectActiveThinkingStep(listOf(completedTool, serverTool), loading = true))
        assertEquals(reasoning, selectActiveThinkingStep(listOf(completedTool, reasoning), loading = true))
    }

    @Test
    fun `thinkingStepContentKey stays stable across streaming chunks and changes on phase shift`() {
        val chunk0 = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-1",
                toolName = "workspace_write_file",
                input = "",
                streamingInputChars = 0,
            )
        )
        val chunkLarge = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-1",
                toolName = "workspace_write_file",
                input = "{\"path\":\"a.kt\",\"text\":\"...",
                streamingInputChars = 8326,
            )
        )
        val executing = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "call-1",
                toolName = "workspace_write_file",
                input = "{\"path\":\"a.kt\",\"text\":\"done\"}",
                startedAt = startedAt,
                streamingInputChars = null,
            )
        )
        assertEquals(thinkingStepContentKey(chunk0), thinkingStepContentKey(chunkLarge))
        assertNotEquals(thinkingStepContentKey(chunkLarge), thinkingStepContentKey(executing))
        assertEquals("finished", thinkingStepContentKey(null))
    }

    @Test
    fun `resolveToolStepVisualState distinguishes streaming, queued, pending, executing, and completed`() {
        val streaming0 = UIMessagePart.Tool(
            toolCallId = "1",
            toolName = "workspace_write_file",
            input = "",
            streamingInputChars = 0,
        )
        val streamingMid = streaming0.copy(input = "{\"path\":\"a", streamingInputChars = 8326)
        val queuedAfterEnd = UIMessagePart.Tool(
            toolCallId = "1",
            toolName = "workspace_write_file",
            input = "{\"path\":\"a.kt\",\"text\":\"hello\"}",
            streamingInputChars = null,
            startedAt = null,
        )
        val pendingApproval = queuedAfterEnd.copy(approvalState = ToolApprovalState.Pending())
        val executing = queuedAfterEnd.copy(startedAt = startedAt)
        val completed = executing.copy(
            output = listOf(UIMessagePart.Text("{\"ok\":true}")),
            finishedAt = finishedAt,
        )

        assertEquals(ToolStepVisualState.STREAMING_ARGUMENTS, resolveToolStepVisualState(streaming0, loading = true))
        assertEquals(ToolStepVisualState.STREAMING_ARGUMENTS, resolveToolStepVisualState(streamingMid, loading = true))
        assertEquals(ToolStepVisualState.QUEUED, resolveToolStepVisualState(queuedAfterEnd, loading = true))
        assertEquals(ToolStepVisualState.PENDING_APPROVAL, resolveToolStepVisualState(pendingApproval, loading = true))
        assertEquals(ToolStepVisualState.PENDING_APPROVAL, resolveToolStepVisualState(pendingApproval, loading = false))
        assertEquals(ToolStepVisualState.EXECUTING, resolveToolStepVisualState(executing, loading = true))
        assertEquals(ToolStepVisualState.COMPLETED, resolveToolStepVisualState(completed, loading = false))
        assertEquals(ToolStepVisualState.COMPLETED, resolveToolStepVisualState(completed, loading = true))
        // Stopped / historical unexecuted tools never show streaming or executing indicators
        assertEquals(ToolStepVisualState.QUEUED, resolveToolStepVisualState(streamingMid, loading = false))
        assertEquals(ToolStepVisualState.QUEUED, resolveToolStepVisualState(executing, loading = false))
    }

    @Test
    fun `ToolUIRegistry resolves localized generic titles without parsing arguments`() {
        assertEquals(R.string.tool_ui_write_file_default, ToolUIRegistry.genericTitleRes("workspace_write_file"))
        assertEquals(R.string.tool_ui_edit_file_default, ToolUIRegistry.genericTitleRes("workspace_edit_file"))
        assertEquals(R.string.tool_ui_read_file_default, ToolUIRegistry.genericTitleRes("workspace_read_file"))
        assertEquals(R.string.workspace_detail_tool_shell, ToolUIRegistry.genericTitleRes("workspace_shell"))
        assertEquals(R.string.tool_ui_shell_output, ToolUIRegistry.genericTitleRes("workspace_shell_output"))
        assertEquals(R.string.tool_ui_shell_kill, ToolUIRegistry.genericTitleRes("workspace_shell_kill"))
        assertEquals(R.string.tool_ui_conversation_read, ToolUIRegistry.genericTitleRes("conversation_read"))
        assertEquals(R.string.tool_ui_search_web_default, ToolUIRegistry.genericTitleRes("search_web"))
        assertEquals(
            R.string.assistant_page_local_tools_ask_user_title,
            ToolUIRegistry.genericTitleRes(ASK_USER_TOOL_NAME)
        )
        assertNull(ToolUIRegistry.genericTitleRes("server__custom_tool"))
        assertEquals("custom_tool", ToolUIRegistry.displayToolName("server__custom_tool"))
    }

    @Test
    fun shellTickRequiresSuccessfulExit() {
        fun result(json: String) = shellSucceeded(Json.parseToJsonElement(json))
        assertEquals(true, result("""{"exitCode":0}"""))
        assertEquals(false, result("""{"exitCode":1}"""))
        assertEquals(false, result("""{"exitCode":0,"timedOut":true}"""))
        assertNull(result("""{"taskId":"background"}"""))
        assertNull(shellSucceeded(null))
    }

    @Test
    fun `formatToolInputCharCount formats zero and thousands and clamps negatives`() {
        assertEquals("0", formatToolInputCharCount(0, Locale.US))
        assertEquals("8,326", formatToolInputCharCount(8326, Locale.US))
        assertEquals("0", formatToolInputCharCount(-5, Locale.US))
    }

    @Test
    fun `truncateToolProgressLabel keeps short names and ellipsizes long names`() {
        assertEquals("Write file", truncateToolProgressLabel("Write file", maxChars = 32))
        assertEquals("abcdef…", truncateToolProgressLabel("abcdefghij", maxChars = 6))
    }

    @Test
    fun `groupThinkingDisplayItems collapses consecutive successful reads of same safe settings tool`() {
        fun safeRead(id: String, name: String, output: String = """{"ok":true}""") = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = id,
                toolName = name,
                input = """{"id":"demo"}""",
                output = listOf(UIMessagePart.Text(output)),
                startedAt = startedAt,
                finishedAt = finishedAt,
            )
        )

        val steps = listOf(
            safeRead("1", SettingsAgentToolNames.EXTENSION_GET),
            safeRead("2", SettingsAgentToolNames.EXTENSION_GET),
            safeRead("3", SettingsAgentToolNames.EXTENSION_GET),
            safeRead("4", SettingsAgentToolNames.LOREBOOK_SEARCH),
            safeRead("5", SettingsAgentToolNames.SETTINGS_GET),
            safeRead("6", SettingsAgentToolNames.SETTINGS_GET),
        )
        val expected = listOf(
            ThinkingDisplayItem.SafeReadGroup(SettingsAgentToolNames.EXTENSION_GET, steps.take(3).map { it.tool }),
            ThinkingDisplayItem.Single(steps[3]),
            ThinkingDisplayItem.SafeReadGroup(SettingsAgentToolNames.SETTINGS_GET, steps.takeLast(2).map { it.tool }),
        )
        for (style in ChainOfThoughtStyle.entries) {
            val grouped = groupThinkingDisplayItems(steps, style)
            assertEquals(style.name, expected, grouped)
            assertEquals(listOf(3, 1, 2), grouped.map { it.actualStepCount })
            assertEquals(steps.size, grouped.sumOf { it.actualStepCount })
        }
    }

    @Test
    fun `groupThinkingDisplayItems keeps errors, pending, streaming, executing, writes, and non-settings tools standalone`() {
        fun okRead(id: String) = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = id,
                toolName = SettingsAgentToolNames.EXTENSION_GET,
                input = """{"id":"demo"}""",
                output = listOf(UIMessagePart.Text("""{"id":"demo"}""")),
                startedAt = startedAt,
                finishedAt = finishedAt,
            )
        )

        val failedRead = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "err",
                toolName = SettingsAgentToolNames.EXTENSION_GET,
                input = """{"id":"missing"}""",
                output = listOf(UIMessagePart.Text("""{"error":"Extension does not exist"}""")),
                startedAt = startedAt,
                finishedAt = finishedAt,
            )
        )
        val unparsableRead = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "raw",
                toolName = SettingsAgentToolNames.EXTENSION_GET,
                input = """{"id":"demo"}""",
                output = listOf(UIMessagePart.Text("truncated plain text")),
            )
        )
        val streamingRead = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "stream",
                toolName = SettingsAgentToolNames.EXTENSION_GET,
                input = """{"id":"de""",
                streamingInputChars = 10,
            )
        )
        val executingRead = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "exec",
                toolName = SettingsAgentToolNames.EXTENSION_GET,
                input = """{"id":"demo"}""",
                startedAt = startedAt,
            )
        )
        val writeStep = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "edit",
                toolName = SettingsAgentToolNames.SETTINGS_PATCH,
                input = """{"operations":[{"op":"replace","path":"/titlePrompt","value":"new"}]}""",
                approvalState = ToolApprovalState.Pending(),
            )
        )
        val workspaceRead1 = ThinkingStep.ToolStep(
            UIMessagePart.Tool(
                toolCallId = "ws1",
                toolName = "workspace_read_file",
                input = """{"path":"a.kt"}""",
                output = listOf(UIMessagePart.Text("""{"content":"hi"}""")),
            )
        )
        val workspaceRead2 = workspaceRead1.copy(tool = workspaceRead1.tool.copy(toolCallId = "ws2"))
        val pendingRead = okRead("pending").let {
            it.copy(tool = it.tool.copy(output = emptyList(), approvalState = ToolApprovalState.Pending()))
        }
        val deniedRead = okRead("denied").let {
            it.copy(tool = it.tool.copy(approvalState = ToolApprovalState.Denied("declined")))
        }
        val secondWrite = writeStep.copy(tool = writeStep.tool.copy(toolCallId = "second-edit"))
        val completedWrite = writeStep.copy(tool = writeStep.tool.copy(
            toolCallId = "completed-edit", output = listOf(UIMessagePart.Text("{}")), approvalState = ToolApprovalState.Approved,
        ))
        val secondCompletedWrite = completedWrite.copy(tool = completedWrite.tool.copy(toolCallId = "completed-edit-2"))

        val steps = listOf(
            okRead("a"),
            failedRead,
            okRead("b"),
            unparsableRead,
            pendingRead,
            deniedRead,
            streamingRead,
            executingRead,
            writeStep,
            secondWrite,
            completedWrite,
            secondCompletedWrite,
            workspaceRead1,
            workspaceRead2,
        )
        val expected = steps.map { ThinkingDisplayItem.Single(it) }
        for (style in ChainOfThoughtStyle.entries) {
            val grouped = groupThinkingDisplayItems(steps, style)
            assertEquals(style.name, expected, grouped)
            assertEquals(steps.size, grouped.sumOf { it.actualStepCount })
        }
        assertEquals(executingRead, selectActiveThinkingStep(steps, loading = true))
    }

    @Test
    fun `reasoning and server tools break runs of otherwise identical successful reads`() {
        val read = UIMessagePart.Tool(
            toolCallId = "read",
            toolName = SettingsAgentToolNames.SETTINGS_GET,
            input = """{"path":"/titlePrompt"}""",
            output = listOf(UIMessagePart.Text("""{"path":"/titlePrompt","value":"hello"}""")),
        )
        val reasoning = ThinkingStep.ReasoningStep(UIMessagePart.Reasoning(reasoning = "Review settings"))
        val server = ThinkingStep.ServerToolStep(
            UIMessagePart.ServerTool("server", "web_search", status = ServerToolStatus.COMPLETED)
        )
        val groups = List(3) { run ->
            List(2) { index -> read.copy(toolCallId = "$run-$index") }
        }
        val steps = groups[0].map(ThinkingStep::ToolStep) + reasoning +
            groups[1].map(ThinkingStep::ToolStep) + server + groups[2].map(ThinkingStep::ToolStep)
        val expected = listOf(
            ThinkingDisplayItem.SafeReadGroup(read.toolName, groups[0]),
            ThinkingDisplayItem.Single(reasoning),
            ThinkingDisplayItem.SafeReadGroup(read.toolName, groups[1]),
            ThinkingDisplayItem.Single(server),
            ThinkingDisplayItem.SafeReadGroup(read.toolName, groups[2]),
        )
        for (style in ChainOfThoughtStyle.entries) {
            assertEquals(style.name, expected, groupThinkingDisplayItems(steps, style))
        }
    }
}
