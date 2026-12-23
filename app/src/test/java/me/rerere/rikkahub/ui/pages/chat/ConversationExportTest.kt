package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.withQuotedText
import me.rerere.rikkahub.data.model.Conversation
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationExportTest {
    private val conversation = Conversation(assistantId = Uuid.random(), title = "Chat", messageNodes = emptyList())

    @Test
    fun `markdown renders each quote line before reply text`() {
        val reply = UIMessage.user("Reply").let { it.copy(parts = it.parts.withQuotedText("First\n\nSecond")) }

        val markdown = buildMarkdownExport(conversation, listOf(reply), ExportOptions())

        assertTrue(markdown.contains("> First\n>\n> Second\n\nReply"))
    }

    @Test
    fun `markdown includes the quote for an attachment only reply`() {
        val imageUrl = "data:image/png;base64,AA=="
        val parts = listOf(UIMessagePart.Image(imageUrl)).withQuotedText("Quoted text")
        val reply = UIMessage.user("").copy(parts = parts)

        val markdown = buildMarkdownExport(conversation, listOf(reply), ExportOptions())

        assertTrue(markdown.contains("> Quoted text\n\n![Image]($imageUrl)"))
    }
}
