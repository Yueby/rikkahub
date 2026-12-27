package me.rerere.ai.provider.stream

import me.rerere.ai.provider.providers.claude.ClaudeStreamDecoder
import me.rerere.ai.provider.providers.google.InteractionsStreamDecoder
import me.rerere.ai.provider.providers.openai.ChatCompletionsStreamDecoder
import me.rerere.ai.provider.providers.openai.ResponseApiStreamDecoder
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderArgumentProgressTest {
    private val chatStart =
        event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c","function":{"name":"f"}}]}}]}""")
    private val chatDelta =
        event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{}"}}]}}]}""")
    private val responseStart =
        event(
            """{"type":"response.output_item.added","item":{"type":"function_call","id":"i","call_id":"c","name":"f","arguments":""}}"""
        )
    private val responseDelta =
        event("""{"type":"response.function_call_arguments.delta","item_id":"i","delta":"{}"}""")
    private val claudeStart =
        event(
            """{"index":0,"content_block":{"type":"tool_use","id":"c","name":"f","input":{}}}""",
            "content_block_start"
        )
    private val claudeDelta =
        event("""{"index":0,"delta":{"type":"input_json_delta","partial_json":"{}"}}""", "content_block_delta")
    private val interactionStart =
        event("""{"index":0,"step":{"type":"function_call","id":"c","name":"f"}}""", "step.start")
    private val interactionDelta =
        event("""{"index":0,"delta":{"type":"arguments_delta","arguments":"{}"}}""", "step.delta")

    private fun event(data: String, type: String? = null) = SseEvent(event = type, data = data)

    private fun checkProgress(decoder: StreamChunkDecoder, start: SseEvent, delta: SseEvent, end: SseEvent) {
        val handler = StreamChunkHandler()
        var messages = listOf(UIMessage.user("go"))
        fun apply(events: List<StreamChunk>) {
            messages = events.fold(messages, handler::handle)
        }
        apply(decoder.accept(start).chunks)
        assertEquals(0, messages.last().getTools().single().streamingInputChars)
        apply(decoder.accept(delta).chunks)
        assertEquals(2, messages.last().getTools().single().streamingInputChars)
        apply(decoder.accept(end).chunks)
        apply(decoder.onClosed())
        val tool = messages.last().getTools().single()
        assertEquals("c", tool.toolCallId)
        assertEquals("{}", tool.input)
        assertNull(tool.streamingInputChars)
    }

    @Test
    fun successfulProviderBoundariesCommitArguments() {
        checkProgress(ChatCompletionsStreamDecoder(), chatStart, chatDelta, event("[DONE]"))
        checkProgress(ClaudeStreamDecoder(), claudeStart, claudeDelta, event("""{"index":0}""", "content_block_stop"))
        checkProgress(
            InteractionsStreamDecoder(),
            interactionStart,
            interactionDelta,
            event("""{"index":0}""", "step.stop")
        )
        // OpenAI Responses、Codex 和 Grok 共用同一解码器，部分网关会省略 output_item.done。
        checkProgress(
            ResponseApiStreamDecoder(),
            responseStart,
            responseDelta,
            event("""{"type":"response.completed"}""")
        )
        checkProgress(ResponseApiStreamDecoder(), responseStart, responseDelta, event("[DONE]"))
    }

    @Test
    fun closingEarlyWithEmptyOrValidLookingArgumentsDoesNotCommit() {
        fun checkCancelled(decoder: StreamChunkDecoder, vararg events: SseEvent) {
            val chunks = events.flatMap { decoder.accept(it).chunks } + decoder.onClosed()
            assertTrue(chunks.none { it is StreamChunk.ToolCallEnd })
            val handler = StreamChunkHandler()
            assertTrue(chunks.fold(listOf(UIMessage.user("go")), handler::handle).last().getTools().isEmpty())
        }
        checkCancelled(ChatCompletionsStreamDecoder(), chatStart)
        checkCancelled(
            ChatCompletionsStreamDecoder(),
            chatStart,
            chatDelta,
            event("""{"choices":[{"finish_reason":"length"}]}"""),
            event("[DONE]")
        )
        checkCancelled(ResponseApiStreamDecoder(), responseStart, responseDelta)
        checkCancelled(
            ResponseApiStreamDecoder(),
            responseStart,
            responseDelta,
            event("""{"type":"response.function_call_arguments.done","item_id":"i","arguments":"{}"}"""),
            event(
                """{"type":"response.output_item.done","item":{"type":"function_call","id":"i","status":"incomplete"}}"""
            ),
            event("""{"type":"response.incomplete"}""")
        )
        checkCancelled(ClaudeStreamDecoder(), claudeStart, claudeDelta)
        checkCancelled(
            ClaudeStreamDecoder(),
            claudeStart,
            event("""{"index":0}""", "content_block_stop"),
            event("""{"delta":{"stop_reason":"max_tokens"}}""", "message_delta")
        )
        checkCancelled(InteractionsStreamDecoder(), interactionStart, interactionDelta)
    }
}
