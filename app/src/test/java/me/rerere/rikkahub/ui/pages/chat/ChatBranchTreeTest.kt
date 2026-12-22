package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ModelSnapshot
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatBranchTreeTest {
    @Test
    fun skipsNodesWithoutBranches() {
        val nodes = listOf(MessageNode(messages = emptyList()), MessageNode.of(message("Single")))
        assertTrue(buildBranchTreeEntries(nodes).isEmpty())
    }

    @Test
    fun extractsBranchesInConversationOrder() {
        val answer = message("Response").copy(modelSnapshot = ModelSnapshot("the-model", "Model Name"))
        val first = MessageNode(messages = listOf(answer, message("Retry")), selectIndex = 1)
        val second = MessageNode(messages = List(3) { message("Version $it", MessageRole.USER) })

        val entries = buildBranchTreeEntries(listOf(MessageNode.of(message("Question")), first, second))

        assertEquals(listOf(first.id, second.id), entries.map { it.id })
        assertEquals(listOf(2, 3), entries.map { it.turn })
        assertEquals(listOf(MessageRole.ASSISTANT, MessageRole.USER), entries.map { it.role })
        assertEquals(listOf(2, 3), entries.map { it.branches.size })
        assertEquals(1, entries.first().selectIndex)
        assertEquals("Response", entries.first().branches.first().preview)
        assertEquals("Model Name", entries.first().branches.first().modelName)
        assertEquals(answer.createdAt, entries.first().branches.first().createdAt)
    }

    @Test
    fun boundsInvalidSelectionIndices() {
        val node = MessageNode(messages = listOf(message("One"), message("Two")))
        val entries = buildBranchTreeEntries(listOf(node.copy(selectIndex = -1), node.copy(selectIndex = 10)))
        assertEquals(listOf(0, 1), entries.map { it.selectIndex })
    }

    @Test
    fun summarizesChangedLinesAndRecognizesIdenticalText() {
        val summary = checkNotNull(branchComparisonSummary("Same\nBefore", "Same\nAfter"))
        assertTrue("-Before" in summary)
        assertTrue("+After" in summary)
        assertTrue(summary.none { it.contains("Same") })
        assertEquals(emptyList<String>(), branchComparisonSummary("Same", "Same"))
        assertNull(branchComparisonSummary("a".repeat(16_001), "b"))
    }

    private fun message(text: String, role: MessageRole = MessageRole.ASSISTANT) =
        UIMessage(role = role, parts = listOf(UIMessagePart.Text(text)))
}
