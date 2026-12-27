package me.rerere.rikkahub.enhancement.reliability

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.provider.ToolDeclarationMetrics
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.EnhancementSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class RelayCompatibilityProviderTest {
    private val providerSetting = ProviderSetting.OpenAI()
    private val params = TextGenerationParams(Model(modelId = "test"))
    private val disabled = EnhancementSetting(enablePromptCacheDiagnostics = false)
    private val conversationId = Uuid.random()

    @Test
    fun returnsDelegateWhenProviderEnhancementsAreDisabled() {
        val delegate = FakeProvider { UIMessage.assistant("") }
        assertSame(delegate, wrapWithEnhancements(delegate, conversationId, disabled))
    }

    @Test
    fun convertsSystemMessagesBeforeSending() = runBlocking {
        val delegate = FakeProvider { UIMessage.assistant("ok") }
        val wrapper = wrapWithEnhancements(delegate, conversationId, disabled.copy(enableSystemPromptInChat = true))
        val messages = listOf(UIMessage.system("rules"), UIMessage.assistant("welcome"), UIMessage.user("question"))
        wrapper.generateText(providerSetting, messages, params)
        assertSame(params, delegate.requestParams.single())
        val sent = delegate.requests.single()
        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT, MessageRole.USER), sent.map { it.role })
        assertEquals("<system_instructions>\nrules\n</system_instructions>", sent[0].toText())
        assertEquals("Understood.\nwelcome", sent[1].toText())
        assertEquals(MessageRole.SYSTEM, messages.first().role)
    }

    @Test
    fun promotesReasoningForBlankAndBareMarkerReplies() = runBlocking {
        for (text in listOf("", "  Response:  ")) {
            val delegate = FakeProvider {
                UIMessage.assistant(text).let { it.copy(parts = it.parts + UIMessagePart.Reasoning("analysis")) }
            }
            val wrapper = wrapWithEnhancements(delegate, conversationId, disabled.copy(enableProxyReplyFix = true))
            val user = listOf(UIMessage.user("question"))
            assertEquals("analysis", wrapper.generateText(providerSetting, user, params).message.parts
                .filterIsInstance<UIMessagePart.Text>().last().text)
            val chunks = wrapper.streamText(providerSetting, user, params).toList()
            assertEquals("analysis", chunks.filterIsInstance<StreamChunk.TextDelta>().single().text)
            assertTrue(chunks.last() is StreamChunk.Finish)
        }
    }

    @Test
    fun reasoningPromotionRequiresSuccessfulCompletionAndIsDisabledForCompression() = runBlocking {
        val messages = listOf(UIMessage.user("fixture"))
        val settings = disabled.copy(enableProxyReplyFix = true)
        for ((reason, allowed) in listOf("length" to true, "error" to true, "STOP" to false, "STOP" to true)) {
            val delegate = FakeProvider(finishReason = reason) {
                UIMessage.assistant("").copy(parts = listOf(UIMessagePart.Reasoning("fixture reasoning")))
            }
            val wrapper = wrapWithEnhancements(delegate, conversationId, settings, allowReasoningPromotion = allowed)
            val expected = if (reason == "STOP" && allowed) "fixture reasoning" else ""
            val result = wrapper.generateText(providerSetting, messages, params)
            val text = result.message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
            assertEquals(expected, text)
            val chunks = wrapper.streamText(providerSetting, messages, params).toList()
            assertEquals(expected, chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text })
        }
    }

    @Test
    fun attachesDiagnosticsOnlyWhileEnabledAcrossStreamingAndNonStreamingRequests() = runBlocking {
        val delegate = FakeProvider { UIMessage.assistant("ok") }
        var enabled = true
        val wrapper = wrapWithEnhancements(
            delegate,
            conversationId,
            disabled.copy(enablePromptCacheDiagnostics = true),
            diagnosticsEnabled = { enabled },
        )
        val input = listOf(UIMessage.user("fixture"))
        val metrics = ToolDeclarationMetrics(1, 100, 25, 0)
        wrapper.generateText(providerSetting, input, params)
        checkNotNull(delegate.requestParams.single().onToolDeclarations)(metrics)
        assertEquals(metrics, PromptDebugCache.diagnose(conversationId.toString())?.toolDeclarations)
        wrapper.streamText(providerSetting, input, params).toList()
        val report = checkNotNull(delegate.requestParams.last().onToolDeclarations)
        enabled = false
        report(metrics)
        assertNull(PromptDebugCache.diagnose(conversationId.toString())?.toolDeclarations)
        wrapper.generateText(providerSetting, input, params)
        assertSame(params, delegate.requestParams.last())
        PromptDebugCache.clear(conversationId.toString())
    }

    @Test
    fun diagnosticsClearPreventsInflightRetryFromRefillingCache() = runBlocking {
        val delegate = FakeProvider { attempt ->
            if (attempt == 1) {
                PromptDebugCache.clear()
                UIMessage.assistant("")
            } else {
                UIMessage.assistant("ok")
            }
        }
        val wrapper = wrapWithEnhancements(
            delegate,
            conversationId,
            disabled.copy(enablePromptCacheDiagnostics = true, enableAntiEmptyResponse = true),
        )
        wrapper.generateText(providerSetting, listOf(UIMessage.user("fixture")), params)
        assertEquals(2, delegate.requests.size)
        assertSame(params, delegate.requestParams.last())
        assertNull(PromptDebugCache.diagnose(conversationId.toString()))
    }

    @Test
    fun retriesStreamAndNonStreamTwiceWithoutMutatingUserMessage() = runBlocking {
        val input = listOf(UIMessage.user("question"))
        val settings = disabled.copy(enableAntiEmptyResponse = true)
        val status = MutableStateFlow<String?>(null)
        for (streaming in listOf(false, true)) {
            val delegate = FakeProvider(emitFailedAttemptUsage = true) { attempt ->
                when (attempt) {
                    1 -> UIMessage.assistant("").copy(parts = listOf(UIMessagePart.Reasoning("thinking")))
                    2 -> UIMessage.assistant("  response:  ")
                    else -> UIMessage.assistant("ok")
                }
            }
            val wrapper = wrapWithEnhancements(delegate, conversationId, settings, status)
            if (streaming) {
                val chunks = wrapper.streamText(providerSetting, input, params).toList()
                val merged = chunks.fold(input, StreamChunkHandler()::handle).last()
                assertEquals(listOf(UIMessagePart.Text("ok")), merged.parts)
                assertNull(merged.usage)
                assertEquals(1, chunks.filterIsInstance<StreamChunk.Finish>().size)
            } else {
                assertEquals("ok", wrapper.generateText(providerSetting, input, params).message.toText())
            }
            assertEquals(listOf("question", "question.", "question ."), delegate.requests.map { it.single().toText() })
            assertEquals("question", input.single().toText())
            assertNull(status.value)
        }
    }

    @Test
    fun retriesUnfinishedCallWithoutLeakingArgumentsIntoNextAttempt() = runBlocking {
        val delegate = FakeProvider(finishReason = "STOP") { attempt ->
            val call = UIMessagePart.Tool(
                toolCallId = "same",
                toolName = "read",
                input = if (attempt == 1) "bad" else "{}",
                streamingInputChars = if (attempt == 1) 3 else null,
            )
            UIMessage.assistant("").copy(parts = listOf(call))
        }
        val wrapper = wrapWithEnhancements(delegate, conversationId, disabled.copy(enableAntiEmptyResponse = true))
        val input = listOf(UIMessage.user("question"))
        val chunks = wrapper.streamText(providerSetting, input, params).toList()
        assertEquals(2, delegate.requests.size)
        assertEquals(1, chunks.count { it is StreamChunk.Finish })
        assertEquals(1, chunks.count { it is StreamChunk.ResetAttempt })
        assertTrue(chunks.takeWhile { it !is StreamChunk.ResetAttempt }.any { it is StreamChunk.ToolCallDelta })
        val merged = chunks.fold(input, StreamChunkHandler()::handle)
        assertEquals(2, merged.size)
        assertEquals("{}", merged.last().getTools().single().input)
    }

    @Test
    fun forwardsOnlyTheLastAttemptWhenRetriesAreExhausted() = runBlocking {
        val delegate = FakeProvider {
            UIMessage.assistant("").copy(parts = listOf(UIMessagePart.Reasoning("thinking")))
        }
        val wrapper = wrapWithEnhancements(delegate, conversationId, disabled.copy(enableAntiEmptyResponse = true))
        val liveAttempts = mutableListOf<Int>()
        val finishAttempts = mutableListOf<Int>()
        wrapper.streamText(providerSetting, listOf(UIMessage.user("question")), params).collect { chunk ->
            when (chunk) {
                is StreamChunk.ReasoningDelta -> liveAttempts.add(delegate.requests.size)
                is StreamChunk.Finish -> finishAttempts.add(delegate.requests.size)
                else -> Unit
            }
        }
        assertEquals(listOf(3), liveAttempts)
        assertEquals(listOf(3), finishAttempts)
        assertEquals(3, delegate.requests.size)
    }

    private class FakeProvider(
        private val emitFailedAttemptUsage: Boolean = false,
        private val finishReason: String? = null,
        private val reply: (Int) -> UIMessage,
    ) : Provider<ProviderSetting.OpenAI> {
        val requests = mutableListOf<List<UIMessage>>()
        val requestParams = mutableListOf<TextGenerationParams>()

        override suspend fun listModels(providerSetting: ProviderSetting.OpenAI) = emptyList<Model>()

        override suspend fun generateText(
            providerSetting: ProviderSetting.OpenAI,
            messages: List<UIMessage>,
            params: TextGenerationParams,
        ): TextGenerationResult {
            requests.add(messages)
            requestParams.add(params)
            return TextGenerationResult("id", params.model.modelId, reply(requests.size), finishReason = finishReason)
        }

        override suspend fun streamText(
            providerSetting: ProviderSetting.OpenAI,
            messages: List<UIMessage>,
            params: TextGenerationParams,
        ) = flow {
            val result = generateText(providerSetting, messages, params)
            if (emitFailedAttemptUsage && requests.size < 3) {
                emit(StreamChunk.Usage(TokenUsage(promptTokens = 100)))
            }
            result.message.parts.forEach { part ->
                when (part) {
                    is UIMessagePart.Text -> if (part.text.isNotEmpty()) {
                        emit(StreamChunk.TextDelta("text", part.text.take(5)))
                        emit(StreamChunk.TextDelta("text", part.text.drop(5)))
                    }
                    is UIMessagePart.Reasoning -> emit(StreamChunk.ReasoningDelta("reasoning", part.reasoning))
                    is UIMessagePart.Tool -> {
                        emit(StreamChunk.ToolCallStart(part.toolCallId, part.toolName))
                        emit(StreamChunk.ToolCallDelta(part.toolCallId, inputDelta = part.input))
                        if (part.streamingInputChars == null) emit(StreamChunk.ToolCallEnd(part.toolCallId))
                    }
                    else -> Unit
                }
            }
            emit(StreamChunk.Finish(finishReason = finishReason))
        }
    }
}
