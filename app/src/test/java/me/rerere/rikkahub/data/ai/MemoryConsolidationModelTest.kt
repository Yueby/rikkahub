package me.rerere.rikkahub.data.ai

import androidx.datastore.preferences.core.mutablePreferencesOf
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.putSettings
import me.rerere.rikkahub.data.datastore.toSettings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.uuid.Uuid

class MemoryConsolidationModelTest {
    private val chat = Model(abilities = listOf(ModelAbility.TOOL), tools = setOf(BuiltInTools.Search))
    private val assistantChat = Model(abilities = listOf(ModelAbility.TOOL))
    private val auto = Model(abilities = listOf(ModelAbility.TOOL))
    private val full = Model(abilities = listOf(ModelAbility.TOOL))
    private val fast = Model(abilities = listOf(ModelAbility.TOOL))
    private val noTools = Model()
    private val assistant = Assistant()
    private val conversationAssistant = Assistant(chatModelId = assistantChat.id, reasoningLevel = ReasoningLevel.HIGH)
    private val conversation = Conversation(
        assistantId = conversationAssistant.id,
        messageNodes = emptyList(),
        config = ConversationConfig(chatModelId = chat.id, reasoningLevel = ReasoningLevel.MEDIUM),
    )
    private val settings = Settings(
        providers = listOf(ProviderSetting.OpenAI(models = listOf(chat, assistantChat, auto, full, fast, noTools))),
        assistants = listOf(assistant, conversationAssistant),
        fastModelId = fast.id,
        fastModelReasoningLevel = ReasoningLevel.AUTO,
        memoryModelId = full.id,
        memoryModelReasoningLevel = ReasoningLevel.OFF,
        autoMemoryModelId = auto.id,
        autoMemoryModelReasoningLevel = ReasoningLevel.LOW,
    )

    @Test
    fun `follow chat uses the conversation model and reasoning with built in tools cleared`() {
        val followChat = settings.copy(autoMemoryFollowChatModel = true)

        assertEquals(
            chat.copy(tools = emptySet()) to ReasoningLevel.MEDIUM,
            followChat.consolidationModel(conversation, assistant, useRealtimeModel = true),
        )
        assertEquals(
            assistantChat to ReasoningLevel.HIGH,
            followChat.consolidationModel(conversation.copy(config = null), assistant, useRealtimeModel = true),
        )
    }

    @Test
    fun `dedicated real time model uses its own reasoning`() {
        assertEquals(
            auto to ReasoningLevel.LOW,
            settings.consolidationModel(conversation, assistant, useRealtimeModel = true)
        )
    }

    @Test
    fun `the manual model ignores both real time options`() {
        for (followChat in listOf(false, true)) {
            val configured = settings.copy(autoMemoryFollowChatModel = followChat)

            assertEquals(
                full to ReasoningLevel.OFF,
                configured.consolidationModel(conversation, assistant, useRealtimeModel = false),
            )
        }
    }

    @Test
    fun `missing or unsupported real time models use the full review model`() {
        for (id in listOf(null, Uuid.random(), noTools.id)) {
            val configured = settings.copy(autoMemoryModelId = id)

            assertEquals(
                full to ReasoningLevel.OFF,
                configured.consolidationModel(conversation, assistant, useRealtimeModel = true),
            )
        }
        val followUnsupportedChat = settings.copy(autoMemoryFollowChatModel = true)
        val unsupportedChat = conversation.copy(config = ConversationConfig(chatModelId = noTools.id))

        assertEquals(
            full to ReasoningLevel.OFF,
            followUnsupportedChat.consolidationModel(unsupportedChat, assistant, useRealtimeModel = true),
        )
    }

    @Test
    fun `both review types fall back to fast then chat when memory models are unavailable`() {
        val useFast = settings.copy(autoMemoryModelId = null, memoryModelId = noTools.id)
        val useChat = useFast.copy(fastModelId = noTools.id)

        for (useRealtimeModel in listOf(false, true)) {
            assertEquals(
                fast to ReasoningLevel.AUTO,
                useFast.consolidationModel(conversation, assistant, useRealtimeModel)
            )
            assertEquals(
                chat.copy(tools = emptySet()) to ReasoningLevel.AUTO,
                useChat.consolidationModel(conversation, assistant, useRealtimeModel),
            )
        }
    }

    @Test
    fun `real time preferences default safely and persist independently of full review preferences`() {
        val preferences = mutablePreferencesOf()
        val defaults = preferences.toSettings()
        assertEquals(ReasoningLevel.AUTO, defaults.memoryModelReasoningLevel)
        assertFalse(defaults.autoMemoryFollowChatModel)
        assertNull(defaults.autoMemoryModelId)
        assertEquals(ReasoningLevel.LOW, defaults.autoMemoryModelReasoningLevel)

        val configured = defaults.copy(
            memoryModelId = full.id,
            memoryModelReasoningLevel = ReasoningLevel.OFF,
            autoMemoryFollowChatModel = true,
            autoMemoryModelId = auto.id,
            autoMemoryModelReasoningLevel = ReasoningLevel.HIGH,
        )
        preferences.putSettings(configured, persisted = defaults)
        val restored = preferences.toSettings()
        assertEquals(configured, restored)

        val cleared = restored.copy(autoMemoryModelId = null)
        preferences.putSettings(cleared, persisted = restored)
        assertEquals(cleared, preferences.toSettings())
    }

    @Test
    fun `follow chat mode groups conversations by resolved model so different providers stay isolated`() {
        val localConv = Conversation(
            assistantId = conversationAssistant.id,
            messageNodes = emptyList(),
            config = ConversationConfig(chatModelId = assistantChat.id, reasoningLevel = ReasoningLevel.LOW),
        )
        val cloudConv = Conversation(
            assistantId = conversationAssistant.id,
            messageNodes = emptyList(),
            config = ConversationConfig(chatModelId = chat.id, reasoningLevel = ReasoningLevel.MEDIUM),
        )
        val followChat = settings.copy(autoMemoryFollowChatModel = true)
        val groups = groupByConsolidationTarget(
            items = listOf(cloudConv, localConv),
            conversationOf = { it },
            settings = followChat,
            assistantById = mapOf(conversationAssistant.id to conversationAssistant),
            fallbackAssistant = assistant,
        )

        assertEquals(2, groups.size)
        assertEquals(chat.copy(tools = emptySet()) to ReasoningLevel.MEDIUM, groups[0].first)
        assertEquals(listOf(cloudConv), groups[0].second)
        assertEquals(assistantChat to ReasoningLevel.LOW, groups[1].first)
        assertEquals(listOf(localConv), groups[1].second)
    }
}
