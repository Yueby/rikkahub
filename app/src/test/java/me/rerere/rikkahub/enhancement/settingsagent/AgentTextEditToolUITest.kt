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
    fun explainsCurrentAndLegacyMatchErrorsInChinese() {
        val failures = mapOf(
            """{"error":"No match for edits[0]. Use extension_get with query and copy exact text."}""" to
                "第 1 处未找到匹配的原文，本次未修改",
            """{"error":"Ambiguous edits[1] at 103370 and 110461. Include surrounding text from extension_get."}""" to
                "第 2 处匹配到多段原文，本次未修改",
            """{"error":"Technical message","errorCode":"OFFSET_MISMATCH","editIndex":1}""" to
                "第 2 处指定位置与原文不符，本次未修改",
            """{"error":"Technical message","errorCode":"INVALID_MATCH_OFFSET","editIndex":0}""" to
                "第 1 处指定位置无效，本次未修改",
            """{"error":"Technical message","errorCode":"STALE_REVISION"}""" to
                "原文已更新，请重新读取，本次未修改",
        )
        for ((output, message) in failures) {
            assertEquals(message, Json.parseToJsonElement(output).editErrorText())
        }
    }

    @Test
    fun editCategoriesAndTargetsStaySeparate() {
        val mode = PromptInjection.ModeInjection(name = "写作")
        val quick = QuickMessage(title = "续写")
        val settings = Settings(modeInjections = listOf(mode), quickMessages = listOf(quick))
        val modePath = "/modeInjections[id=${mode.id}]/content"
        val quickPath = "/quickMessages/[id=${quick.id}]/content"
        assertEquals(R.string.ex_agent_path_mode_injections, settingsTargetCategory(modePath))
        assertEquals(R.string.ex_agent_path_quick_messages, settingsTargetCategory(quickPath))
        assertEquals(R.string.ex_agent_path_assistants, settingsTargetCategory("/assistants[id=a]/systemPrompt"))
        assertEquals(R.string.setting_model_page_prompt, settingsTargetCategory("/titlePrompt"))
        assertEquals("写作", resolveCompactSettingsEditTarget(modePath, null, settings))
        assertEquals("续写", resolveCompactSettingsEditTarget(quickPath, null, settings))
        assertEquals("标题生成", resolveCompactSettingsEditTarget("/titlePrompt", null, settings, knownFieldLabel = "标题生成"))
    }

    @Test
    fun toggleUsesOnlyRequestedAndConfirmedStates() {
        fun obj(json: String) = Json.parseToJsonElement(json) as JsonObject
        val single = obj("""{"updatedEntries":[{"entryName":"山谷","enabled":true,"constantActive":false}]}""")
        val enabled = resolveLorebookToggle(obj("""{"enabled":true}"""), single)
        assertEquals(R.string.ex_agent_enable_entry, enabled.action)
        assertEquals("山谷", enabled.entryName)
        assertNull(enabled.constantAction)
        val constant = resolveLorebookToggle(obj("""{"constant_active":false}"""), single)
        assertEquals(R.string.ex_agent_path_lorebooks, constant.action)
        assertEquals(R.string.prompt_page_unset_constant_active, constant.constantAction)
        val disable = obj("""{"enabled":false}""")
        val batch = resolveLorebookToggle(
            disable,
            obj("""{"lorebookName":"北境","updatedCount":2,"updatedEntries":[{"enabled":false},{"enabled":false}]}"""),
        )
        assertEquals(R.string.ex_agent_disable_entry, batch.action)
        assertEquals("北境", batch.bookName)
        assertEquals(2, batch.count)
        assertNull(batch.entryName)
        val unconfirmed = listOf(
            single,
            null,
            obj("""{"updatedCount":3}"""),
            obj("""{"updatedEntries":[{"enabled":true},{"enabled":false}]}"""),
            obj("""{"updatedCount":2,"updatedEntries":[{"enabled":false}]}"""),
        )
        for (result in unconfirmed) {
            assertEquals(R.string.ex_agent_lorebook_toggle_entry, resolveLorebookToggle(disable, result).action)
        }
    }

    @Test
    fun prefixedCredentialsStayOutOfSearchLabelsAndDeletionResults() {
        for (key in listOf(
            "DB_PASSWORD",
            "GITHUB_TOKEN",
            "OPENAI_API_KEY",
            "MY_APP_CLIENT_SECRET",
            "stage-access-key"
        )) {
            val input = "$key=demo123"
            assertEquals("$key=[REDACTED]", redactFreeTextSecrets(input))
            assertEquals(JsonPrimitive("$key=[REDACTED]"), deletionResult(input)["name"])
            assertFalse(requireNotNull(compactRedactedQuery(input)).contains("demo123"))
        }
        assertEquals("token_count=20", redactFreeTextSecrets("token_count=20"))
    }

    @Test
    fun deletionPreservesSafeNamesAndCompactTargetsPreferHistory() {
        fun context(tool: String, input: String, output: JsonObject) = ToolUIContext(
            tool = UIMessagePart.Tool(toolCallId = "history", toolName = tool, input = input),
            arguments = Json.parseToJsonElement(input),
            content = output,
            loading = false,
        )
        val deleted = deletionResult("状态面板 sk-abcdefg")
        assertEquals(JsonPrimitive(true), deleted["success"])
        val script = context(SettingsAgentToolNames.EXTENSION_DELETE, """{"id":"hud"}""", deleted)
        assertEquals("状态面板 [REDACTED]", compactExtensionTarget(script))
        val skill = context(
            SettingsAgentToolNames.SKILL_DELETE,
            """{"name":"old","relativePath":"references/notes.md"}""",
            deletionResult("travel"),
        )
        assertEquals("travel/notes.md", compactSkillTarget(skill))
        for (unsafe in listOf("记录 ${Uuid.random()}", "/private/path", """{"token":"value"}""", """["data"]""")) {
            assertNull(deletionResult(unsafe)["name"])
            assertNull(compactRedactedQuery(unsafe))
        }
    }

    @Test
    fun `compact diff keeps leading pairs of minus and plus signs inside a hunk`() {
        val diff = "--- a/file\n+++ b/file\n@@ -1 +1 @@\n--- old\n+++count"
        assertEquals(CompactDiffLines("-- old", "++count"), extractCompactDiffFromUnifiedDiff(diff))
        assertEquals(
            CompactDiffLines("-- old", "-- new"),
            extractCompactDiffFromUnifiedDiff(diff.replace("+++count", "+-- new")),
        )
    }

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

    @Test
    fun `compact diff only describes the first actual change block`() {
        val oldText = "A\nB"
        val newText = "X\nA\nB\nY"
        val document = buildEditHunkDiff(AgentEditHunk(0, oldText, newText))
        assertEquals(2, document?.additions)
        assertEquals(0, document?.deletions)
        assertEquals(CompactDiffLines(addedLine = "X"), extractCompactDiffLines(document))
        assertEquals(CompactDiffLines(addedLine = "X"), extractCompactDiffLines(oldText, newText))
        assertEquals(CompactDiffLines(removedLine = "X"), extractCompactDiffLines(newText, oldText))

        assertNull(extractCompactDiffLines("A\nB", "\nA\nB\nY"))
        assertNull(
            extractCompactDiffLines(
                "Bearer old_secret_value_123456\nA\nB",
                "Bearer new_secret_value_654321\nA\nB\nY",
            ),
        )
    }

    @Test
    fun `compact diff omits a coarse block that may contain unchanged lines`() {
        val oldText = (1..350).joinToString("\n") { "line $it" }
        val newText = "X\n$oldText\nY"
        assertNull(extractCompactDiffLines(oldText, newText))
    }

    @Test
    fun `unified compact diff respects context and no newline markers`() {
        val diff = listOf(
            "--- a/file",
            "+++ b/file",
            "@@ -1,2 +1,4 @@",
            "+X",
            " A",
            " B",
            "+Y",
        ).joinToString("\n")
        assertEquals(CompactDiffLines(addedLine = "X"), extractCompactDiffFromUnifiedDiff(diff))

        val noNewline = listOf(
            "@@ -1 +1 @@",
            "-old",
            "\\ No newline at end of file",
            "+new",
        ).joinToString("\n")
        assertEquals(
            CompactDiffLines(removedLine = "old", addedLine = "new"),
            extractCompactDiffFromUnifiedDiff(noNewline),
        )
    }

    @Test
    fun `extractCompactDiffLines handles replace, pure add or delete, long focus, and redacts before truncating`() {
        val simple = extractCompactDiffLines("ctx\n山中深秋\ntail", "ctx\n山中初冬\ntail")
        assertEquals(CompactDiffLines(removedLine = "山中深秋", addedLine = "山中初冬"), simple)

        val pureDelete = extractCompactDiffLines("line1\ndebug();\nline3", "line1\nline3")
        assertEquals(CompactDiffLines(removedLine = "debug();", addedLine = null), pureDelete)

        val pureAdd = extractCompactDiffLines("line1\nline3", "line1\nline2\nline3")
        assertEquals(CompactDiffLines(removedLine = null, addedLine = "line2"), pureAdd)

        val longPrefix = "在遥远的北方群山深处有一座终年被薄雾笼罩的古老石城，"
        val longSuffix = "，旅人们会在城门旁的酒馆里围炉取暖听老人讲星辰传说。"
        val focused = extractCompactDiffLines(
            "${longPrefix}到了深秋时节山谷寒风凛冽$longSuffix",
            "${longPrefix}到了初冬时节山谷飘落初雪$longSuffix",
        )
        assertNotNull(focused)
        assertTrue(focused!!.removedLine!!.startsWith("…"))
        assertTrue(focused.removedLine!!.contains("深秋时节"))
        assertFalse(focused.removedLine!!.contains("在遥远的北方"))
        assertFalse(focused.removedLine!!.contains("星辰传说"))
        assertTrue(focused.addedLine!!.startsWith("…"))
        assertTrue(focused.addedLine!!.contains("初冬时节"))

        // 先脱敏再截断，绝不泄露敏感值片段；仅密钥变更时脱敏后无可见差异
        val secretOnly = extractCompactDiffLines(
            "prefix ".repeat(15) + "Bearer old_secret_value_123456",
            "prefix ".repeat(15) + "Bearer new_secret_value_654321",
        )
        assertNull(secretOnly)

        val secretWithText = extractCompactDiffLines(
            "prefix ".repeat(10) + "use alpha with sk-oldsecret123456",
            "prefix ".repeat(10) + "use beta with sk-newsecret654321",
        )
        assertNotNull(secretWithText)
        assertFalse(secretWithText!!.removedLine!!.contains("oldsecret"))
        assertFalse(secretWithText.addedLine!!.contains("newsecret"))
        assertTrue(secretWithText.removedLine!!.contains("[REDACTED]"))
        assertTrue(secretWithText.addedLine!!.contains("[REDACTED]"))

        val atLimit = extractCompactDiffLines("", "a".repeat(42) + " sk-private123456")
        assertEquals("a".repeat(42) + " …", atLimit?.addedLine)

        val hiddenChanges = extractCompactDiffLines(
            "Bearer old_secret_value_123456\n".repeat(70),
            "Bearer new_secret_value_654321\n".repeat(70),
        )
        assertNull(hiddenChanges)

        // 多处编辑只提取首处差异，隐藏后续修改
        val multiArgs = Json.parseToJsonElement(
            """{"edits":[
                {"oldText":"第一处旧","newText":"第一处新"},
                {"oldText":"第二处旧","newText":"第二处新"}
            ]}""",
        )
        assertEquals(
            CompactDiffLines(removedLine = "第一处旧", addedLine = "第一处新"),
            extractFirstCompactAgentEditDiff(multiArgs),
        )
    }

    @Test
    fun `compact edit target resolvers prioritize entry name and reject raw paths, UUIDs, and sensitive paths`() {
        val bookId = Uuid.random()
        val entryId = Uuid.random()
        val unnamedEntryId = Uuid.random()
        val settings = Settings(
            lorebooks = listOf(
                Lorebook(
                    id = bookId,
                    name = "北境档案",
                    entries = listOf(
                        PromptInjection.RegexInjection(id = entryId, name = "山谷气候"),
                        PromptInjection.RegexInjection(id = unnamedEntryId, name = "  "),
                    ),
                ),
            ),
        )

        assertEquals(
            "山谷气候",
            resolveCompactSettingsEditTarget(
                "/lorebooks[id=$bookId]/entries[id=$entryId]/content",
                content = null,
                settings = settings,
            ),
        )
        assertEquals(
            "北境档案",
            resolveCompactSettingsEditTarget(
                "/lorebooks[id=$bookId]/entries[id=$unnamedEntryId]/content",
                content = null,
                settings = settings,
            ),
        )
        assertNull(
            resolveCompactSettingsEditTarget(
                "/lorebooks[id=${Uuid.random()}]/entries[id=${Uuid.random()}]/content",
                content = null,
                settings = settings,
            ),
        )
        assertNull(
            resolveCompactSettingsEditTarget(
                "/providers[id=p1]/apiKey",
                content = null,
                settings = settings,
                knownFieldLabel = "密钥",
            ),
        )
        assertNull(cleanCompactTargetName(bookId.toString()))
        assertNull(cleanCompactTargetName("/lorebooks[id=$bookId]/entries[id=$entryId]/content"))
        assertEquals("App.kt", extractCompactFileName("/workspace/src/main/App.kt"))
        assertEquals("travel", formatCompactSkillTarget("travel", null))
        assertEquals("travel", formatCompactSkillTarget("travel", "SKILL.md"))
        assertEquals("travel/notes.md", formatCompactSkillTarget("travel", "references/notes.md"))
        assertEquals(
            "山谷气候",
            resolveCompactLorebookUpsertTarget(
                arguments = Json.parseToJsonElement(
                    """{"lorebook_id":"$bookId","entry_id":"$entryId"}"""
                ) as JsonObject,
                content = null,
                settings = settings,
            ),
        )
        assertNull(
            resolveCompactLorebookUpsertTarget(
                arguments = Json.parseToJsonElement("""{"lorebook_id":"${Uuid.random()}"}""") as JsonObject,
                content = Json.parseToJsonElement("""{"action":"updated"}""") as JsonObject,
                settings = settings,
            ),
        )
    }
}
