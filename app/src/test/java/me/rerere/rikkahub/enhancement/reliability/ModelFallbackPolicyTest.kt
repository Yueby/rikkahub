package me.rerere.rikkahub.enhancement.reliability

import kotlinx.coroutines.CancellationException
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.limitContext
import me.rerere.ai.util.HttpException
import me.rerere.rikkahub.data.ai.applyFallbackSearchMode
import me.rerere.rikkahub.data.ai.isFallbackEligible
import me.rerere.rikkahub.data.ai.withoutFallbackPlaceholder
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.service.withoutFailedFallbackReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.uuid.Uuid

class ModelFallbackPolicyTest {
    @Test
    fun acceptsTransientHttpAndIoFailures() {
        for (status in listOf(429, 500, 502, 503, 504, 529)) {
            assertTrue(HttpException("failure", statusCode = status).isFallbackEligible())
        }
        assertTrue(IOException("connection reset").isFallbackEligible())
    }

    @Test
    fun rejectsCancellationAndOtherErrors() {
        for (status in listOf(null, 400, 401, 402, 403, 404, 501)) {
            assertFalse(HttpException("failure", statusCode = status).isFallbackEligible())
        }
        assertFalse(CancellationException().isFallbackEligible(admissionRetriesExhausted = true))
        assertFalse(IllegalStateException().isFallbackEligible())
    }

    @Test
    fun waitsForAdmissionRetriesToBeExhausted() {
        val timeout = HttpException(
            "admission timeout",
            statusCode = 429,
            limitSource = "openrouter_admission_control",
        )
        assertFalse(timeout.isFallbackEligible())
        assertTrue(timeout.isFallbackEligible(admissionRetriesExhausted = true))
    }

    @Test
    fun fallbackHonorsConversationSearchMode() {
        val primary = Model(modelId = "primary", tools = setOf(BuiltInTools.Search))
        val fallback = Model(modelId = "fallback", tools = setOf(BuiltInTools.Search, BuiltInTools.UrlContext))
        val assistant = Assistant(chatModelId = primary.id)
        val settings = Settings(
            assistants = listOf(assistant),
            providers = listOf(ProviderSetting.Google(models = listOf(primary, fallback))),
        )
        val config = ConversationConfig(chatModelId = primary.id)
        val conversation = Conversation(assistantId = assistant.id, messageNodes = emptyList(), config = config)

        assertEquals(setOf(BuiltInTools.UrlContext), settings.applyFallbackSearchMode(conversation, fallback).tools)
        val missingPrimary = conversation.copy(config = config.copy(chatModelId = Uuid.random()))
        assertEquals(setOf(BuiltInTools.UrlContext), settings.applyFallbackSearchMode(missingPrimary, fallback).tools)
        val external = conversation.copy(config = config.copy(builtInSearch = true, enableWebSearch = true))
        assertEquals(setOf(BuiltInTools.UrlContext), settings.applyFallbackSearchMode(external, fallback).tools)
        val builtIn = conversation.copy(config = config.copy(builtInSearch = true))
        assertEquals(fallback.tools, settings.applyFallbackSearchMode(builtIn, fallback).tools)

        // Reverse case: pinned model had builtInSearch=true, then was deleted, while assistant's active model has no Search.
        val noSearchModel = Model(modelId = "no-search", tools = emptySet())
        val assistantWithoutSearch = Assistant(chatModelId = noSearchModel.id)
        val updatedSettings = Settings(
            assistants = listOf(assistantWithoutSearch),
            providers = listOf(ProviderSetting.Google(models = listOf(noSearchModel, fallback))),
        )
        val deletedSearchModelConv = Conversation(
            assistantId = assistantWithoutSearch.id,
            messageNodes = emptyList(),
            config = ConversationConfig(chatModelId = Uuid.random(), builtInSearch = true),
        )
        assertEquals(
            setOf(BuiltInTools.UrlContext),
            updatedSettings.applyFallbackSearchMode(deletedSearchModelConv, fallback).tools,
        )
    }

    @Test
    fun fallbackPlaceholderDoesNotConsumeTheOnlyContextMessage() {
        val user = UIMessage.user("Keep this request")
        val placeholder = UIMessage.assistant("").copy(parts = emptyList())
        val notice = UIMessagePart.Notice(title = "Notice", text = "Keep this notice")
        for (reply in listOf(placeholder, placeholder.copy(parts = listOf(notice)))) {
            val messages = listOf(user, reply)
            assertEquals(listOf(user), messages.withoutFallbackPlaceholder(reply.id).limitContext(1))
        }
        val answer = placeholder.copy(parts = listOf(UIMessagePart.Text("Fallback answer")))
        assertEquals(listOf(user, answer), listOf(user, answer).withoutFallbackPlaceholder(answer.id))
    }

    @Test
    fun failedFallbackRemovesOnlyItsReplyWithoutVisibleContent() {
        val user = UIMessage.user("Keep this request")
        val previousReply = UIMessage.assistant("Keep this branch")
        val failedReply = UIMessage.assistant("").copy(parts = listOf(UIMessagePart.Reasoning("Partial analysis")))
        val conversation = Conversation(
            assistantId = Assistant().id,
            messageNodes = listOf(
                MessageNode(messages = listOf(user)),
                MessageNode(messages = listOf(previousReply, failedReply), selectIndex = 1),
            ),
        )
        assertEquals(
            listOf(user, previousReply),
            conversation.withoutFailedFallbackReply(failedReply.id).currentMessages,
        )
        assertEquals(conversation, conversation.withoutFailedFallbackReply(previousReply.id))
    }
}
