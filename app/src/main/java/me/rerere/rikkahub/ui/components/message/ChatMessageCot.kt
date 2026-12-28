package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.toolDisplayName
import me.rerere.rikkahub.data.ai.tools.WORKSPACE_PRESENT_FILE_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.ai.transformers.quotedText
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.activeToolOrNull
import me.rerere.rikkahub.data.model.isExecuting
import me.rerere.rikkahub.data.model.isStreamingArguments
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.extractThinkingTitle
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.DurationUnit
import me.rerere.rikkahub.utils.JsonInstant

internal const val CHART_DISPLAY_TOOL_NAME = "chart_display"

/**
 * 思考步骤类型，用于分组 Reasoning、客户端 Tool、ServerTool 和 Notice
 */
sealed interface ThinkingStep {
    data class ReasoningStep(
        val reasoning: UIMessagePart.Reasoning,
    ) : ThinkingStep

    data class ToolStep(
        val tool: UIMessagePart.Tool,
    ) : ThinkingStep

    data class ServerToolStep(
        val tool: UIMessagePart.ServerTool,
    ) : ThinkingStep

    data class NoticeStep(
        val notice: UIMessagePart.Notice,
    ) : ThinkingStep
}

/**
 * 从思考步骤中选出当前真正处于进行中的步骤，用于文本样式折叠摘要。
 *
 * 优先级：
 * 1. 真正执行中的客户端工具（[UIMessagePart.Tool.isExecuting]，即 startedAt != null 且未完成）
 * 2. 正在流式生成参数的客户端工具（[UIMessagePart.Tool.isStreamingArguments]，即 streamingInputChars != null）
 * 3. 进行中的服务端工具或进行中的推理
 *
 * 队列中尚未开始执行（startedAt == null 且未流式生成参数）或等待审批的工具不会被误判为执行中。
 */
internal fun selectActiveThinkingStep(
    steps: List<ThinkingStep>,
    loading: Boolean,
): ThinkingStep? {
    if (!loading) return null
    steps.activeToolOrNull { (it as? ThinkingStep.ToolStep)?.tool }?.let { return it }
    return steps.lastOrNull { step ->
        when (step) {
            is ThinkingStep.ServerToolStep -> !step.tool.isFinished
            is ThinkingStep.ReasoningStep -> step.reasoning.finishedAt == null
            is ThinkingStep.ToolStep,
            is ThinkingStep.NoticeStep,
            -> false
        }
    }
}

/**
 * 折叠摘要的阶段切换键：同一工具在参数流式增长期间保持同一键，不触发逐 token 动画；
 * 仅在工具切换或阶段从“生成参数”切入“执行中”时触发一次阶段切换动画。
 */
internal fun thinkingStepContentKey(step: ThinkingStep?): String = when (step) {
    is ThinkingStep.ReasoningStep ->
        "reasoning:${step.reasoning.createdAt}:${step.reasoning.reasoning.extractThinkingTitle()}"

    is ThinkingStep.ToolStep -> when {
        step.tool.isStreamingArguments -> "tool:${step.tool.toolCallId}:streaming"
        step.tool.isExecuting -> "tool:${step.tool.toolCallId}:executing"
        else -> "tool:${step.tool.toolCallId}:idle"
    }

    is ThinkingStep.ServerToolStep -> "server_tool:${step.tool.toolCallId}"
    else -> "finished"
}

/**
 * 文本样式下思考链折叠后的一行摘要。
 *
 * 生成中显示正在进行的步骤，带加载动画：思考时显示思考标题和实时计时（没有标题时为"思考了 N 秒"），
 * 生成工具参数时显示“正在生成参数 · 通用工具名 · N 字符”，真正执行工具时显示“正在执行 · 工具标题”；
 * 否则汇总思考时长和工具调用次数，例如"思考了 5.2 秒 · 调用了 3 个工具"。
 */
