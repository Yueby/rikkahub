package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationToolsTest {
    private val assistantId = Uuid.random()
    private val ownConversation = Conversation(
        assistantId = assistantId,
        messageNodes = listOf(
            MessageNode.of(UIMessage.user("First message")),
            MessageNode(
                messages = listOf(UIMessage.assistant("Other branch"), UIMessage.assistant("Selected branch")),
                selectIndex = 1,
            ),
            MessageNode.of(UIMessage.user("Last message")),
        ),
    )
    private val foreignConversation = ownConversation.copy(id = Uuid.random(), assistantId = Uuid.random())
    private val conversations = listOf(ownConversation, foreignConversation).associateBy { it.id }
    private val tools = createConversationTools(
        assistantId = assistantId,
        loadRecent = { emptyList() },
        search = { emptyList() },
        loadConversation = { conversations[it] },
    )

    @Test
    fun `registers the recent search and read tools once each`() {
        assertEquals(listOf("recent_chats", "conversation_search", "conversation_read"), tools.map { it.name })
    }

    @Test
    fun `reads pages of the selected branch for the current assistant`() = runTest {
        val first = readPage(ownConversation.id, offset = 0, limit = 1)
        val second = readPage(ownConversation.id, offset = 1, limit = 2)
        assertEquals(3, first.getValue("total").jsonPrimitive.int)
        val messages = first.getValue("messages").jsonArray + second.getValue("messages").jsonArray
        assertEquals(listOf(0, 1, 2), messages.map { it.jsonObject.getValue("position").jsonPrimitive.int })
        assertEquals(
            listOf("First message", "Selected branch", "Last message"),
            messages.map { it.jsonObject.getValue("text").jsonPrimitive.contentOrNull },
        )
    }

    @Test
    fun `returns the same error for a foreign conversation and a missing conversation`() = runTest {
        for (id in listOf(foreignConversation.id, Uuid.random())) {
            val error = runCatching { readPage(id, offset = 0, limit = 1) }.exceptionOrNull()
            assertEquals("conversation not found", error?.message)
        }
    }

    private suspend fun readPage(id: Uuid, offset: Int, limit: Int) = Json.parseToJsonElement(
        (tools.single { it.name == "conversation_read" }.execute(buildJsonObject {
            put("conversation_id", id.toString())
            put("offset", offset)
            put("limit", limit)
        }).single() as UIMessagePart.Text).text,
    ).jsonObject
}
