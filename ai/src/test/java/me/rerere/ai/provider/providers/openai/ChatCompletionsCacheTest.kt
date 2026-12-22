package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.util.KeyRoulette
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ChatCompletionsCacheTest {
    private val api = ChatCompletionsAPI(OkHttpClient(), KeyRoulette.default())
    private val openAI = "https://api.openai.com/v1"
    private val openRouter = "https://openrouter.ai/api/v1"
    private val claude = "anthropic/claude-sonnet-4"
    private val history = listOf(
        UIMessage.system("Instructions"),
        UIMessage.user("First question"),
        UIMessage.assistant("First answer"),
        UIMessage.user("Latest question"),
    )

    @Test
    fun `official OpenAI uses the session ID as the prompt cache key`() {
        val body = buildRequest(openAI, "gpt-4o")

        assertEquals(JsonPrimitive("session-123"), body["prompt_cache_key"])
        assertNull(buildRequest(openAI, "gpt-4o", sessionId = null)["prompt_cache_key"])
    }

    @Test
    fun `custom relay omits provider-specific cache fields for Claude`() {
        val body = buildRequest("https://relay.example.com/v1", claude)

        assertNull(body["prompt_cache_key"])
        assertFalse(body.toString().contains("\"cache_control\""))
        assertEquals(JsonPrimitive("Instructions"), body.messages()[0]["content"])
        assertEquals(JsonPrimitive("First question"), body.messages()[1]["content"])
    }

    @Test
    fun `OpenRouter Claude marks the system text and penultimate user block`() {
        val previousUser = history[1].copy(
            parts = listOf(UIMessagePart.Text("Context"), UIMessagePart.Text("First question")),
        )
        val toolCall = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Tool(
                    toolCallId = "call_1",
                    toolName = "search",
                    input = "{}",
                    output = listOf(UIMessagePart.Text("Tool result")),
                ),
            ),
        )
        val body = buildRequest(openRouter, claude, listOf(history[0], previousUser, toolCall, history[3]))
        val messages = body.messages()
        val systemBlock = messages[0].getValue("content").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("text"), systemBlock["type"])
        assertEquals(JsonPrimitive("Instructions"), systemBlock["text"])
        assertEquals(JsonObject(mapOf("type" to JsonPrimitive("ephemeral"))), systemBlock["cache_control"])

        val userBlocks = messages[1].getValue("content").jsonArray
        assertNull(userBlocks.first().jsonObject["cache_control"])
        assertEquals(JsonPrimitive("First question"), userBlocks.last().jsonObject["text"])
        assertEquals(systemBlock["cache_control"], userBlocks.last().jsonObject["cache_control"])
        assertEquals(JsonPrimitive("tool"), messages[3]["role"])
        assertEquals(JsonPrimitive("Tool result"), messages[3]["content"])
        assertEquals(JsonPrimitive("Latest question"), messages.last()["content"])
        assertEquals(JsonPrimitive("session-123"), body["session_id"])
        assertNull(body["prompt_cache_key"])
    }

    @Test
    fun `OpenRouter non-Claude models omit cache breakpoints`() {
        val body = buildRequest(openRouter, "openai/gpt-4o")

        assertFalse(body.toString().contains("\"cache_control\""))
        assertEquals(JsonPrimitive("Instructions"), body.messages()[0]["content"])
    }

    @Test
    fun `OpenRouter Claude accepts a single user message without a system prompt`() {
        val body = buildRequest(openRouter, claude, listOf(history.last()))

        assertEquals(JsonPrimitive("Latest question"), body.messages().single()["content"])
    }

    @Test
    fun `custom body overrides the generated prompt cache key`() {
        val body = buildRequest(
            openAI,
            "gpt-4o",
            customBody = listOf(CustomBody("prompt_cache_key", JsonPrimitive("custom-key"))),
        )

        assertEquals(JsonPrimitive("custom-key"), body["prompt_cache_key"])
    }

    private fun buildRequest(
        baseUrl: String,
        modelId: String,
        messages: List<UIMessage> = history,
        sessionId: String? = "session-123",
        customBody: List<CustomBody> = emptyList(),
    ): JsonObject = api.buildChatCompletionRequest(
        messages = messages,
        params = TextGenerationParams(Model(modelId = modelId), sessionId = sessionId, customBody = customBody),
        providerSetting = ProviderSetting.OpenAI(baseUrl = baseUrl),
    )

    private fun JsonObject.messages() = getValue("messages").jsonArray.map { it.jsonObject }
}