@Composable
fun ThinkingStepsSummary(
    steps: List<ThinkingStep>,
    loading: Boolean,
    modifier: Modifier = Modifier,
    assistant: Assistant? = null,
) {
    val activeStep = selectActiveThinkingStep(steps = steps, loading = loading)
    // 只在阶段变化时（换了思考标题、换了工具、从生成参数进入执行、进入汇总）播放切换动画；
    // 同一阶段内的更新（计时、流式参数字符数增长）直接刷新，不触发动画
    AnimatedContent(
        targetState = activeStep,
        contentKey = ::thinkingStepContentKey,
        transitionSpec = {
            (slideInVertically { height -> height } + fadeIn())
                .togetherWith(slideOutVertically { height -> -height } + fadeOut())
                .using(SizeTransform(clip = true))
        },
        modifier = modifier,
    ) { step ->
        when (step) {
            is ThinkingStep.ReasoningStep -> ActiveReasoningSummary(reasoning = step.reasoning)

            is ThinkingStep.ToolStep -> {
                val tool = step.tool
                when {
                    tool.isStreamingArguments -> SummaryText(
                        text = streamingToolArgumentsLabel(tool, assistant, truncateLabel = true),
                        loading = true,
                        tabularNums = true,
                    )

                    tool.isExecuting -> {
                        val mcpTitle = rememberMcpServer(tool.toolName, assistant)?.toolDisplayName(tool.toolName)
                        val toolTitle = mcpTitle ?: if (tool.toolName == ASK_USER_TOOL_NAME) {
                            ToolUIRegistry.genericTitle(tool.toolName)
                        } else {
                            val arguments = remember(tool.toolCallId, tool.input) { tool.inputAsJson() }
                            ToolUIRegistry.resolve(tool.toolName).title(
                                ToolUIContext(
                                    tool = tool,
                                    arguments = arguments,
                                    content = null,
                                    loading = true,
                                    assistant = assistant,
                                )
                            )
                        }
                        SummaryText(
                            text = stringResource(R.string.tool_status_executing, toolTitle),
                            loading = true,
                        )
                    }

                    else -> SummaryText(text = finishedSummary(steps), loading = false)
                }
            }

            is ThinkingStep.ServerToolStep -> SummaryText(
                text = stringResource(R.string.chat_message_tool_call_generic, step.tool.toolName),
                loading = true,
            )

            else -> SummaryText(text = finishedSummary(steps), loading = false)
        }
    }
}

@Composable
private fun SummaryText(
    text: String,
    loading: Boolean,
    tabularNums: Boolean = false,
) {
    val baseStyle = summaryTextStyle()
    Text(
        text = text,
        style = if (tabularNums) baseStyle.copy(fontFeatureSettings = "tnum") else baseStyle,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.shimmer(isLoading = loading),
    )
}

