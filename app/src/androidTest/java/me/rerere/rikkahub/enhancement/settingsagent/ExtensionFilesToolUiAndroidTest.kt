package me.rerere.rikkahub.enhancement.settingsagent

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.ui.components.message.ChatMessage
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalTTSState
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.rememberCustomTtsState
import me.rerere.ui.toast.rememberToasterState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExtensionFilesToolUiAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun pendingExtensionFilesShowsFullPathsMoveDeleteDependencyRiskAndExpandsDetailsInCardStyle() {
        checkPendingExtensionFiles(ChainOfThoughtStyle.CARD)
    }

    @Test
    fun pendingExtensionFilesShowsApprovalAndRisksInTextStyle() {
        checkPendingExtensionFiles(ChainOfThoughtStyle.TEXT)
    }

    private fun checkPendingExtensionFiles(style: ChainOfThoughtStyle) {
        val digest = "a".repeat(64)
        val input = """{
            "id":"novel-hud",
            "revision":"rev123",
            "capabilities":["render","prompt"],
            "permissions":{"kv":true,"allowedDomains":["api.example.com"]},
            "operations":[
                {"op":"move","from":"legacy/panel.js","to":"src/views/panel.js"},
                {"op":"delete","relativePath":"legacy/unused"},
                {"op":"add_dependency","libraryId":"fmt-lib","version":"1.2.0","digest":"$digest"},
                {"op":"edit_file","relativePath":"src/views/panel.js","edits":[{"oldText":"const a = 1;","newText":"const a = 2;","matchOffset":42}]}
            ]
        }"""
        val tool = UIMessagePart.Tool(
            toolCallId = "pending-files-$style",
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = input,
            approvalState = ToolApprovalState.Pending(),
        )
        showMessage(style, listOf(tool))

        // 标题仅动作与数量，不含扩展 ID 或路径
        composeRule.onNodeWithText("修改扩展项目（4 项）", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("legacy/panel.js → src/views/panel.js", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("legacy/unused", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("@lib/fmt-lib", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("公共库共享宿主权限风险", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("网络域名权限：api.example.com", useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("网络域名 api.example.com", substring = true, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("原文位置 42", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        val activity = composeRule.activity
        composeRule.onNodeWithContentDescription(activity.getString(R.string.chat_message_tool_approve))
            .performScrollTo().assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithContentDescription(activity.getString(R.string.chat_message_tool_deny))
            .performScrollTo().assertIsDisplayed().assertHasClickAction()

        // 打开详情抽屉，确认完整 64 位摘要与可折叠原始详情存在
        composeRule.onNodeWithText("修改扩展项目（4 项）", useUnmergedTree = true)
            .performScrollTo().performTouchInput { click() }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(digest, substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasText(digest, substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasText(activity.getString(R.string.ex_agent_edit_raw_details)) and hasAnyAncestor(isDialog()),
            useUnmergedTree = true,
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun completedExtensionFilesKeepsSummaryCompactAndExpandsLongDiffInDetails() {
        val longContent = (1..40).joinToString("\n") { "export const line$it = $it;" }
        val input = """{
            "id":"compact-kit",
            "revision":"rev1",
            "capabilities":[],
            "permissions":{"kv":false,"allowedDomains":[]},
            "operations":[
                {"op":"create_file","relativePath":"src/big.js","content":${JsonPrimitive(longContent)}}
            ]
        }"""
        val output = """{
            "id":"compact-kit",
            "name":"紧凑测试项目",
            "entry":"main.js",
            "moduleMode":"esm",
            "capabilities":[],
            "permissions":{"kv":false,"allowedDomains":[]},
            "operationCount":1,
            "revision":"rev2",
            "contentDigest":"${"b".repeat(64)}",
            "operations":[
                {"op":"create_file","operationIndex":0,"relativePath":"src/big.js","diff":{"beforeLength":0,"afterLength":${longContent.length},"after":"export const line1 = 1;"}}
            ]
        }"""
        val tool = UIMessagePart.Tool(
            toolCallId = "completed-files",
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = input,
            output = listOf(UIMessagePart.Text(output)),
        )
        showMessage(ChainOfThoughtStyle.CARD, listOf(tool))

        composeRule.onNodeWithText("修改扩展项目", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("紧凑测试项目", substring = true, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("src/big.js", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("+export const line1 = 1;", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        // 长文件后续行绝不刷屏到聊天摘要
        composeRule.onNodeWithText("line40", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun extensionGetShowsRelativePathTreeSearchHitsAndLockedLibraries() {
        val output = """{
            "id":"multi-kit",
            "name":"多文件助手",
            "entry":"main.js",
            "relativePath":"src/nested/util.js",
            "kind":"script",
            "moduleMode":"esm",
            "enabled":true,
            "fileCount":3,
            "directoryCount":1,
            "fileTree":[
                {"relativePath":"main.js","isDirectory":false},
                {"relativePath":"src/nested","isDirectory":true},
                {"relativePath":"src/nested/util.js","isDirectory":false}
            ],
            "lockedLibraryCount":1,
            "lockedLibraries":[
                {"id":"fmt-lib","version":"1.0.0","digest":"${"c".repeat(64)}","entry":"index.js"}
            ],
            "searchResults":[
                {"relativePath":"src/nested/util.js","hits":[{"offset":0,"matchOffsets":[6],"text":"const needle = 1;"}]}
            ],
            "source":{"length":17,"offset":0,"hits":[{"offset":0,"matchOffsets":[6],"text":"const needle = 1;"}]}
        }"""
        val tool = UIMessagePart.Tool(
            toolCallId = "ext-get-multi",
            toolName = SettingsAgentToolNames.EXTENSION_GET,
            input = """{"id":"multi-kit","query":"needle"}""",
            output = listOf(UIMessagePart.Text(output)),
        )
        showMessage(ChainOfThoughtStyle.CARD, listOf(tool))

        val action = composeRule.activity.getString(R.string.ex_agent_view_extension)
        composeRule.onNodeWithText(action, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("多文件助手 · src/nested/util.js", useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(action).performScrollTo().performClick()
        composeRule.onNode(hasText("项目文件树") and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("已锁定公共库（1）") and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("@lib/fmt-lib") and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun staleToolApprovalAndUpsertMultiFileErrorsShowFriendlyChinese() {
        val staleTool = UIMessagePart.Tool(
            toolCallId = "ext-stale",
            toolName = "ext__novel-hud__read_state",
            input = "{}",
            output = listOf(
                UIMessagePart.Text(
                    """{"error":"Extension changed or was disabled. Request a new tool approval.","code":"stale_tool_approval"}""",
                ),
            ),
        )
        val upsertErr = UIMessagePart.Tool(
            toolCallId = "upsert-err",
            toolName = SettingsAgentToolNames.EXTENSION_UPSERT,
            input = """{"id":"novel-hud","source":"export const x = 1;"}""",
            output = listOf(
                UIMessagePart.Text(
                    """{"error":"Use extension_edit or extension_files to change project files, entry, or module mode"}""",
                ),
            ),
        )
        showMessage(ChainOfThoughtStyle.CARD, listOf(staleTool, upsertErr))

        composeRule.onNodeWithText(STALE_TOOL_APPROVAL_MESSAGE, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("extension_files", substring = true, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun deniedExtensionFilesDoesNotDuplicateRawEnglishErrorBanner() {
        val tool = UIMessagePart.Tool(
            toolCallId = "denied-files",
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = """{"id":"novel-hud","revision":"rev1","capabilities":[],"permissions":{},"operations":[{"op":"delete","relativePath":"src/a.js"}]}""",
            output = listOf(
                UIMessagePart.Text("""{"error":"Tool execution denied by user. Reason: 先不删"}"""),
            ),
            approvalState = ToolApprovalState.Denied("先不删"),
        )
        showMessage(ChainOfThoughtStyle.CARD, listOf(tool))

        composeRule.onNodeWithText("Tool execution denied", substring = true, useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule.onNodeWithText("src/a.js", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.chat_message_tool_denied) + ": 先不删",
            useUnmergedTree = true,
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun streamingExtensionFilesShowsGenericProgressWithoutLeakingPartialInput() {
        val streaming = UIMessagePart.Tool(
            toolCallId = "stream-files",
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = """{"id":"secret-kit","operations":[{"op":"create_file","relativePath":"src/hidden.js","content":"leak_me""",
            streamingInputChars = 104,
        )
        showMessage(ChainOfThoughtStyle.CARD, listOf(streaming), loading = true)

        val generic = composeRule.activity.getString(R.string.ex_agent_edit_extension)
        composeRule.onNodeWithText(generic, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.tool_status_argument_progress),
            useUnmergedTree = true,
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("leak_me", substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("src/hidden.js", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun extensionEditDisplaysRelativePathInPendingAndCompletedStates() {
        val pendingEdit = UIMessagePart.Tool(
            toolCallId = "edit-rel-pending",
            toolName = SettingsAgentToolNames.EXTENSION_EDIT,
            input = """{"id":"multi-kit","revision":"rev1","relativePath":"src/nested/panel.js","edits":[{"oldText":"oldVal","newText":"newVal","matchOffset":12}]}""",
            approvalState = ToolApprovalState.Pending(),
        )
        val completedEdit = UIMessagePart.Tool(
            toolCallId = "edit-rel-done",
            toolName = SettingsAgentToolNames.EXTENSION_EDIT,
            input = """{"id":"multi-kit","revision":"rev1","relativePath":"src/nested/theme.js","edits":[{"oldText":"light","newText":"dark"}]}""",
            output = listOf(UIMessagePart.Text("""{"id":"multi-kit","name":"多文件扩展","relativePath":"src/nested/theme.js","editCount":1}""")),
        )
        showMessage(ChainOfThoughtStyle.CARD, listOf(completedEdit, pendingEdit))

        composeRule.onNodeWithText("src/nested/theme.js", substring = true, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("src/nested/panel.js", substring = true, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("原文位置 12", useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    private fun showMessage(
        style: ChainOfThoughtStyle,
        tools: List<UIMessagePart.Tool>,
        loading: Boolean = false,
    ) {
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = tools)
        val settings = Settings(displaySetting = DisplaySetting(chainOfThoughtStyle = style))
        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides Navigator(mutableListOf()),
                    LocalSettings provides settings,
                    LocalTTSState provides rememberCustomTtsState(),
                    LocalToaster provides rememberToasterState(),
                ) {
                    Box(Modifier.verticalScroll(rememberScrollState())) {
                        ChatMessage(
                            node = MessageNode(messages = listOf(message)),
                            assistant = null,
                            loading = loading,
                            lastMessage = true,
                            onFork = {},
                            onRegenerate = {},
                            onEdit = {},
                            onShare = {},
                            onDelete = {},
                            onUpdate = {},
                            onToolApproval = { _, _, _ -> },
                        )
                    }
                }
            }
        }
    }
}
