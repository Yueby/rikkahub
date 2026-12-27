package me.rerere.rikkahub.ui.components.message

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.DiffMetadata
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.toMetadata
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.MemoryToolNames
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.ui.toast.rememberToasterState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Clock
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ToolStreamingProgressTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun collapsedTextSummaryTracksStreamingArguments() {
        checkProgress(ChainOfThoughtStyle.TEXT)
    }

    @Test
    fun cardTracksStreamingArguments() {
        checkProgress(ChainOfThoughtStyle.CARD)
    }

    @Test
    fun pendingScriptEditShowsBothChangesBeforeApproval() {
        val tool = UIMessagePart.Tool(
            toolCallId = "edit",
            toolName = "extension_edit",
            input = """{"id":"sample-kit","revision":"abc","edits":[
                {"oldText":"const value = 1;","newText":"const value = 2;"},
                {"oldText":"debug();","newText":""}
            ],"permissions":{"kv":false,"allowedDomains":[]},"capabilities":[]}""",
            approvalState = ToolApprovalState.Pending,
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }
        for (line in listOf("-const value = 1;", "+const value = 2;", "-debug();")) {
            composeRule.onNodeWithText(line, useUnmergedTree = true).assertIsDisplayed()
        }
        val approve = composeRule.activity.getString(R.string.chat_message_tool_approve)
        val deny = composeRule.activity.getString(R.string.chat_message_tool_deny)
        composeRule.onNodeWithContentDescription(approve).assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithContentDescription(deny).assertIsDisplayed().assertHasClickAction().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chat_message_tool_deny_dialog_title))
            .assertIsDisplayed()
    }

    @Test
    fun pendingLorebookEditShowsChangedTextInCollapsedStyle() {
        val book = "57eb2f14-aa60-4d6f-98b3-a7c4524e639c"
        val entry = "bbb95c44-40b7-4480-91c1-7c892c9c45cb"
        checkTextEdit(
            "settings_edit",
            """"path":"/lorebooks[id=$book]/entries[id=$entry]/content"""",
            ChainOfThoughtStyle.TEXT
        )
    }

    @Test
    fun pendingSkillEditShowsChangedTextInCardStyle() {
        checkTextEdit("skill_edit", """"name":"travel","relativePath":"notes.md"""", ChainOfThoughtStyle.CARD)
    }

    @Test
    fun completedLorebookEditShowsTargetAndFirstDiffWithFullDetailsAndSnapshotOnlyInDetails() {
        val bookId = Uuid.parse("57eb2f14-aa60-4d6f-98b3-a7c4524e639c")
        val entryId = Uuid.parse("bbb95c44-40b7-4480-91c1-7c892c9c45cb")
        val path = "/lorebooks[id=$bookId]/entries[id=$entryId]/content"
        val snapshot = "d571bf30-b507-4f66-98c8-d23193250071"
        val reason = "更新山谷的季节与天气"
        val tool = UIMessagePart.Tool(
            toolCallId = "edit-valley",
            toolName = "settings_edit",
            input = """{"path":"$path","revision":"abc","reason":"$reason","edits":[
                {"oldText":"山中深秋","newText":"山中初冬"},
                {"oldText":"谷底薄雾","newText":"谷底初雪"}
            ]}""",
            output = listOf(
                UIMessagePart.Text("""{"path":"$path","editCount":2,"snapshotId":"$snapshot","summary":"$reason"}""")
            ),
        )
        val settings = Settings(
            lorebooks = listOf(
                Lorebook(
                    id = bookId,
                    name = "北境档案",
                    entries = listOf(PromptInjection.RegexInjection(id = entryId, name = "山谷气候")),
                ),
            ),
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD, settings = settings) { MessageNode(messages = listOf(message)) }

        val action = composeRule.activity.getString(R.string.prompt_page_edit_lorebook)
        val count = composeRule.activity.getString(R.string.ex_agent_edit_hunk_count, 2)
        val restore = composeRule.activity.getString(R.string.ex_agent_open_restore)
        val title = "$action · $count"
        assertSingleLineToolRow(title)
        composeRule.onNodeWithText("山谷气候").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("-山中深秋").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("+山中初冬").assertIsDisplayed().assertHasClickAction()

        val cardHidden = listOf(
            "北境档案",
            bookId.toString().take(8),
            reason,
            "-谷底薄雾",
            "+谷底初雪",
            snapshot.take(8),
            restore,
        )
        for (text in cardHidden) {
            composeRule.onNodeWithText(text, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

        // 点击紧凑预览区域同样打开原详情并展示全量差异、说明与快照还原
        composeRule.onNodeWithText("+山中初冬").performClick()
        val details = listOf(reason, "-山中深秋", "+山中初冬", "-谷底薄雾", "+谷底初雪", snapshot.take(8), restore)
        for (text in details) {
            composeRule.onNode(
                hasText(text) and hasAnyAncestor(isDialog()),
                useUnmergedTree = true,
            ).performScrollTo().assertIsDisplayed()
        }
        composeRule.onNode(hasText(restore) and hasAnyAncestor(isDialog())).assertHasClickAction()
    }

    @Test
    fun compactEditPreviewFocusesLongLinesRedactsSecretsAndHidesSensitivePaths() {
        val bookId = Uuid.parse("11111111-1111-1111-1111-111111111111")
        val entryId = Uuid.parse("22222222-2222-2222-2222-222222222222")
        val lorebookPath = "/lorebooks[id=$bookId]/entries[id=$entryId]/content"
        val longOld = "在遥远的北方群山深处有一座终年被薄雾笼罩的古老石城，到了深秋时节携带 Bearer secret_old_999 寒风凛冽，旅人们在酒馆里围炉取暖谈论星辰传说。"
        val longNew = "在遥远的北方群山深处有一座终年被薄雾笼罩的古老石城，到了初冬时节携带 Bearer secret_new_888 飘落初雪，旅人们在酒馆里围炉取暖谈论星辰传说。"

        val longLorebookEdit = completedTool(
            name = "settings_edit",
            result = """{"path":"$lorebookPath","editCount":1}""",
            input = """{"path":"$lorebookPath","revision":"rev1","edits":[{"oldText":"$longOld","newText":"$longNew"}]}""",
        )
        val sensitiveEdit = completedTool(
            name = "settings_edit",
            result = """{"path":"/providers[id=p1]/apiKey","editCount":1}""",
            input = """{"path":"/providers[id=p1]/apiKey","revision":"rev2","edits":[{"oldText":"sk-oldsecret123456","newText":"sk-newsecret654321"}]}""",
        )

        val settings = Settings(
            lorebooks = listOf(
                Lorebook(
                    id = bookId,
                    name = "北境档案",
                    entries = listOf(PromptInjection.RegexInjection(id = entryId, name = "古老石城")),
                ),
            ),
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(longLorebookEdit, sensitiveEdit))
        showMessage(ChainOfThoughtStyle.CARD, assistant = Assistant(), settings = settings) {
            MessageNode(messages = listOf(message))
        }

        // 长文本定位实际差异并先脱敏再截断
        composeRule.onNodeWithText("古老石城").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("深秋时节携带 Bearer [REDACTED]", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("初冬时节携带 Bearer [REDACTED]", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
        for (hidden in listOf("在遥远的北方", "星辰传说", "secret_old_999", "secret_new_888")) {
            composeRule.onNodeWithText(hidden, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

        // 敏感路径不暴露目标与对比
        for (sensitive in listOf("apiKey", "providers", "sk-oldsecret123456", "sk-newsecret654321")) {
            composeRule.onNodeWithText(sensitive, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun workspacePreviewUsesActualChangesForAnchorMatches() {
        val result = """{"path":"/workspace/a.txt","replacements":1,"matchStrategy":"block_anchor"}"""
        val edit = completedTool(
            name = "workspace_edit_file",
            result = result,
            input = """{"path":"/workspace/a.txt","old_text":"A\nexpected\nZ","new_text":"A\nreplacement\nZ"}""",
        )
        val diff = "@@ -1,3 +1,3 @@\n A\n-actual\n+replacement\n Z"
        showCompletedTools(edit.copy(output = listOf(UIMessagePart.Text(result, metadata = DiffMetadata(diff = diff).toMetadata()))))
        composeRule.onNodeWithText("-actual").assertIsDisplayed()
        composeRule.onNodeWithText("+replacement").assertIsDisplayed()
        composeRule.onNodeWithText("-expected", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun compactEditPreviewCoversWorkspaceExtensionSkillAndUpsertTargetOnly() {
        val bookId = Uuid.parse("33333333-3333-3333-3333-333333333333")
        val entryId = Uuid.parse("44444444-4444-4444-4444-444444444444")
        val workspaceDelete = completedTool(
            name = "workspace_edit_file",
            result = """{"path":"/workspace/src/main/App.kt","replacements":1}""",
            input = """{"path":"/workspace/src/main/App.kt","old_text":"line1\ndebugLog();\nline3","new_text":"line1\nline3"}""",
        )
        val extensionEdit = completedTool(
            name = "extension_edit",
            result = """{"id":"sample-kit","editCount":1}""",
            input = """{"id":"sample-kit","revision":"rev3","edits":[{"oldText":"const v = 1;","newText":"const v = 2;"}]}""",
        )
        val skillPureAdd = completedTool(
            name = "skill_edit",
            result = """{"name":"travel","relativePath":"references/notes.md","editCount":1}""",
            input = """{"name":"travel","relativePath":"references/notes.md","revision":"rev4","edits":[{"oldText":"规则一","newText":"规则一\n新增规则二"}]}""",
        )
        val lorebookUpsert = completedTool(
            name = "lorebook_upsert_entry",
            result = """{"action":"updated","entryName":"雪山小径"}""",
            input = """{"lorebook_id":"$bookId","entry_id":"$entryId","content":"完整正文内容不应伪造对比"}""",
        )

        showCompletedTools(workspaceDelete, extensionEdit, skillPureAdd, lorebookUpsert)

        // workspace_edit_file 展示文件名（非原始路径）与纯删除单行
        composeRule.onNodeWithText("App.kt").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("-debugLog();").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("/workspace/src", substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("+line1", substring = true, useUnmergedTree = true).assertDoesNotExist()

        // extension_edit 与 skill_edit（纯新增仅一行）
        composeRule.onNodeWithText("sample-kit").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("-const v = 1;").assertIsDisplayed()
        composeRule.onNodeWithText("+const v = 2;").assertIsDisplayed()
        composeRule.onNodeWithText("travel/notes.md").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("+新增规则二").assertIsDisplayed()
        composeRule.onNodeWithText("-规则一", useUnmergedTree = true).assertDoesNotExist()

        // lorebook_upsert_entry 无前后内容仅展示目标名，不编造对比
        composeRule.onNodeWithText("雪山小径").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("完整正文内容", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun consecutiveLorebookSearchesShowSeparateRowsWithTheirOwnResults() {
        val book = "北境旅行指南与沿途风物档案"
        val first = UIMessagePart.Tool(
            toolCallId = "search-snow",
            toolName = "lorebook_search",
            input = """{"lorebook_id":"$book","query":"雪","include_content":true}""",
            output = listOf(
                UIMessagePart.Text(
                    """{"lorebooks":[{"lorebookName":"$book"}],"entries":[
                        {"lorebookName":"$book","name":"雪山小径","hits":[{"matchOffsets":[1,4]},{"matchOffsets":[95]}]}
                    ]}"""
                )
            ),
        )
        val second = UIMessagePart.Tool(
            toolCallId = "search-lake",
            toolName = "lorebook_search",
            input = """{"lorebook_id":"$book","query":"湖"}""",
            output = listOf(
                UIMessagePart.Text(
                    """{"lorebooks":[{"lorebookName":"$book"}],"entries":[
                        {"lorebookName":"$book","name":"湖心岛"},{"lorebookName":"$book","name":"湖边村落"}
                    ]}"""
                )
            ),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(first, second))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }

        val action = composeRule.activity.getString(R.string.ex_agent_lorebook_search)
        val matches = composeRule.activity.getString(R.string.ex_agent_match_count, 3)
        val totals = composeRule.activity.getString(R.string.ex_agent_lorebook_search_result, 1, 2)
        val firstTitle = "$action · $matches · 雪"
        assertSingleLineToolRow(firstTitle)
        assertSingleLineToolRow("$action · $totals · 湖")
        composeRule.onNodeWithText(book, substring = true, useUnmergedTree = true).assertDoesNotExist()

        composeRule.onNodeWithText(firstTitle).performClick()
        composeRule.onNodeWithText("$book / 雪山小径", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("湖心岛", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun searchRowsDistinguishZeroMultipleAndUnavailableCounts() {
        val activity = composeRule.activity
        val query = """{"query":"sun"}"""
        showCompletedTools(
            completedTool("search_web", """{"items":[]}""", query),
            completedTool("conversation_search", "[{},{}]", query),
            completedTool("calendar_query", """{"events":[{},{},{}]}"""),
            completedTool("search_web", """{"answer":"unknown"}""", query),
        )
        val web = activity.getString(R.string.tool_ui_search_web_default)
        val chat = activity.getString(R.string.tool_ui_conversation_search_default)
        val calendar = activity.getString(R.string.chat_message_tool_calendar_query)
        fun count(n: Int) = activity.getString(R.string.chat_message_tool_search_results_count, n)
        assertSingleLineToolRow("$web · ${count(0)} · sun")
        assertSingleLineToolRow("$chat · ${count(2)} · sun")
        assertSingleLineToolRow("$calendar · ${count(3)}")
        assertSingleLineToolRow("$web · sun")
    }

    @Test
    fun editRowsUseReturnedActionsAndSettingsNeverExposeStructuredValues() {
        val activity = composeRule.activity
        showCompletedTools(
            completedTool("workspace_edit_file", """{"replacements":7}""", """{"path":"doc.md"}"""),
            completedTool("lorebook_upsert_entry", """{"action":"created"}"""),
            completedTool("lorebook_upsert_entry", """{"action":"updated"}"""),
            completedTool("settings_get", """{"path":"/private","value":{"token":"hidden-value"}}"""),
            completedTool("settings_get", """{"path":"/private","value":123456}"""),
            completedTool("settings_get", """{"path":"/assistants[id=private]/temperature","value":0.8123}"""),
        )
        val edit = activity.getString(R.string.tool_ui_edit_file_default)
        val count = activity.getString(R.string.ex_agent_edit_hunk_count, 7)
        assertSingleLineToolRow("$edit · $count")
        composeRule.onNodeWithText("doc.md").assertIsDisplayed().assertHasClickAction()
        val book = activity.getString(R.string.ex_agent_path_lorebooks)
        assertSingleLineToolRow("$book · ${activity.getString(R.string.prompt_page_add_entry)}")
        assertSingleLineToolRow("$book · ${activity.getString(R.string.prompt_page_edit_entry)}")
        val settings = activity.getString(R.string.ex_agent_read_settings)
        assertSingleLineToolRow("$settings · object")
        assertSingleLineToolRow("$settings · number")
        assertSingleLineToolRow("$settings · ${activity.getString(R.string.ex_agent_path_temperature)}")
        for (privateText in listOf("private", "hidden-value", "123456", "0.8123")) {
            composeRule.onNodeWithText(privateText, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun onlyFailedAndDeniedCallsHaveStatusIcons() {
        showCompletedTools(
            completedTool("search_web", """{"items":[]}"""),
            completedTool("calendar_query", """{"error":"unavailable"}"""),
            completedTool("extension_edit", """{"error":"denied"}""").copy(
                approvalState = ToolApprovalState.Denied("declined"),
            ),
        )
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.media_creation_status_succeeded),
            useUnmergedTree = true,
        ).assertDoesNotExist()
        for (label in listOf(R.string.error_title_operation, R.string.chat_message_tool_denied)) {
            composeRule.onNodeWithContentDescription(composeRule.activity.getString(label), useUnmergedTree = true)
                .assertIsDisplayed()
        }
    }

    @Test
    fun missingMemoryRowsShowActualReadRatioAndPathsInDetails() {
        val input = """{"path":["/a","/b"]}"""
        showCompletedTools(
            completedTool(MemoryToolNames.READ, """{"files":[],"not_found":["/a","/b"]}""", input),
            completedTool(MemoryToolNames.READ, """{"files":[{"path":"/a"}],"not_found":["/b"]}""", input),
        )
        val read = composeRule.activity.getString(R.string.chat_message_tool_read_memory)
        val missed = composeRule.activity.getString(R.string.ex_reliability_prefix_missed)
        val partial = "$read · 1/2 · $missed 1"
        assertSingleLineToolRow("$read · 0/2 · $missed 2")
        assertSingleLineToolRow(partial)
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.media_creation_status_succeeded),
            useUnmergedTree = true,
        ).assertDoesNotExist()
        composeRule.onNodeWithText("/a", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText(partial).performClick()
        composeRule.onNodeWithText("/a").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText("/b").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.memory_file_page_missing)).assertIsDisplayed()
    }

    @Test
    fun longEditDetailsLoadTheFinalLineBeyondTheOldLimit() {
        val content = JsonPrimitive((1..512).joinToString("\n") { "line-$it" })
        val input = """{"name":"travel","edits":[{"oldText":"original","newText":$content}]}"""
        showCompletedTools(completedTool("skill_edit", """{"editCount":1}""", input))
        val action = composeRule.activity.getString(R.string.ex_agent_edit_skill_text)
        val count = composeRule.activity.getString(R.string.ex_agent_edit_hunk_count, 1)
        composeRule.onNodeWithText("$action · $count").performClick()
        composeRule.onNodeWithText("+line-512", useUnmergedTree = true).assertDoesNotExist()
        // 去掉文件头后，区块头、删除行与 512 个新增行共 514 行。
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex), useUnmergedTree = true)
            .performScrollToIndex(513)
        composeRule.onNodeWithText("+line-512", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    private fun completedTool(name: String, result: String, input: String = "{}") = UIMessagePart.Tool(
        toolCallId = "$name-$result",
        toolName = name,
        input = input,
        output = listOf(UIMessagePart.Text(result)),
    )

    private fun showCompletedTools(vararg tools: UIMessagePart.Tool) {
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = tools.toList())
        showMessage(ChainOfThoughtStyle.CARD, assistant = Assistant()) { MessageNode(messages = listOf(message)) }
        if (tools.size > 2) {
            val more = composeRule.activity.getString(R.string.chain_of_thought_show_more_steps, tools.size - 2)
            composeRule.onNodeWithText(more).performClick()
        }
    }

    private fun assertSingleLineToolRow(title: String) {
        composeRule.onNodeWithText(title).assertIsDisplayed().assertHasClickAction()
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(title, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
    }

    private fun checkTextEdit(name: String, target: String, style: ChainOfThoughtStyle) {
        val tool = UIMessagePart.Tool(
            toolCallId = "partial-edit",
            toolName = name,
            input = """{$target,"revision":"abc","edits":[{"oldText":"冬雨","newText":"春雨"}]}""",
            approvalState = ToolApprovalState.Pending,
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(style) { MessageNode(messages = listOf(message)) }
        composeRule.onNodeWithText("-冬雨", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("+春雨", useUnmergedTree = true).assertIsDisplayed()
        val approve = composeRule.activity.getString(R.string.chat_message_tool_approve)
        composeRule.onNodeWithContentDescription(approve, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun showMessage(
        style: ChainOfThoughtStyle,
        assistant: Assistant? = null,
        settings: Settings = Settings(displaySetting = DisplaySetting(chainOfThoughtStyle = style)),
        current: () -> MessageNode,
    ) {
        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides Navigator(mutableListOf()),
                    LocalSettings provides settings,
                    LocalToaster provides rememberToasterState(),
                ) {
                    ChatMessage(
                        node = current(),
                        assistant = assistant,
                        loading = true,
                        lastMessage = true,
                        onFork = {},
                        onRegenerate = {},
                        onEdit = {},
                        onShare = {},
                        onDelete = {},
                        onUpdate = {},
                        onToolApproval = { _, _, _ -> error("Preview must not approve a tool") },
                    )
                }
            }
        }
    }

    private fun checkProgress(style: ChainOfThoughtStyle) {
        val handler = StreamChunkHandler()
        var node by mutableStateOf(
            MessageNode(messages = listOf(UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())))
        )
        fun send(chunk: StreamChunk) {
            node = node.copy(messages = handler.handle(node.messages, chunk))
        }

        fun tool() = node.currentMessage.parts.last() as UIMessagePart.Tool

        // 先显示思考标题，收到工具名后文本样式会切换到折叠摘要。
        val thinkingTitle = "Plan the file"
        if (style == ChainOfThoughtStyle.TEXT) {
            send(StreamChunk.ReasoningStart("plan"))
            send(StreamChunk.ReasoningDelta("plan", "**$thinkingTitle**"))
        }
        val marker = "emitStreamingMarker()"
        val first = "{\"path\":\"example.kt\",\"text\":\"" + "$marker\\n".repeat(100)
        val second = "$marker\\n".repeat(150)
        showMessage(style) { node }

        val label = composeRule.activity.getString(R.string.tool_ui_write_file_default)
        fun assertStreaming(length: Int) {
            assertEquals(length, tool().streamingInputChars)
            composeRule.onNodeWithText(label, substring = true, useUnmergedTree = true).assertIsDisplayed()
            progress(length).assertIsDisplayed()
            composeRule.onNodeWithText(marker, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

        if (style == ChainOfThoughtStyle.TEXT) {
            composeRule.onNodeWithText(thinkingTitle, useUnmergedTree = true).assertIsDisplayed()
        }
        composeRule.runOnIdle {
            if (style == ChainOfThoughtStyle.TEXT) send(StreamChunk.ReasoningEnd("plan"))
            send(StreamChunk.ToolCallStart("write", "workspace_write_file"))
        }
        // 第一个参数片段尚未到达时就应该看到工具提示。
        assertEquals(0, tool().streamingInputChars)
        composeRule.onNodeWithText(thinkingTitle, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText(label, substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.runOnIdle { send(StreamChunk.ToolCallDelta("write", inputDelta = first)) }
        assertStreaming(first.length)
        composeRule.runOnIdle { send(StreamChunk.ToolCallDelta("write", inputDelta = second)) }
        val length = first.length + second.length
        assertStreaming(length)
        progress(first.length).assertDoesNotExist()

        val closing = "\"}"
        composeRule.runOnIdle {
            send(StreamChunk.ToolCallDelta("write", inputDelta = closing))
            send(StreamChunk.ToolCallEnd("write"))
        }
        assertNull(tool().streamingInputChars)
        progress(length).assertDoesNotExist()
        progress(length + closing.length).assertDoesNotExist()
        // 参数到齐与开始执行是两个不同的事件。审批前不能显示执行中。
        val title = composeRule.activity.getString(R.string.tool_ui_write_file, "example.kt")
        val executing = composeRule.activity.getString(R.string.tool_status_executing, title)
        fun executingLabel() = composeRule.onNodeWithText(executing, useUnmergedTree = true)
        executingLabel().assertDoesNotExist()
        composeRule.runOnIdle {
            val message = node.currentMessage
            val running = tool().copy(startedAt = Clock.System.now())
            node = node.copy(messages = listOf(message.copy(parts = message.parts.dropLast(1) + running)))
        }
        executingLabel().assertIsDisplayed()
        composeRule.runOnIdle { send(StreamChunk.ToolCallOutput("write", "{}")) }
        executingLabel().assertDoesNotExist()
    }

    private fun progress(length: Int) = composeRule.onNode(
        SemanticsMatcher("Streaming character count $length") { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { text ->
                // Ignore localized units and grouping separators, including non-ASCII digits.
                text.text.filter { it.isDigit() }.map { it.digitToInt() }.joinToString("") == length.toString()
            }
        },
        useUnmergedTree = true,
    )
}
