package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.*
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.asr.ASRProviderSetting
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpOAuthState
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.McpTool
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantRegex
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection.ModeInjection
import me.rerere.rikkahub.data.model.PromptInjection.RegexInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.ui.theme.CustomTheme
import me.rerere.tts.provider.TTSProviderSetting
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class SettingsCoverageTest {
    private val secret = "coverage-private-marker"
    private val prompt = "保留开头\n旧词\n保留结尾"
    private val model = Model(modelId = "coverage", displayName = "测试模型")
    private val mode = ModeInjection(name = "模式", content = prompt)
    private val quick = QuickMessage(title = "短语", content = prompt)
    private val entry = RegexInjection(name = "条目", keywords = listOf("触发词"), content = prompt)
    private val book = Lorebook(name = "世界书", entries = listOf(entry))
    private val tag = Tag(Uuid.random(), "分组")
    private val server = McpServerConfig.StreamableHTTPServer(
        url = "https://example.invalid/mcp?token=$secret",
        commonOptions = McpCommonOptions(
            headers = listOf("Authorization" to "Bearer $secret"),
            oauth = McpOAuthState(accessToken = secret),
            tools = listOf(McpTool(name = "lookup")),
        ),
    )
    private val assistant = Assistant(
        name = "助手",
        tags = listOf(tag.id),
        systemPrompt = prompt,
        messageTemplate = "旧词 {{ message }}",
        compressPrompt = prompt,
        presetMessages = listOf(UIMessage.user("示例")),
        alternateGreetings = listOf("你好"),
        regexes = listOf(AssistantRegex(Uuid.random(), findRegex = "(旧词)", replaceString = "旧词-$1")),
        customHeaders = listOf(CustomHeader("Accept", "application/json")),
        customBodies = listOf(CustomBody("options", buildJsonObject { put("a/b~c", true) })),
        quickMessageIds = setOf(quick.id),
        modeInjectionIds = setOf(mode.id),
        lorebookIds = setOf(book.id),
        mcpServers = setOf(server.id),
        enabledSkills = setOf("demo"),
        enabledExtensionIds = setOf("demo-extension"),
    )
    private val settings = Settings(
        titlePrompt = prompt,
        translatePrompt = prompt,
        ocrPrompt = prompt,
        suggestionPrompt = prompt,
        providers = listOf(ProviderSetting.OpenAI(apiKey = secret, models = listOf(model))),
        chatModelId = model.id,
        favoriteModels = listOf(model.id),
        assistants = listOf(assistant),
        assistantTags = listOf(tag),
        modeInjections = listOf(mode),
        quickMessages = listOf(quick),
        lorebooks = listOf(book),
        customThemes = listOf(CustomTheme(name = "主题")),
        mcpServers = listOf(server),
        asrProviders = listOf(ASRProviderSetting.OpenAIRealtime(apiKey = secret)),
        ttsProviders = listOf(TTSProviderSetting.OpenAI(apiKey = secret)),
        mediaGenerationProviders = listOf(MediaGenerationProviderSetting.OpenAI(apiKey = secret)),
        webServerAccessPassword = secret,
    ).normalized()

    private fun paths(root: JsonObject): Map<String, JsonElement> = buildMap {
        fun visit(path: String, value: JsonElement) {
            if (path.isNotEmpty()) put(path, value)
            when (value) {
                is JsonObject -> value.forEach { (key, child) ->
                    visit("$path/${key.replace("~", "~0").replace("/", "~1")}", child)
                }
                is JsonArray -> value.forEachIndexed { index, child -> visit("$path/$index", child) }
                is JsonPrimitive -> Unit
            }
        }
        visit("", root)
    }

    private fun display(path: String, summary: String) =
        formatPatchValue(settings, path, summary) { id, count -> "$id/$count" }

    @Test
    fun readsAndAttemptsReplacementOfEverySerializedPath() {
        val original = encodeSettingsJson(settings)
        val all = paths(original)
        val visible = paths(redactJson(original).jsonObject)
        val sensitiveSections = setOf(
            "providers", "chatGPTRegistrations", "networkSetting", "webDavConfig", "s3Config", "uploadS3Config", "mcpServers",
            "searchServices", "searchCommonOptions", "searchServiceSelected", "ttsProviders", "asrProviders",
            "selectedTTSProviderId", "selectedASRProviderId", "mediaGenerationProviders", "webServerEnabled",
            "webServerPort", "webServerJwtEnabled", "webServerAccessPassword", "webServerLocalhostOnly",
        )
        val blocked = mutableListOf<String>()
        var replaced = 0
        var protectedReplacements = 0
        var labeled = 0
        for ((path, value) in all) {
            val page = SettingsPathEngine.readPath(settings, path, maxDepth = 16)
            assertEquals(JsonPrimitive(path), page["path"])
            assertTrue(path, page["value"] == visible.getValue(path))
            assertFalse(path, secret in page.toString())
            val target = resolveSettingsReadTarget(path, page, query = null, settings = settings)
            val fallback = settingsSchemaTitle(path) { it.toString() }
            assertFalse(path, fallback.isNullOrBlank())
            assertFalse(path, secret in fallback.orEmpty() || "a/b~c" in fallback.orEmpty())
            if (target != null) labeled++
            assertFalse(path, secret in target.toString())

            val operations = listOf(SettingsPatchOperation("replace", path, value))
            assertFalse(path, secret in buildFallbackPatchSummary(operations))
            assertFalse(path, secret in formatReadableSnapshotPath(path))
            val section = path.drop(1).substringBefore('/')
            val sensitive = section in sensitiveSections || path == "/displaySetting/allowHtmlCardExternalResources" ||
                path == "/displaySetting/allowHtmlCardFakeIp" ||
                path == "/assistants/0/workspaceId" || path.startsWith("/assistants/0/extraWorkspaceIds") ||
                path.startsWith("/assistants/0/mcpServers")
            val rejection = when {
                sensitive -> sensitiveWriteError().message
                path == "/displaySetting/chatCustomFontPath" -> "自定义字体路径"
                path == "/assistants/0/id" -> "不能通过通用设置补丁"
                else -> null
            }
            if (rejection != null) {
                val error = assertThrows(path, IllegalArgumentException::class.java) {
                    SettingsPathEngine.applyPatch(settings, operations, allowSensitiveWrites = false)
                }
                assertTrue(path, error.message.orEmpty().startsWith(rejection))
                if (sensitive) {
                    assertNull(path, target)
                    assertTrue(path, display(path, value.toString()) == "__REDACTED__")
                    // Exercise the separate opt-in policy only on this in-memory fixture.
                    val allowed = SettingsPathEngine.applyPatch(settings, operations, allowSensitiveWrites = true)
                    assertTrue(path, original == encodeSettingsJson(allowed.settings))
                    val diff = allowed.diff.single()
                    assertFalse(path, secret in diff.toString())
                    assertEquals(path, "__REDACTED__", display(path, diff.afterSummary))
                    protectedReplacements++
                }
                blocked += if (section in sensitiveSections) "/$section" else path
                continue
            }
            val result = SettingsPathEngine.applyPatch(settings, operations, allowSensitiveWrites = false)
            assertTrue(path, original == encodeSettingsJson(result.settings))
            val diff = result.diff.single()
            assertEquals(path, diff.path)
            assertTrue(path, diff.beforeSummary == diff.afterSummary && diff.beforeSummary != "(missing)")
            assertFalse(path, secret in diff.toString())
            assertFalse(path, secret in display(path, diff.afterSummary))
            replaced++
        }
        assertEquals(original.keys.map { "/$it" }.toSet(), all.keys.filter { '/' !in it.drop(1) }.toSet())
        assertEquals(all.size, replaced + blocked.size)
        assertEquals(all.size - 2, replaced + protectedReplacements)
        println("独立内存样例中授权后替换 $protectedReplacements 项，助手 ID 和本地字体路径仍不可直接修改")
        println("设置路径：顶层 ${original.size}，嵌套 ${all.size - original.size}，读取 ${all.size}，专用摘要 $labeled，结构标签 ${all.size - labeled}，同值替换 $replaced")
        println("拒绝替换 ${blocked.size}，按受限范围统计 ${blocked.groupingBy { it }.eachCount()}")
    }

    @Test
    fun replacesValuesAndReadsBackTheChangedSettings() {
        val changes = mapOf(
            "/dynamicColor" to JsonPrimitive(false),
            "/displaySetting/fontSizeRatio" to JsonPrimitive(1.25),
            "/assistants/0/chatModelId" to JsonPrimitive(model.id.toString()),
            "/assistants/0/name" to JsonPrimitive("新助手"),
            "/lorebooks/0/entries/0/enabled" to JsonPrimitive(false),
            "/quickMessages/0/content" to JsonPrimitive("整段替换"),
        )
        val result = SettingsPathEngine.applyPatch(
            settings, changes.map { (path, value) -> SettingsPatchOperation("replace", path, value) },
            allowSensitiveWrites = false,
        )
        assertTrue(result.affectsConversationDefaults)
        assertEquals(changes.keys.toList(), result.diff.map { it.path })
        for ((path, _, before, after) in result.diff) {
            assertEquals(path, changes.getValue(path), SettingsPathEngine.readPath(result.settings, path)["value"])
            assertFalse(path, isUnchangedPatchValue(before, after))
            assertNotEquals(path, display(path, before), display(path, after))
        }
        println("实际变更并回读 ${changes.size} 项 ${changes.keys}")
    }

    @Test
    fun editsEveryAllowedTextFieldUsingTheRevisionAndStablePathFromRead() {
        val fields = listOf(
            "/titlePrompt", "/translatePrompt", "/ocrPrompt", "/suggestionPrompt",
            "/assistants/0/systemPrompt", "/assistants/0/messageTemplate", "/assistants/0/compressPrompt",
            "/assistants/0/regexes/0/findRegex", "/assistants/0/regexes/0/replaceString",
            "/quickMessages/0/content", "/modeInjections/0/content", "/lorebooks/0/entries/0/content",
        )
        val edits = buildJsonArray {
            add(buildJsonObject {
                put("oldText", "旧词")
                put("newText", "新词")
            })
        }
        var current = settings
        for (path in fields) {
            val page = SettingsPathEngine.readPath(current, path, query = "旧词")
            val stable = page.getValue("editPath").jsonPrimitive.content
            val revision = page.getValue("revision").jsonPrimitive.content
            val before = page.getValue("value").jsonPrimitive.content
            assertTrue(path, "旧词" in before)
            current = prepareSettingsEdit(current, stable, revision, edits, allowSensitiveWrites = false).settings
            val after = SettingsPathEngine.readPath(current, path)
            assertEquals(path, JsonPrimitive(before.replace("旧词", "新词")), after["value"])
            assertNotEquals(path, page["revision"], after["revision"])
        }
        println("局部替换并回读 ${fields.size} 项 $fields")
    }
}
