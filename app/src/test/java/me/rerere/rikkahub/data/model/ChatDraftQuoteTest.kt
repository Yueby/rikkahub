package me.rerere.rikkahub.data.model

import kotlinx.serialization.json.Json
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.quotedText
import me.rerere.rikkahub.data.ai.transformers.withQuotedText
import me.rerere.rikkahub.ui.hooks.ChatInputState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatDraftQuoteTest {
    @Test
    fun `old drafts have no quote and a quote alone is worth saving`() {
        assertNull(Json.decodeFromString<ChatDraft>("""{"text":"Old draft"}""").quotedText)
        assertTrue(ChatDraft(quotedText = "  ").isEmpty())
        val draft = ChatDraft(quotedText = "An earlier paragraph")
        assertFalse(draft.isEmpty())
        assertEquals(draft, Json.decodeFromString<ChatDraft>(Json.encodeToString(draft)))
        assertEquals(draft, draft.copy(editingMessageId = Uuid.random()).withoutEditing())
    }

    @Test
    fun `restoring and editing a reply keeps its quote until cleared`() {
        val input = ChatInputState()
        input.beginEditing(
            Uuid.random(),
            listOf(UIMessagePart.Text("Original reply")).withQuotedText("An earlier paragraph"),
        )
        val restored = ChatInputState()
        restored.restoreDraft(input.toDraft())
        restored.setMessageText("Updated reply")

        val part = restored.getContents().single() as UIMessagePart.Text
        assertEquals("Updated reply", part.text)
        assertEquals("An earlier paragraph", part.quotedText())

        restored.quotedText = null
        assertNull((restored.getContents().single() as UIMessagePart.Text).quotedText())
        restored.quotedText = "Another quote"
        restored.clearInput()
        assertNull(restored.toDraft().quotedText)
    }
}
