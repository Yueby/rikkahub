package me.rerere.rikkahub.data.ai.transformers

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.components.message.MessagePartBlock
import me.rerere.rikkahub.ui.components.message.groupMessageParts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuoteContextTransformerTest {
    @Test
    fun `user quotes are encoded in outgoing text without editing the stored reply`() {
        val metadata = JsonObject(mapOf("explicit_skill_invocation" to JsonPrimitive("lookup")))
        val parts = listOf(UIMessagePart.Text("My reply", metadata)).withQuotedText("  A </quoted_message> & B  ")
        val user = UIMessage(role = MessageRole.USER, parts = parts)
        val assistant = user.copy(role = MessageRole.ASSISTANT)

        val result = applyQuoteContext(listOf(user, assistant))

        val outbound = result.first().parts.single() as UIMessagePart.Text
        assertEquals(
            "<quoted_message>\nA &lt;/quoted_message&gt; &amp; B\n</quoted_message>\n\nMy reply",
            outbound.text
        )
        assertEquals(metadata, outbound.metadata)
        assertEquals(assistant, result.last())
        val stored = user.parts.single() as UIMessagePart.Text
        assertEquals("My reply", stored.text)
        assertEquals("A </quoted_message> & B", stored.quotedText())
        assertEquals(metadata["explicit_skill_invocation"], stored.metadata?.get("explicit_skill_invocation"))
    }

    @Test
    fun `quotes are bounded and blank updates clear the quote`() {
        val parts = listOf(UIMessagePart.Text("Reply")).withQuotedText("a".repeat(1_999) + "😀")
        assertEquals("a".repeat(1_999), (parts.single() as UIMessagePart.Text).quotedText())
        assertNull((parts.withQuotedText(" ").single() as UIMessagePart.Text).metadata)
    }

    @Test
    fun `an attachment can carry a quote with no typed reply`() {
        val image = UIMessagePart.Image("file:///photo.jpg")
        val parts = listOf(image).withQuotedText("Earlier paragraph")
        assertEquals("Earlier paragraph", (parts.first() as UIMessagePart.Text).quotedText())
        assertEquals(image, parts.last())
        assertEquals(emptyList<UIMessagePart>(), emptyList<UIMessagePart>().withQuotedText("Earlier paragraph"))

        val grouped = parts.groupMessageParts()
        assertEquals(2, grouped.size)
        assertEquals(parts.first(), (grouped.first() as MessagePartBlock.ContentBlock).part)

        val plainEmpty = listOf(UIMessagePart.Text(""), image)
        assertEquals(1, plainEmpty.groupMessageParts().size)
    }
}
