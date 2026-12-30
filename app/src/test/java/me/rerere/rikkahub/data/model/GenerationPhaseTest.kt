package me.rerere.rikkahub.data.model

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Instant

class GenerationPhaseTest {
    private val startedAt = Instant.parse("2026-08-20T00:00:00Z")

    private fun phaseOf(vararg parts: UIMessagePart) =
        UIMessage(role = MessageRole.ASSISTANT, parts = parts.toList()).generationPhase()

    @Test
    fun `executing tool wins and drops the MCP server prefix`() {
        val phase = phaseOf(
            UIMessagePart.Text("let me check"),
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "server__search",
                input = "{\"q\":1}",
                startedAt = startedAt,
            ),
        )
        assertEquals(GenerationPhase.RunningTool(toolName = "search", input = "{\"q\":1}"), phase)
    }

    @Test
    fun `streaming tool arguments reports progress from zero chars`() {
        val phase = phaseOf(
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "workspace_write_file",
                input = "",
                streamingInputChars = 0,
            ),
        )
        assertEquals(
            GenerationPhase.GeneratingToolArguments(toolName = "workspace_write_file", inputChars = 0),
            phase,
        )
    }

    @Test
    fun `phase follows interleaved input while both calls remain open`() {
        val handler = StreamChunkHandler()
        var messages = listOf(UIMessage.user("go"))
        fun phaseAfter(chunk: StreamChunk): GenerationPhase {
            messages = handler.handle(messages, chunk)
            return messages.last().generationPhase()
        }

        phaseAfter(StreamChunk.ToolCallStart("a", "first"))
        phaseAfter(StreamChunk.ToolCallDelta("a", inputChars = 8))
        assertEquals(
            GenerationPhase.GeneratingToolArguments("second", 0),
            phaseAfter(StreamChunk.ToolCallStart("b", "second")),
        )
        phaseAfter(StreamChunk.ToolCallDelta("b", inputDelta = "{}"))
        assertEquals(
            GenerationPhase.GeneratingToolArguments("first", 8326),
            phaseAfter(StreamChunk.ToolCallDelta("a", inputChars = 8326)),
        )
        assertEquals(
            GenerationPhase.GeneratingToolArguments("second", 2),
            phaseAfter(StreamChunk.ToolCallEnd("a")),
        )
    }

    @Test
    fun `streaming tool arguments drops MCP prefix and preserves char count`() {
        val phase = phaseOf(
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "mcp__write_doc",
                input = "{\"content\":\"partial",
                streamingInputChars = 8326,
            ),
        )
        assertEquals(
            GenerationPhase.GeneratingToolArguments(toolName = "write_doc", inputChars = 8326),
            phase,
        )
    }

    @Test
    fun `queued tool after ToolCallEnd before startedAt does not falsely report executing`() {
        val phase = phaseOf(
            UIMessagePart.Text("writing now"),
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "workspace_write_file",
                input = "{\"path\":\"a.kt\",\"text\":\"ok\"}",
                startedAt = null,
                streamingInputChars = null,
            ),
        )
        assertEquals(GenerationPhase.Waiting, phase)
    }

    @Test
    fun `pending approval tool with trailing queued tool does not falsely report executing`() {
        val phase = phaseOf(
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "workspace_shell",
                input = "{\"command\":\"rm -rf tmp\"}",
                approvalState = ToolApprovalState.Pending(),
            ),
            UIMessagePart.Tool(
                toolCallId = "2",
                toolName = "workspace_read_file",
                input = "{\"path\":\"README.md\"}",
            ),
        )
        assertEquals(GenerationPhase.Waiting, phase)
    }

    @Test
    fun `multi-tool batch prefers truly executing tool over trailing queued step`() {
        val phase = phaseOf(
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "workspace_write_file",
                input = "{\"path\":\"a.kt\"}",
                startedAt = startedAt,
            ),
            UIMessagePart.Tool(
                toolCallId = "2",
                toolName = "workspace_shell",
                input = "{\"command\":\"./gradlew test\"}",
                startedAt = null,
            ),
        )
        assertEquals(
            GenerationPhase.RunningTool(toolName = "workspace_write_file", input = "{\"path\":\"a.kt\"}"),
            phase,
        )
    }

    @Test
    fun `multi-tool batch prefers streaming tool over earlier queued tool`() {
        val phase = phaseOf(
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "workspace_read_file",
                input = "{\"path\":\"a.kt\"}",
                streamingInputChars = null,
                startedAt = null,
            ),
            UIMessagePart.Tool(
                toolCallId = "2",
                toolName = "workspace_write_file",
                input = "{\"path\":\"b.kt",
                streamingInputChars = 1280,
                startedAt = null,
            ),
        )
        assertEquals(
            GenerationPhase.GeneratingToolArguments(toolName = "workspace_write_file", inputChars = 1280),
            phase,
        )
    }

    @Test
    fun `unfinished reasoning is thinking`() {
        val phase = phaseOf(UIMessagePart.Reasoning(reasoning = "hmm", finishedAt = null))
        assertEquals(GenerationPhase.Thinking("hmm"), phase)
    }

    @Test
    fun `text after finished reasoning and executed tool is writing`() {
        val phase = phaseOf(
            UIMessagePart.Reasoning(reasoning = "done"),
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "search",
                input = "{}",
                output = listOf(UIMessagePart.Text("result")),
            ),
            UIMessagePart.Text("answer"),
        )
        assertEquals(GenerationPhase.Writing("answer"), phase)
    }

    @Test
    fun `no content yet is waiting`() {
        assertEquals(GenerationPhase.Waiting, phaseOf())
    }
}
