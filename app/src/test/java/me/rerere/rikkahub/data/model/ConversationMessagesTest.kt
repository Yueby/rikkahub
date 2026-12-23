package me.rerere.rikkahub.data.model

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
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
        val reply = toolReply(ToolApprovalState.Pending)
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
        val pending = toolReply(ToolApprovalState.Pending)
        val toolCallId = pending.getTools().single().toolCallId
        val conversation = conversationOf(
            MessageNode(messages = listOf(pending, UIMessage.assistant("other")), selectIndex = 1)
        )

        assertNull(conversation.withToolApproval(toolCallId, ToolApprovalState.Approved))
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
