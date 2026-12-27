package me.rerere.rikkahub.ui.components.message

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.MessageNode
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
        composeRule.onNodeWithContentDescription(approve, useUnmergedTree = true).assertIsDisplayed()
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

    private fun showMessage(style: ChainOfThoughtStyle, current: () -> MessageNode) {
        val settings = Settings(displaySetting = DisplaySetting(chainOfThoughtStyle = style))
        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides Navigator(mutableListOf()),
                    LocalSettings provides settings,
                    LocalToaster provides rememberToasterState(),
                ) {
                    ChatMessage(
                        node = current(),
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
