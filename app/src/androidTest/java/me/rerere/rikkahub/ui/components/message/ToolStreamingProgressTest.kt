package me.rerere.rikkahub.ui.components.message

import android.icu.text.ListFormatter
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.DiffMetadata
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.toMetadata
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.McpTool
import me.rerere.rikkahub.data.ai.tools.MemoryToolNames
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantRegex
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.enhancement.settingsagent.SettingsPathEngine
import me.rerere.rikkahub.enhancement.settingsagent.SettingsPatchOperation
import me.rerere.rikkahub.enhancement.settingsagent.encodeSettingsJson
import me.rerere.rikkahub.enhancement.settingsagent.patchDisplayMetadata
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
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
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }
        for (line in listOf("-const value = 1;", "+const value = 2;", "-debug();")) {
            composeRule.onNodeWithText(line, useUnmergedTree = true).assertIsDisplayed()
        }
        val activity = composeRule.activity
        summaryText(activity.getString(R.string.ex_agent_edit_op_replace)).assertDoesNotExist()
        assertSummaryText(activity.getString(R.string.ex_agent_edit_op_delete))
        val approve = composeRule.activity.getString(R.string.chat_message_tool_approve)
        val deny = composeRule.activity.getString(R.string.chat_message_tool_deny)
        composeRule.onNodeWithContentDescription(approve).assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithContentDescription(deny).assertIsDisplayed().assertHasClickAction().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chat_message_tool_deny_dialog_title))
            .assertIsDisplayed()
    }

    @Test
    fun pendingInsertionsNeverShowAnUnchangedLineAsRemoved() {
        val tool = UIMessagePart.Tool(
            toolCallId = "insert-around",
            toolName = "extension_edit",
            input = """{"id":"sample-kit","revision":"abc","edits":[{"oldText":"A\nB","newText":"X\nA\nB\nY"}]}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }
        assertSummaryText("+X")
        assertSummaryText("+2")
        summaryText(composeRule.activity.getString(R.string.ex_agent_edit_op_replace)).assertDoesNotExist()
        summaryText("-A").assertDoesNotExist()
        summaryText("-B").assertDoesNotExist()
        openToolRow("sample-kit")
        assertDetailText("+X")
        assertDetailText("+Y")
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.ex_agent_edit_op_replace), useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun longScriptBatchOnlyShowsThreeShortPairsAndOffersAllFiveInDetails() {
        val prefix = "const css = '" + ".panel{display:block;}".repeat(70)
        val suffix = ".label{color:inherit;}".repeat(70) + "';"
        val edits = (1..5).joinToString(",") { i ->
            val old = JsonPrimitive("${prefix}旧状态-$i$suffix\n旧尾行-$i")
            val new = JsonPrimitive("${prefix}新状态-$i$suffix\n新尾行-$i")
            """{"oldText":$old,"newText":$new}"""
        }
        val input = """{"id":"sample-hud","revision":"abc","edits":[$edits]}"""
        showCompletedTools(completedTool("extension_edit", """{"id":"sample-hud","editCount":5}""", input))
        val activity = composeRule.activity
        val previews = composeRule.onAllNodesWithText("状态-", substring = true, useUnmergedTree = true)
        composeRule.waitUntil(timeoutMillis = 5_000) { previews.fetchSemanticsNodes().size == 6 }
        val lines = previews.fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].single().text }
        for (i in 1..3) {
            check(lines.single { "旧状态-$i" in it }.startsWith("-"))
            check(lines.single { "新状态-$i" in it }.startsWith("+"))
        }
        check(lines.all { it.length <= 49 }) // 包含 + 或 - 前缀
        composeRule.onNodeWithText("尾行-", substring = true, useUnmergedTree = true).assertDoesNotExist()
        assertSummaryText(activity.getString(R.string.ex_agent_edit_more_hunks, 2))
        val total = activity.getString(R.string.ex_agent_edit_hunk_count, 5)
        for (label in listOf("#1", "+1", "-1", total, activity.getString(R.string.ex_agent_edit_op_replace))) {
            summaryText(label).assertDoesNotExist()
        }
        openToolCard(activity.getString(R.string.ex_agent_edit_extension))
        assertDetailText(total)
        assertDetailText(activity.getString(R.string.ex_agent_edit_expand_all))
        assertDetailText("#5")
    }

    @Test
    fun editMatchFailuresShowChineseInChatAndDetailWithRawOutputCollapsed() {
        val legacy = "Ambiguous edits[1] at 103370 and 110461. Include surrounding text from extension_get."
        val technical = "No exact match at matchOffset for edits[0]."
        showCompletedTools(
            completedTool("extension_edit", """{"error":${JsonPrimitive(legacy)}}"""),
            completedTool("skill_edit", """{"error":${JsonPrimitive(technical)},"errorCode":"OFFSET_MISMATCH","editIndex":0}"""),
        )
        assertSummaryText("第 2 处匹配到多段原文，本次未修改")
        val localized = "第 1 处指定位置与原文不符，本次未修改"
        assertSummaryText(localized)
        val activity = composeRule.activity
        openToolCard(activity.getString(R.string.ex_agent_edit_skill_text))
        assertDetailText(localized)
        for (raw in listOf(legacy, technical)) {
            composeRule.onNodeWithText(raw, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        val result = activity.getString(R.string.ex_agent_execution_result)
        composeRule.onNodeWithText(result).assertDoesNotExist()
        composeRule.onNodeWithText(activity.getString(R.string.ex_agent_edit_raw_details)).performScrollTo().performClick()
        assertDetailText(result)
    }

    @Test
    fun pendingExtensionEditShowsSpecifiedOffsetInApprovalAndDetails() {
        val tool = UIMessagePart.Tool(
            toolCallId = "positioned-edit",
            toolName = "extension_edit",
            input = """{"id":"sample-hud","revision":"abc","edits":[
                {"oldText":"旧面板","newText":"新面板","matchOffset":110461},
                {"oldText":"旧标题","newText":"新标题"},
                {"oldText":"旧图标","newText":"新图标"},
                {"oldText":"旧数据","newText":"新数据","matchOffset":110601}
            ]}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }
        val position = "原文位置 110461"
        assertSummaryText(position)
        assertSummaryText("第 4 处原文位置 110601")
        openToolCard(composeRule.activity.getString(R.string.ex_agent_edit_extension))
        assertDetailText(position)
        assertDetailText("原文位置 110601")
    }

    @Test
    fun largeUnalignedApprovalDoesNotClaimUnchangedLinesWereRemovedOrNothingChanged() {
        val before = (1..320).joinToString("\n") { "keep-$it" }
        val after = "intro\n$before\nend"
        val tool = UIMessagePart.Tool(
            toolCallId = "large-insert-around",
            toolName = "extension_edit",
            input = """{"id":"sample-kit","revision":"abc","edits":[{"oldText":${JsonPrimitive(before)},"newText":${JsonPrimitive(after)}}]}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }
        val unavailable = composeRule.activity.getString(R.string.ex_agent_edit_preview_unavailable)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(unavailable, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        assertSummaryText(unavailable)
        summaryText(composeRule.activity.getString(R.string.ex_agent_edit_no_visual_diff)).assertDoesNotExist()
        summaryText("-keep-1").assertDoesNotExist()
    }

    @Test
    fun pendingSettingsEditsShowParentsForSameNamedEntriesAndRegexes() {
        val books = listOf("北岸档案", "南岸档案").map {
            Lorebook(name = it, entries = listOf(PromptInjection.RegexInjection(name = "灯塔")))
        }
        val assistants = listOf("北岸助手", "南岸助手").map {
            Assistant(name = it, regexes = listOf(AssistantRegex(Uuid.random(), name = "修正标点")))
        }
        val paths = books.map { "/lorebooks/[id=${it.id}]/entries/[id=${it.entries.single().id}]/content" } +
            assistants.map { "/assistants/[id=${it.id}]/regexes/[id=${it.regexes.single().id}]/findRegex" }
        val calls = paths.mapIndexed { index, path ->
            UIMessagePart.Tool(
                toolCallId = "edit-$index",
                toolName = "settings_edit",
                input = """{"path":"$path","revision":"abc","edits":[{"oldText":"冬雨","newText":"春雨"}]}""",
                approvalState = ToolApprovalState.Pending(),
            )
        }
        val settings = Settings(
            lorebooks = books,
            assistants = assistants,
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = calls)
        showMessage(ChainOfThoughtStyle.CARD, settings = settings, modifier = Modifier.widthIn(max = 260.dp)) {
            MessageNode(messages = listOf(message))
        }
        val activity = composeRule.activity
        val content = activity.getString(R.string.ex_agent_path_content)
        val pattern = activity.getString(R.string.assistant_page_regex_find_regex)
        val labels = books.map { "${it.name} / 灯塔 · $content" } + assistants.map { "${it.name} / 修正标点 · $pattern" }
        for (label in labels) {
            assertSummaryText(label)
            check(!textLayout(label).hasVisualOverflow)
        }
        composeRule.onAllNodes(hasContentDescription(activity.getString(R.string.chat_message_tool_approve)))
            .assertCountEquals(calls.size)
        composeRule.onNodeWithText("[id=", substring = true, useUnmergedTree = true).assertDoesNotExist()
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
    fun completedLorebookEditKeepsDiffsInChatAndRestoreInDetails() {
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
        val title = action
        assertToolCardTitle(title)
        val content = composeRule.activity.getString(R.string.ex_agent_path_content)
        assertSummaryText("山谷气候 · $content")
        val diffLines = listOf("-山中深秋", "+山中初冬", "-谷底薄雾", "+谷底初雪")
        val details = listOf(count, reason) + diffLines + listOf(snapshot.take(8), restore)
        for (text in listOf(reason, count, snapshot.take(8), restore, "#1", "+1", "-1")) {
            summaryText(text).assertDoesNotExist()
        }
        for (text in diffLines) assertSummaryText(text)
        assertNoDiffHeader()
        for (text in listOf("北境档案", bookId.toString(), entryId.toString(), path)) {
            composeRule.onNodeWithText(text, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

        openToolCard(title)
        assertDetailText(title)
        assertDetailText("北境档案 / 山谷气候 · $content")
        for (label in listOf("settings_edit", "rev abc")) {
            composeRule.onNode(hasText(label) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .assertDoesNotExist()
        }
        assertNoDiffHeader()
        for (text in details) {
            assertDetailText(text)
        }
        composeRule.onNode(hasText(restore) and hasAnyAncestor(isDialog())).assertHasClickAction()
    }

    @Test
    fun editSummaryFocusesLongChangesWithSecretsAndSensitivePathsRedacted() {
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

        val action = composeRule.activity.getString(R.string.prompt_page_edit_lorebook)
        assertToolCardTitle(action)
        assertSummaryText("古老石城 · ${composeRule.activity.getString(R.string.ex_agent_path_content)}")
        for (change in listOf("深秋", "初冬")) {
            composeRule.onNodeWithText(change, substring = true, useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
        }
        for (unchanged in listOf("在遥远的北方", "取暖谈论星辰传说")) {
            composeRule.onNodeWithText(unchanged, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        for (hidden in listOf("secret_old_999", "secret_new_888")) {
            composeRule.onNodeWithText(hidden, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

        // 敏感路径不暴露目标与对比
        for (sensitive in listOf("apiKey", "/providers", "sk-oldsecret123456", "sk-newsecret654321")) {
            composeRule.onNodeWithText(sensitive, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        val activity = composeRule.activity
        val providerTitle = activity.getString(R.string.ex_agent_edit_target, activity.getString(R.string.ex_agent_path_providers))
        openToolCard(providerTitle)
        for (sensitive in listOf("apiKey", "/providers", "sk-oldsecret123456", "sk-newsecret654321")) {
            composeRule.onNode(hasText(sensitive, substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .assertDoesNotExist()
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
        val title = composeRule.activity.getString(R.string.tool_ui_edit_file_default)
        assertToolCardTitle(title)
        assertSummaryText("/workspace/a.txt")
        assertSummaryText("-actual")
        assertSummaryText("+replacement")
        summaryText("+1").assertDoesNotExist()
        summaryText("-1").assertDoesNotExist()
        composeRule.onNodeWithText("expected", substring = true, useUnmergedTree = true).assertDoesNotExist()
        openToolCard(title)
        assertDetailText(title)
        assertDetailText("/workspace/a.txt")
        assertNoDiffHeader()
        for (line in listOf("-actual", "+replacement")) {
            composeRule.onNode(hasText(line) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun failedWorkspaceWriteShowsTheErrorInsteadOfTheRequestedFileContents() {
        val path = "/workspace/test.txt"
        val error = "Workspace architecture mismatch"
        val draft = "unsaved-draft-marker"
        showCompletedTools(
            completedTool(
                "workspace_write_file",
                """{"error":"$error","code":"tool_execution_failed"}""",
                """{"path":"$path","text":"$draft"}""",
            ),
        )
        composeRule.onNodeWithText(draft, substring = true, useUnmergedTree = true).assertDoesNotExist()
        assertSummaryText(error)
        val title = composeRule.activity.getString(R.string.tool_ui_write_file_default)
        assertSummaryText(path)
        openToolCard(title)
        composeRule.onNode(hasText(error, substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun incompatibleShellShowsLocalizedArchitectureGuidance() {
        val app = composeRule.activity
        val guidance = app.getString(R.string.workspace_rootfs_architecture_mismatch, "arm64", "amd64")
        showCompletedTools(
            completedTool(
                "workspace_shell",
                """{"error":"unsupported image","code":"rootfs_architecture_mismatch","imageArch":"arm64","requiredArch":"amd64"}""",
                """{"command":"pwd"}""",
            ),
        )
        composeRule.onNodeWithText(guidance, useUnmergedTree = true).assertIsDisplayed()
        assertSummaryText("pwd")
        openToolCard(app.getString(R.string.workspace_detail_tool_shell))
        composeRule.onNode(hasText(guidance) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun expandedEditSummariesShowDeletionReplacementAndAdditionAndUpsertNamesItsEntry() {
        val bookId = Uuid.parse("33333333-3333-3333-3333-333333333333")
        val entryId = Uuid.parse("44444444-4444-4444-4444-444444444444")
        val deleteResult = """{"path":"/workspace/src/main/App.kt","replacements":1}"""
        val workspaceDelete = completedTool(
            name = "workspace_edit_file",
            result = deleteResult,
            input = """{"path":"/workspace/src/main/App.kt","old_text":"line1\ndebugLog();\nline3","new_text":"line1\nline3"}""",
        ).copy(
            output = listOf(UIMessagePart.Text(
                deleteResult,
                metadata = DiffMetadata(diff = "@@ -1,3 +1,2 @@\n line1\n-debugLog();\n line3").toMetadata(),
            )),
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

        val activity = composeRule.activity
        assertToolCardTitle(activity.getString(R.string.tool_ui_edit_file_default))
        assertSummaryText("/workspace/src/main/App.kt")
        assertSummaryText("-debugLog();")
        composeRule.onNodeWithText("+debugLog();", useUnmergedTree = true).assertDoesNotExist()
        assertToolCardTitle(activity.getString(R.string.ex_agent_edit_extension))
        assertSummaryText("sample-kit")
        assertSummaryText("-const v = 1;")
        assertSummaryText("+const v = 2;")
        assertToolCardTitle(activity.getString(R.string.ex_agent_edit_skill_text))
        assertSummaryText("travel/notes.md")
        assertSummaryText("+新增规则二")
        composeRule.onNodeWithText("-规则一", useUnmergedTree = true).assertDoesNotExist()

        val book = activity.getString(R.string.ex_agent_path_lorebooks)
        val edit = activity.getString(R.string.prompt_page_edit_entry)
        assertToolCardTitle("$book · $edit")
        assertSummaryText("雪山小径")
        composeRule.onNodeWithText("完整正文内容", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun consecutiveLorebookSearchesGroupInCardAndOpenTheirOwnDetails() {
        checkConsecutiveLorebookSearches(ChainOfThoughtStyle.CARD)
    }

    @Test
    fun consecutiveLorebookSearchesStartCollapsedInTextAndOpenTheirOwnDetails() {
        checkConsecutiveLorebookSearches(ChainOfThoughtStyle.TEXT)
    }

    private fun checkConsecutiveLorebookSearches(style: ChainOfThoughtStyle) {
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
        showMessage(style) { MessageNode(messages = listOf(message)) }

        val action = composeRule.activity.getString(R.string.ex_agent_lorebook_search)
        val matches = composeRule.activity.getString(R.string.ex_agent_match_count, 3)
        val totals = composeRule.activity.getString(R.string.ex_agent_lorebook_search_result, 1, 2)
        val groupTitle = readGroupTitle(action, 2)
        val header = composeRule.onNodeWithText(groupTitle).assertIsDisplayed().assertHasClickAction()
        val firstTarget = "$book · 雪"
        val secondTarget = "$book · 湖"
        if (style == ChainOfThoughtStyle.TEXT) {
            summaryText(firstTarget).assertDoesNotExist()
            summaryText(secondTarget).assertDoesNotExist()
            summaryText(matches).assertDoesNotExist()
            summaryText(totals).assertDoesNotExist()
            header.performClick()
        }
        assertSummaryText(matches)
        assertSummaryText("雪山小径")
        composeRule.onNode(hasText(firstTarget) and hasText(matches) and hasText("雪山小径")).assertHasClickAction()
        assertSummaryText(totals)
        assertSummaryText("湖心岛")
        composeRule.onNode(hasText(secondTarget) and hasText(totals) and hasText("湖心岛")).assertHasClickAction()
        composeRule.onNodeWithText("$book /", substring = true, useUnmergedTree = true).assertDoesNotExist()

        openToolRow(firstTarget)
        assertDetailText(action)
        assertDetailText("$book / 雪山小径")
        composeRule.onNode(hasText("湖心岛", substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .assertDoesNotExist()
        dismissDetail()

        openToolRow(secondTarget)
        assertDetailText(action)
        assertDetailText(book)
        assertDetailText("湖")
        assertDetailText("$book / 湖心岛")
        composeRule.onNode(hasText("雪山小径", substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun cardKeepsFailedAndSingleReadsOutsideTheSuccessfulGroup() {
        checkReadGroupingBoundary(ChainOfThoughtStyle.CARD)
    }

    @Test
    fun collapsedTextCountsEveryReadAcrossTheGroupingBoundary() {
        checkReadGroupingBoundary(ChainOfThoughtStyle.TEXT)
    }

    private fun checkReadGroupingBoundary(style: ChainOfThoughtStyle) {
        val error = "Could not find the extension"
        val names = listOf("Canvas helper", "Sidebar helper", "Standalone helper")
        val reads = names.map { name -> completedTool("extension_get", """{"name":"$name"}""") }
        val failed = completedTool("extension_get", """{"error":"$error"}""")
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(reads[0], reads[1], failed, reads[2]),
        )
        showMessage(style) { MessageNode(messages = listOf(message)) }

        val activity = composeRule.activity
        val action = activity.getString(R.string.ex_agent_view_extension)
        val group = readGroupTitle(action, 2)
        summaryText(group).assertDoesNotExist()
        summaryText(names[0]).assertDoesNotExist()
        summaryText(names[1]).assertDoesNotExist()
        val expand = if (style == ChainOfThoughtStyle.CARD) {
            assertSummaryText(error)
            assertSummaryText(names[2])
            activity.getString(R.string.chain_of_thought_show_more_steps, 1)
        } else {
            summaryText(names[2]).assertDoesNotExist()
            activity.getString(R.string.chain_of_thought_summary_tools, 4)
        }
        composeRule.onNodeWithText(expand).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onAllNodesWithText(action, useUnmergedTree = true).assertCountEquals(2)
        composeRule.onNodeWithContentDescription(activity.getString(R.string.error_title_operation), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        val groupHeader = composeRule.onNodeWithText(group).performScrollTo().assertIsDisplayed().assertHasClickAction()
        if (style == ChainOfThoughtStyle.TEXT) {
            summaryText(names[0]).assertDoesNotExist()
            summaryText(names[1]).assertDoesNotExist()
            groupHeader.performClick()
        }
        assertSummaryText(names[0])
        assertSummaryText(names[1])
        groupHeader.performScrollTo().performClick()
        summaryText(names[0]).assertDoesNotExist()
        summaryText(names[1]).assertDoesNotExist()
    }

    @Test
    fun searchCardsShowQueriesAndAvailableResultSummaries() {
        val activity = composeRule.activity
        val query = """{"query":"sun"}"""
        showCompletedTools(
            completedTool("search_web", """{"items":[]}""", """{"query":"empty search"}"""),
            completedTool("conversation_search", "[{},{}]", query),
            completedTool("calendar_query", """{"events":[{},{},{}]}"""),
            completedTool("search_web", """{"answer":"answer without a result list"}""", query),
        )
        val web = activity.getString(R.string.tool_ui_search_web_default)
        val chat = activity.getString(R.string.tool_ui_conversation_search_default)
        val calendar = activity.getString(R.string.chat_message_tool_calendar_query)
        fun count(n: Int) = activity.getString(R.string.chat_message_tool_search_results_count, n)
        composeRule.onAllNodesWithText(web, useUnmergedTree = true).assertCountEquals(2)
        val emptyWeb = composeRule.onNode(hasText(web) and hasText("empty search") and hasText(count(0)))
        emptyWeb.performScrollTo().assertIsDisplayed().assertHasClickAction()
        assertSummaryText(count(0))
        assertToolCardTitle(chat)
        composeRule.onNode(hasText(chat) and hasText("sun") and hasText(count(2))).assertExists()
        assertSummaryText(count(2))
        assertToolCardTitle(calendar)
        assertSummaryText(count(3))
        val answer = hasText(web) and hasText("sun") and hasText("answer without a result list")
        composeRule.onNode(answer).performScrollTo().assertIsDisplayed().assertHasClickAction()
        assertSummaryText("answer without a result list")
        composeRule.onNode(answer and hasText(count(0))).assertDoesNotExist()
    }

    @Test
    fun editCardsUseReturnedActionsAndSettingsNeverExposeStructuredValues() {
        val activity = composeRule.activity
        val editResult = """{"replacements":7}"""
        showCompletedTools(
            completedTool("workspace_edit_file", editResult, """{"path":"doc.md"}"""),
            completedTool("lorebook_upsert_entry", """{"action":"created"}"""),
            completedTool("lorebook_upsert_entry", """{"action":"updated"}"""),
            completedTool("settings_get", """{"path":"/private","value":{"name":"hidden-name","token":"hidden-value"}}"""),
            completedTool("settings_get", """{"path":"/private","value":123456}"""),
            completedTool("settings_get", """{"path":"/assistants[id=private]/temperature","value":0.8123}"""),
        )
        val editTitle = activity.getString(R.string.tool_ui_edit_file_default)
        assertToolCardTitle(editTitle)
        assertSummaryText("doc.md")
        assertSummaryText(activity.getString(R.string.ex_agent_edit_hunk_count, 7))
        val book = activity.getString(R.string.ex_agent_path_lorebooks)
        assertToolCardTitle("$book · ${activity.getString(R.string.prompt_page_add_entry)}")
        assertToolCardTitle("$book · ${activity.getString(R.string.prompt_page_edit_entry)}")
        val settings = activity.getString(R.string.ex_agent_read_settings)
        assertToolCardTitle(readGroupTitle(settings, 3))
        val readAssistant = activity.getString(R.string.ex_agent_read_target, activity.getString(R.string.ex_agent_path_assistants))
        assertSummaryText(activity.getString(R.string.ex_agent_path_temperature))
        summaryText(readAssistant).assertDoesNotExist()
        for (privateText in listOf("private", "hidden-name", "hidden-value", "123456", "0.8123", "· object", "· number")) {
            composeRule.onNodeWithText(privateText, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        openToolCard(editTitle)
        assertDetailText(JsonInstantPretty.encodeToString(Json.parseToJsonElement(editResult)))
    }

    @Test
    fun everySettingsSectionAndEditableTextHasAnIdentifiablePreview() {
        val regex = AssistantRegex(Uuid.random(), name = "修正标点")
        val assistant = Assistant(name = "写作助手", regexes = listOf(regex))
        val quick = QuickMessage(title = "开场白", content = "旧词")
        val mode = PromptInjection.ModeInjection(name = "人称规则")
        val entry = PromptInjection.RegexInjection(name = "山谷气候")
        val book = Lorebook(name = "北境档案", entries = listOf(entry))
        val settings = Settings(
            assistants = listOf(assistant), modeInjections = listOf(mode),
            quickMessages = listOf(quick), lorebooks = listOf(book),
        )
        val prefix = "/assistants/[id=${assistant.id}]"
        val edits = listOf(
            "/titlePrompt", "/ocrPrompt", "/suggestionPrompt", "/translatePrompt",
            "$prefix/systemPrompt", "$prefix/compressPrompt", "$prefix/messageTemplate",
            "$prefix/regexes/[id=${regex.id}]/findRegex", "$prefix/regexes/[id=${regex.id}]/replaceString",
            "/quickMessages/[id=${quick.id}]/content", "/modeInjections/[id=${mode.id}]/content",
            "/lorebooks/[id=${book.id}]/entries/[id=${entry.id}]/content",
        )
        val paths = encodeSettingsJson(settings).keys.map { "/$it" } + edits + listOf(
            "/providers/0/apiKey", "/displaySetting/fontSizeRatio", "/networkSetting/proxyPassword",
        )
        fun context(name: String, result: String, input: String = "{}") = ToolUIContext(
            completedTool(name, result, input), Json.parseToJsonElement(input), Json.parseToJsonElement(result), false,
        )
        val reads = paths.map { context("settings_get", """{"path":"$it","value":{"token":"secret-marker"}}""") }
        val patches = paths.map {
            context("settings_patch", """{"diff":[{"path":"$it","op":"replace","afterSummary":"\"secret-marker\""}]}""")
        }
        val replacements = edits.map {
            context("settings_edit", """{"path":"$it","editCount":1}""",
                """{"path":"$it","edits":[{"oldText":"旧词","newText":"新词"}]}""")
        }
        val read = ToolUIRegistry.resolve("settings_get")
        val patch = ToolUIRegistry.resolve("settings_patch")
        val edit = ToolUIRegistry.resolve("settings_edit")
        val batch = context("settings_patch", paths.take(6).joinToString(",", """{"diff":[""", "]}") {
            """{"path":"$it","op":"replace","afterSummary":"true"}"""
        })
        val more = composeRule.activity.getString(R.string.ex_agent_more_changes, 2)
        val generic = composeRule.activity.getString(R.string.ex_agent_read_settings)
        val genericEdit = composeRule.activity.getString(R.string.ex_agent_edit_settings_text)
        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(LocalSettings provides settings) {
                    for (i in paths.indices) {
                        val title = read.title(reads[i])
                        val target = read.groupItemTitle(reads[i])
                        val row = requireNotNull(patch.compactEditPreview(patches[i])).changes.single().text
                        val labels = listOfNotNull(title, target?.primary, target?.secondary, row)
                        check(title != generic || !target?.primary.isNullOrBlank()) { paths[i] }
                        check(labels.none { "secret-marker" in it || "[id=" in it || "· object" in it }) { paths[i] }
                    }
                    for (i in edits.indices) {
                        val title = edit.title(replacements[i])
                        val preview = requireNotNull(edit.compactEditPreview(replacements[i]))
                        check(title != genericEdit || !preview.target.isNullOrBlank()) { edits[i] }
                        check(!preview.target.isNullOrBlank() && "[id=" !in preview.target.orEmpty()) { edits[i] }
                        check(preview.removedLine == "旧词" && preview.addedLine == "新词") { edits[i] }
                    }
                    val preview = requireNotNull(patch.compactEditPreview(batch))
                    check(preview.changes.size == 4 && preview.overflow == more)
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun globalPromptAndScriptShowSeparateNamesAndChanges() {
        val edit = """{"oldText":"旧标题","newText":"新标题"}"""
        showCompletedTools(
            completedTool("settings_edit", """{"path":"/titlePrompt","editCount":1}""",
                """{"path":"/titlePrompt","edits":[$edit]}"""),
            completedTool("extension_edit", """{"id":"status-hud","name":"状态面板","editCount":1}""",
                """{"id":"status-hud","edits":[{"oldText":"const n = 1;","newText":"const n = 2;"}]}"""),
        )
        val title = composeRule.activity.getString(R.string.setting_model_page_prompt_title)
        val prompt = composeRule.activity.getString(R.string.setting_model_page_prompt)
        val action = composeRule.activity.getString(R.string.ex_agent_edit_target, prompt)
        assertToolCardTitle(action)
        assertSummaryText(title)
        assertSummaryText("-旧标题")
        assertSummaryText("+新标题")
        val script = composeRule.activity.getString(R.string.ex_agent_edit_extension)
        assertToolCardTitle(script)
        assertSummaryText("状态面板")
        assertSummaryText("-const n = 1;")
        assertSummaryText("+const n = 2;")
    }

    @Test
    fun pendingPatchDistinguishesProvidersAndIdentifiesScriptBinding() {
        val tool = UIMessagePart.Tool(
            toolCallId = "pending-settings",
            toolName = "settings_patch",
            input = """{"operations":[
                {"op":"replace","path":"/providers/0/baseUrl","value":"https://user:private-pass@first.example/v1?token=secret-value"},
                {"op":"replace","path":"/providers/1/baseUrl","value":"https://second.example:8443/private-path?extra=private-query"},
                {"op":"add","path":"/assistants/0/enabledExtensionIds/-","value":"status-hud"}
            ]}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }
        val field = composeRule.activity.getString(R.string.ex_agent_path_base_url)
        assertSummaryText(composeRule.activity.getString(R.string.ex_agent_credential_destination))
        val labels = composeRule.onAllNodesWithText(field, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].single().text }
        for (index in 1..2) {
            check(labels.any { "#$index" in it }) { "Missing provider #$index in $labels" }
        }
        composeRule.onNodeWithText("status-hud", substring = true, useUnmergedTree = true).assertIsDisplayed()
        for (origin in listOf("https://first.example", "https://second.example:8443")) {
            composeRule.onNodeWithText(origin, substring = true, useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
        }
        for (hidden in listOf("private-pass", "secret-value", "private-path", "private-query")) {
            composeRule.onNodeWithText(hidden, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.chat_message_tool_approve))
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun pendingWorldbookPatchUsesSummaryRows() {
        val lighthouse = PromptInjection.RegexInjection(name = "北堤灯塔", injectDepth = 4, content = "旧灯塔正文")
        val pier = PromptInjection.RegexInjection(name = "晚渡码头", injectDepth = 5, content = "旧码头正文")
        val book = Lorebook(name = "沿岸见闻", entries = listOf(lighthouse, pier))
        val settings = Settings(
            lorebooks = listOf(book),
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val activity = composeRule.activity
        val depth = activity.getString(R.string.prompt_page_inject_depth)
        val content = activity.getString(R.string.ex_agent_path_content)
        val entries = listOf(Triple(lighthouse, 2, "灯火已亮"), Triple(pier, 3, "末班船靠岸"))
        val operations = entries.joinToString(",") { (entry, newDepth, newContent) ->
            val path = "/lorebooks/[id=${book.id}]/entries/[id=${entry.id}]"
            """{"op":"replace","path":"$path/injectDepth","value":$newDepth},
                {"op":"replace","path":"$path/content","value":"$newContent"}"""
        }
        val tool = UIMessagePart.Tool(
            toolCallId = "pending-lorebook-patch",
            toolName = "settings_patch",
            input = """{"operations":[$operations]}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD, settings = settings) { MessageNode(messages = listOf(message)) }

        composeRule.onAllNodes(
            hasText(lighthouse.name, substring = true) or hasText(pier.name, substring = true), useUnmergedTree = true,
        ).assertCountEquals(4)
        val expectedLines = buildList {
            for ((entry, newDepth, newContent) in entries) {
                add("${entry.name} · $depth" to newDepth.toString())
                add("${entry.name} · $content" to newContent)
            }
        }
        assertPatchRows(expectedLines)
        for ((entry, newDepth, newContent) in entries) {
            for ((field, value, oldValue) in listOf(
                Triple(depth, newDepth.toString(), entry.injectDepth.toString()),
                Triple(content, newContent, entry.content),
            )) {
                val label = "${entry.name} · $field"
                assertSummaryText(label)
                assertSummaryText(value)
                val target = textLayout(label).layoutInput.text
                val span = target.spanStyles.single()
                assertEquals(entry.name, target.text.substring(span.start, span.end))
                assertEquals(FontWeight.Medium, span.item.fontWeight)
                val valueLayout = textLayout(value).layoutInput
                assertEquals(FontWeight.SemiBold, valueLayout.style.fontWeight)
                check(oldValue !in valueLayout.text.text && valueLayout.text.spanStyles.none {
                    it.item.textDecoration?.contains(TextDecoration.LineThrough) == true
                }) { "Found an old value in ${valueLayout.text}" }
            }
        }
        composeRule.onNodeWithText(activity.getString(R.string.ex_agent_edit_op_replace), useUnmergedTree = true)
            .assertDoesNotExist()
        for (action in listOf(R.string.chat_message_tool_approve, R.string.chat_message_tool_deny)) {
            composeRule.onNodeWithContentDescription(activity.getString(action))
                .performScrollTo().assertIsDisplayed().assertHasClickAction()
        }
    }

    @Test
    fun pendingPatchesKeepIndependentApprovalButtonsInTextStyle() {
        val operations = listOf("Title replacement", "OCR replacement")
        val tools = listOf("titlePrompt", "ocrPrompt").zip(operations).mapIndexed { index, (field, value) ->
            UIMessagePart.Tool(
                toolCallId = "approve-$index",
                toolName = "settings_patch",
                input = """{"operations":[{"op":"replace","path":"/$field","value":"$value"}]}""",
                approvalState = ToolApprovalState.Pending(),
            )
        }
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = tools)
        val approvals = mutableListOf<Triple<String, Boolean, String>>()
        showMessage(ChainOfThoughtStyle.TEXT, onToolApproval = { id, approved, reason ->
            approvals += Triple(id, approved, reason)
        }) { MessageNode(messages = listOf(message)) }

        val activity = composeRule.activity
        val action = activity.getString(R.string.ex_agent_edit_target, activity.getString(R.string.setting_model_page_prompt))
        val titles = composeRule.onAllNodesWithText(action)
        titles.assertCountEquals(2)
        val approve = composeRule.onAllNodes(hasContentDescription(activity.getString(R.string.chat_message_tool_approve)))
        val deny = composeRule.onAllNodes(hasContentDescription(activity.getString(R.string.chat_message_tool_deny)))
        approve.assertCountEquals(2)
        deny.assertCountEquals(2)
        for (index in tools.indices) {
            assertSummaryText(operations[index])
            approve[index].performScrollTo().assertIsDisplayed().assertHasClickAction()
            deny[index].performScrollTo().assertIsDisplayed().assertHasClickAction()
        }

        titles[0].performScrollTo().performClick()
        assertDetailText(action)
        assertDetailText(operations[0])
        composeRule.onNode(hasText(operations[1]) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .assertDoesNotExist()
        dismissDetail()
        deny[0].performScrollTo().performClick()
        composeRule.onNodeWithText(activity.getString(R.string.chat_message_tool_deny_dialog_title)).assertIsDisplayed()
        dismissDetail()
        composeRule.runOnIdle { assertEquals(emptyList<Triple<String, Boolean, String>>(), approvals) }

        approve[1].performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(listOf(Triple(tools[1].toolCallId, true, "")), approvals) }
    }

    @Test
    fun truncatedPatchShowsTargetsAndCountWithoutClaimingValues() {
        val operations = (0 until 6).joinToString(",") {
            """{"op":"replace","path":"/modeInjections/$it/priority","value":123456}"""
        }
        showCompletedTools(
            completedTool("settings_patch", """{"snapshotId":"abc12345","truncated":true}""", """{"operations":[$operations]}"""),
        )
        val activity = composeRule.activity
        composeRule.onNodeWithText(patchTitle(R.string.ex_agent_path_mode_injections, 6)).assertIsDisplayed()
        assertSummaryText(activity.getString(R.string.ex_agent_more_changes, 2))
        val field = activity.getString(R.string.prompt_page_priority_label)
        composeRule.onAllNodesWithText(field, substring = true, useUnmergedTree = true).assertCountEquals(4)
        for (value in listOf("123456", "→", activity.getString(R.string.ex_agent_patch_unchanged))) {
            composeRule.onNodeWithText(value, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun shiftedPatchIndexDoesNotClaimUnchanged() {
        showCompletedTools(
            completedTool("settings_patch", """{"diff":[
                {"op":"remove","path":"/modeInjections/0","beforeSummary":"Object (3 fields)","afterSummary":"Object (3 fields)"},
                {"op":"replace","path":"/modeInjections/0/priority","beforeSummary":"10","afterSummary":"10"}
            ]}"""),
        )
        val unchanged = composeRule.activity.getString(R.string.ex_agent_patch_unchanged)
        composeRule.onNodeWithText(unchanged, substring = true, useUnmergedTree = true).assertDoesNotExist()
        openToolCard(patchTitle(R.string.ex_agent_path_mode_injections, 2))
        composeRule.onNodeWithText(unchanged, substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun batchPatchShowsFourModeContentAndPriorityChanges() {
        val rain = PromptInjection.ModeInjection(name = "夜雨试写")
        val mist = PromptInjection.ModeInjection(name = "晨雾试写")
        val settings = Settings(
            modeInjections = listOf(rain, mist),
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        fun changes(mode: PromptInjection.ModeInjection, before: String, after: String, priority: Int): String {
            val path = "/modeInjections/[id=${mode.id}]"
            return """{"op":"replace","path":"$path/content","beforeSummary":"\"$before\"","afterSummary":"\"$after\""},
                {"op":"replace","path":"$path/priority","beforeSummary":"10","afterSummary":"$priority"}"""
        }
        val rainChanges = changes(rain, "窗外小雨", "雨打窗棂", 20)
        val mistChanges = changes(mist, "林间薄雾", "薄雾漫过松林", 30)
        val patch = completedTool("settings_patch", """{"diff":[$rainChanges,$mistChanges]}""")
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(patch))
        showMessage(ChainOfThoughtStyle.CARD, settings = settings) { MessageNode(messages = listOf(message)) }

        val content = composeRule.activity.getString(R.string.ex_agent_path_content)
        val priority = composeRule.activity.getString(R.string.prompt_page_priority_label)
        composeRule.onNodeWithText(patchTitle(R.string.ex_agent_path_mode_injections, 4)).assertIsDisplayed()
        val rows = listOf(
            "${rain.name} · $content" to "窗外小雨\u2002雨打窗棂",
            "${rain.name} · $priority" to "10\u200220",
            "${mist.name} · $content" to "林间薄雾\u2002薄雾漫过松林",
            "${mist.name} · $priority" to "10\u200230",
        )
        assertPatchRows(rows)
        for (line in rows.flatMap { (target, value) -> listOf(target, value) }) {
            assertSummaryText(line)
            val layout = textLayout(line)
            assertEquals(1, layout.lineCount)
            assertEquals(line.length, layout.getLineEnd(0, visibleEnd = true))
        }
    }

    @Test
    fun sameNamePatchTargetsKeepInterleavedRepeatedPathsAndArrowsInsideValues() {
        val modes = List(2) { PromptInjection.ModeInjection(name = "同名 · 试写") }
        val settings = Settings(
            modeInjections = modes,
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val diffs = List(4) { index ->
            val path = "/modeInjections/[id=${modes[index % 2].id}]/content"
            """{"op":"replace","path":"$path","beforeSummary":"\"甲 → $index\"","afterSummary":"\"乙 → $index\""}"""
        }
        val patch = completedTool("settings_patch", """{"diff":[${diffs.joinToString(",")}]}""")
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(patch))
        showMessage(ChainOfThoughtStyle.CARD, settings = settings) { MessageNode(messages = listOf(message)) }
        val name = modes.first().name
        val content = composeRule.activity.getString(R.string.ex_agent_path_content)
        val target = "$name · $content"
        val lines = diffs.indices.map { "甲 → $it\u2002乙 → $it" }
        val targets = composeRule.onAllNodesWithText(target, useUnmergedTree = true)
        targets.assertCountEquals(4)
        assertPatchRows(lines.map { target to it })
        for ((index, line) in lines.withIndex()) {
            assertSummaryText(line)
            val targetLayouts = mutableListOf<TextLayoutResult>()
            targets[index].performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(targetLayouts) }
            val titleSpan = targetLayouts.single().layoutInput.text.spanStyles.single()
            assertEquals(name, target.substring(titleSpan.start, titleSpan.end))
            val spans = textLayout(line).layoutInput.text.spanStyles
            assertEquals(listOf("甲 → $index", "乙 → $index"), spans.map { line.substring(it.start, it.end) })
            assertEquals(TextDecoration.LineThrough, spans[0].item.textDecoration)
            assertNull(spans[1].item.textDecoration)
            assertEquals(FontWeight.SemiBold, spans[1].item.fontWeight)
        }
    }

    @Test
    fun patchHidesValuesForEmptyBeforeAndSensitivePaths() {
        showCompletedTools(
            completedTool("settings_patch", """{"diff":[
                {"op":"replace","path":"/titlePrompt","beforeSummary":"","afterSummary":"\"hidden-prompt\""},
                {"op":"replace","path":"/providers/0/apiKey","beforeSummary":"\"hidden-old\"","afterSummary":"\"hidden-new\""}
            ]}"""),
        )
        val activity = composeRule.activity
        val prompt = activity.getString(R.string.setting_model_page_prompt)
        val providers = activity.getString(R.string.ex_agent_path_providers)
        val categories = ListFormatter.getInstance(activity.resources.configuration.locales[0]).format(listOf(prompt, providers))
        val title = activity.getString(R.string.ex_agent_change_target_count, categories, 2)
        assertToolCardTitle(title)
        assertSummaryText("${activity.getString(R.string.setting_model_page_prompt_title)} · $prompt")
        composeRule.onNode(hasText(providers, substring = true) and !hasText(title), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("hidden-", substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("→", substring = true, useUnmergedTree = true).assertDoesNotExist()
        openToolCard(title)
        composeRule.onNode(hasText("hidden-", substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun batchPatchShowsLatePromptChangesInChatAndFullDiffsInDetails() {
        val context = """
            以当前场景为起点，通过人物的动作和感官描写推动叙事。
            延续已经建立的人物关系和背景，遵守前文给出的世界规则。
            人物做决定时应有清楚的动机，并为决定承担合理的后果。
            每段对话都应符合说话者的性格、经历和当时的处境。
            环境细节随人物的观察自然出现，避免集中罗列背景设定。
            让视角人物先观察，再根据信息判断眼前发生的事情。
            保留没有解释的线索，等人物有机会核实后再揭示答案。
            新人物出场时，先用一个具体动作交代身份或态度。
            描写地点时交代可见的出口和场景中值得注意的物件。
            通过段落长短调整节奏，在行动之间保留适当的停顿。
            转入下一幕之前确认人物的位置、目标和随身物品。
            对后续有影响的承诺或约定，应在场景结束前落定。
        """.trimIndent()
        val replacements = listOf(
            "用旁白交代动机" to "用对话揭示动机",
            "先写村口木桥" to "先写牧场晨钟",
            "旁观者视角" to "主角第一人称",
            "收尾概括战况" to "收尾留下线索",
        )
        val oldEnding = "以一句总结结束本幕"
        val newEnding = "以人物的下一个行动收束本幕"
        fun prompt(change: String, ending: String) = "$context\n$change\n记录本幕的结果。\n$ending"

        val novel = Assistant(name = "小说", systemPrompt = prompt(replacements[0].first, oldEnding))
        val ranch = Assistant(name = "异世界奶牛娘", systemPrompt = prompt(replacements[1].first, oldEnding))
        val viewpoint = PromptInjection.ModeInjection(name = "叙事视角", content = prompt(replacements[2].first, oldEnding))
        val pacing = PromptInjection.ModeInjection(name = "章节节奏", content = prompt(replacements[3].first, oldEnding))
        val settings = Settings(
            init = false,
            assistants = listOf(novel, ranch),
            modeInjections = listOf(viewpoint, pacing),
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val paths = listOf(
            "/assistants/[id=${novel.id}]/systemPrompt",
            "/assistants/[id=${ranch.id}]/systemPrompt",
            "/modeInjections/[id=${viewpoint.id}]/content",
            "/modeInjections/[id=${pacing.id}]/content",
        )
        val operations = paths.zip(replacements) { path, (_, after) ->
            SettingsPatchOperation("replace", path, JsonPrimitive(prompt(after, newEnding)))
        }
        val result = SettingsPathEngine.applyPatch(settings, operations, false)
        val snapshot = "d571bf30-b507-4f66-98c8-d23193250071"
        val resultJson = buildJsonObject {
            put("snapshotId", snapshot)
            put("summary", "调整写作助手和模式的叙事规则")
            put("diff", JsonInstant.encodeToJsonElement(result.diff))
        }.toString()
        val input = buildJsonObject { put("operations", JsonInstant.encodeToJsonElement(operations)) }.toString()
        val tool = completedTool("settings_patch", resultJson, input).copy(
            output = listOf(UIMessagePart.Text(resultJson, metadata = result.patchDisplayMetadata())),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD, settings = result.settings) { MessageNode(messages = listOf(message)) }

        val activity = composeRule.activity
        val categories = listOf(R.string.ex_agent_path_assistants, R.string.ex_agent_path_mode_injections)
            .map { activity.getString(it) }
        val label = ListFormatter.getInstance(activity.resources.configuration.locales[0]).format(categories)
        val title = activity.getString(R.string.ex_agent_change_target_count, label, 4)
        val restore = activity.getString(R.string.ex_agent_open_restore)
        assertToolCardTitle(title)
        for ((before, after) in replacements) {
            for (value in listOf(before, after)) {
                composeRule.onNodeWithText(value, substring = true, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            }
        }
        for (hidden in context.lines() + listOf(oldEnding, newEnding, "@@", snapshot.take(8), restore)) {
            composeRule.onNodeWithText(hidden, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        composeRule.onNodeWithText("…", useUnmergedTree = true).assertDoesNotExist()

        openToolCard(title)
        val dialog = hasAnyAncestor(isDialog())
        val changedLines = replacements.flatMap { (before, after) -> listOf("-$before", "+$after") }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            changedLines.all { line ->
                composeRule.onAllNodes(hasText(line) and dialog, useUnmergedTree = true).fetchSemanticsNodes().size == 1
            }
        }
        for (line in changedLines) {
            composeRule.onNode(hasText(line) and dialog, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
        for (line in listOf("-$oldEnding", "+$newEnding")) {
            composeRule.onAllNodes(hasText(line) and dialog, useUnmergedTree = true).assertCountEquals(4)
        }
        val firstContext = hasText(context.lineSequence().first(), substring = true) and dialog
        composeRule.onNode(firstContext, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onAllNodes(hasText("展开省略的", substring = true) and dialog)[0]
            .performScrollTo().performClick()
        composeRule.onNode(firstContext, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("收起未变更上下文") and dialog).performScrollTo().performClick()
        composeRule.onNode(firstContext, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNode(hasText(title) and dialog, useUnmergedTree = true).assertExists()
        composeRule.onNode(hasText(snapshot.take(8)) and dialog, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText(restore) and dialog).assertHasClickAction()
        composeRule.onNode(hasText("…") and dialog, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun legacyPatchWithIncompleteSummariesShowsTargetsWithoutGuessingValues() {
        val viewpoint = PromptInjection.ModeInjection(name = "叙事视角")
        val pacing = PromptInjection.ModeInjection(name = "章节节奏")
        val settings = Settings(
            modeInjections = listOf(viewpoint, pacing),
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val viewpointPath = "/modeInjections/[id=${viewpoint.id}]/content"
        val pacingPath = "/modeInjections/[id=${pacing.id}]/content"
        val prefix = "人物只能根据已经观察到的情况行动，并用对话交代自己的判断。\n".repeat(8)
        val cutSummary = JsonPrimitive(prefix).toString().take(160)
        val requestedViewpoint = "改用主角第一人称"
        val requestedPacing = "将线索留到下一幕"
        val input = """{"operations":[
            {"op":"replace","path":"$viewpointPath","value":${JsonPrimitive(prefix + requestedViewpoint)}},
            {"op":"replace","path":"$pacingPath","value":${JsonPrimitive(requestedPacing)}}
        ]}"""
        val result = """{"diff":[
            {"op":"replace","path":"$viewpointPath","beforeSummary":${JsonPrimitive(cutSummary)},"afterSummary":${JsonPrimitive(cutSummary)}},
            {"op":"replace","path":"$pacingPath","beforeSummary":${JsonPrimitive(cutSummary)}}
        ]}"""
        val tool = completedTool("settings_patch", result, input)
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD, settings = settings) { MessageNode(messages = listOf(message)) }

        val activity = composeRule.activity
        val field = activity.getString(R.string.ex_agent_path_content)
        val unchanged = activity.getString(R.string.ex_agent_patch_unchanged)
        val targets = listOf("${viewpoint.name} · $field", "${pacing.name} · $field")
        val title = patchTitle(R.string.ex_agent_path_mode_injections, 2)
        val hidden = listOf(unchanged, requestedViewpoint, requestedPacing, prefix.lineSequence().first(), "@@")
        for (target in targets) {
            assertSummaryText(target)
        }
        for (value in hidden) {
            composeRule.onNodeWithText(value, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        composeRule.onNodeWithText("…", useUnmergedTree = true).assertDoesNotExist()

        openToolCard(title)
        val dialog = hasAnyAncestor(isDialog())
        for (target in targets) {
            composeRule.onNode(hasText(target) and dialog, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
        for (value in hidden) {
            composeRule.onNode(hasText(value, substring = true) and dialog, useUnmergedTree = true).assertDoesNotExist()
        }
        for (ellipsis in listOf("…", "-…", "+…")) {
            composeRule.onNode(hasText(ellipsis) and dialog, useUnmergedTree = true).assertDoesNotExist()
        }
        composeRule.onAllNodes(hasText("此记录未保留完整对比内容") and dialog, useUnmergedTree = true)
            .assertCountEquals(2)
    }

    @Test
    fun batchPatchShowsAllFourTargetsAndReadableModelChangesInDetails() {
        val assistants = listOf(Assistant(name = "小说"), Assistant(name = "异世界奶牛娘"))
        val old = Model(modelId = "gemini-4-neon-preview")
        val new = Model(modelId = "gemini-4-carbon-preview")
        val settings = Settings(
            assistants = assistants,
            providers = listOf(ProviderSetting.OpenAI(models = listOf(old, new))),
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val diffs = assistants.joinToString(",") {
            val path = "/assistants/[id=${it.id}]"
            """{"op":"replace","path":"$path/chatModelId","beforeSummary":"\"${old.id}\"","afterSummary":"\"${new.id}\""},
                {"op":"replace","path":"$path/reasoningLevel","beforeSummary":"\"medium\"","afterSummary":"\"medium\""}"""
        }
        val read = completedTool(
            "settings_get",
            """{"path":"/assistants/[id=${assistants.first().id}]/chatModelId","value":"${old.id}","length":36}""",
        )
        val patch = completedTool("settings_patch", """{"diff":[$diffs]}""")
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(read, patch))
        showMessage(ChainOfThoughtStyle.CARD, settings = settings, modifier = Modifier.widthIn(max = 360.dp)) {
            MessageNode(messages = listOf(message))
        }
        val activity = composeRule.activity
        val model = activity.getString(R.string.ex_agent_path_chat_model_id)
        val reasoning = activity.getString(R.string.ex_agent_path_reasoning_level)
        val unchanged = activity.getString(R.string.ex_agent_patch_unchanged)
        val readAssistant = activity.getString(R.string.ex_agent_read_target, activity.getString(R.string.ex_agent_path_assistants))
        assertToolCardTitle(readAssistant)
        composeRule.onNode(hasText(readAssistant) and hasText("小说 · $model")).performScrollTo().assertIsDisplayed()
        val modelLine = "${old.modelId}\u2002${new.modelId}"
        val title = patchTitle(R.string.ex_agent_path_assistants, 4)
        val patchScope = hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText(title)))
        assertPatchRows(
            assistants.flatMap { listOf("${it.name} · $model" to modelLine, "${it.name} · $reasoning" to unchanged) },
            scope = patchScope,
        )
        val modelRows = composeRule.onAllNodesWithText(modelLine, useUnmergedTree = true)
        modelRows.assertCountEquals(2)
        for (assistant in assistants) {
            assertSummaryText("${assistant.name} · $reasoning")
        }
        for (index in assistants.indices) {
            val layouts = mutableListOf<TextLayoutResult>()
            modelRows[index].performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            val lastLine = layout.lineCount - 1
            check(layout.lineCount <= 2 && !layout.isLineEllipsized(lastLine) &&
                layout.getLineEnd(lastLine, visibleEnd = true) == modelLine.length
            ) {
                "$modelLine: ${layout.size}, ${layout.lineCount} lines, max=${layout.layoutInput.maxLines}, " +
                    "end=${layout.getLineEnd(lastLine, visibleEnd = true)}, ellipsis=${layout.isLineEllipsized(lastLine)}"
            }
        }
        for (id in listOf(old.id, new.id)) {
            composeRule.onNodeWithText(id.toString(), substring = true).assertDoesNotExist()
        }
        openToolCard(title)
        for (target in assistants.flatMap { listOf("${it.name} · $model", "${it.name} · $reasoning") }) {
            composeRule.onNode(hasText(target) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
        }
        val modelLines = listOf("-${old.modelId}", "+${new.modelId}")
        val dialog = hasAnyAncestor(isDialog())
        composeRule.waitUntil(timeoutMillis = 5_000) {
            modelLines.all { line ->
                composeRule.onAllNodes(hasText(line) and dialog, useUnmergedTree = true).fetchSemanticsNodes().size == 2
            }
        }
        for (value in modelLines + listOf(activity.getString(R.string.reasoning_medium), unchanged)) {
            composeRule.onAllNodes(hasText(value) and dialog, useUnmergedTree = true)
                .assertCountEquals(2)
        }
        composeRule.onNodeWithText("→", substring = true, useUnmergedTree = true).assertDoesNotExist()
        val raw = activity.getString(R.string.ex_agent_redacted_arguments)
        composeRule.onNodeWithText(raw).assertDoesNotExist()
        composeRule.onNodeWithText(activity.getString(R.string.ex_agent_edit_raw_details)).performScrollTo().performClick()
        composeRule.onNodeWithText(raw).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun groupedModeReadsNameTheCategoryOnceAndKeepTheField() {
        val mode = PromptInjection.ModeInjection(name = "晨雾试写")
        val settings = Settings(
            modeInjections = listOf(mode),
            displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
        )
        val path = "/modeInjections/[id=${mode.id}]"
        val parts = listOf(
            completedTool("settings_get", """{"path":"$path","value":{"name":"晨雾试写"}}"""),
            completedTool("settings_get", """{"path":"$path/priority","value":10}"""),
        )
        showMessage(ChainOfThoughtStyle.CARD, settings = settings) {
            MessageNode(messages = listOf(UIMessage(role = MessageRole.ASSISTANT, parts = parts)))
        }
        val activity = composeRule.activity
        val action = activity.getString(R.string.ex_agent_read_target, activity.getString(R.string.ex_agent_path_mode_injections))
        val field = activity.getString(R.string.prompt_page_priority_label)
        assertToolCardTitle(readGroupTitle(action, 2))
        assertSummaryText(mode.name)
        assertSummaryText("${mode.name} · $field")
        assertSummaryText("10")
        openToolRow("${mode.name} · $field")
        assertDetailText(action)
        assertDetailText("${mode.name} · $field")
    }

    @Test
    fun largeReadGroupPreviewsFourItemsAndOpensTheLastReadOnDemand() {
        val reads = (1..6).map { index ->
            val id = "a180e100-2222-4b00-8b00-00000000000$index"
            val path = "/lorebooks/[id=$id]"
            completedTool(
                "settings_get",
                """{"path":"$path","value":{"id":"$id","name":"测试书$index","entries":[]}}""",
                """{"path":"$path"}""",
            )
        }
        showCompletedTools(*reads.toTypedArray())
        val action = composeRule.activity.getString(R.string.ex_agent_read_lorebook)
        assertToolCardTitle(readGroupTitle(action, 6))
        assertSummaryText("测试书4")
        summaryText("测试书5").assertDoesNotExist()
        val more = composeRule.activity.getString(R.string.chain_of_thought_show_more_steps, 2)
        composeRule.onNodeWithText(more).performScrollTo().performClick()
        assertSummaryText("测试书5")
        openToolRow("测试书6")
        assertDetailText(action)
        assertDetailText("测试书6")
    }

    @Test
    fun consecutiveReadsUseHistoricalLorebookNamesInsteadOfTypesOrIds() {
        val id = "a180e100-2222-4b00-8b00-000000000000"
        fun book(path: String, name: String) = completedTool(
            "settings_get",
            """{"path":"$path","value":{"id":"$id","name":"$name","entries":[],"description":"hidden-description"}}""",
            """{"path":"$path"}""",
        )
        showCompletedTools(
            book("/lorebooks/[id=$id]", "生态｜真实活人感"),
            book("/lorebooks[id=$id]", "第二版"),
        )
        val action = composeRule.activity.getString(R.string.ex_agent_read_lorebook)
        assertToolCardTitle(readGroupTitle(action, 2))
        assertSummaryText("生态｜真实活人感")
        assertSummaryText("第二版")
        for (text in listOf(id, "hidden-description", "· object")) {
            composeRule.onNodeWithText(text, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        openToolRow("第二版")
        assertDetailText(action)
        composeRule.onAllNodes(hasText("第二版", substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .assertCountEquals(1)
        composeRule.onNodeWithText(id, substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("hidden-description", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.ex_agent_edit_raw_details))
            .performScrollTo().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.ex_agent_redacted_arguments))
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun allReportedMatchesFitEvenWhenTheTextHasAnotherPage() {
        showCompletedTools(
            completedTool(
                "extension_get",
                """{"name":"雾港时钟","source":{"length":8,"hasMore":true,"hits":[{"offset":0,"text":"hourhour","matchOffsets":[0,4]}]}}""",
                """{"query":"hour"}""",
            ),
        )
        val action = composeRule.activity.getString(R.string.ex_agent_view_extension)
        assertSummaryText("雾港时钟")
        openToolCard(action)
        assertDetailText(action)
        assertDetailText("雾港时钟")
        composeRule.onNode(hasText("hourhour") and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("还有更多匹配未显示", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun metadataOnlySkillReadDoesNotClaimAQueryMiss() {
        showCompletedTools(
            completedTool(
                "skill_get",
                """{"name":"mist-check","content":{"length":120,"offset":0,"hasMore":true,"text":""}}""",
                """{"name":"mist-check","limit":0,"query":"渡口"}""",
            ),
        )
        val action = composeRule.activity.getString(R.string.ex_agent_view_skill)
        assertSummaryText("mist-check")
        openToolCard(action)
        assertDetailText(action)
        assertDetailText("mist-check")
        composeRule.onNodeWithText("本次仅读取技能元信息", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("未找到匹配", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun safeReadExcerptsReplaceBareLengths() {
        val lorebookText = "暖黄灯"
        val script = "const glow = true;"
        val skillText = "沿北堤行走"
        val hiddenScript = "renderPrivateHarborNotes()"
        val path = "/lorebooks/[id=harbor]/entries/[id=lighthouse]/content"
        showCompletedTools(
            completedTool("settings_get", """{"path":"$path","value":"$lorebookText","length":${lorebookText.length}}"""),
            completedTool("extension_get", """{"name":"港口面板","source":{"text":"$script","length":${script.length}}}"""),
            completedTool("skill_get", """{"name":"travel","content":{"text":"$skillText","length":${skillText.length}}}"""),
            completedTool(
                "extension_get",
                """{"name":"私有面板","redacted":true,"source":{"text":"$hiddenScript","length":${hiddenScript.length}}}""",
            ),
        )
        val activity = composeRule.activity
        for (excerpt in listOf(lorebookText, script, skillText)) {
            assertSummaryText(excerpt)
            val length = activity.getString(R.string.ex_agent_character_count, excerpt.length)
            composeRule.onNodeWithText(length, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        assertSummaryText("私有面板")
        assertSummaryText(activity.getString(R.string.ex_agent_character_count, hiddenScript.length))
        composeRule.onNodeWithText(hiddenScript, substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun pagedScriptAndSkillReadsKeepNamesAlongsideResults() {
        val activity = composeRule.activity
        showCompletedTools(
            completedTool("extension_get", """{"id":"old-script-id","manifest":{"name":"旧版面板"},"source":{"length":128}}"""),
            completedTool("extension_get", """{"id":"script-id","name":"状态面板","source":{"hits":[{"matchOffsets":[2]}]}}""", """{"query":"render"}"""),
            completedTool("skill_get", """{"name":"travel","relativePath":"notes.md","content":{"hits":[{"matchOffsets":[3,5]}]}}""", """{"query":"山"}"""),
        )
        val script = activity.getString(R.string.ex_agent_view_extension)
        val skill = activity.getString(R.string.ex_agent_view_skill)
        assertToolCardTitle(readGroupTitle(script, 2))
        assertSummaryText("旧版面板")
        assertSummaryText(activity.getString(R.string.ex_agent_character_count, 128))
        assertSummaryText("状态面板")
        assertSummaryText("render")
        assertSummaryText(activity.getString(R.string.ex_agent_match_count, 1))
        assertToolCardTitle(skill)
        assertSummaryText("travel/notes.md")
        assertSummaryText("山")
        assertSummaryText(activity.getString(R.string.ex_agent_match_count, 2))
    }

    @Test
    fun longScriptTargetCanWrapWhileQueryAndMatchCountStayVisible() {
        val name = "通用小说积木面板 (Universal HUD)"
        val query = "渲染角色状态与场景信息面板"
        val read = completedTool(
            "extension_get",
            """{"id":"universal-hud","name":"$name","source":{"hits":[{"matchOffsets":[2,18,40]}]}}""",
            """{"query":"$query"}""",
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(read))
        showMessage(ChainOfThoughtStyle.CARD, modifier = Modifier.widthIn(max = 240.dp)) {
            MessageNode(messages = listOf(message))
        }
        val action = composeRule.activity.getString(R.string.ex_agent_view_extension)
        val matches = composeRule.activity.getString(R.string.ex_agent_match_count, 3)
        assertToolCardTitle(action)
        assertSummaryText(name)
        val layout = textLayout(name)
        assertEquals(2, layout.lineCount)
        assertSummaryText(query)
        assertSummaryText(matches)
    }

    @Test
    fun readToolsShowNativeSummariesAndRedactScrapeCredentials() {
        val activity = composeRule.activity
        showCompletedTools(
            completedTool("workspace_read_file",
                """{"text":"report preview\nAPI_KEY=sample-file-key"}""", """{"path":"/workspace/docs/report.md"}"""),
            completedTool("scrape_web", """{"urls":[{"url":"https://user:sample-password@example.org/report?token=sample-token"}]}"""),
            completedTool("recent_chats", """[{"title":"Recent chat title","content":"hidden-message"}]"""),
            completedTool("get_screen_time", """{"total_minutes":90,"apps":[{"app_name":"Timer","total_minutes":15}]}"""),
            completedTool("server__lookup", """{"name":"hidden-name"}"""),
        )
        assertToolCardTitle(activity.getString(R.string.tool_ui_read_file_default))
        assertSummaryText("/workspace/docs/report.md")
        assertSummaryText("report preview\nAPI_KEY=[REDACTED]")
        assertToolCardTitle(activity.getString(R.string.chat_message_tool_scrape_web))
        composeRule.onNodeWithText("example.org/report", substring = true, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        assertToolCardTitle(activity.getString(R.string.chat_message_tool_recent_chats))
        assertSummaryText("Recent chat title")
        assertToolCardTitle(activity.getString(R.string.chat_message_tool_screen_time))
        assertSummaryText("1h 30m")
        assertSummaryText("Timer")
        assertToolCardTitle(activity.getString(R.string.chat_message_tool_call_title))
        assertSummaryText("lookup")
        for (text in listOf("sample-file-key", "sample-password", "sample-token", "hidden-", "server__")) {
            composeRule.onNodeWithText(text, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun namedActionsKeepReadableTargetsAndHidePrivateInputs() {
        val activity = composeRule.activity
        showCompletedTools(
            completedTool("use_skill", "{}", """{"name":"travel","path":"private/notes.md"}"""),
            completedTool("save_skill", "{}", """{"name":"travel","content":"private"}"""),
            completedTool(MemoryToolNames.APPEND, "{}", """{"path":"notes/story.md","text":"private"}"""),
            completedTool("calendar_create", "{}", """{"title":"周会","description":"private"}"""),
            completedTool("chart_display", "{}", """{"title":"趋势","values":["private"]}"""),
        )
        assertToolCardTitle(activity.getString(R.string.tool_ui_use_skill_default))
        assertSummaryText("travel/notes.md")
        assertToolCardTitle(activity.getString(R.string.tool_ui_save_skill_default))
        assertSummaryText("travel")
        assertToolCardTitle(activity.getString(R.string.chat_message_tool_edit_memory))
        assertSummaryText("notes/story.md")
        assertToolCardTitle(activity.getString(R.string.tool_ui_calendar_create_default))
        assertSummaryText("周会")
        assertToolCardTitle(activity.getString(R.string.chat_message_tool_chart_display))
        assertSummaryText("趋势")
        composeRule.onNodeWithText("private", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun pendingToolsKeepServerAndExtensionNamesForIdenticalActions() {
        val servers = listOf("prod", "test").map { server ->
            McpServerConfig.StreamableHTTPServer(
                commonOptions = McpCommonOptions(
                    name = server,
                    tools = listOf(McpTool(name = "delete", title = "Shared title")),
                ),
            )
        }
        val names = listOf("mcp__prod__delete", "mcp__test__delete", "mcp__removed__delete", "ext__local__delete")
        val tools = names.map { name ->
            UIMessagePart.Tool(
                toolCallId = name,
                toolName = name,
                input = "{}",
                approvalState = ToolApprovalState.Pending(),
            )
        }
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = tools)
        showMessage(
            style = ChainOfThoughtStyle.CARD,
            settings = Settings(
                displaySetting = DisplaySetting(chainOfThoughtStyle = ChainOfThoughtStyle.CARD),
                mcpServers = servers,
            ),
        ) { MessageNode(messages = listOf(message)) }
        val activity = composeRule.activity
        val action = activity.getString(R.string.chat_message_tool_call_title)
        composeRule.onAllNodesWithText(action, useUnmergedTree = true).assertCountEquals(names.size)
        val approve = composeRule.onAllNodes(hasContentDescription(activity.getString(R.string.chat_message_tool_approve)))
        val deny = composeRule.onAllNodes(hasContentDescription(activity.getString(R.string.chat_message_tool_deny)))
        approve.assertCountEquals(names.size)
        deny.assertCountEquals(names.size)
        for (name in names) {
            assertSummaryText(name)
        }
        composeRule.onNodeWithText("Shared title", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun pendingMcpToolKeepsFullIdentityWhenTextRowIsNarrow() {
        checkPendingDynamicToolIdentity("mcp__production__delete_permanently_without_backup")
    }

    @Test
    fun pendingExtensionToolKeepsFullIdentityWhenTextRowIsNarrow() {
        checkPendingDynamicToolIdentity("ext__workspace_manager__remove_archived_draft_without_backup")
    }

    private fun checkPendingDynamicToolIdentity(name: String) {
        val tool = UIMessagePart.Tool(
            toolCallId = "narrow-approval",
            toolName = name,
            input = "{}",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.TEXT, modifier = Modifier.widthIn(max = 300.dp)) {
            MessageNode(messages = listOf(message))
        }
        val action = composeRule.activity.getString(R.string.chat_message_tool_call_title)
        assertSummaryText(action)
        assertSummaryText(name)
        val layout = textLayout(name)
        assertEquals(false, layout.hasVisualOverflow)
        assertEquals(name.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        openToolRow(action)
        assertDetailText(action)
        assertDetailText(name)
    }

    @Test
    fun pendingShellShowsCommandEvenWithoutDescription() {
        val tool = UIMessagePart.Tool(
            toolCallId = "shell-approval",
            toolName = "workspace_shell",
            input = """{"command":"echo hello"}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }
        assertToolCardTitle(composeRule.activity.getString(R.string.workspace_detail_tool_shell))
        assertSummaryText("echo hello")
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.chat_message_tool_approve))
            .assertIsDisplayed().assertHasClickAction()
    }

    @Test
    fun pendingShellShowsWorkspaceDescriptionCommandAndApproval() {
        val command = "printf 'approval check'"
        val tool = UIMessagePart.Tool(
            toolCallId = "workspace-shell-approval",
            toolName = "workspace_shell",
            input = """{"workspace":"docs","description":"Check output","command":"$command"}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }

        assertToolCardTitle(composeRule.activity.getString(R.string.workspace_detail_tool_shell))
        assertSummaryText("docs · Check output")
        assertSummaryText(command)
        val activity = composeRule.activity
        for (action in listOf(R.string.chat_message_tool_approve, R.string.chat_message_tool_deny)) {
            composeRule.onNodeWithContentDescription(activity.getString(action)).assertIsDisplayed().assertHasClickAction()
        }
    }

    @Test
    fun workspaceShellContextFollowsVisibleStepsAcrossReasoning() {
        val workspace = "docs"
        val firstDescription = "List reports"
        val secondDescription = "Print report"
        val first = completedTool(
            "workspace_shell", """{"exitCode":0,"stdout":"report.txt"}""",
            """{"workspace":"$workspace","description":"$firstDescription","command":"ls"}""",
        )
        val second = completedTool(
            "workspace_shell", """{"exitCode":0,"stdout":"report content"}""",
            """{"workspace":"$workspace","description":"$secondDescription","command":"cat report.txt"}""",
        )
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(first, UIMessagePart.Reasoning(reasoning = "Read the report next."), second),
        )
        showMessage(ChainOfThoughtStyle.CARD) { MessageNode(messages = listOf(message)) }

        val activity = composeRule.activity
        val title = activity.getString(R.string.workspace_detail_tool_shell)
        val firstTarget = "$workspace · $firstDescription"
        val secondTarget = "$workspace · $secondDescription"
        assertToolCardTitle(title)
        assertSummaryText(secondTarget)
        summaryText(firstTarget).assertDoesNotExist()

        val more = activity.getString(R.string.chain_of_thought_show_more_steps, 1)
        composeRule.onNodeWithText(more).performScrollTo().performClick()
        composeRule.onAllNodesWithText(title, useUnmergedTree = true).assertCountEquals(2)
        assertSummaryText(firstTarget)
        assertSummaryText(secondTarget)

        val collapse = activity.getString(R.string.chain_of_thought_collapse)
        composeRule.onNodeWithText(collapse).performScrollTo().performClick()
        assertToolCardTitle(title)
        assertSummaryText(secondTarget)
        summaryText(firstTarget).assertDoesNotExist()
    }

    @Test
    fun successfulWorkspaceShellKeepsExitCodeInDetailsOnly() {
        val stdout = (1..4).joinToString("\n") { "report row $it" }
        val finalRow = "report complete"
        checkCompletedWorkspaceShell(
            description = "Print report",
            command = "cat report.txt",
            exitCode = 0,
            stdout = "$stdout\n$finalRow",
            stderr = "",
            summary = stdout,
            detailsOnly = finalRow,
        )
    }

    @Test
    fun longWorkspaceShellWrapsTargetAndLimitsRedactedCommandPreview() {
        val description = "提取聊天导出的头部、每轮角色标题与 HUD 卡片概览，并核对各轮的文本长度".repeat(2)
        val command = "pwd\nls\nexport API_KEY=sample-command-key\ncat report.md"
        val input = buildJsonObject {
            put("workspace", "docs")
            put("description", description)
            put("command", command)
        }
        showCompletedTools(
            completedTool("workspace_shell", """{"exitCode":0,"stdout":"API_KEY=sample-output-key"}""", input.toString()),
        )

        val title = composeRule.activity.getString(R.string.workspace_detail_tool_shell)
        assertToolCardTitle(title)
        val target = "docs · $description"
        assertSummaryText(target)
        assertEquals(2, textLayout(target).lineCount)
        val preview = command.replace("sample-command-key", "[REDACTED]")
        assertSummaryText(preview)
        val layout = textLayout(preview)
        assertEquals(3, layout.lineCount)
        assertEquals(3, layout.layoutInput.maxLines)
        assertSummaryText("API_KEY=[REDACTED]")
        for (secret in listOf("sample-command-key", "sample-output-key")) {
            composeRule.onNodeWithText(secret, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        openToolCard(title)
        assertDetailText(title)
        assertDetailText("docs")
        assertDetailText(description)
        assertDetailText("# workspace: docs\n$command")
    }

    @Test
    fun failedWorkspaceShellShowsDescriptionCommandExit127AndStderr() {
        val stderr = "report-tool: command not found"
        checkCompletedWorkspaceShell(
            description = "Check report tool",
            command = "report-tool --version",
            exitCode = 127,
            stdout = "",
            stderr = stderr,
            summary = stderr,
        )
    }

    @Test
    fun textAndShellSummariesKeepContentAndCountsOutOfActionTitles() {
        val activity = composeRule.activity
        showCompletedTools(
            completedTool("text_to_speech", "{}", """{"text":"reading🌿"}"""),
            completedTool("phone_use", "{}", """{"action":"type","text":"private🌿"}"""),
            completedTool("workspace_shell", """{"exitCode":0}""", """{"command":"echo ready"}"""),
            completedTool("workspace_shell_output", """{"output":"private"}"""),
            completedTool("workspace_shell_kill", """{"taskId":"private"}"""),
            completedTool("conversation_read", """{"messages":[{"text":"private"}]}"""),
        )
        val count = activity.getString(R.string.ex_agent_character_count, 8)
        assertToolCardTitle(activity.getString(R.string.assistant_page_local_tools_tts_title))
        assertSummaryText("reading🌿")
        val type = activity.getString(R.string.chat_message_tool_phone_use_type)
        assertToolCardTitle(type)
        composeRule.onNode(hasText(type) and hasText(count)).performScrollTo().assertIsDisplayed()
        assertToolCardTitle(activity.getString(R.string.workspace_detail_tool_shell))
        assertSummaryText("echo ready")
        assertToolCardTitle(activity.getString(R.string.tool_ui_shell_output))
        assertToolCardTitle(activity.getString(R.string.tool_ui_shell_kill))
        assertToolCardTitle(activity.getString(R.string.tool_ui_conversation_read))
        composeRule.onNodeWithText("private", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun completedSpeechRedactsCredentialsAndKeepsReplay() {
        showCompletedTools(completedTool("text_to_speech", "{}", """{"text":"API_KEY=demo123"}"""))
        assertSummaryText("API_KEY=[REDACTED]")
        composeRule.onNodeWithText("demo123", substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.tool_ui_replay))
            .assertIsDisplayed().assertHasClickAction()
        openToolCard(composeRule.activity.getString(R.string.assistant_page_local_tools_tts_title))
        assertDetailText("API_KEY=[REDACTED]")
        composeRule.onNodeWithText("demo123", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun textChainShowsDistinctShellTargetsWhenExpandedAndStillOpensDetails() {
        val calls = listOf("north", "south").map { workspace ->
            completedTool(
                "workspace_shell",
                """{"exitCode":0,"stdout":"/work/$workspace"}""",
                """{"workspace":"$workspace","description":"查看目录","command":"pwd"}""",
            )
        }
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = calls)
        showMessage(ChainOfThoughtStyle.TEXT) { MessageNode(messages = listOf(message)) }
        val activity = composeRule.activity
        val expand = activity.getString(R.string.chain_of_thought_summary_tools, calls.size)
        summaryText("north · 查看目录").assertDoesNotExist()
        composeRule.onNodeWithText(expand).performScrollTo().performClick()
        assertSummaryText("north · 查看目录")
        assertSummaryText("south · 查看目录")
        val title = activity.getString(R.string.workspace_detail_tool_shell)
        composeRule.onAllNodesWithText(title).assertCountEquals(2)[1].performScrollTo().performClick()
        assertDetailText("south")
        assertDetailText("查看目录")
        assertDetailText("/work/south")
    }

    @Test
    fun lorebookWriteSummariesKeepTheEntryWhenTheReasonOmitsIt() {
        showCompletedTools(
            completedTool(
                "lorebook_toggle_entry",
                """{"summary":"停用世界书「海港」的 1 个条目","lorebookName":"海港","updatedCount":1,
                    "updatedEntries":[{"entryName":"北堤灯塔","enabled":false,"constantActive":false}]}""",
                """{"lorebook_id":"海港","entry_ids":["北堤灯塔"],"enabled":false}""",
            ),
            completedTool(
                "lorebook_upsert_entry",
                """{"summary":"补充场景细节","action":"updated","lorebookName":"海港","entryName":"晚渡码头"}""",
                """{"lorebook_id":"海港","entry_id":"晚渡码头","content":"木船"}""",
            ),
        )
        for (name in listOf("北堤灯塔", "晚渡码头", "补充场景细节")) {
            composeRule.onAllNodesWithText(name, substring = true, useUnmergedTree = true)
                .assertCountEquals(1)[0].performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun toggleAndDeleteUseConfirmedHistoricalNames() {
        val activity = composeRule.activity
        showCompletedTools(
            completedTool("lorebook_toggle_entry",
                """{"updatedCount":1,"updatedEntries":[{"enabled":false,"entryName":"雨声"}]}""",
                """{"enabled":false}"""),
            completedTool("extension_delete", """{"success":true,"name":"状态面板"}""", """{"id":"private-id"}"""),
            completedTool("skill_delete", """{"success":true,"name":"travel"}"""),
        )
        assertToolCardTitle(activity.getString(R.string.ex_agent_disable_entry))
        assertSummaryText("雨声")
        assertToolCardTitle(activity.getString(R.string.ex_agent_delete_extension))
        assertSummaryText("状态面板")
        assertToolCardTitle(activity.getString(R.string.ex_agent_delete_skill))
        assertSummaryText("travel")
        composeRule.onNodeWithText("private-id", substring = true, useUnmergedTree = true).assertDoesNotExist()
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
                .performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun memorySummariesDistinguishMissingPathsFromFoundPaths() {
        showCompletedTools(
            completedTool(MemoryToolNames.READ,
                """{"files":[],"not_found":["/a","/b"]}""", """{"path":["/a","/b"]}"""),
            completedTool(MemoryToolNames.READ,
                """{"files":[{"path":"/c"}],"not_found":["/d"]}""", """{"path":["/c","/d"]}"""),
        )
        val read = composeRule.activity.getString(R.string.chat_message_tool_read_memory)
        val missing = composeRule.activity.getString(R.string.memory_file_page_missing)
        composeRule.onAllNodesWithText(read, useUnmergedTree = true).assertCountEquals(2)
        assertSummaryText("0/2")
        assertSummaryText("1/2")
        composeRule.onAllNodesWithText(missing, useUnmergedTree = true).assertCountEquals(3)
        for (path in listOf("/a", "/b", "/d")) {
            assertSummaryText(path)
            composeRule.onNode(hasText(path) and hasText(missing)).assertIsNotEnabled()
        }
        assertSummaryText("/c")
        composeRule.onNodeWithText("/c").assertHasClickAction()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.error_title_operation), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.media_creation_status_succeeded),
            useUnmergedTree = true,
        ).assertDoesNotExist()
        composeRule.onNode(
            hasClickAction() and hasAnyDescendant(hasText(read)) and hasAnyDescendant(hasText("/c")),
            useUnmergedTree = true,
        ).performSemanticsAction(SemanticsActions.OnClick) { it() }
        val dialog = hasAnyAncestor(isDialog())
        assertDetailText("/c")
        assertDetailText("/d")
        composeRule.onNode(hasText("/c") and dialog).assertHasClickAction()
        composeRule.onNode(hasText("/d") and hasText(missing) and dialog).assertIsNotEnabled()
        composeRule.onNode(hasText("/a") and dialog, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun longEditDetailsLoadTheFinalLineBeyondTheOldLimit() {
        val content = JsonPrimitive((1..512).joinToString("\n") { "line-$it" })
        val input = """{"name":"travel","edits":[{"oldText":"original","newText":$content}]}"""
        showCompletedTools(completedTool("skill_edit", """{"editCount":1}""", input))
        val action = composeRule.activity.getString(R.string.ex_agent_edit_skill_text)
        assertSummaryText("travel")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasText("+line-1") and !hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .fetchSemanticsNodes().size == 1
        }
        assertSummaryText("-original")
        assertSummaryText("+line-1")
        summaryText("+line-6").assertDoesNotExist()
        summaryText("+line-512").assertDoesNotExist()
        openToolCard(action)
        assertDetailText(action)
        assertDetailText("travel/SKILL.md")
        composeRule.onNodeWithText("+line-512", useUnmergedTree = true).assertDoesNotExist()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and hasAnyAncestor(isDialog()),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().size == 1
        }
        assertNoDiffHeader()
        // 隐藏文件头和区块头，剩下 1 行删除与 512 行新增。
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex), useUnmergedTree = true)
            .performScrollToIndex(512)
        composeRule.onNodeWithText("+line-512", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    private fun patchTitle(targetRes: Int, count: Int): String {
        val activity = composeRule.activity
        return activity.getString(R.string.ex_agent_change_target_count, activity.getString(targetRes), count)
    }

    private fun readGroupTitle(action: String, count: Int): String =
        composeRule.activity.getString(R.string.ex_agent_read_group, action, count)

    private fun completedTool(name: String, result: String, input: String = "{}") = UIMessagePart.Tool(
        toolCallId = "$name-$result",
        toolName = name,
        input = input,
        output = listOf(UIMessagePart.Text(result)),
    )

    private fun showCompletedTools(vararg tools: UIMessagePart.Tool) {
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = tools.toList())
        showMessage(ChainOfThoughtStyle.CARD, assistant = Assistant()) { MessageNode(messages = listOf(message)) }
        val hiddenCount = groupThinkingDisplayItems(tools.map { ThinkingStep.ToolStep(it) }, ChainOfThoughtStyle.CARD).size - 2
        if (hiddenCount > 0) {
            val more = composeRule.activity.getString(R.string.chain_of_thought_show_more_steps, hiddenCount)
            composeRule.onNodeWithText(more).performScrollTo().performClick()
        }
    }

    private fun checkCompletedWorkspaceShell(
        description: String,
        command: String,
        exitCode: Int,
        stdout: String,
        stderr: String,
        summary: String,
        detailsOnly: String? = null,
    ) {
        val workspace = "docs"
        val cwd = "/workspace/reports"
        val input = buildJsonObject {
            put("workspace", workspace)
            put("description", description)
            put("command", command)
            put("cwd", cwd)
        }
        val result = buildJsonObject {
            put("exitCode", exitCode)
            put("stdout", stdout)
            put("stderr", stderr)
        }
        showCompletedTools(completedTool("workspace_shell", result.toString(), input.toString()))

        val activity = composeRule.activity
        val title = activity.getString(R.string.workspace_detail_tool_shell)
        val status = activity.getString(R.string.tool_ui_shell_exit, exitCode.toString())
        assertToolCardTitle(title)
        assertSummaryText("$workspace · $description")
        assertSummaryText(command)
        if (exitCode == 0) summaryText(status).assertDoesNotExist() else assertSummaryText(status)
        assertSummaryText(summary)
        detailsOnly?.let { composeRule.onNodeWithText(it, substring = true, useUnmergedTree = true).assertDoesNotExist() }
        composeRule.onNode(isDialog()).assertDoesNotExist()
        val failure = composeRule.onNodeWithContentDescription(activity.getString(R.string.error_title_operation), useUnmergedTree = true)
        if (exitCode == 0) failure.assertDoesNotExist() else failure.performScrollTo().assertIsDisplayed()

        openToolCard(title)
        assertDetailText(title)
        assertDetailText(workspace)
        assertDetailText(description)
        assertDetailText(status)
        assertDetailText("# workspace: $workspace\n# cwd: $cwd\n$command")
        if (stdout.isNotEmpty()) {
            assertDetailText("stdout")
            assertDetailText(stdout)
        }
        if (stderr.isNotEmpty()) {
            assertDetailText("stderr")
            assertDetailText(stderr)
        }
    }

    private fun assertToolCardTitle(title: String): TextLayoutResult {
        composeRule.onNodeWithText(title, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(title).assertHasClickAction()
        return textLayout(title).also { assertEquals(2, it.layoutInput.maxLines) }
    }

    private fun openToolCard(title: String) {
        assertToolCardTitle(title)
        openToolRow(title)
    }

    private fun openToolRow(label: String) {
        composeRule.onNodeWithText(label).performScrollTo().assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
    }

    private fun dismissDetail() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    private fun summaryText(text: String) =
        composeRule.onNode(hasText(text) and !hasAnyAncestor(isDialog()), useUnmergedTree = true)

    private fun assertSummaryText(text: String) = summaryText(text).performScrollTo().assertIsDisplayed()

    private fun assertPatchRows(rows: List<Pair<String, String>>, scope: SemanticsMatcher? = null) {
        val texts = rows.flatMap { (target, values) -> listOf(target, values) }
        val lines = SemanticsMatcher("Patch target or value line") { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.singleOrNull()?.text in texts
        }
        val nodes = composeRule.onAllNodes(if (scope == null) lines else lines and scope, useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertEquals(texts, nodes.map { it.config[SemanticsProperties.Text].single().text })
        for ((target, value) in nodes.chunked(2)) {
            check(target.positionInRoot.y < value.positionInRoot.y) { "Patch values must be below their target" }
        }
    }

    private fun assertDetailText(text: String) =
        composeRule.onNode(hasText(text) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()

    private fun textLayout(title: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(title, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun assertNoDiffHeader() {
        composeRule.onNodeWithText("@@ ", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun checkTextEdit(name: String, target: String, style: ChainOfThoughtStyle) {
        val tool = UIMessagePart.Tool(
            toolCallId = "partial-edit",
            toolName = name,
            input = """{$target,"revision":"abc","edits":[{"oldText":"冬雨","newText":"春雨"}]}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
        showMessage(style) { MessageNode(messages = listOf(message)) }
        composeRule.onNodeWithText("-冬雨", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("+春雨", useUnmergedTree = true).assertIsDisplayed()
        assertNoDiffHeader()
        val approve = composeRule.activity.getString(R.string.chat_message_tool_approve)
        composeRule.onNodeWithContentDescription(approve, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun showMessage(
        style: ChainOfThoughtStyle,
        assistant: Assistant? = null,
        settings: Settings = Settings(displaySetting = DisplaySetting(chainOfThoughtStyle = style)),
        modifier: Modifier = Modifier,
        onToolApproval: (String, Boolean, String) -> Unit = { _, _, _ -> error("Preview must not approve a tool") },
        current: () -> MessageNode,
    ) {
        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides Navigator(mutableListOf()),
                    LocalSettings provides settings,
                    LocalToaster provides rememberToasterState(),
                ) {
                    Box(Modifier.verticalScroll(rememberScrollState())) {
                        ChatMessage(
                            node = current(),
                            modifier = modifier,
                            assistant = assistant,
                            loading = true,
                            lastMessage = true,
                            onFork = {},
                            onRegenerate = {},
                            onEdit = {},
                            onShare = {},
                            onDelete = {},
                            onUpdate = {},
                            onToolApproval = onToolApproval,
                        )
                    }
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

        val activity = composeRule.activity
        val label = activity.getString(R.string.tool_ui_write_file_default)
        val isCard = style == ChainOfThoughtStyle.CARD
        val status = activity.getString(R.string.tool_status_argument_progress)
        fun assertStreamingTitle() {
            composeRule.onNodeWithText(label, substring = !isCard, useUnmergedTree = true).assertIsDisplayed()
            if (isCard) composeRule.onNodeWithText(status, useUnmergedTree = true).assertIsDisplayed()
        }
        fun assertStreaming(length: Int) {
            assertEquals(length, tool().streamingInputChars)
            assertStreamingTitle()
            progress(length).assertIsDisplayed()
            composeRule.onNodeWithText(marker, substring = true, useUnmergedTree = true).assertDoesNotExist()
            if (isCard) {
                composeRule.onNodeWithText("example.kt", substring = true, useUnmergedTree = true).assertDoesNotExist()
            }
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
        assertStreamingTitle()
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
        if (isCard) composeRule.onNodeWithText(status, useUnmergedTree = true).assertDoesNotExist()
        // 参数到齐与开始执行是两个不同的事件。审批前不能显示执行中。
        val executing = composeRule.activity.getString(R.string.tool_status_executing, label)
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
