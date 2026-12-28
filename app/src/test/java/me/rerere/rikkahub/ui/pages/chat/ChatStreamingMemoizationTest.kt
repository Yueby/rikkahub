package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.AssistantRegex
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.replaceRegexes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatStreamingMemoizationTest {
    @Test
    fun visualRegexesRespectScopeAndDepthSeparately() {
        val userRule = AssistantRegex(
            id = Uuid.random(),
            findRegex = "secret",
            replaceString = "[USER_MASKED]",
            affectingScope = setOf(AssistantAffectScope.USER),
            visualOnly = true,
            minDepth = 0,
            maxDepth = 1,
        )
        val assistantRule = AssistantRegex(
            id = Uuid.random(),
            findRegex = "secret",
            replaceString = "[ASSISTANT_MASKED]",
            affectingScope = setOf(AssistantAffectScope.ASSISTANT),
            visualOnly = true,
            minDepth = 1,
            maxDepth = 2,
        )
        val assistant = Assistant(regexes = listOf(userRule, assistantRule))

        assertEquals(
            "[USER_MASKED]",
            "secret".replaceRegexes(assistant, AssistantAffectScope.USER, visual = true, messageDepth = 0),
        )
        assertEquals(
            "secret",
            "secret".replaceRegexes(assistant, AssistantAffectScope.USER, visual = true, messageDepth = 2),
        )
        assertEquals(
            "secret",
            "secret".replaceRegexes(assistant, AssistantAffectScope.ASSISTANT, visual = true, messageDepth = 0),
        )
        assertEquals(
            "[ASSISTANT_MASKED]",
            "secret".replaceRegexes(assistant, AssistantAffectScope.ASSISTANT, visual = true, messageDepth = 1),
        )
    }

    @Test
    fun shareSelectionRangeMatchesPrefixThroughTargetNodeId() {
        val n1 =
            MessageNode(messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("1")))))
        val n2 =
            MessageNode(
                messages = listOf(UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("2"))))
            )
        val n3 =
            MessageNode(messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("3")))))
        val nodes = listOf(n1, n2, n3)

        val targetIndex = nodes.indexOfFirst { it.id == n2.id }
        val selectedIds = nodes.take(targetIndex + 1).map { it.id }

        assertEquals(listOf(n1.id, n2.id), selectedIds)
    }

    @Test
    fun branchCountAndHasMessagesRemainStableDuringTextStreaming() {
        val streamingMsgId = Uuid.random()
        val n1 =
            MessageNode(messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("hi")))))
        val n2 = MessageNode(
            messages = listOf(
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("v1"))),
                UIMessage(id = streamingMsgId, role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("v2"))),
            ),
            selectIndex = 1,
        )
        val beforeNodes = listOf(n1, n2)
        val afterChunkNodes = listOf(
            n1,
            n2.copy(
                messages = listOf(
                    n2.messages[0],
                    UIMessage(
                        id = streamingMsgId,
                        role = MessageRole.ASSISTANT,
                        parts = listOf(UIMessagePart.Text("v2 chunk"))
                    ),
                ),
            ),
        )

        assertTrue(beforeNodes.isNotEmpty())
        assertEquals(beforeNodes.isNotEmpty(), afterChunkNodes.isNotEmpty())
        assertEquals(
            beforeNodes.count { it.messages.size > 1 },
            afterChunkNodes.count { it.messages.size > 1 },
        )
        assertEquals(
            n2.id,
            afterChunkNodes.firstOrNull { node -> node.messages.any { it.id == streamingMsgId } }?.id,
        )
    }
}
