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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.tools.ChatToolFactory
import me.rerere.rikkahub.data.ai.tools.READ_DOCUMENT_TOOL
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.DocumentReader
import me.rerere.rikkahub.data.files.shortId
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.parseSkillDir
import me.rerere.rikkahub.service.BackgroundShellManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.File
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
            env.requestFactory.createContext(env.settings, env.conversation, env.conversation.currentMessages)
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
            env.requestFactory.createFallbackContext(
                env.settings,
                env.conversation,
                env.fallbackModel.id,
                env.conversation.currentMessages,
            )
        }

        assertNotNull(turn)
        assertTrue("Expected use_skill tool to be created", turn!!.tools.any { it.name == "use_skill" })
        assertTrue("Expected SkillManager to parse skills at least once", env.parseThreads.isNotEmpty())
        assertTrue(
            "Expected SkillManager.listSkills to run off Main thread, but observed: ${env.parseThreads}",
            env.parseThreads.none { it.startsWith(MAIN_THREAD_NAME) },
        )
    }

    @Test
    fun `primary and fallback page only the turn history without truncating long lines`() = withTestEnv { env ->
        val upload = env.filesDir.resolve("upload").apply { mkdirs() }
        fun attach(name: String, text: String): UIMessagePart.Document {
            val file = upload.resolve(name).apply { writeText(text) }
            return UIMessagePart.Document(file.toURI().toString(), name, "text/plain")
        }
        val text = "a".repeat(70_000) + "needle" + "z".repeat(30_000)
        val earlier = attach("earlier.txt", text)
        val later = attach("later.txt", "private".repeat(4_000))
        val history = listOf(UIMessage.user("").copy(parts = listOf(earlier)))
        val conversation = env.conversation.copy(
            messageNodes = (history + UIMessage.user("").copy(parts = listOf(later))).map { MessageNode.of(it) },
        )
        val primary = env.requestFactory.createContext(env.settings, conversation, history)
        val fallback = checkNotNull(
            env.requestFactory.createFallbackContext(env.settings, conversation, env.fallbackModel.id, history)
        )
        for (turn in listOf(primary, fallback)) {
            val tool = turn.tools.single { it.name == READ_DOCUMENT_TOOL }
            suspend fun call(document: UIMessagePart.Document, query: String = ""): String {
                val result = tool.execute(buildJsonObject {
                    put("file_id", document.shortId)
                    put("offset", 60_000)
                    put("query", query)
                })
                return (result.single() as UIMessagePart.Text).text
            }
            assertEquals(text.substring(60_000, 80_000), call(earlier).substringAfter("]\n"))
            assertTrue("offset 70000" in call(earlier, "needle"))
            val unknown = call(later)
            assertTrue("unknown file_id" in unknown)
            assertFalse(later.fileName in unknown)
        }
    }

    internal data class TestEnv(
        val filesDir: File,
        val requestFactory: ChatRequestFactory,
        val settings: Settings,
        val conversation: Conversation,
        val fallbackModel: Model,
        val parseThreads: CopyOnWriteArrayList<String>,
    )

    internal fun withTestEnv(
        context: ContextWrapper? = null,
        block: suspend (TestEnv) -> Unit,
    ) = runBlocking {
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
                abilities = listOf(ModelAbility.TOOL),
                type = ModelType.CHAT,
            )
            val fallbackModel = Model(
                id = Uuid.random(),
                modelId = "gpt-4o",
                displayName = "Fallback",
                abilities = listOf(ModelAbility.TOOL),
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

            val contextStub: ContextWrapper = context ?: allocateStub()
            val documentReader = DocumentReader(tempFolder.newFolder(), filesDir)
            val toolFactory = ChatToolFactory(
                context = contextStub,
                memoryRepository = allocateStub(),
                conversationRepository = allocateStub(),
                localTools = LocalTools(
                    contextStub, allocateStub(), allocateStub(), settingsStore, allocateStub(), allocateStub(),
                    skillManager, allocateStub(), lazy { error("Unexpected chat service access") }, allocateStub(),
                    automationStore = allocateStub(), automationScheduler = allocateStub(), devicePinStore = allocateStub(),
                ),
                mcpManager = mcpManager,
                skillManager = skillManager,
                workspaceRepository = allocateStub(),
                backgroundShellManager = allocateStub(),
                documentReader = documentReader,
            )
            val requestFactory = ChatRequestFactory(
                context = contextStub,
                providerManager = allocateStub(),
                usageRecorder = allocateStub(),
                chatToolFactory = toolFactory,
                memoryRepository = allocateStub(),
                templateTransformer = allocateStub(),
                workspaceRepository = allocateStub(),
                documentReader = documentReader,
            )

            block(
                TestEnv(
                    filesDir = filesDir,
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
