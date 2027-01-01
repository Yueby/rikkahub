package me.rerere.rikkahub.enhancement.automation

import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.local.PHONE_USE_TOOL_NAME
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Clock

class AutomationProgressTest {
    private fun message(vararg parts: UIMessagePart) = UIMessage.assistant("").copy(parts = parts.toList())

    private fun phone(action: String) = UIMessagePart.Tool("call", PHONE_USE_TOOL_NAME, """{"action":"$action"}""")

    @Test
    fun processingStatusTakesPriorityEvenBeforeFirstMessage() {
        assertEquals("打卡 · 重试中", formatAutomationProgress("打卡", null, "重试中"))
        assertEquals("打卡 · 审核中", formatAutomationProgress("打卡", message(phone("tap")), "审核中"))
        assertEquals("打卡 · 正在执行…", formatAutomationProgress("打卡", null, " "))
    }

    @Test
    fun pendingPhoneActionsUseLabelsWithoutExposingArguments() {
        val labels = mapOf(
            "open_app" to "打开应用",
            "observe" to "读取屏幕",
            "screenshot" to "截屏",
            "tap" to "点击屏幕",
            "long_press" to "长按屏幕",
            "swipe" to "滑动屏幕",
            "scroll" to "滚动页面",
            "type" to "输入文本",
            "press" to "按键",
            "list_apps" to "查找应用",
            "wait" to "等待界面",
            "unknown" to "操作手机",
        )
        for ((action, label) in labels) {
            val tool = phone(action).copy(approvalState = ToolApprovalState.Pending())
            assertEquals("打卡 · 正在$label…", formatAutomationProgress("打卡", message(tool), null))
        }
        val partial = phone("type").copy(input = "{", streamingInputChars = 1)
        assertEquals("打卡 · 正在操作手机…", formatAutomationProgress("打卡", message(partial), null))
    }

    @Test
    fun runningToolBeatsQueuedCallsAndCompletedToolsAreIgnored() {
        val running = phone("open_app").copy(startedAt = Clock.System.now())
        val queued = UIMessagePart.Tool("other", "search", "{}")
        assertEquals("打卡 · 正在打开应用…", formatAutomationProgress("打卡", message(running, queued), null))
        val done = running.copy(output = listOf(UIMessagePart.Text("ok")))
        val search = queued.copy(startedAt = Clock.System.now())
        assertEquals("打卡 · 正在调用 search…", formatAutomationProgress("打卡", message(done, search), null))
        val reasoning = UIMessagePart.Reasoning("private", finishedAt = null)
        assertEquals("打卡 · 正在思考…", formatAutomationProgress("打卡", message(done, reasoning), null))
        val text = UIMessagePart.Text("reply")
        assertEquals("打卡 · 正在生成回复…", formatAutomationProgress("打卡", message(done, text), " "))
        assertEquals("打卡 · 正在执行…", formatAutomationProgress("打卡", message(done), null))
    }
}
