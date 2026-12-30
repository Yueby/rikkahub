package me.rerere.rikkahub.data.model

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationMessagesTest {
    @Test
    fun `deleting the only message of a node removes the node`() {
        val user = UIMessage.user("hi")
        val reply = UIMessage.assistant("hello")
        val conversation = conversationOf(user.toMessageNode(), reply.toMessageNode())

        val updated = conversation.deleteMessage(reply.id)!!

        assertEquals(listOf(user.id), updated.currentMessages.map { it.id })
    }

    @Test
    fun `deleting the selected last branch selects the previous one`() {
        val first = UIMessage.assistant("first")
        val second = UIMessage.assistant("second")
        val conversation = conversationOf(MessageNode(messages = listOf(first, second), selectIndex = 1))

        val updated = conversation.deleteMessage(second.id)!!

        assertEquals(listOf(first.id), updated.currentMessages.map { it.id })
    }

    @Test
    fun `deleting a missing message returns null`() {
        assertNull(conversationOf(UIMessage.user("hi").toMessageNode()).deleteMessage(Uuid.random()))
    }

    @Test
    fun `batch deleting branches keeps sibling attachments and only removes favorites of empty nodes`() {
        val sharedFile = "file:///shared.png"
        val selectedFile = "file:///selected.png"
        val siblingFile = "file:///sibling.png"
        val userNode = messageWithImages(sharedFile).toMessageNode()
        val sibling = messageWithImages(siblingFile, sharedFile)
        val selected = messageWithImages(selectedFile)
        val replyNode = MessageNode(messages = listOf(sibling, selected), selectIndex = 1, isFavorite = true)
        val conversation = conversationOf(userNode, replyNode)

        val updated = conversation.withoutMessages(setOf(userNode.currentMessage.id, selected.id))

        assertEquals(listOf(replyNode.copy(messages = listOf(sibling), selectIndex = 0)), updated.messageNodes)
        assertEquals(listOf(userNode.id), updated.removedNodeIdsSince(conversation))
        assertEquals(setOf(selectedFile), updated.unreferencedFileUrlsSince(conversation))
    }

    @Test
    fun `batch deleting whole turns removes all branches and protects shared and queued attachments`() {
        val selectedFile = "file:///selected.png"
        val siblingFile = "file:///sibling.png"
        val sharedFile = "file:///shared.png"
        val queuedFile = "file:///queued.png"
        val userNode = messageWithImages(queuedFile).toMessageNode()
        val selected = messageWithImages(selectedFile)
        val replyNode = MessageNode(messages = listOf(selected, messageWithImages(siblingFile, sharedFile)))
        val retainedNode = messageWithImages(sharedFile).toMessageNode()
        val conversation = conversationOf(userNode, replyNode, retainedNode)

        val updated = conversation.withoutMessages(
            setOf(userNode.currentMessage.id, selected.id),
            deleteWholeNode = true,
        )

        assertEquals(listOf(retainedNode), updated.messageNodes)
        assertEquals(listOf(userNode.id, replyNode.id), updated.removedNodeIdsSince(conversation))
        assertEquals(
            setOf(selectedFile, siblingFile),
            updated.unreferencedFileUrlsSince(conversation, setOf(queuedFile))
        )
    }

    @Test
    fun `batch deleting an earlier branch preserves the active reply`() {
        val first = UIMessage.assistant("first")
        val active = UIMessage.assistant("active")
        val last = UIMessage.assistant("last")
        val node = MessageNode(messages = listOf(first, active, last), selectIndex = 1)

        val updated = conversationOf(node).withoutMessages(setOf(first.id))

        assertEquals(listOf(active), updated.currentMessages)
    }

    @Test
    fun `batch deleting with no matching messages leaves the conversation untouched`() {
        val conversation = conversationOf(UIMessage.user("hi").toMessageNode())

        assertSame(conversation, conversation.withoutMessages(emptySet()))
        assertSame(conversation, conversation.withoutMessages(setOf(Uuid.random()), deleteWholeNode = true))
    }

    @Test
    fun `editing a message adds a branch that keeps its model`() {
        val modelId = Uuid.random()
        val reply = UIMessage.assistant("old").copy(modelId = modelId)
        val conversation = conversationOf(reply.toMessageNode())

        val node = conversation.editMessage(reply.id, listOf(UIMessagePart.Text("new"))).messageNodes.single()

        assertEquals(2, node.messages.size)
        assertEquals(1, node.selectIndex)
        assertNotEquals(reply.id, node.currentMessage.id)
        assertEquals("new", node.currentMessage.toText())
        assertEquals(MessageRole.ASSISTANT, node.currentMessage.role)
        assertEquals(modelId, node.currentMessage.modelId)
    }

    @Test
    fun `editing a checkpoint rewrites it in place`() {
        val checkpoint = UIMessage.user("summary").copy(isContextCheckpoint = true)
        val conversation = conversationOf(checkpoint.toMessageNode())

        val node = conversation.editMessage(checkpoint.id, listOf(UIMessagePart.Text("edited"))).messageNodes.single()

        assertEquals(listOf(checkpoint.id), node.messages.map { it.id })
        assertTrue(node.currentMessage.isContextCheckpoint)
        assertEquals("edited", node.currentMessage.toText())
    }

    @Test
    fun `translation is set on the matching message without switching branches`() {
        val first = UIMessage.assistant("first")
        val second = UIMessage.assistant("second")
        val conversation = conversationOf(MessageNode(messages = listOf(first, second), selectIndex = 1))

        val node = conversation.withTranslation(first.id, "翻译").messageNodes.single()

        assertEquals(1, node.selectIndex)
        assertEquals("翻译", node.messages[0].translation)
        assertNull(node.messages[1].translation)
    }

    @Test
    fun `approval is recorded on the pending tool`() {
        val reply = toolReply(ToolApprovalState.Pending())
        val toolCallId = reply.getTools().single().toolCallId
        val conversation = conversationOf(reply.toMessageNode())

        val updated = conversation.withToolApproval(toolCallId, ToolApprovalState.Approved)!!

        assertEquals(ToolApprovalState.Approved, updated.currentMessages.single().getTools().single().approvalState)
    }

    @Test
    fun `approval for a tool that is no longer pending is ignored`() {
        val reply = toolReply(ToolApprovalState.Approved)
        val toolCallId = reply.getTools().single().toolCallId
        val conversation = conversationOf(reply.toMessageNode())

        assertNull(conversation.withToolApproval(toolCallId, ToolApprovalState.Denied("no")))
    }

    @Test
    fun `approval for a tool on an unselected branch is ignored`() {
        val pending = toolReply(ToolApprovalState.Pending())
        val toolCallId = pending.getTools().single().toolCallId
        val conversation = conversationOf(
            MessageNode(messages = listOf(pending, UIMessage.assistant("other")), selectIndex = 1)
        )

        assertNull(conversation.withToolApproval(toolCallId, ToolApprovalState.Approved))
    }

    @Test
    fun `approving a pending tool preserves historical results and other branches with the same call id`() {
        val reply = toolReply(ToolApprovalState.Pending())
        val tool = reply.getTools().single()
        val history = reply.copy(
            id = Uuid.random(),
            parts = listOf(tool.copy(approvalState = ToolApprovalState.Denied()))
        )
        val alternate = reply.copy(id = Uuid.random())
        val node = MessageNode(messages = listOf(alternate, reply), selectIndex = 1)
        val conversation = conversationOf(history.toMessageNode(), node)

        val updated = conversation.withToolApproval(tool.toolCallId, ToolApprovalState.Approved)!!

        assertSame(history, updated.currentMessages.first())
        assertSame(alternate, updated.messageNodes.last().messages.first())
        assertEquals(ToolApprovalState.Approved, updated.currentMessages.last().getTools().single().approvalState)
    }

    @Test
    fun `id only approval rejects multiple matches and a bound approval updates only its own message`() {
        val first = toolReply(ToolApprovalState.Pending())
        val second = first.copy(id = Uuid.random())
        val conversation = conversationOf(first.toMessageNode(), second.toMessageNode())
        val request = conversation.pendingToolApprovals.last()
        val toolCallId = request.tool.toolCallId

        assertNull(conversation.withToolApproval(toolCallId, ToolApprovalState.Approved))

        val updated = conversation.withToolApproval(toolCallId, ToolApprovalState.Approved, request)!!

        assertSame(first, updated.currentMessages.first())
        assertEquals(ToolApprovalState.Approved, updated.currentMessages.last().getTools().single().approvalState)
        assertTrue(updated.isAwaitingToolApproval)
        assertNull(updated.withToolApproval(toolCallId, ToolApprovalState.Approved, request))
        assertFalse(updated.withToolApproval(toolCallId, ToolApprovalState.Denied())!!.isAwaitingToolApproval)
    }

    @Test
    fun `even a bound approval rejects duplicate pending call ids in the same message`() {
        val reply = toolReply(ToolApprovalState.Pending())
        val tool = reply.getTools().single()
        val duplicate = reply.copy(parts = listOf(tool, tool.copy(input = "{\"other\":true}")))
        val conversation = conversationOf(duplicate.toMessageNode())

        val request = conversation.pendingToolApprovals.first()

        assertNull(conversation.findPendingToolApproval(tool.toolCallId, request))
        assertNull(conversation.withToolApproval(tool.toolCallId, ToolApprovalState.Approved, request))
    }

    @Test
    fun `pending approval from a branch is stale after selecting a branch with an identical tool`() {
        val first = toolReply(ToolApprovalState.Pending())
        val second = first.copy(id = Uuid.random())
        val node = MessageNode(messages = listOf(first, second), selectIndex = 0)
        val conversation = conversationOf(node)
        val request = conversation.pendingToolApprovals.single()
        val switched = conversation.selectBranch(node.id, 1)

        assertNull(switched.findPendingToolApproval(request.tool.toolCallId, request))
        assertNull(switched.withToolApproval(request.tool.toolCallId, ToolApprovalState.Approved, request))
    }

    @Test
    fun `bound approval rejects replacement calls reusing the same call id in the same message`() {
        val reply = toolReply(ToolApprovalState.Pending())
        val node = reply.toMessageNode()
        val conversation = conversationOf(node)
        val request = conversation.pendingToolApprovals.single()
        val tool = request.tool

        val replacements = listOf(
            tool.copy(toolName = "other_tool"),
            tool.copy(input = "{\"path\":\"other\"}"),
            tool.copy(approvalRevision = "new-revision"),
            tool.copy(),
        )
        for (replacement in replacements) {
            val updated = conversation.upsertMessage(node.id, reply.copy(parts = listOf(replacement)))
            assertNull(updated.findPendingToolApproval(tool.toolCallId, request))
            assertNull(updated.withToolApproval(tool.toolCallId, ToolApprovalState.Approved, request))
        }
    }

    @Test
    fun `bound approval can save an ask user answer`() {
        val pending = toolReply(ToolApprovalState.Pending())
        val reply = pending.copy(parts = listOf(pending.getTools().single().copy(toolName = "ask_user")))
        val conversation = conversationOf(reply.toMessageNode())
        val request = conversation.pendingToolApprovals.single()
        val answer = ToolApprovalState.Answered("selected")

        val updated = conversation.withToolApproval(request.tool.toolCallId, answer, request)!!

        assertEquals(answer, updated.currentMessages.single().getTools().single().approvalState)
        assertFalse(updated.isAwaitingToolApproval)
    }

    @Test
    fun `interrupted tools on the last message get a cancelled result`() {
        val conversation = conversationOf(
            UIMessage.user("run it").toMessageNode(),
            toolReply(ToolApprovalState.Approved).toMessageNode(),
        )

        val tool = conversation.cancelInterruptedTools()!!.currentMessages.last().getTools().single()

        assertTrue(tool.isExecuted)
        assertTrue((tool.output.single() as UIMessagePart.Text).text.contains("cancelled"))
    }

    @Test
    fun `nothing to cancel returns null`() {
        val conversation =
            conversationOf(UIMessage.user("hi").toMessageNode(), UIMessage.assistant("done").toMessageNode())

        assertNull(conversation.cancelInterruptedTools())
        assertNull(Conversation.ofId(Uuid.random()).cancelInterruptedTools())
    }

    private fun conversationOf(vararg nodes: MessageNode) =
        Conversation.ofId(Uuid.random()).copy(messageNodes = nodes.toList())

    private fun messageWithImages(vararg urls: String) =
        UIMessage(role = MessageRole.ASSISTANT, parts = urls.map { UIMessagePart.Image(it) })

    private fun toolReply(approvalState: ToolApprovalState) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(
            UIMessagePart.Tool(
                toolCallId = Uuid.random().toString(),
                toolName = "workspace_shell",
                input = "{}",
                approvalState = approvalState,
            )
        ),
    )
}
