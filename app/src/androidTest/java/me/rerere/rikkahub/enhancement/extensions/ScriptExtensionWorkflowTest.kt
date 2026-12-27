package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentPolicyStore
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentTools
import me.rerere.rikkahub.enhancement.settingsagent.SettingsSnapshotStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class ScriptExtensionWorkflowTest {
    @Test fun atomicEditPreservesExecutableSkillPermissions() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val file = Files.createTempFile(app.cacheDir.toPath(), "skill-mode-", ".sh").toFile()
        try {
            file.writeText("old")
            assertTrue(file.setExecutable(true, true))
            val mode = android.system.Os.stat(file.path).st_mode and 0x1ff
            file.writeAtomically("new".encodeToByteArray(), preservePermissions = true)
            assertEquals("new", file.readText())
            assertEquals(mode, android.system.Os.stat(file.path).st_mode and 0x1ff)
        } finally {
            file.delete()
        }
    }

    @Test fun editThenReinstallSharedScriptAndZip() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "script-workflow-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir() = root
            override fun getFilesDir() = root.resolve("files").apply { mkdirs() }
        }
        fun repository(name: String) = ExtensionRepository(root.resolve(name), ExtensionStorage(root.resolve("$name-kv")))
        try {
            val repo = repository("original")
            val manifest = ExtensionManifest(
                id = "workflow-test", name = "Workflow",
                capabilities = setOf(ExtensionCapability.RENDER),
                permissions = ExtensionPermissions(kv = true),
            )
            repo.createExtension(manifest, "function renderMessage({text}) { return '[' + text + ']'; }")
            val settings = GlobalContext.get().get<SettingsStore>()
            val tools = SettingsAgentTools.createTools(
                settings, repo, SkillManager(context, settings), SettingsAgentPolicyStore(),
                SettingsSnapshotStore(root.resolve("snapshots")),
            ).associateBy { it.name }
            val result = tools.getValue("extension_get").call(buildJsonObject {
                put("id", manifest.id)
                put("query", "renderMessage")
            })
            val revision = result.getValue("revision").jsonPrimitive
            fun editRequest(vararg changes: Pair<String, String>) = buildJsonObject {
                put("id", manifest.id)
                put("revision", revision)
                putJsonArray("edits") {
                    for ((old, new) in changes) addJsonObject {
                        put("oldText", old)
                        put("newText", new)
                    }
                }
                put("capabilities", Json.encodeToJsonElement(manifest.capabilities))
                put("permissions", Json.encodeToJsonElement(manifest.permissions))
            }
            val edit = tools.getValue("extension_edit")
            val request = editRequest("'['" to "'【'", "']'" to "'】'")
            assertTrue(edit.needsApproval(request))
            val response = edit.call(request)
            assertFalse(response.toString(), "error" in response)
            assertEquals(manifest.name, response.getValue("name").jsonPrimitive.content)
            val edited = repo.listInstalled().single()
            assertEquals("function renderMessage({text}) { return '【' + text + '】'; }", edited.scriptSource)
            assertEquals(manifest, edited.manifest)

            // The target still matches, so only the stale revision should prevent this edit.
            val stale = edit.call(editRequest("+ text +" to "+ text.trim() +"))
            assertTrue(stale.toString(), "error" in stale)
            assertEquals(edited, repo.listInstalled().single())

            for (format in ExtensionExportFormat.entries) {
                val intent = shareExtensionIntent(context, edited, format)
                assertEquals(Intent.ACTION_SEND, intent.action)
                assertEquals(format.mimeType, intent.type)
                assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val uri = requireNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                assertEquals("content", uri.scheme)
                assertEquals("${app.packageName}.fileprovider", uri.authority)
                val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
                val restored = repository(format.name).importFromBytes(extensionExportFileName(edited, format), bytes)
                assertEquals(manifest, restored.manifest)
                assertEquals(edited.scriptSource, restored.scriptSource)
            }
            val replacement = "function renderMessage({text}) { return text.trim(); }"
            val replace = tools.getValue("extension_upsert")
            val fullRequest = buildJsonObject {
                put("id", manifest.id)
                put("manifest", Json.encodeToJsonElement(manifest))
                put("source", replacement)
            }
            assertTrue(replace.needsApproval(fullRequest))
            assertEquals(manifest.name, replace.call(fullRequest).getValue("name").jsonPrimitive.content)
            val reread = tools.getValue("extension_get").call(buildJsonObject { put("id", manifest.id) })
            assertEquals(replacement, reread.getValue("source").jsonObject.getValue("text").jsonPrimitive.content)
            assertEquals(manifest, repo.listInstalled().single().manifest)
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun Tool.call(input: JsonObject): JsonObject {
        val output = execute(input).single() as UIMessagePart.Text
        return Json.parseToJsonElement(output.text).jsonObject
    }
}