/** 正在思考：有思考标题时显示"标题 3.2s"，否则显示"思考了 3.2 秒"，计时实时刷新 */
@Composable
private fun ActiveReasoningSummary(
    reasoning: UIMessagePart.Reasoning,
    modifier: Modifier = Modifier,
) {
    val duration by produceState(Clock.System.now() - reasoning.createdAt, reasoning.createdAt) {
        while (true) {
            value = Clock.System.now() - reasoning.createdAt
            delay(100)
        }
    }
    val title = reasoning.reasoning.extractThinkingTitle()
    val textStyle = summaryTextStyle()
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier.shimmer(isLoading = true),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title ?: stringResource(
                R.string.deep_thinking_seconds,
                duration.toDouble(DurationUnit.SECONDS).toFloat()
            ),
            style = textStyle,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        // 标题可能很长，计时单独放一个 Text，不会被省略号截掉
        if (title != null) {
            Text(
                text = duration.toString(DurationUnit.SECONDS, 1),
                style = textStyle,
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun summaryTextStyle(): TextStyle =
    MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalTextStyle.current.fontFamily)

@Composable
private fun finishedSummary(steps: List<ThinkingStep>): String {
    val thinkingDuration = steps.fold(Duration.ZERO) { acc, step ->
        val reasoning = (step as? ThinkingStep.ReasoningStep)?.reasoning ?: return@fold acc
        val finishedAt = reasoning.finishedAt ?: return@fold acc
        acc + (finishedAt - reasoning.createdAt)
    }
    val hasReasoning = steps.any { it is ThinkingStep.ReasoningStep }
    val toolCount = steps.count { it is ThinkingStep.ToolStep || it is ThinkingStep.ServerToolStep }

    val parts = buildList {
        if (hasReasoning) {
            add(
                stringResource(
                    R.string.deep_thinking_seconds,
                    thinkingDuration.toDouble(DurationUnit.SECONDS).toFloat()
                )
            )
        }
        // 文案写成"Tools used: N"这种与单复数无关的形式，不用 plurals
        if (toolCount > 0) {
            add(stringResource(R.string.chain_of_thought_summary_tools, toolCount))
        }
    }
    return parts.joinToString(" · ").ifEmpty {
        stringResource(R.string.chain_of_thought_summary_steps, steps.size)
    }
}

/**
 * 消息部分块类型，用于保持渲染顺序
 */
sealed interface MessagePartBlock {
    data class ThinkingBlock(val steps: List<ThinkingStep>) : MessagePartBlock
    data class ContentBlock(val part: UIMessagePart, val index: Int) : MessagePartBlock

    /** 成功执行的 chart_display 工具调用, 在正文中以图表卡片展示 */
    data class ChartBlock(val tool: UIMessagePart.Tool, val index: Int) : MessagePartBlock
    data class WorkspaceFileBlock(val index: Int, val tool: UIMessagePart.Tool) : MessagePartBlock
}

/**
 * 将 parts 分组成 ThinkingBlock 和 ContentBlock
 * 连续的 Reasoning、客户端 Tool、ServerTool 和 Notice 会被分组到一个 ThinkingBlock 中
 * 成功执行的 chart_display 和 workspace_present_file 拆成正文卡片 (会切断所在的 ThinkingBlock);
 * 生成中或失败的调用仍作为普通 ToolStep 展示
 */
fun List<UIMessagePart>.groupMessageParts(): List<MessagePartBlock> {
    val result = mutableListOf<MessagePartBlock>()
    var currentThinkingSteps = mutableListOf<ThinkingStep>()

    fun flushThinkingSteps() {
        if (currentThinkingSteps.isNotEmpty()) {
            result.add(MessagePartBlock.ThinkingBlock(currentThinkingSteps.toList()))
            currentThinkingSteps = mutableListOf()
        }
    }

    this.fastForEachIndexed { index, part ->
        when (part) {
            is UIMessagePart.Reasoning -> {
                currentThinkingSteps.add(ThinkingStep.ReasoningStep(part))
            }

            is UIMessagePart.Tool -> {
                when {
                    part.isSuccessfulChartDisplay() -> {
                        flushThinkingSteps()
                        result.add(MessagePartBlock.ChartBlock(part, index))
                    }

                    part.toolName == WORKSPACE_PRESENT_FILE_TOOL_NAME && part.isExecuted &&
                        WorkspacePresentedFile.fromToolOutput(part.output) != null -> {
                        flushThinkingSteps()
                        result.add(MessagePartBlock.WorkspaceFileBlock(index, part))
                    }

                    else -> currentThinkingSteps.add(ThinkingStep.ToolStep(part))
                }
            }

            is UIMessagePart.ServerTool -> {
                currentThinkingSteps.add(ThinkingStep.ServerToolStep(part))
            }

            is UIMessagePart.Notice -> {
                currentThinkingSteps.add(ThinkingStep.NoticeStep(part))
            }

            // 只承载 thoughtSignature 等元数据的空文本不显示，也不打断思考块；但带引用元数据的纯附件回复需保留
            is UIMessagePart.Text if part.text.isEmpty() && part.quotedText() == null -> Unit

            else -> {
                flushThinkingSteps()
                result.add(MessagePartBlock.ContentBlock(part, index))
            }
        }
    }
    flushThinkingSteps()
    return result
}

internal val GROUPABLE_SAFE_SETTINGS_READ_TOOLS: Set<String> = setOf(
    SettingsAgentToolNames.SETTINGS_OVERVIEW,
    SettingsAgentToolNames.SETTINGS_SCHEMA,
    SettingsAgentToolNames.SETTINGS_GET,
    SettingsAgentToolNames.LOREBOOK_SEARCH,
    SettingsAgentToolNames.EXTENSION_GET,
    SettingsAgentToolNames.SKILL_GET,
)

/**
 * 思考链展示节点：将连续且成功完成的同一安全设置只读工具折叠为单个可展开分组行，
 * 原始 [ThinkingStep] 列表仍用于实际步骤计数及流式/执行态判断。
 */
internal sealed interface ThinkingDisplayItem {
    val actualStepCount: Int

    data class Single(val step: ThinkingStep) : ThinkingDisplayItem {
        override val actualStepCount: Int get() = 1
    }

    data class SafeReadGroup(
        val toolName: String,
        val tools: List<UIMessagePart.Tool>,
    ) : ThinkingDisplayItem {
        override val actualStepCount: Int get() = tools.size
    }
}

internal fun isGroupableSafeSettingsRead(tool: UIMessagePart.Tool): Boolean {
    if (tool.toolName !in GROUPABLE_SAFE_SETTINGS_READ_TOOLS) return false
    if (!tool.isExecuted) return false
    if (tool.isPending || tool.isStreamingArguments || tool.isExecuting) return false
    if (tool.approvalState is ToolApprovalState.Denied) return false
    if (tool.output.any { it is UIMessagePart.Image }) return false
    val rawText = tool.output
        .filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .trim()
    if (rawText.isEmpty()) return false
    val outputJson = runCatching { JsonInstant.parseToJsonElement(rawText) }.getOrNull() ?: return false
    val hasError = outputJson.jsonObjectOrNull?.get("error").let { it != null && it !is JsonNull }
    return !hasError
}

/**
 * 按思考链展示样式生成展示节点：
 * - [ChainOfThoughtStyle.CARD]：每次工具调用独立成行，不合并连续安全只读分组。
 * - [ChainOfThoughtStyle.TEXT]：保持连续成功安全只读分组与折叠摘要行为。
 */
internal fun groupThinkingDisplayItems(
    steps: List<ThinkingStep>,
    style: ChainOfThoughtStyle,
): List<ThinkingDisplayItem> = when (style) {
    ChainOfThoughtStyle.CARD -> steps.map { ThinkingDisplayItem.Single(it) }
    ChainOfThoughtStyle.TEXT -> groupThinkingDisplayItems(steps)
}

/**
 * 将连续且成功完成的同一安全设置只读工具合并为单个可展开展示分组；
 * 单次读取、失败调用、等待审批、流式参数或执行中的步骤保持原样独立展示。
 */
internal fun groupThinkingDisplayItems(steps: List<ThinkingStep>): List<ThinkingDisplayItem> {
    if (steps.size < 2) return steps.map { ThinkingDisplayItem.Single(it) }
    val result = ArrayList<ThinkingDisplayItem>(steps.size)
    var index = 0
    while (index < steps.size) {
        val step = steps[index]
        val tool = (step as? ThinkingStep.ToolStep)?.tool
        if (tool != null && isGroupableSafeSettingsRead(tool)) {
            val run = mutableListOf(tool)
            var next = index + 1
            while (next < steps.size) {
                val nextTool = (steps[next] as? ThinkingStep.ToolStep)?.tool
                if (nextTool != null && nextTool.toolName == tool.toolName && isGroupableSafeSettingsRead(nextTool)) {
                    run.add(nextTool)
                    next++
                } else {
                    break
                }
            }
            if (run.size >= 2) {
                result.add(ThinkingDisplayItem.SafeReadGroup(toolName = tool.toolName, tools = run))
            } else {
                result.add(ThinkingDisplayItem.Single(step))
            }
            index = next
        } else {
            result.add(ThinkingDisplayItem.Single(step))
            index++
        }
    }
    return result
}

private fun UIMessagePart.Tool.isSuccessfulChartDisplay(): Boolean {
    if (toolName != CHART_DISPLAY_TOOL_NAME || !isExecuted) return false
    val outputText = output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
    val result = runCatching { JsonInstant.parseToJsonElement(outputText) }.getOrNull() as? JsonObject
    return (result?.get("success") as? JsonPrimitive)?.booleanOrNull == true
}
