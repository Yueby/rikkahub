package me.rerere.rikkahub.enhancement.extensions

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.OutputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.TransformerContext
import me.rerere.rikkahub.data.ai.transformers.onGenerationFinish
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentPolicyStore
import me.rerere.rikkahub.enhancement.settingsagent.createExtensionUpsertTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ExtensionProjectRuntimeTest {
    @Test fun completedReplyStoresAvatarsForTheSameConversationOnly() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "avatar-session-").toFile()
        try {
            val repo = ExtensionRepository(root.resolve("extensions"), ExtensionStorage(root.resolve("kv")))
            val project = repo.createExtension(
                ExtensionManifest(
                    "avatar-test",
                    "Avatar test",
                    capabilities = setOf(ExtensionCapability.AFTER_RESPONSE, ExtensionCapability.RENDER),
                    permissions = ExtensionPermissions(kv = true),
                ),
                """
                    function onAfterResponse({text}) { RikkaExt.sessionKv.set("avatar", text); }
                    function renderMessage() { return RikkaExt.sessionKv.get("avatar") || "none"; }
                """.trimIndent(),
            )
            val hook = object : OutputMessageTransformer {
                override suspend fun onGenerationFinish(ctx: TransformerContext, messages: List<UIMessage>) =
                    ExtensionResponseTransformer.finish(
                        setOf(project.manifest.id),
                        ctx.assistant.name,
                        messages,
                        conversationId = ctx.conversationId?.toString(),
                    ) { repo }
            }
            val chat = Uuid.random()
            val url = "https://images.example.org/cat.jpg"
            listOf(UIMessage.assistant(url)).onGenerationFinish(
                listOf(hook),
                context,
                Model(),
                Assistant(),
                Settings(),
                conversationId = chat,
            )
            assertEquals(url, repo.runtime.runRender(project, "next", 0, "assistant", chat.toString()))
            assertEquals("none", repo.runtime.runRender(project, "next", 0, "assistant", Uuid.random().toString()))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun approvedConfigEnablesRealQuickJsStorageWithoutReplacingCode() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val root = Files.createTempDirectory(cache.toPath(), "agent-grants-").toFile()
        try {
            val repo = ExtensionRepository(root.resolve("extensions"), ExtensionStorage(root.resolve("kv")))
            val original = repo.createExtension(
                ExtensionManifest("local-test", "Local test"),
                """
                    function runTool() {
                        RikkaExt.kv.set("saved", 42);
                        RikkaExt.sessionKv.set("note", "ok");
                        return "done";
                    }
                """.trimIndent(),
            )
            val tool = createExtensionUpsertTool(repo, SettingsAgentPolicyStore())
            val input = buildJsonObject {
                put("id", original.manifest.id)
                put("revision", original.revision)
                putJsonArray("capabilities") { add(JsonPrimitive("tools")) }
                putJsonObject("permissions") { put("kv", true) }
                putJsonArray("tools") {
                    add(buildJsonObject {
                        put("name", "save")
                        put("description", "Save test data")
                    })
                }
            }
            assertTrue(tool.needsApproval(input))
            val result = (tool.execute(input).single() as UIMessagePart.Text).text
            assertTrue(result, "revision" in Json.parseToJsonElement(result).jsonObject)
            val reloaded = ExtensionRepository(root.resolve("extensions"), repo.storage)
            val project = reloaded.project(original.manifest.id)
            assertEquals(original.scriptSource, project.scriptSource)
            reloaded.runtime.runTool(project, "save", buildJsonObject {}, conversationId = "test-chat")
            assertEquals(JsonPrimitive(42), repo.storage.listEntries(original.manifest.id)["saved"])
            assertEquals(
                JsonPrimitive("ok"),
                repo.storage.readSessionSnapshot(original.manifest.id, "test-chat")["note"]
            )
            assertTrue(repo.storage.readSessionSnapshot(original.manifest.id, "other-chat").isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun nativeModulesLoadLockedLibrariesAndResourcesWithHostBindingsHidden() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val root = Files.createTempDirectory(cache.toPath(), "extension-modules-").toFile()
        try {
            val repo = ExtensionRepository(root.resolve("extensions"), ExtensionStorage(root.resolve("kv")))
            val manifest = ExtensionManifest("android-kit", "Host", moduleMode = ExtensionModuleMode.ESM)
            val library = repo.createProject(
                manifest.copy(id = "android-lib", kind = ExtensionKind.LIBRARY),
                "export {format} from './src/format.js'",
            ) {
                createFile("src/format.js", """
                    import data from '../info.json' with {type:'json'}
                    import css from './main.css' with {type:'text'}
                    const hidden = typeof __extLog
                    export const format = () => [RikkaExt.extension.id, hidden, data.x, css].join('|')
                """.trimIndent())
                createFile("info.json", """{"x":"你好"}""")
                createFile("src/main.css", "p{}")
            }
            val host = repo.createProject(
                manifest.copy(entry = "目录/入口.js", capabilities = setOf(ExtensionCapability.RENDER)),
                "import {format} from '@lib/android-lib'; export const renderMessage = () => format()",
            ) { lockLibrary(library.manifest.id, library.contentDigest) }
            repo.delete(library.manifest.id)
            assertTrue(runCatching { repo.updateSource(manifest.id, "import '../missing.js'") }.isFailure)
            assertEquals("android-kit|undefined|你好|p{}", repo.runtime.runRender(host, "", 0, "assistant"))
        } finally {
            root.deleteRecursively()
        }
    }
}
