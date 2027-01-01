package me.rerere.rikkahub.enhancement.automation

import me.rerere.ai.core.ReasoningLevel
import me.rerere.rikkahub.data.ai.ChatRequestFactoryContextDispatchTest
import me.rerere.rikkahub.data.model.bindConfig
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import kotlin.uuid.Uuid

class AutomationTurnOverrideTest {
    private val fixture = ChatRequestFactoryContextDispatchTest()

    @get:Rule
    val directory = fixture.tempFolder

    @Test
    fun overridesAreLimitedToOneTurnAndReasoningSurvivesFallback() = fixture.withTestEnv { env ->
        val settings = env.settings
        val conversation = env.conversation.bindConfig(settings)
        val factory = env.requestFactory
        val turn = factory.createContext(
            settings,
            conversation,
            emptyList(),
            modelIdOverride = env.fallbackModel.id,
            reasoningLevelOverride = ReasoningLevel.HIGH,
        )
        assertEquals(env.fallbackModel.id, turn.model.id)
        assertEquals(ReasoningLevel.HIGH, turn.assistant.reasoningLevel)
        val fallback = factory.createFallbackContext(
            settings,
            conversation,
            env.fallbackModel.id,
            emptyList(),
            reasoningLevelOverride = ReasoningLevel.LOW,
        )
        assertEquals(ReasoningLevel.LOW, fallback?.assistant?.reasoningLevel)
        val next = factory.createContext(settings, conversation, emptyList())
        assertEquals(settings.chatModelId, next.model.id)
        assertEquals(ReasoningLevel.AUTO, next.assistant.reasoningLevel)
        assertEquals(ReasoningLevel.AUTO, settings.assistants.single().reasoningLevel)
        assertEquals(ReasoningLevel.AUTO, conversation.config?.reasoningLevel)
    }

    @Test
    fun missingOrDisabledModelUsesConversationModelAndKeepsReasoningOverride() = fixture.withTestEnv { env ->
        val provider = env.settings.providers.single()
        val disabled = provider.copyProvider(id = Uuid.random(), enabled = false, models = listOf(env.fallbackModel))
        val enabled = provider.copyProvider(models = provider.models - env.fallbackModel)
        val settings = env.settings.copy(providers = listOf(enabled, disabled))
        val conversation = env.conversation.bindConfig(settings)
        for (id in listOf(Uuid.random(), env.fallbackModel.id)) {
            val turn = env.requestFactory.createContext(
                settings,
                conversation,
                emptyList(),
                modelIdOverride = id,
                reasoningLevelOverride = ReasoningLevel.OFF,
            )
            assertEquals(settings.chatModelId, turn.model.id)
            assertEquals(ReasoningLevel.OFF, turn.assistant.reasoningLevel)
        }
    }
}
