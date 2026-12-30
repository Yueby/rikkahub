package me.rerere.rikkahub.ui.floating

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.model.GenerationPhase
import me.rerere.rikkahub.data.model.PendingToolApproval
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.components.message.tools.formatGeneratingToolArguments
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class FloatingChatProgressTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun bubbleAndPanelFollowTheSameReplyThroughEachPhase() {
        val context = compose.activity
        val active = FloatingChatUiState(
            conversationId = Uuid.random(),
            title = "Chat",
            generating = true,
            processingStatus = null,
            phase = GenerationPhase.Waiting,
            hasReply = true,
            preview = "",
            previewIsReasoning = false,
            pendingTools = emptyList(),
            queuedCount = 0,
            queuePaused = false,
            error = null,
        )
        var state by mutableStateOf(active.copy(hasReply = false))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialExpressiveTheme {
                Column {
                    ChatFloatingBubble(state) {}
                    ChatFloatingPanel(
                        state = state,
                        maxHeight = 400.dp,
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
        }
        fun check(next: FloatingChatUiState, label: String) {
            compose.runOnIdle { state = next }
            compose.mainClock.advanceTimeBy(300)
            compose.onNodeWithTag("floating_status_badge", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithContentDescription(label).assertIsDisplayed()
            compose.onNodeWithText(label).assertIsDisplayed()
        }

        check(state, context.getString(R.string.notification_live_update_title))
        val thinking = active.copy(phase = GenerationPhase.Thinking("..."))
        check(thinking, context.getString(R.string.notification_live_update_thinking))
        val tool = "workspace_write_file"
        check(
            active.copy(phase = GenerationPhase.GeneratingToolArguments(tool, 8326)),
            formatGeneratingToolArguments(context, tool, 8326),
        )
        check(
            active.copy(phase = GenerationPhase.RunningTool(tool, "{}")),
            context.getString(R.string.notification_live_update_tool, ToolUIRegistry.genericTitle(context, tool)),
        )
        val writing = active.copy(phase = GenerationPhase.Writing("Hello"))
        check(writing, context.getString(R.string.notification_live_update_writing))
        check(writing.copy(processingStatus = "Retrying"), "Retrying")
        val finished = writing.copy(generating = false)
        val pending = UIMessagePart.Tool(
            toolCallId = "1",
            toolName = tool,
            input = "{}",
            approvalState = ToolApprovalState.Pending(),
        )
        check(
            finished.copy(pendingTools = listOf(PendingToolApproval(Uuid.random(), pending))),
            context.getString(R.string.floating_chat_status_awaiting_approval),
        )
        check(
            finished.copy(
                pendingTools = listOf(PendingToolApproval(Uuid.random(), pending.copy(toolName = ASK_USER_TOOL_NAME)))
            ),
            context.getString(R.string.floating_chat_status_awaiting_answer),
        )
        check(finished, context.getString(R.string.floating_chat_status_done))
        check(finished.copy(error = ChatError(error = Exception("Offline"))), "Offline")
    }
}
