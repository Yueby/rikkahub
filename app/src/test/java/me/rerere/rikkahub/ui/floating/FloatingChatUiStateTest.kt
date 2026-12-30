package me.rerere.rikkahub.ui.floating

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.GenerationPhase
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.service.InboxState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.time.Instant
import kotlin.uuid.Uuid

class FloatingChatUiStateTest {
    private fun state(conversation: Conversation, replyMessageId: Uuid?, generating: Boolean = false) =
        buildFloatingChatUiState(
            conversation = conversation,
            replyMessageId = replyMessageId,
            generating = generating,
            processingStatus = null,
            queue = InboxState(),
            error = null,
        )

    private fun pendingToolReply() = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(
            UIMessagePart.Tool(
                toolCallId = "1",
                toolName = "shell",
                input = "{}",
                approvalState = ToolApprovalState.Pending()
            )
        ),
    )

    // 重新生成较早的助手消息：回复写回那个节点的新分支，后面的节点保留
    private fun regenerated(newBranch: UIMessage, selectIndex: Int = 1): Conversation {
        val node =
            MessageNode(messages = listOf(UIMessage.assistant("old answer"), newBranch), selectIndex = selectIndex)
        return Conversation.ofId(Uuid.random()).copy(
            messageNodes = listOf(
                UIMessage.user("first").toMessageNode(),
                node,
                UIMessage.user("second").toMessageNode(),
                UIMessage.assistant("tail answer").toMessageNode(),
            )
        )
    }

    @Test
    fun `regenerating an earlier reply previews that reply instead of the tail`() {
        val reply = UIMessage.assistant("new answer")
        val state = state(regenerated(reply), reply.id, generating = true)
        assertEquals("new answer", state.preview)
        assertEquals(GenerationPhase.Writing("new answer"), state.phase)
    }

    @Test
    fun `switching the node back to the old branch keeps previewing the generating reply`() {
        val reply = UIMessage.assistant("new answer")
        val state = state(regenerated(reply, selectIndex = 0), reply.id, generating = true)
        assertEquals("new answer", state.preview)
    }

    @Test
    fun `pending approval in an earlier node is reported`() {
        val reply = pendingToolReply()
        val conversation = regenerated(reply)
        // 即使不知道本轮写的是哪条消息，审批也不能漏
        val request = state(conversation, replyMessageId = null).pendingTools.single()
        assertEquals(reply.id, request.messageId)
        assertSame(reply.getTools().single(), request.tool)
    }

    @Test
    fun `new turn without output yet does not show the previous reply`() {
        val state = state(regenerated(UIMessage.assistant("new answer")), replyMessageId = null, generating = true)
        assertFalse(state.hasReply)
        assertEquals("", state.preview)
    }

    @Test
    fun `streaming tool arguments and executing tool phases are surfaced distinctly`() {
        val streamingReply = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Tool(
                    toolCallId = "1",
                    toolName = "workspace_write_file",
                    input = "{\"path\":\"a",
                    streamingInputChars = 8326,
                ),
            ),
        )
        val streamingState = state(regenerated(streamingReply), streamingReply.id, generating = true)
        assertEquals(
            GenerationPhase.GeneratingToolArguments(toolName = "workspace_write_file", inputChars = 8326),
            streamingState.phase,
        )

        val executingReply = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Tool(
                    toolCallId = "1",
                    toolName = "workspace_write_file",
                    input = "{\"path\":\"a.kt\",\"text\":\"ok\"}",
                    startedAt = Instant.parse("2026-08-20T00:00:00Z"),
                ),
            ),
        )
        val executingState = state(regenerated(executingReply), executingReply.id, generating = true)
        assertEquals(
            GenerationPhase.RunningTool(
                toolName = "workspace_write_file",
                input = "{\"path\":\"a.kt\",\"text\":\"ok\"}"
            ),
            executingState.phase,
        )
    }

    @Test
    fun `pending approval tool does not report running tool phase`() {
        val reply = pendingToolReply()
        val state = state(regenerated(reply), reply.id, generating = true)
        assertEquals(GenerationPhase.Waiting, state.phase)
    }
}
