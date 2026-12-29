package me.rerere.rikkahub.data.ai

import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.tools.ChatToolFactory
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.parseSkillDir
import me.rerere.rikkahub.service.BackgroundShellManager
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.uuid.Uuid

class ChatRequestFactoryContextDispatchTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `createContext runs SkillManager listSkills off Dispatchers_Main`() = withTestEnv { env ->
        val turn = withContext(Dispatchers.Main) {
            assertTrue(Thread.currentThread().name.startsWith(MAIN_THREAD_NAME))
            env.requestFactory.createContext(env.settings, env.conversation)
        }

        assertTrue("Expected use_skill tool to be created", turn.tools.any { it.name == "use_skill" })
        assertTrue("Expected SkillManager to parse skills at least once", env.parseThreads.isNotEmpty())
        assertTrue(
            "Expected SkillManager.listSkills to run off Main thread, but observed: ${env.parseThreads}",
            env.parseThreads.none { it.startsWith(MAIN_THREAD_NAME) },
        )
    }

    @Test
    fun `createFallbackContext runs SkillManager listSkills off Dispatchers_Main`() = withTestEnv { env ->
        val turn = withContext(Dispatchers.Main) {
            assertTrue(Thread.currentThread().name.startsWith(MAIN_THREAD_NAME))
            env.requestFactory.createFallbackContext(env.settings, env.conversation, env.fallbackModel.id)
        }

        assertNotNull(turn)
        assertTrue("Expected use_skill tool to be created", turn!!.tools.any { it.name == "use_skill" })
        assertTrue("Expected SkillManager to parse skills at least once", env.parseThreads.isNotEmpty())
        assertTrue(
            "Expected SkillManager.listSkills to run off Main thread, but observed: ${env.parseThreads}",
            env.parseThreads.none { it.startsWith(MAIN_THREAD_NAME) },
        )
    }

    private data class TestEnv(
        val requestFactory: ChatRequestFactory,
        val settings: Settings,
        val conversation: Conversation,
        val fallbackModel: Model,
        val parseThreads: CopyOnWriteArrayList<String>,
    )

    private fun withTestEnv(block: suspend (TestEnv) -> Unit) = runBlocking {
        val mainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, MAIN_THREAD_NAME)
        }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)

        val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val filesDir = tempFolder.newFolder()
            val dataStore = PreferenceDataStoreFactory.create(scope = storeScope) {
                tempFolder.newFile("settings-${System.nanoTime()}.preferences_pb")
            }
            val settingsStore = SettingsStore(dataStore, storeScope)
            val mcpManager: McpManager = allocateStub()
            McpManager::class.java.getDeclaredField("settingsStore").apply {
                isAccessible = true
                set(mcpManager, settingsStore)
            }
            stopKoin()
            startKoin {
                modules(
                    module {
                        single { mcpManager }
                    }
                )
            }

            val parseThreads = CopyOnWriteArrayList<String>()
            val skillManager = SkillManager(
                filesDirProvider = { filesDir },
                settingsStore = settingsStore,
                extractBuiltinSkills = {},
                skillDirParser = { dir, builtin, source ->
                    parseThreads.add(Thread.currentThread().name)
                    parseSkillDir(dir, builtin, source)
                },
            )
            skillManager.getSkillsDir().resolve("demo-skill").apply {
                mkdirs()
                resolve("SKILL.md").writeText(
                    """
                        ---
                        name: demo-skill
                        description: Demo skill for IO dispatch test
                        ---
                        Demo body
                    """.trimIndent()
                )
            }

            val primaryModel = Model(
                id = Uuid.random(),
                modelId = "gpt-4o-mini",
                displayName = "Primary",
                type = ModelType.CHAT,
            )
            val fallbackModel = Model(
                id = Uuid.random(),
                modelId = "gpt-4o",
                displayName = "Fallback",
                type = ModelType.CHAT,
            )
            val provider = ProviderSetting.OpenAI(
                id = Uuid.random(),
                enabled = true,
                name = "Test OpenAI",
                apiKey = "test-key",
                baseUrl = "https://example.invalid/v1",
                models = listOf(primaryModel, fallbackModel),
            )
            val assistant = Assistant(
                id = Uuid.random(),
                name = "Test Assistant",
                chatModelId = primaryModel.id,
                enableMemory = false,
                enableWebSearch = false,
                enableRecentChatsReference = false,
                localTools = emptyList(),
                mcpServers = emptySet(),
                enabledSkills = setOf("demo-skill"),
                workspaceId = null,
                enabledExtensionIds = emptySet(),
            )
            val settings = Settings(
                providers = listOf(provider),
                assistants = listOf(assistant),
                chatModelId = primaryModel.id,
            )
            val conversation = Conversation(
                assistantId = assistant.id,
                messageNodes = emptyList(),
            )

            val contextStub: ContextWrapper = allocateStub()
            val toolFactory = ChatToolFactory(
                context = contextStub,
                memoryRepository = allocateStub(),
                conversationRepository = allocateStub(),
                localTools = allocateStub(),
                mcpManager = mcpManager,
                skillManager = skillManager,
                workspaceRepository = allocateStub(),
                backgroundShellManager = allocateStub(),
            )
            val requestFactory = ChatRequestFactory(
                context = contextStub,
                providerManager = allocateStub(),
                usageRecorder = allocateStub(),
                chatToolFactory = toolFactory,
                memoryRepository = allocateStub(),
                templateTransformer = allocateStub(),
                workspaceRepository = allocateStub(),
            )

            block(
                TestEnv(
                    requestFactory = requestFactory,
                    settings = settings,
                    conversation = conversation,
                    fallbackModel = fallbackModel,
                    parseThreads = parseThreads,
                )
            )
        } finally {
            stopKoin()
            storeScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
            mainDispatcher.close()
        }
    }

    private inline fun <reified T> allocateStub(): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(theUnsafe, T::class.java) as T
    }

    private companion object {
        const val MAIN_THREAD_NAME = "test-main-thread"
    }
}
