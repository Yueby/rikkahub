package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.BubbleChatQuestion
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.isExecuting
import me.rerere.rikkahub.data.model.isStreamingArguments
import me.rerere.rikkahub.ui.components.message.tools.DefaultToolPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.components.message.tools.formatGeneratingToolArguments
import me.rerere.rikkahub.ui.components.message.tools.shellSucceeded
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import me.rerere.ai.ui.ServerToolStatus
import kotlinx.serialization.json.JsonNull
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.ui.components.ui.StepContentBlock
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.stepIconTint
import me.rerere.rikkahub.ui.components.ui.stepLabelColor
import me.rerere.rikkahub.ui.components.ui.stepLabelMaxLines
import me.rerere.rikkahub.ui.components.ui.stepLabelTextStyle
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.ui.components.DotLoading
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

@Composable
fun ChainOfThoughtScope.ChatMessageServerToolStep(tool: UIMessagePart.ServerTool) {
    val loading = !tool.isFinished
    val failed = tool.status == ServerToolStatus.FAILED
    ChainOfThoughtStep(
        icon = {
            if (loading) {
                DotLoading(size = 10.dp)
            } else {
                Icon(
                    imageVector = if (failed && style == ChainOfThoughtStyle.TEXT) HugeIcons.AlertCircle else HugeIcons.Tools,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = stepIconTint(failed = failed),
                )
            }
        },
        label = {
            Text(
                text = stringResource(R.string.chat_message_tool_call_generic, tool.toolName),
                style = stepLabelTextStyle,
                color = stepLabelColor(failed = failed),
                modifier = Modifier.shimmer(isLoading = loading),
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/** 发给模型的运行时通知，例如后台命令结束；展开后显示发给模型的原文 */
@Composable
fun ChainOfThoughtScope.ChatMessageNoticeStep(notice: UIMessagePart.Notice) {
    ChainOfThoughtStep(
        icon = {
            Icon(
                imageVector = HugeIcons.Notification01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = stepIconTint(),
            )
        },
        label = {
            Text(
                text = notice.title,
                style = stepLabelTextStyle,
                color = stepLabelColor(),
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        content = {
            StepContentBlock {
                Text(
                    text = notice.text,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

internal enum class ToolStepVisualState {
    STREAMING_ARGUMENTS,
    QUEUED,
    PENDING_APPROVAL,
    EXECUTING,
    COMPLETED,
}

internal fun resolveToolStepVisualState(
    tool: UIMessagePart.Tool,
    loading: Boolean,
): ToolStepVisualState = when {
    tool.isExecuted -> ToolStepVisualState.COMPLETED
    tool.isPending -> ToolStepVisualState.PENDING_APPROVAL
    loading && tool.isStreamingArguments -> ToolStepVisualState.STREAMING_ARGUMENTS
    loading && tool.isExecuting -> ToolStepVisualState.EXECUTING
    else -> ToolStepVisualState.QUEUED
}

@Composable
private fun ChainOfThoughtScope.StreamingToolArgumentsStep(
    tool: UIMessagePart.Tool,
) {
    val label = formatGeneratingToolArguments(
        toolName = tool.toolName,
        inputChars = tool.streamingInputChars ?: 0,
        truncateLabel = style == ChainOfThoughtStyle.TEXT,
    )
    ChainOfThoughtStep(
        icon = { DotLoading(size = 10.dp) },
        label = {
            Text(
                text = label,
                style = stepLabelTextStyle.copy(fontFeatureSettings = "tnum"),
                color = stepLabelColor(),
                modifier = Modifier.shimmer(isLoading = true),
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
fun ChainOfThoughtScope.ChatMessageToolStep(
    tool: UIMessagePart.Tool,
    loading: Boolean = false,
    assistant: Assistant? = null,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
) {
    val visualState = resolveToolStepVisualState(tool = tool, loading = loading)

    // 入参仍在流式生成时：绝不解析不完整 JSON、不计算 diff、不渲染占位摘要或详情页（包括 ask_user）
    if (visualState == ToolStepVisualState.STREAMING_ARGUMENTS) {
        StreamingToolArgumentsStep(tool = tool)
        return
    }

    // ask_user 是交互式问答流程, 不走注册式渲染框架
    if (tool.toolName == ASK_USER_TOOL_NAME) {
        AskUserToolStep(
            tool = tool,
            isExecuting = visualState == ToolStepVisualState.EXECUTING,
            onToolAnswer = onToolAnswer,
        )
        return
    }

    val isExecuting = visualState == ToolStepVisualState.EXECUTING
    val isQueued = visualState == ToolStepVisualState.QUEUED
    val isCompleted = visualState == ToolStepVisualState.COMPLETED
    val renderer = remember(tool.toolName) { ToolUIRegistry.resolve(tool.toolName) }
    val parsedArguments = remember(tool.input) { tool.inputAsJson() }
    val outputJson = remember(tool.isExecuted, tool.output) {
        if (tool.isExecuted) {
            runCatching {
                JsonInstant.parseToJsonElement(
                    tool.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                )
            }.getOrNull()
        } else {
            null
        }
    }
    // 输出不是 JSON (例如超长被截断后只剩文本预览) 时, 定制渲染器读不到任何字段, 详情改用默认渲染展示原文
    val outputUnparsable = tool.isExecuted && outputJson == null
    val context = remember(tool, parsedArguments, outputJson, isExecuting, assistant) {
        ToolUIContext(
            tool = tool,
            arguments = parsedArguments,
            content = if (tool.isExecuted) outputJson ?: JsonObject(emptyMap()) else null,
            loading = isExecuting,
            assistant = assistant,
        )
    }

    var showResult by remember { mutableStateOf(false) }
    var showDenyDialog by remember { mutableStateOf(false) }
    // 文本样式的步骤内容默认收起
    var expanded by remember { mutableStateOf(style == ChainOfThoughtStyle.CARD) }
    val isPending = tool.isPending
    val isDenied = tool.approvalState is ToolApprovalState.Denied
    val shellResult = if (tool.toolName == "workspace_shell") shellSucceeded(outputJson) else true
    val failed = isDenied || shellResult == false ||
        outputJson?.jsonObjectOrNull?.get("error").let { it != null && it !is JsonNull }
    val images = tool.output.filterIsInstance<UIMessagePart.Image>()
    val duration = rememberToolDuration(tool, isExecuting)

    // 摘要由注册的渲染器决定; 图片输出与拒绝原因为所有工具通用
    val hasExtraContent = renderer.hasSummary(context) || isDenied || images.isNotEmpty()
    // 行点击固定用来打开详情，没有地方切换展开，文本样式下普通摘要就一直收起；
    // 但等待审批（要看清批准的是什么）、被拒绝（拒绝原因）、有图片输出时必须直接显示
    val alwaysShowContent = isPending || isDenied || images.isNotEmpty()

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        contentVisible = expanded || alwaysShowContent,
        icon = {
            if (isExecuting) {
                DotLoading(
                    size = 10.dp
                )
            } else {
                Icon(
                    imageVector = if (failed && style == ChainOfThoughtStyle.TEXT) {
                        HugeIcons.AlertCircle
                    } else {
                        renderer.icon(context)
                    },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (isQueued) {
                        stepIconTint().copy(alpha = 0.6f)
                    } else {
                        stepIconTint(failed = failed)
                    },
                )
            }
        },
        label = {
            val baseTitle = renderer.title(context)
            val labelText = if (isExecuting) {
                stringResource(R.string.tool_status_executing, baseTitle)
            } else {
                baseTitle
            }
            Text(
                text = labelText,
                style = stepLabelTextStyle,
                color = if (isQueued) {
                    stepLabelColor().copy(alpha = 0.7f)
                } else {
                    stepLabelColor(failed = failed)
                },
                modifier = Modifier.shimmer(isLoading = isExecuting),
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = when {
            isPending && onToolApproval != null -> {
                {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalIconButton(
                            onClick = { showDenyDialog = true },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Cancel01,
                                contentDescription = stringResource(R.string.chat_message_tool_deny),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        FilledTonalIconButton(
                            onClick = { onToolApproval(tool.toolCallId, true, "") },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Tick01,
                                contentDescription = stringResource(R.string.chat_message_tool_approve),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            isExecuting && duration != null && duration >= 100.milliseconds -> {
                {
                    Text(
                        text = duration.toString(DurationUnit.SECONDS, 1),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = stepLabelColor(),
                        modifier = Modifier.shimmer(isLoading = true),
                    )
                }
            }

            isCompleted -> {
                val completedDuration = duration?.takeIf { it >= 100.milliseconds }
                val showCardErrorIcon = failed && style == ChainOfThoughtStyle.CARD
                val showSuccessIcon = !failed && shellResult == true
                if (completedDuration != null || showCardErrorIcon || showSuccessIcon) {
                    {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (completedDuration != null) {
                                Text(
                                    text = completedDuration.toString(DurationUnit.SECONDS, 1),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = stepLabelColor(failed = failed),
                                )
                            }
                            if (showSuccessIcon) {
                                Icon(
                                    imageVector = HugeIcons.Tick01,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = stepLabelColor(),
                                )
                            } else if (showCardErrorIcon) {
                                Icon(
                                    imageVector = HugeIcons.AlertCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                } else {
                    null
                }
            }

            else -> null
        },
        onClick = { showResult = true },
        content = if (hasExtraContent) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    renderer.Summary(context)
                    if (images.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.wrapContentWidth(),
                        ) {
                            items(images) { image ->
                                ZoomableAsyncImage(
                                    model = image.url,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .height(64.dp)
                                        .wrapContentWidth(),
                                )
                            }
                        }
                    }
                    if (isDenied) {
                        val reason = (tool.approvalState as ToolApprovalState.Denied).reason
                        Text(
                            text = stringResource(R.string.chat_message_tool_denied) +
                                if (reason.isNotBlank()) ": $reason" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        } else {
            null
        },
    )

    if (showDenyDialog && onToolApproval != null) {
        ToolDenyReasonDialog(
            onDismiss = { showDenyDialog = false },
            onConfirm = { reason ->
                showDenyDialog = false
                onToolApproval(tool.toolCallId, false, reason)
            }
        )
    }

    if (showResult) {
        ModalBottomSheet(
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
            ),
            onDismissRequest = { showResult = false },
            content = {
                if (outputUnparsable) {
                    DefaultToolPreview(context = context)
                } else {
                    renderer.Preview(
                        context = context,
                        onDismissRequest = { showResult = false },
                    )
                }
            },
        )
    }
}

/**
 * 连续成功的同一安全设置只读工具分组行：默认折叠为一行摘要，展开后列出每次调用的标题与摘要，
 * 点击任意子项可打开该次调用的完整详情 BottomSheet。
 */
@Composable
fun ChainOfThoughtScope.ChatMessageSafeReadGroupStep(
    toolName: String,
    tools: List<UIMessagePart.Tool>,
    assistant: Assistant? = null,
) {
    if (tools.isEmpty()) return
    val renderer = remember(toolName) { ToolUIRegistry.resolve(toolName) }
    val groupKey = remember(toolName, tools.firstOrNull()?.toolCallId) {
        "read_group:$toolName:${tools.firstOrNull()?.toolCallId.orEmpty()}"
    }
    var expanded by remember(groupKey) { mutableStateOf(false) }
    var selectedToolKey by remember(groupKey) { mutableStateOf<String?>(null) }

    val itemContexts = remember(tools, assistant) {
        tools.mapIndexed { index, tool ->
            val args = tool.inputAsJson()
            val outputJson = runCatching {
                JsonInstant.parseToJsonElement(
                    tool.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                )
            }.getOrNull()
            val key = tool.toolCallId.ifBlank { "$groupKey:$index" }
            val duration = if (tool.startedAt != null && tool.finishedAt != null) {
                (tool.finishedAt!! - tool.startedAt!!).takeIf { it >= 100.milliseconds }
            } else {
                null
            }
            Triple(
                key,
                ToolUIContext(
                    tool = tool,
                    arguments = args,
                    content = outputJson ?: JsonObject(emptyMap()),
                    loading = false,
                    assistant = assistant,
                ),
                duration,
            )
        }
    }

    val totalDuration = remember(tools) {
        var total = Duration.ZERO
        var anyTimed = false
        for (tool in tools) {
            val started = tool.startedAt
            val finished = tool.finishedAt
            if (started != null && finished != null) {
                total += (finished - started)
                anyTimed = true
            }
        }
        total.takeIf { anyTimed && it >= 100.milliseconds }
    }

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        icon = {
            Icon(
                imageVector = renderer.icon(itemContexts.first().second),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = stepIconTint(),
            )
        },
        label = {
            val genericTitle = ToolUIRegistry.genericTitle(toolName)
            Text(
                text = stringResource(R.string.ex_agent_read_group, genericTitle, tools.size),
                style = stepLabelTextStyle.copy(fontFeatureSettings = "tnum"),
                color = stepLabelColor(),
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (totalDuration != null) {
                    Text(
                        text = totalDuration.toString(DurationUnit.SECONDS, 1),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = stepLabelColor(),
                    )
                }
                Icon(
                    imageVector = HugeIcons.Tick01,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = stepLabelColor(),
                )
            }
        },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemContexts.fastForEachIndexed { index, (itemKey, itemContext, itemDuration) ->
                    val shape = cardGroupItemShape(index = index, count = itemContexts.size)
                    Surface(
                        onClick = { selectedToolKey = itemKey },
                        modifier = Modifier.fillMaxWidth(),
                        shape = shape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = renderer.title(itemContext),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (itemDuration != null) {
                                    Text(
                                        text = itemDuration.toString(DurationUnit.SECONDS, 1),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(
                                    imageVector = HugeIcons.ArrowRight01,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (renderer.hasSummary(itemContext)) {
                                renderer.Summary(itemContext)
                            }
                        }
                    }
                }
            }
        },
    )

    val selectedContext = selectedToolKey?.let { key ->
        itemContexts.firstOrNull { it.first == key }?.second
    }
    if (selectedContext != null) {
        ModalBottomSheet(
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
            onDismissRequest = { selectedToolKey = null },
            content = {
                renderer.Preview(
                    context = selectedContext,
                    onDismissRequest = { selectedToolKey = null },
                )
            },
        )
    }
}

/**
 * 工具执行耗时；执行中随时间刷新，没有计时（拒绝、问答、旧消息）时为 null
 */
@Composable
private fun rememberToolDuration(tool: UIMessagePart.Tool, loading: Boolean): Duration? {
    val startedAt = tool.startedAt
    val finishedAt = tool.finishedAt
    val running = loading && startedAt != null && finishedAt == null
    val now by produceState(Clock.System.now(), running) {
        while (running) {
            value = Clock.System.now()
            delay(100)
        }
    }
    return when {
        startedAt == null -> null
        finishedAt != null -> finishedAt - startedAt
        running -> now - startedAt
        else -> null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChainOfThoughtScope.AskUserToolStep(
    tool: UIMessagePart.Tool,
    isExecuting: Boolean,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)?,
) {
    val isPending = tool.isPending
    val isAnswered = tool.approvalState is ToolApprovalState.Answered
    val arguments = remember(tool.input) { tool.inputAsJson() }

    // Parse questions from arguments
    val questions = remember(arguments) {
        runCatching {
            arguments.jsonObject["questions"]?.jsonArray?.map { q ->
                val obj = q.jsonObject
                AskUserQuestion(
                    id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "",
                    question = obj["question"]?.jsonPrimitive?.contentOrNull ?: "",
                    options = obj["options"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList(),
                    selectionType = obj["selection_type"]?.jsonPrimitive?.contentOrNull ?: "text"
                )
            } ?: emptyList()
        }.getOrElse { emptyList() }
    }

    // Track answers for text/single questions
    val answers = remember { mutableStateMapOf<String, String>() }
    // Track selected options for multi questions
    val multiAnswers = remember { mutableStateMapOf<String, Set<String>>() }

    val firstQuestion = questions.firstOrNull()?.question ?: "..."

    // 等待回答时必须展开，否则看不到问题和输入框
    var expanded by remember { mutableStateOf(style == ChainOfThoughtStyle.CARD || isPending) }
    LaunchedEffect(isPending) {
        if (isPending) expanded = true
    }

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        icon = {
            if (isExecuting) {
                DotLoading(size = 10.dp)
            } else {
                Icon(
                    imageVector = HugeIcons.BubbleChatQuestion,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = stepIconTint(),
                )
            }
        },
        label = {
            Text(
                text = if (questions.size <= 1) firstQuestion else stringResource(
                    R.string.chat_message_tool_ask_questions,
                    questions.size
                ),
                style = stepLabelTextStyle,
                color = stepLabelColor(),
                modifier = Modifier.shimmer(isLoading = isExecuting),
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = if (tool.isExecuted && !isPending) {
            {
                Icon(
                    imageVector = HugeIcons.Tick01,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = stepLabelColor(),
                )
            }
        } else {
            null
        },
        content = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                questions.forEach { q ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = q.question,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )

                        if (isPending && onToolAnswer != null) {
                            if (q.options.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    q.options.forEach { option ->
                                        val selectedOptions = multiAnswers[q.id] ?: emptySet()
                                        FilterChip(
                                            selected = if (q.selectionType == "multi") {
                                                option in selectedOptions
                                            } else {
                                                answers[q.id] == option
                                            },
                                            onClick = {
                                                if (q.selectionType == "multi") {
                                                    multiAnswers[q.id] = if (option in selectedOptions) {
                                                        selectedOptions - option
                                                    } else {
                                                        selectedOptions + option
                                                    }
                                                } else {
                                                    answers[q.id] = option
                                                }
                                            },
                                            label = {
                                                Text(
                                                    text = option,
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            },
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = answers[q.id] ?: "",
                                onValueChange = { answers[q.id] = it },
                                modifier = Modifier.fillMaxWidth(),
                                textStyle = MaterialTheme.typography.bodySmall,
                                singleLine = false,
                                minLines = 1,
                                maxLines = 3,
                            )
                        } else if (isAnswered) {
                            // Show the user's answer
                            val answeredState = tool.approvalState as ToolApprovalState.Answered
                            val answerJson = runCatching {
                                JsonInstant.parseToJsonElement(answeredState.answer)
                            }.getOrNull()
                            val answerText = answerJson?.jsonObject?.get("answers")
                                ?.jsonObject?.get(q.id)?.jsonPrimitive?.contentOrNull
                                ?: answeredState.answer
                            Text(
                                text = answerText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                // Submit button
                if (isPending && onToolAnswer != null) {
                    FilledTonalButton(
                        onClick = {
                            val answerPayload = buildJsonObject {
                                put("answers", buildJsonObject {
                                    questions.forEach { q ->
                                        when (q.selectionType) {
                                            "multi" -> put(q.id, JsonPrimitive(
                                                (multiAnswers[q.id].orEmpty().toList() +
                                                    listOfNotNull(answers[q.id]?.takeIf { it.isNotBlank() }))
                                                    .joinToString(", ")
                                            ))
                                            else -> put(q.id, JsonPrimitive(answers[q.id] ?: ""))
                                        }
                                    }
                                })
                            }
                            onToolAnswer(tool.toolCallId, answerPayload.toString())
                        },
                        enabled = questions.all { q ->
                            when (q.selectionType) {
                                "multi" -> !multiAnswers[q.id].isNullOrEmpty() || !answers[q.id].isNullOrBlank()
                                else -> !answers[q.id].isNullOrBlank()
                            }
                        },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Tick01,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.chat_message_tool_submit),
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        },
    )
}

private data class AskUserQuestion(
    val id: String,
    val question: String,
    val options: List<String>,
    val selectionType: String = "text", // "text" | "single" | "multi"
)

@Composable
private fun ToolDenyReasonDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var reason by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.chat_message_tool_deny_dialog_title))
        },
        text = {
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it },
                label = { Text(stringResource(R.string.chat_message_tool_deny_dialog_hint)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                minLines = 2,
                maxLines = 4
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(reason) }) {
                Text(stringResource(R.string.chat_message_tool_deny))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}
