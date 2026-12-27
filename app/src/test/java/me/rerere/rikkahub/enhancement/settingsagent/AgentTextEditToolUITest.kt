package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantRegex
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class AgentTextEditToolUITest {
    @Test
    fun `ToolUIRegistry registers settings_edit, skill_edit, and extension_edit with generic titles`() {
        assertEquals(
            R.string.ex_agent_edit_settings_text,
            ToolUIRegistry.genericTitleRes(SettingsAgentToolNames.SETTINGS_EDIT)
        )
        assertEquals(
            R.string.ex_agent_edit_skill_text,
            ToolUIRegistry.genericTitleRes(SettingsAgentToolNames.SKILL_EDIT)
        )
        assertEquals(
            R.string.ex_agent_edit_extension,
            ToolUIRegistry.genericTitleRes(SettingsAgentToolNames.EXTENSION_EDIT)
        )
        assertEquals(
            SettingsAgentToolNames.SETTINGS_EDIT,
            ToolUIRegistry.resolve(SettingsAgentToolNames.SETTINGS_EDIT).toolName
        )
        assertEquals(
            SettingsAgentToolNames.SKILL_EDIT,
            ToolUIRegistry.resolve(SettingsAgentToolNames.SKILL_EDIT).toolName
        )
        assertEquals(
            SettingsAgentToolNames.EXTENSION_EDIT,
            ToolUIRegistry.resolve(SettingsAgentToolNames.EXTENSION_EDIT).toolName
        )
    }

    @Test
    fun `resolveSettingsEditTarget resolves friendly names and falls back to stable path`() {
        val entryId = Uuid.random()
        val unnamedEntryId = Uuid.random()
        val bookId = Uuid.random()
        val regexId = Uuid.random()
        val assistantId = Uuid.random()
        val modeId = Uuid.random()
        val quickId = Uuid.random()
        val settings = Settings(
            lorebooks = listOf(
                Lorebook(
                    id = bookId,
                    name = "主世界书",
                    entries = listOf(
                        PromptInjection.RegexInjection(id = entryId, name = "角色档案"),
                        PromptInjection.RegexInjection(id = unnamedEntryId, name = "   "),
                    ),
                ),
            ),
            assistants = listOf(
                Assistant(
                    id = assistantId,
                    name = "小说助手",
                    regexes = listOf(AssistantRegex(id = regexId, name = "清理标签")),
                ),
            ),
            modeInjections = listOf(PromptInjection.ModeInjection(id = modeId, name = "写作模式")),
            quickMessages = listOf(QuickMessage(id = quickId, title = "续写提示")),
        )
        val labels = SettingsEditFieldLabels(
            systemPrompt = "系统提示词",
            regexes = "正则替换",
            content = "正文内容",
            modeInjections = "模式注入",
            quickMessages = "快捷消息",
            unnamedEntry = "未命名条目",
        )

        val lorebookTarget = resolveSettingsEditTarget(
            "/lorebooks[id=$bookId]/entries[id=$entryId]/content",
            settings,
            labels,
        )
        assertTrue(lorebookTarget.isFriendly)
        assertEquals("主世界书 / 角色档案 · 正文内容", lorebookTarget.displayLabel)
        assertFalse(lorebookTarget.displayLabel.endsWith(".js"))

        val unnamedTarget = resolveSettingsEditTarget(
            "/lorebooks[id=$bookId]/entries[id=$unnamedEntryId]/content",
            settings,
            labels,
        )
        assertEquals("主世界书 / 未命名条目 · 正文内容", unnamedTarget.displayLabel)

        val promptTarget = resolveSettingsEditTarget(
            "/assistants[id=$assistantId]/systemPrompt",
            settings,
            labels,
        )
        assertEquals("小说助手 · 系统提示词", promptTarget.displayLabel)

        val regexTarget = resolveSettingsEditTarget(
            "/assistants[id=$assistantId]/regexes[id=$regexId]/findRegex",
            settings,
            labels,
        )
        assertEquals("小说助手 / 清理标签 · findRegex", regexTarget.displayLabel)

        val modeTarget = resolveSettingsEditTarget(
            "/modeInjections[id=$modeId]/content",
            settings,
            labels,
        )
        assertEquals("模式注入 / 写作模式 · 正文内容", modeTarget.displayLabel)

        val quickTarget = resolveSettingsEditTarget(
            "/quickMessages[id=$quickId]/content",
            settings,
            labels,
        )
        assertEquals("快捷消息 / 续写提示 · 正文内容", quickTarget.displayLabel)

        val topLevelTarget = resolveSettingsEditTarget("/titlePrompt", settings, labels)
        assertFalse(topLevelTarget.isFriendly)
        assertEquals("/titlePrompt", topLevelTarget.displayLabel)

        val missingPath = "/lorebooks[id=${Uuid.random()}]/entries[id=${Uuid.random()}]/content"
        val fallbackTarget = resolveSettingsEditTarget(missingPath, settings, labels)
        assertFalse(fallbackTarget.isFriendly)
        assertEquals(missingPath, fallbackTarget.displayLabel)
    }

    @Test
    fun `resolveSettingsEditTarget and formatSkillFileTarget redact embedded secrets and avoid fake js suffix`() {
        val bookId = Uuid.random()
        val entryId = Uuid.random()
        val settings = Settings(
            lorebooks = listOf(
                Lorebook(
                    id = bookId,
                    name = "Book sk-secret123456",
                    entries = listOf(PromptInjection.RegexInjection(id = entryId, name = "Bearer topsecret_token")),
                ),
            ),
        )
        val resolved = resolveSettingsEditTarget(
            "/lorebooks[id=$bookId]/entries[id=$entryId]/content",
            settings,
        )
        assertFalse(resolved.displayLabel.contains("sk-secret123456"))
        assertFalse(resolved.displayLabel.contains("topsecret_token"))
        assertTrue(resolved.displayLabel.contains("[REDACTED]"))

        assertEquals("demo-skill/SKILL.md", formatSkillFileTarget("demo-skill", null))
        assertEquals("demo-skill/SKILL.md", formatSkillFileTarget("demo-skill", "  "))
        assertEquals("demo-skill/references/guide.md", formatSkillFileTarget("demo-skill", "references/guide.md"))
        assertFalse(formatSkillFileTarget("demo-skill", "notes.txt")!!.endsWith(".js"))
    }

    @Test
    fun `parseAgentTextEdits ignores streaming fragments and redacts secrets in hunks`() {
        val streamingTool = UIMessagePart.Tool(
            toolCallId = "s-1",
            toolName = SettingsAgentToolNames.SETTINGS_EDIT,
            input = """{"path":"/titlePrompt","edits":[{"oldText":"a","newText":"b"}]}""",
            streamingInputChars = 42,
        )
        val streamingContext = ToolUIContext(
            tool = streamingTool,
            arguments = Json.parseToJsonElement(streamingTool.input),
            content = null,
            loading = true,
        )
        assertTrue(isStreamingIncompleteEditArgs(streamingContext))
        assertNull(parseAgentTextEdits(streamingContext))

        val secretInput = """{"path":"/titlePrompt","revision":"rev1234567890","edits":[
            {"oldText":"api_key=super-secret-value","newText":"Authorization: Bearer token_abcdef123"}
        ]}"""
        val readyTool = UIMessagePart.Tool(
            toolCallId = "s-2",
            toolName = SettingsAgentToolNames.SETTINGS_EDIT,
            input = secretInput,
        )
        val readyContext = ToolUIContext(
            tool = readyTool,
            arguments = Json.parseToJsonElement(secretInput),
            content = null,
            loading = false,
        )
        val parsed = parseAgentTextEdits(readyContext)
        assertNotNull(parsed)
        val hunk = parsed!!.edits.single()
        assertFalse(hunk.oldText.contains("super-secret-value"))
        assertFalse(hunk.newText.contains("token_abcdef123"))
        assertTrue(hunk.oldText.contains("[REDACTED]"))
        assertTrue(hunk.newText.contains("[REDACTED]"))
    }

    @Test
    fun `redactToolArguments and output display redact free text secrets for edit tools`() {
        val args = Json.parseToJsonElement(
            """{"path":"/titlePrompt","revision":"abc","reason":"use sk-secret987654","edits":[
                {"oldText":"Bearer old_secret_123","newText":"api_key=new_secret_456"}
            ]}""",
        )
        for (toolName in listOf(
            SettingsAgentToolNames.SETTINGS_EDIT,
            SettingsAgentToolNames.SKILL_EDIT,
            SettingsAgentToolNames.EXTENSION_EDIT,
        )) {
            val redacted = redactToolArguments(toolName, args).toString()
            assertFalse(redacted.contains("sk-secret987654"))
            assertFalse(redacted.contains("old_secret_123"))
            assertFalse(redacted.contains("new_secret_456"))
        }

        val jsonOutput = formatRedactedOutputForDisplay(
            """{"excerpts":[{"offset":0,"text":"token=secret_value_xyz"}],"undo":"retry"}""",
        )
        assertFalse(jsonOutput.contains("secret_value_xyz"))
        assertTrue(jsonOutput.contains("[REDACTED]"))

        val rawFallback = formatRedactedOutputForDisplay("not-json Bearer leaked_raw_token")
        assertFalse(rawFallback.contains("leaked_raw_token"))
        assertTrue(rawFallback.contains("[REDACTED]"))
    }

    @Test
    fun `extractMessageSettingsSnapshots includes executed settings_edit and skips errors`() {
        val goodEdit = UIMessagePart.Tool(
            toolCallId = "e-1",
            toolName = SettingsAgentToolNames.SETTINGS_EDIT,
            input = "{}",
            output = listOf(
                UIMessagePart.Text("""{"path":"/titlePrompt","snapshotId":"snap-12345678","summary":"更新标题提示词"}""")
            ),
        )
        val failedEdit = UIMessagePart.Tool(
            toolCallId = "e-2",
            toolName = SettingsAgentToolNames.SETTINGS_EDIT,
            input = "{}",
            output = listOf(UIMessagePart.Text("""{"error":"Field changed","snapshotId":"snap-ignored"}""")),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(goodEdit, failedEdit))
        val refs = extractMessageSettingsSnapshots(message)
        assertEquals(listOf(SettingsSnapshotRef(id = "snap-12345678", isRollback = false)), refs)
    }

    @Test
    fun `countTextPageMatches and countLorebookSearchMatches count individual hit offsets`() {
        val page = Json.parseToJsonElement(
            """{"matchOffset":10,"hits":[
                {"offset":0,"matchOffsets":[10,18],"text":"a"},
                {"offset":500,"matchOffsets":[520],"text":"b"}
            ]}""",
        ) as JsonObject
        assertEquals(3, countTextPageMatches(page))

        val noMatchPage = Json.parseToJsonElement("""{"matchOffset":null,"hits":[]}""") as JsonObject
        assertEquals(0, countTextPageMatches(noMatchPage))

        val metadataOnly = buildJsonObject { put("length", JsonPrimitive(100)) }
        assertNull(countTextPageMatches(metadataOnly))

        val entries = Json.parseToJsonElement(
            """[
                {"name":"A","hits":[{"offset":0,"matchOffsets":[5,12]}]},
                {"name":"B","hits":[{"offset":20,"matchOffsets":[30]}]},
                {"name":"C"}
            ]""",
        ) as kotlinx.serialization.json.JsonArray
        assertEquals(3, countLorebookSearchMatches(entries))
    }
}
