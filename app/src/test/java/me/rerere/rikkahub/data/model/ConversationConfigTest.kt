package me.rerere.rikkahub.data.model

import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationConfigTest {
    private val modelA = Model(modelId = "model-a", displayName = "Model A", tools = setOf(BuiltInTools.Search))
    private val modelB = Model(modelId = "model-b", displayName = "Model B")
    private val mcpServer = Uuid.random()
    private val workspace = Uuid.random()
    private val injection = Uuid.random()
    private val lorebook = Uuid.random()

    private val assistant = Assistant(
        chatModelId = modelA.id,
        reasoningLevel = ReasoningLevel.HIGH,
        enableWebSearch = true,
        mcpServers = setOf(mcpServer),
        workspaceId = workspace,
        enabledSkills = setOf("skill"),
        modeInjectionIds = setOf(injection),
        lorebookIds = setOf(lorebook),
    )

    private fun settings(assistant: Assistant = this.assistant) = Settings(
        assistantId = assistant.id,
        assistants = listOf(assistant),
        chatModelId = modelB.id,
        providers = listOf(ProviderSetting.OpenAI(models = listOf(modelA, modelB))),
        mcpServers = listOf(McpServerConfig.StreamableHTTPServer(id = mcpServer)),
        modeInjections = listOf(PromptInjection.ModeInjection(id = injection)),
        lorebooks = listOf(Lorebook(id = lorebook)),
    )

    private fun conversation(assistant: Assistant = this.assistant) = Conversation(
        assistantId = assistant.id,
        messageNodes = emptyList(),
    )

    @Test
    fun `unstarted conversation follows the assistant`() {
        val conversation = conversation()

        assertSame(assistant, settings().getAssistantOf(conversation))
        assertEquals(modelA, settings().getChatModelOf(conversation))
    }

    @Test
    fun `binding snapshots the assistant configuration`() {
        val bound = conversation().bindConfig(settings())

        assertEquals(
            ConversationConfig(
                chatModelId = modelA.id,
                reasoningLevel = ReasoningLevel.HIGH,
                enableWebSearch = true,
                builtInSearch = true,
                mcpServers = setOf(mcpServer),
                workspaceId = workspace,
                enabledSkills = setOf("skill"),
                enabledExtensionIds = emptySet(),
            ),
            bound.config,
        )
        assertEquals(setOf(injection), bound.modeInjectionIds)
        assertEquals(setOf(lorebook), bound.lorebookIds)
        assertSame(bound, bound.bindConfig(settings(assistant.copy(reasoningLevel = ReasoningLevel.OFF))))
    }

    @Test
    fun `automation binds model and reasoning without changing the assistant or sibling chats`() {
        val settings = settings()
        val sibling = conversation().bindConfig(settings)
        val updated = conversation().withAutomationOverrides(settings, modelB.id, ReasoningLevel.LOW)

        assertEquals(
            sibling.config?.copy(chatModelId = modelB.id, builtInSearch = false, reasoningLevel = ReasoningLevel.LOW),
            updated.config,
        )
        assertEquals(modelB, settings.getChatModelOf(updated))
        assertEquals(ReasoningLevel.LOW, settings.getAssistantOf(updated).reasoningLevel)
        assertSame(assistant, settings.getStoredAssistantOf(updated))
        assertEquals(assistant, settings.getAssistantOf(sibling))
        assertEquals(modelA, settings.getChatModelOf(sibling))
    }

    @Test
    fun `automation model override preserves conversation choices and follows model search`() {
        val settings = settings()
        val config = ConversationConfig(
            chatModelId = modelB.id,
            reasoningLevel = ReasoningLevel.OFF,
            enabledSkills = setOf("custom"),
            extraWorkspaceIds = setOf(Uuid.random()),
        )
        val updated = conversation().copy(config = config).withAutomationOverrides(settings, modelA.id, null)

        assertEquals(
            config.copy(chatModelId = modelA.id, builtInSearch = true, reasoningLevel = assistant.reasoningLevel),
            updated.config
        )
    }

    @Test
    fun `clearing automation overrides follows current assistant while preserving other conversation choices`() {
        val previous = conversation().withAutomationOverrides(settings(), modelB.id, ReasoningLevel.LOW)
        val config = previous.config!!.copy(
            enableWebSearch = false,
            mcpServers = setOf(Uuid.random()),
            workspaceId = Uuid.random(),
            extraWorkspaceIds = setOf(Uuid.random()),
            enabledSkills = setOf("custom"),
            enabledExtensionIds = setOf("extension"),
        )
        val reused = previous.copy(config = config)
        val current = settings(assistant.copy(reasoningLevel = ReasoningLevel.MEDIUM))
        val assistantModel = config.copy(chatModelId = modelA.id, builtInSearch = true)
        assertEquals(assistantModel, reused.withAutomationOverrides(current, null, ReasoningLevel.LOW).config)
        assertEquals(
            config.copy(reasoningLevel = ReasoningLevel.MEDIUM),
            reused.withAutomationOverrides(current, modelB.id, null).config,
        )
        assertEquals(
            assistantModel.copy(reasoningLevel = ReasoningLevel.MEDIUM),
            reused.withAutomationOverrides(current, null, null).config,
        )
    }

    @Test
    fun `disabled assistant and override models fall back to enabled global model`() {
        val previous = conversation().bindConfig(settings())
        val current = settings().copy(
            providers = listOf(
                ProviderSetting.OpenAI(enabled = false, models = listOf(modelA)),
                ProviderSetting.OpenAI(models = listOf(modelB)),
            )
        )
        assertEquals(
            previous.config?.copy(chatModelId = modelB.id, builtInSearch = false),
            previous.withAutomationOverrides(current, modelA.id, null).config,
        )
    }

    @Test
    fun `automation ignores missing disabled and non-chat models independently of reasoning`() {
        val imageModel = modelB.copy(id = Uuid.random(), type = ModelType.IMAGE)
        val settings = settings().copy(
            providers = listOf(
                ProviderSetting.OpenAI(models = listOf(modelA, imageModel)),
                ProviderSetting.OpenAI(enabled = false, models = listOf(modelB)),
            )
        )
        val bound = conversation().bindConfig(settings)
        for (id in listOf(null, Uuid.random(), modelB.id, imageModel.id)) {
            assertSame(bound, bound.withAutomationOverrides(settings, id, null))
            val updated = bound.withAutomationOverrides(settings, id, ReasoningLevel.OFF)
            assertEquals(bound.config?.copy(reasoningLevel = ReasoningLevel.OFF), updated.config)
        }
    }

    @Test
    fun `extension changes do not leak between persisted conversations`() {
        fun persist(conversation: Conversation): Conversation =
            JsonInstant.decodeFromString(JsonInstant.encodeToString(conversation))

        val first = persist(conversation().bindConfig(settings()))
        val second = persist(conversation().bindConfig(settings()))
        val enabled = setOf("test-extension")
        val updated = settings().getAssistantOf(first).copy(enabledExtensionIds = enabled)
        val stored = updated.withoutConversationFields(first, assistant)
        val changed = persist(first.withAssistantUpdate(updated, settings()))

        assertEquals(emptySet<String>(), stored.enabledExtensionIds)
        assertEquals(enabled, settings(stored).getAssistantOf(changed).enabledExtensionIds)
        assertEquals(emptySet<String>(), second.config?.enabledExtensionIds)
        assertEquals(emptySet<String>(), settings(stored).getAssistantOf(second).enabledExtensionIds)
        assertEquals(emptySet<String>(), settings(updated).getAssistantOf(second).enabledExtensionIds)

        val legacy = persist(second.copy(config = second.config?.copy(enabledExtensionIds = null)))
        assertNull(legacy.config?.enabledExtensionIds)
        assertEquals(enabled, settings(updated).getAssistantOf(legacy).enabledExtensionIds)
    }

    @Test
    fun `binding resolves the global default model`() {
        val assistant = assistant.copy(chatModelId = null)

        val bound = conversation(assistant).bindConfig(settings(assistant))

        assertEquals(modelB.id, bound.config?.chatModelId)
        assertEquals(false, bound.config?.builtInSearch)
    }

    @Test
    fun `bound conversation ignores later assistant changes`() {
        val bound = conversation().bindConfig(settings())
        val changed = assistant.copy(
            chatModelId = modelB.id,
            reasoningLevel = ReasoningLevel.OFF,
            enableWebSearch = false,
            mcpServers = emptySet(),
            workspaceId = null,
            enabledSkills = emptySet(),
            modeInjectionIds = emptySet(),
            lorebookIds = emptySet(),
            systemPrompt = "changed",
        )

        val resolved = settings(changed).getAssistantOf(bound)

        assertEquals(assistant.copy(systemPrompt = "changed"), resolved)
        assertEquals(modelA, settings(changed).getChatModelOf(bound))
    }

    @Test
    fun `bound built-in search overrides the model switch`() {
        val bound = conversation().bindConfig(settings())
        val disabled = bound.copy(config = bound.config?.copy(builtInSearch = false))
        val withoutModelSearch = settings().copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelA.copy(tools = emptySet()), modelB))),
        )

        assertFalse(BuiltInTools.Search in settings().getChatModelOf(disabled)!!.tools)
        assertTrue(BuiltInTools.Search in withoutModelSearch.getChatModelOf(bound)!!.tools)
    }

    @Test
    fun `bound conversation falls back to the assistant model when its model is removed`() {
        val bound = conversation().bindConfig(settings())
        val withoutModelA = settings(assistant.copy(chatModelId = null)).copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelB))),
        )

        assertEquals(modelB.id, withoutModelA.getChatModelOf(bound)?.id)
        // 会话上固定的内置搜索开关属于被删掉的模型，不能套到退回的模型上
        assertEquals(modelB, withoutModelA.getChatModelOf(bound))
    }

    @Test
    fun `binding again pins the assistant model once the pinned model is removed`() {
        val bound = conversation().bindConfig(settings())
        val withoutModelA = settings(assistant.copy(chatModelId = null)).copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelB))),
        )

        val rebound = bound.bindConfig(withoutModelA)

        assertEquals(bound.config?.copy(chatModelId = modelB.id, builtInSearch = false), rebound.config)
        assertEquals(bound.modeInjectionIds, rebound.modeInjectionIds)
        assertSame(rebound, rebound.bindConfig(withoutModelA))
    }

    @Test
    fun `bound conversation drops references to removed items`() {
        val bound = conversation().bindConfig(settings())
        val emptied = settings().copy(mcpServers = emptyList(), modeInjections = emptyList(), lorebooks = emptyList())

        val resolved = emptied.getAssistantOf(bound)

        assertEquals(emptySet<Uuid>(), resolved.mcpServers)
        assertEquals(emptySet<Uuid>(), resolved.modeInjectionIds)
        assertEquals(emptySet<Uuid>(), resolved.lorebookIds)
    }

    @Test
    fun `chat page update goes to the assistant before the conversation starts`() {
        val conversation = conversation()
        val updated = assistant.copy(reasoningLevel = ReasoningLevel.LOW)

        assertSame(conversation, conversation.withAssistantUpdate(updated, settings()))
        assertSame(updated, updated.withoutConversationFields(conversation, assistant))
    }

    @Test
    fun `chat page update stays on the started conversation`() {
        val bound = conversation().bindConfig(settings())
        val newInjection = Uuid.random()
        val updated = settings().getAssistantOf(bound).copy(
            reasoningLevel = ReasoningLevel.LOW,
            modeInjectionIds = setOf(newInjection),
            quickMessageIds = setOf(Uuid.random()),
        )

        val conversation = bound.withAssistantUpdate(updated, settings())
        val stored = updated.withoutConversationFields(bound, assistant)

        assertEquals(ReasoningLevel.LOW, conversation.config?.reasoningLevel)
        assertEquals(setOf(newInjection), conversation.modeInjectionIds)
        // 不随会话固定的字段仍然写回助手
        assertEquals(assistant.copy(quickMessageIds = updated.quickMessageIds), stored)
    }

    @Test
    fun `switching model follows the new model's built-in search`() {
        val bound = conversation().bindConfig(settings())
        val updated = settings().getAssistantOf(bound).copy(chatModelId = modelB.id)

        val conversation = bound.withAssistantUpdate(updated, settings())

        assertEquals(modelB.id, conversation.config?.chatModelId)
        assertEquals(false, conversation.config?.builtInSearch)
    }

    @Test
    fun `switching workspace resets the working directory`() {
        val bound = conversation().bindConfig(settings()).copy(workspaceCwd = "/workspace/project")
        val assistantView = settings().getAssistantOf(bound)

        val sameWorkspace = bound.withAssistantUpdate(
            assistantView.copy(reasoningLevel = ReasoningLevel.LOW),
            settings()
        )
        val otherWorkspace = bound.withAssistantUpdate(assistantView.copy(workspaceId = Uuid.random()), settings())

        assertEquals("/workspace/project", sameWorkspace.workspaceCwd)
        assertNull(otherWorkspace.workspaceCwd)
    }

    @Test
    fun `extra workspaces stay on the conversation and keep the working directory`() {
        val bound = conversation().bindConfig(settings()).copy(workspaceCwd = "/workspace/project")
        val extra = Uuid.random()
        val updated = settings().getAssistantOf(bound).copy(extraWorkspaceIds = setOf(extra))

        val conversation = bound.withAssistantUpdate(updated, settings())

        assertEquals(setOf(extra), settings().getAssistantOf(conversation).extraWorkspaceIds)
        assertEquals("/workspace/project", conversation.workspaceCwd)
        assertEquals(assistant, updated.withoutConversationFields(bound, assistant))
    }

    @Test
    fun `conversation bound before per-conversation config keeps its own injections`() {
        val conversationInjection = Uuid.random()
        val conversation = conversation().copy(modeInjectionIds = setOf(conversationInjection))

        val bound = conversation.bindConfig(settings())

        // 会话自己绑定过的保留，没绑定过的继承助手
        assertEquals(setOf(conversationInjection), bound.modeInjectionIds)
        assertEquals(setOf(lorebook), bound.lorebookIds)
    }
}
