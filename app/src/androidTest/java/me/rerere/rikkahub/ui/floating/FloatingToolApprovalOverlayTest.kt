package me.rerere.rikkahub.ui.floating

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.GenerationPhase
import me.rerere.rikkahub.data.model.PendingToolApproval
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames
import me.rerere.rikkahub.utils.getActivity
import me.rerere.ui.theme.ProvideSemanticColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.uuid.Uuid

/**
 * 模拟真实悬浮窗 Service 环境约束的 UI 测试：
 * - LocalContext 为 Application（无 Activity）
 * - LocalActivityResultRegistryOwner 与 LocalOnBackPressedDispatcherOwner 为 null
 * - 不提供 LocalNavController、LocalToaster 或外层 LocalSettings
 * - 任何展开详情或二次确认都不能弹出 Dialog / ModalBottomSheet
 */
@RunWith(AndroidJUnit4::class)
class FloatingToolApprovalOverlayTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Composable
    private fun RealOverlayEnvironment(content: @Composable () -> Unit) {
        val appContext = compose.activity.applicationContext
        MaterialExpressiveTheme {
            ProvideSemanticColors {
                CompositionLocalProvider(
                    LocalContext provides appContext,
                ) {
                    assertNull(LocalContext.current.getActivity())
                    assertNull(LocalActivityResultRegistryOwner.current)
                    content()
                }
            }
        }
    }

    private fun baseState(pendingTools: List<PendingToolApproval>) = FloatingChatUiState(
        conversationId = Uuid.random(),
        title = "测试对话",
        generating = false,
        processingStatus = null,
        phase = GenerationPhase.Waiting,
        hasReply = true,
        preview = "",
        previewIsReasoning = false,
        pendingTools = pendingTools,
        queuedCount = 0,
        queuePaused = false,
        error = null,
    )

    private fun pendingRequest(
        toolName: String,
        input: String,
        toolCallId: String = "call-1",
    ): PendingToolApproval = PendingToolApproval(
        messageId = Uuid.random(),
        tool = UIMessagePart.Tool(
            toolCallId = toolCallId,
            toolName = toolName,
            input = input,
            approvalState = ToolApprovalState.Pending(),
        ),
    )

    @Test
    fun safeSettingsPatchApprovesInPlaceWithDetailsExpansionAndDoubleClickGuard() {
        val assistant = Assistant(name = "写作助手")
        val settings = Settings(assistants = listOf(assistant))
        val request = pendingRequest(
            toolName = SettingsAgentToolNames.SETTINGS_PATCH,
            input = """{"operations":[{"op":"replace","path":"/assistants[id=${assistant.id}]/temperature","value":0.5}],"reason":"降低随机性"}""",
        )
        val submitted = mutableListOf<Pair<PendingToolApproval, Boolean>>()

        compose.setContent {
            RealOverlayEnvironment {
                ChatFloatingPanel(
                    state = baseState(listOf(request)),
                    maxHeight = 520.dp,
                    onCollapse = {},
                    onDismiss = {},
                    onOpenConversation = {},
                    onToolApproval = { req, approved -> submitted += req to approved },
                    onStop = {},
                    onSend = {},
                    onResumeQueue = {},
                    settings = settings,
                    assistant = assistant,
                )
            }
        }

        // 标题仅留动作，目标与结果在内容区
        compose.onNodeWithText("修改助手").assertIsDisplayed()
        compose.onNodeWithText("写作助手", substring = true).assertIsDisplayed()

        // 展开完整详情且不弹出 Dialog
        compose.onNodeWithText("展开详情").performClick()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNodeWithText("降低随机性", substring = true).assertIsDisplayed()

        // 批准与防连点
        val approveDesc = compose.activity.getString(R.string.chat_message_tool_approve)
        compose.onNodeWithContentDescription(approveDesc).performClick()
        assertEquals(1, submitted.size)
        assertSame(request, submitted.single().first)
        assertEquals(true, submitted.single().second)
        compose.onNodeWithText("正在批准…").assertIsDisplayed()
        compose.onAllNodesWithContentDescription(approveDesc).assertCountEquals(0)
    }

    @Test
    fun sensitivePermissionPatchRedactsSecretRequiresInlineConfirmationAndGuidesToApp() {
        val rawSecret = "sk-topsecret_overlay_123456"
        val request = pendingRequest(
            toolName = SettingsAgentToolNames.SETTINGS_PATCH,
            input = """{
                "operations": [
                    {"op": "replace", "path": "/displaySetting/allowHtmlCardExternalResources", "value": true},
                    {"op": "replace", "path": "/providers/0/apiKey", "value": "$rawSecret"}
                ]
            }""",
        )
        val submitted = mutableListOf<Pair<PendingToolApproval, Boolean>>()
        var openAppCount = 0

        compose.setContent {
            RealOverlayEnvironment {
                ChatFloatingPanel(
                    state = baseState(listOf(request)),
                    maxHeight = 560.dp,
                    onCollapse = {},
                    onDismiss = {},
                    onOpenConversation = { openAppCount++ },
                    onToolApproval = { req, approved -> submitted += req to approved },
                    onStop = {},
                    onSend = {},
                    onResumeQueue = {},
                )
            }
        }

        // 绝不在桌面浮层暴露原始敏感输入
        compose.onAllNodesWithText(rawSecret, substring = true).assertCountEquals(0)
        compose.onNodeWithText("回应用查看").assertIsDisplayed().performClick()
        assertEquals(1, openAppCount)

        // 展开脱敏参数后依然不暴露原始密钥
        compose.onNodeWithText("展开详情").performClick()
        compose.onAllNodesWithText(rawSecret, substring = true).assertCountEquals(0)
        compose.onAllNodes(isDialog()).assertCountEquals(0)

        // 权限变更需原地二次确认，不弹 Dialog
        val approveDesc = compose.activity.getString(R.string.chat_message_tool_approve)
        compose.onNodeWithContentDescription(approveDesc).performScrollTo().performClick()
        assertEquals(0, submitted.size)
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNodeWithTag("floating_second_confirm_panel").assertIsDisplayed()

        // 点击「确认批准」才真正提交原请求
        compose.onNodeWithText("确认批准").performScrollTo().performClick()
        assertEquals(1, submitted.size)
        assertSame(request, submitted.single().first)
        assertEquals(true, submitted.single().second)
    }

    @Test
    fun expandedAndConfirmationStateDoNotLeakAcrossRequestsWithReusedToolCallId() {
        val first = pendingRequest(
            toolName = "workspace_shell",
            input = """{"command":"rm -rf tmp_dir"}""",
            toolCallId = "reused-id",
        )
        val second = pendingRequest(
            toolName = "workspace_shell",
            input = """{"command":"git status"}""",
            toolCallId = "reused-id",
        )
        var current by mutableStateOf(listOf(first))

        compose.setContent {
            RealOverlayEnvironment {
                ChatFloatingPanel(
                    state = baseState(current),
                    maxHeight = 560.dp,
                    onCollapse = {},
                    onDismiss = {},
                    onOpenConversation = {},
                    onToolApproval = { _, _ -> },
                    onStop = {},
                    onSend = {},
                    onResumeQueue = {},
                )
            }
        }

        // 在第一个请求上展开详情并进入二次确认
        compose.onNodeWithText("展开详情").performClick()
        compose.onNodeWithText("收起详情").assertIsDisplayed()
        val approveDesc = compose.activity.getString(R.string.chat_message_tool_approve)
        compose.onNodeWithContentDescription(approveDesc).performScrollTo().performClick()
        compose.onNodeWithTag("floating_second_confirm_panel").assertIsDisplayed()

        // 切换为同一 toolCallId 的新请求后，展开与确认态必须重置
        compose.runOnIdle { current = listOf(second) }
        compose.onNodeWithText("展开详情").assertIsDisplayed()
        compose.onAllNodesWithText("确认批准").assertCountEquals(0)
    }

    @Test
    fun multiplePendingApprovalsAndAskUserWorkIndependentlyUnderOverlayConstraints() {
        val editReq = pendingRequest(
            toolName = "workspace_edit_file",
            input = """{"workspace":"dev","path":"src/Main.kt","old_text":"val token = \"sk-secret123456\"","new_text":"val token = \"\""}""",
            toolCallId = "ws-edit",
        )
        val extFilesReq = pendingRequest(
            toolName = SettingsAgentToolNames.EXTENSION_FILES,
            input = """{"id":"demo-ext","manifest":{"id":"demo-ext","name":"示例脚本","capabilities":["render"],"permissions":{"kv":false,"allowedDomains":[]}},"source":"export const x = 1;","operations":[{"op":"create_file","relativePath":"src/a.js","content":"export const a = 1;"}]}""",
            toolCallId = "ext-files",
        )
        val askReq = pendingRequest(
            toolName = ASK_USER_TOOL_NAME,
            input = """{"questions":[{"id":"q1","question":"是否继续部署？","options":["继续","取消"]}]}""",
            toolCallId = "ask-1",
        )
        val submitted = mutableListOf<Pair<PendingToolApproval, Boolean>>()
        var openAppCount = 0

        compose.setContent {
            RealOverlayEnvironment {
                ChatFloatingPanel(
                    state = baseState(listOf(editReq, extFilesReq, askReq)),
                    maxHeight = 620.dp,
                    onCollapse = {},
                    onDismiss = {},
                    onOpenConversation = { openAppCount++ },
                    onToolApproval = { req, approved -> submitted += req to approved },
                    onStop = {},
                    onSend = {},
                    onResumeQueue = {},
                )
            }
        }

        // 多项汇总标题
        compose.onNodeWithText("待处理审批（3 项）").assertIsDisplayed()
        // 脱敏保护：edit diff 里的密钥不外露
        compose.onAllNodesWithText("sk-secret123456", substring = true).assertCountEquals(0)

        // 拒绝第一项，验证传入原请求
        val denyDesc = compose.activity.getString(R.string.chat_message_tool_deny)
        compose.onAllNodesWithContentDescription(denyDesc)[0].performScrollTo().performClick()
        assertEquals(1, submitted.size)
        assertSame(editReq, submitted.single().first)
        assertEquals(false, submitted.single().second)

        // ask_user 保留回应用作答
        val answerText = compose.activity.getString(R.string.floating_chat_answer)
        compose.onNodeWithText(answerText).performScrollTo().performClick()
        assertEquals(1, openAppCount)
        compose.onAllNodes(isDialog()).assertCountEquals(0)
    }
}
