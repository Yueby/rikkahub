package me.rerere.rikkahub.data.ai.transformers

import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Base64ImageToLocalFileTransformerTest {
    @Test
    fun localizesTopLevelAndNestedImages() = runBlocking {
        val data = UIMessagePart.Image("data:image/png;base64,AQID")
        val local = UIMessagePart.Image("file:///upload/image.png")
        val remote = UIMessagePart.Image("https://example.com/image.png")
        val tool = UIMessagePart.Tool("call", "image_tool", "{}", output = listOf(data, remote))
        val message = UIMessage.assistant("generated").copy(parts = listOf(data, tool))
        val saved = mutableListOf<ByteArray>()

        val result = message.localizeBase64Images {
            saved.add(it)
            local.url
        }

        assertEquals(listOf(local, tool.copy(output = listOf(local, remote))), result.parts)
        assertEquals(2, saved.size)
        saved.forEach { assertArrayEquals(byteArrayOf(1, 2, 3), it) }
        assertFalse(result.hasBase64Part())
    }

    @Test
    fun dropsInvalidPreviewsAndKeepsCompletedToolsExecuted() = runBlocking {
        val malformed = UIMessagePart.Image("data:image/png;base64,!")
        val empty = UIMessagePart.Image("data:image/png;base64,")
        val unreadable = UIMessagePart.Image("data:image/png;base64,AQID")
        val tool = UIMessagePart.Tool("call", "image_tool", "{}", output = listOf(empty, unreadable))
        val message = UIMessage.assistant("generated").copy(parts = listOf(malformed, tool))
        var attemptCount = 0

        val result = message.localizeBase64Images {
            attemptCount++
            null
        }

        assertEquals(1, attemptCount)
        assertFalse(result.hasBase64Part())
        val completed = result.parts.single() as UIMessagePart.Tool
        assertTrue(completed.isExecuted)
        assertEquals(listOf(UIMessagePart.Text("(no output)")), completed.output)
    }
}
