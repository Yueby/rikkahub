package me.rerere.rikkahub.data.model

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/** 正在生成的助手消息此刻在做什么，通知和悬浮窗用它展示进度 */
sealed interface GenerationPhase {
    /** 正在流式生成工具入参，[toolName] 已去掉 MCP 服务器前缀，[inputChars] 为已生成的参数字符数（含 0） */
    data class GeneratingToolArguments(val toolName: String, val inputChars: Int) : GenerationPhase

    /** 正在本地执行工具（startedAt != null），[toolName] 已去掉 MCP 服务器前缀 */
    data class RunningTool(val toolName: String, val input: String) : GenerationPhase

    data class Thinking(val reasoning: String) : GenerationPhase

    data class Writing(val text: String) : GenerationPhase

    /** 还没有输出内容，或工具已就绪但尚未开始执行 / 正在等待审批 */
    data object Waiting : GenerationPhase
}

/** 工具入参是否正在流式生成（含 0 字符的 ToolCallStart 阶段） */
internal val UIMessagePart.Tool.isStreamingArguments: Boolean
    get() = !isExecuted && !isPending && streamingInputChars != null

/** 工具是否已真正开始本地执行（区别于流式生成参数、等待审批及排队中） */
internal val UIMessagePart.Tool.isExecuting: Boolean
    get() = !isExecuted && !isPending && streamingInputChars == null && startedAt != null

/** 执行优先，其次跟随最近收到参数的调用。倒序遍历使无顺序记录时仍优先最后一个工具。 */
internal inline fun <T> List<T>.activeToolOrNull(toolOf: (T) -> UIMessagePart.Tool?): T? {
    var streaming: T? = null
    var latestOrder = -1L
    for (index in indices.reversed()) {
        val item = this[index]
        val tool = toolOf(item) ?: continue
        if (tool.isExecuting) return item
        if (tool.isStreamingArguments && tool.streamingInputOrder > latestOrder) {
            streaming = item
            latestOrder = tool.streamingInputOrder
        }
    }
    return streaming
}

/** 去掉 MCP 服务器前缀（`server__tool` -> `tool`） */
internal fun stripMcpToolPrefix(toolName: String): String =
    toolName.substringAfterLast("__").ifBlank { toolName }

/**
 * 按当前最活跃的状态判断：
 * 1. 真正执行中的工具（startedAt != null）
 * 2. 正在流式生成参数的工具（streamingInputChars != null）
 * 3. 尚未结束的思考
 * 4. 存在未执行但排队中/等待审批的工具时返回 [GenerationPhase.Waiting]，避免在审批或执行前误报“正在运行工具”
 * 5. 正文
 */
fun UIMessage.generationPhase(): GenerationPhase {
    val tools = parts.filterIsInstance<UIMessagePart.Tool>()
    val activeTool = tools.activeToolOrNull { it }
    val lastReasoning = parts.filterIsInstance<UIMessagePart.Reasoning>().lastOrNull()
    val lastText = parts.filterIsInstance<UIMessagePart.Text>().lastOrNull()
    return when {
        activeTool != null && activeTool.isExecuting -> GenerationPhase.RunningTool(
            toolName = stripMcpToolPrefix(activeTool.toolName),
            input = activeTool.input,
        )

        activeTool != null -> GenerationPhase.GeneratingToolArguments(
            toolName = stripMcpToolPrefix(activeTool.toolName),
            inputChars = (activeTool.streamingInputChars ?: 0).coerceAtLeast(0),
        )

        lastReasoning != null && lastReasoning.finishedAt == null -> GenerationPhase.Thinking(lastReasoning.reasoning)
        tools.any { !it.isExecuted } -> GenerationPhase.Waiting
        lastText != null -> GenerationPhase.Writing(lastText.text)
        else -> GenerationPhase.Waiting
    }
}
