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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.BubbleChatQuestion
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.ExclamationMark
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.findByMcpToolName
import me.rerere.rikkahub.data.ai.mcp.toolDisplayName
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.enhancement.settingsagent.compactRedactedQuery
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.isExecuting
import me.rerere.rikkahub.data.model.isStreamingArguments
import me.rerere.rikkahub.ui.components.ai.McpServerIcon
import me.rerere.rikkahub.ui.components.message.tools.DefaultToolPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolCompactEditPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.components.message.tools.formatGeneratingToolArguments
import me.rerere.rikkahub.ui.components.message.tools.formatToolInputCharCount
import me.rerere.rikkahub.ui.components.message.tools.getStringContent
import me.rerere.rikkahub.ui.components.message.tools.shellSucceeded
import me.rerere.rikkahub.ui.components.message.tools.toolRowTitle
import me.rerere.rikkahub.ui.components.message.tools.truncateToolProgressLabel
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import me.rerere.ai.ui.ServerToolStatus
import kotlinx.serialization.json.JsonNull
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.StepContentBlock
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.stepIconTint
import me.rerere.rikkahub.ui.components.ui.stepLabelColor
import me.rerere.rikkahub.ui.components.ui.stepLabelMaxLines
import me.rerere.rikkahub.ui.components.ui.stepLabelTextStyle
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.ui.components.DotLoading
import me.rerere.ui.components.FormItem
import me.rerere.ui.components.SimpleInputDialog
import me.rerere.ui.theme.semanticColors
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

@Composable
fun ChainOfThoughtScope.ChatMessageServerToolStep(
    tool: UIMessagePart.ServerTool,
    interactive: Boolean = true,
) {
    val loading = !tool.isFinished
    val failed = tool.status == ServerToolStatus.FAILED
    val completedCard = !loading && style == ChainOfThoughtStyle.CARD
    val title = serverToolTitle(tool)
    val canOpen = interactive && completedCard && (tool.input.hasServerToolData() || tool.output.hasServerToolData())
    var showDetails by remember(tool.toolCallId, canOpen) { mutableStateOf(false) }
    ChainOfThoughtStep(
        icon = {
            if (loading) {
                DotLoading(size = 10.dp)
            } else if (failed && style == ChainOfThoughtStyle.TEXT) {
                ToolStatusIcon(ToolCompletionStatus.FAILED)
            } else {
                Icon(
                    imageVector = HugeIcons.Tools,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = stepIconTint(failed = failed),
                )
            }
        },
        label = {
            Text(
                text = title,
                style = stepLabelTextStyle,
                color = stepLabelColor(failed = failed),
                modifier = Modifier.shimmer(isLoading = loading),
                maxLines = if (completedCard) 1 else stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = if (completedCard && failed) {
            { ToolStatusIcon(ToolCompletionStatus.FAILED) }
        } else {
            null
        },
        onClick = if (canOpen) ({ showDetails = true }) else null,
    )

    if (showDetails) {
        EditorSheet(page = tool.toolCallId, onDismiss = { showDetails = false }) {
            EditorPage(title = title, onCancel = { showDetails = false }) {
                ServerToolData(stringResource(R.string.chat_message_usage_input), tool.input)
                ServerToolData(stringResource(R.string.chat_message_tool_call_result), tool.output)
            }
        }
    }
}

@Composable
private fun serverToolTitle(tool: UIMessagePart.ServerTool): String {
    val action = when (tool.toolName.lowercase()) {
        "web_search", "google_search" -> R.string.tool_ui_search_web_default
        "file_search" -> R.string.tool_ui_file_search
        "url_context", "web_fetch" -> R.string.chat_message_tool_scrape_web
        "code_execution", "code_interpreter", "bash_code_execution" -> R.string.tool_ui_code_execution
        "image_generation" -> R.string.setting_page_built_in_tools_image_generation
        else -> return if (tool.toolName.isBlank()) {
            stringResource(R.string.chat_message_tool_call_title)
        } else {
            stringResource(R.string.chat_message_tool_call_generic, ToolUIRegistry.displayToolName(tool.toolName))
        }
    }
    // 不从任意服务端工具的入参推断标题。搜索接口可能传单条 query 或 queries 数组。
    val query = remember(action, tool.input, tool.status) {
        if (tool.status != ServerToolStatus.COMPLETED ||
            (action != R.string.tool_ui_search_web_default && action != R.string.tool_ui_file_search)
        ) return@remember null
        val queries = tool.input?.jsonObjectOrNull?.get("queries") as? JsonArray
        compactRedactedQuery(tool.input.getStringContent("query") ?: (queries?.firstOrNull() as? JsonPrimitive)?.contentOrNull)
    }
    return toolRowTitle(stringResource(action), query)
}

private fun JsonElement?.hasServerToolData(): Boolean = when (this) {
    null, JsonNull -> false
    is JsonArray -> isNotEmpty()
    is JsonObject -> isNotEmpty()
    is JsonPrimitive -> content.isNotBlank()
}

@Composable
private fun ServerToolData(label: String, value: JsonElement?) {
    if (value == null || !value.hasServerToolData()) return
    FormItem(label = { Text(label) }) {
        val plainText = value is JsonPrimitive && value.isString
        HighlightCodeBlock(
            code = remember(value) {
                if (plainText) value.jsonPrimitive.content else JsonInstantPretty.encodeToString(value)
            },
            language = if (plainText) "text" else "json",
            modifier = Modifier.fillMaxWidth(),
        )
    }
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
internal fun streamingToolArgumentsLabel(
    tool: UIMessagePart.Tool,
    assistant: Assistant?,
    truncateLabel: Boolean,
): String {
    val inputChars = tool.streamingInputChars ?: 0
    val title = rememberMcpServer(tool.toolName, assistant)?.toolDisplayName(tool.toolName)
        ?: return formatGeneratingToolArguments(tool.toolName, inputChars, truncateLabel)
    return stringResource(
        R.string.tool_status_generating_arguments,
        if (truncateLabel) truncateToolProgressLabel(title) else title,
        formatToolInputCharCount(inputChars),
    )
}

@Composable
private fun ChainOfThoughtScope.StreamingToolArgumentsStep(
    tool: UIMessagePart.Tool,
    assistant: Assistant?,
) {
    val label = streamingToolArgumentsLabel(tool, assistant, truncateLabel = style == ChainOfThoughtStyle.TEXT)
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
        StreamingToolArgumentsStep(tool = tool, assistant = assistant)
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

    val mcpServer = rememberMcpServer(tool.toolName, assistant)

    var showResult by remember { mutableStateOf(false) }
    var showDenyDialog by remember { mutableStateOf(false) }
    // 文本样式的步骤内容默认收起
    var expanded by remember { mutableStateOf(style == ChainOfThoughtStyle.CARD) }
    val isPending = tool.isPending
    val isDenied = tool.approvalState is ToolApprovalState.Denied
    val shellResult = if (tool.toolName == "workspace_shell") shellSucceeded(outputJson) else true
    val hasToolError = isDenied || shellResult == false ||
        outputJson?.jsonObjectOrNull?.get("error").let { it != null && it !is JsonNull }
    val failed = hasToolError || context.memoryRead?.allMissing == true
    val images = tool.output.filterIsInstance<UIMessagePart.Image>()
    val duration = rememberToolDuration(tool, isExecuting)

    // 后台命令尚无退出状态，继续显示实时进度。已成功的卡片仅按需展示轻量编辑预览，全量差异在详情中计算。
    val isCompactCompletedCardRow = style == ChainOfThoughtStyle.CARD && isCompleted && !hasToolError && shellResult == true
    // 审批必须显示实际调用的连接器和工具名，不能由服务器自定义的标题代替。
    val pendingMcp = isPending && tool.toolName.startsWith("mcp__")
    val baseTitle = when {
        pendingMcp -> renderer.title(context)
        mcpServer != null -> mcpServer.toolDisplayName(tool.toolName)
        isCompactCompletedCardRow -> renderer.compactTitle(context)
        else -> renderer.title(context)
    }
    val compactEditPreview = if (isCompactCompletedCardRow) {
        renderer.compactEditPreview(context)?.let { preview ->
            val dedupedTarget = preview.target?.takeUnless { target ->
                baseTitle.split(" · ").any { it == target }
            }
            preview.copy(target = dedupedTarget).takeUnless { it.isEmpty }
        }
    } else {
        null
    }
    val showRendererSummary = !isCompactCompletedCardRow && renderer.hasSummary(context)
    // 摘要由注册的渲染器决定; 图片输出与拒绝原因为所有工具通用
    val hasExtraContent = compactEditPreview != null || showRendererSummary || isDenied || images.isNotEmpty()
    // 行点击固定用来打开详情，没有地方切换展开，文本样式下普通摘要就一直收起；
    // 但等待审批（要看清批准的是什么）、被拒绝（拒绝原因）、有图片输出或卡片紧凑编辑预览时直接显示
    val alwaysShowContent = compactEditPreview != null || isPending || isDenied || images.isNotEmpty()

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        contentVisible = expanded || alwaysShowContent,
        icon = {
            if (isExecuting) {
                DotLoading(size = 10.dp)
            } else if (style == ChainOfThoughtStyle.TEXT && (isDenied || failed)) {
                ToolStatusIcon(if (isDenied) ToolCompletionStatus.DENIED else ToolCompletionStatus.FAILED)
            } else {
                val stepIcon = @Composable {
                    Icon(
                        imageVector = if (mcpServer != null) HugeIcons.McpServer else renderer.icon(context),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (isQueued) {
                            stepIconTint().copy(alpha = 0.6f)
                        } else {
                            stepIconTint(failed = failed && !isDenied)
                        },
                    )
                }
                if (mcpServer != null) {
                    McpServerIcon(
                        server = mcpServer,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        fallback = stepIcon,
                    )
                } else {
                    stepIcon()
                }
            }
        },
        label = {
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
                    stepLabelColor(failed = failed && !isDenied)
                },
                modifier = Modifier.shimmer(isLoading = isExecuting),
                maxLines = when {
                    pendingMcp -> Int.MAX_VALUE
                    isCompactCompletedCardRow -> 1
                    else -> stepLabelMaxLines
                },
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = when {
            isPending && onToolApproval != null -> {
                {
                    val approvalShapes = IconButtonDefaults.shapes(
                        shape = IconButtonDefaults.extraSmallRoundShape,
                        pressedShape = IconButtonDefaults.extraSmallPressedShape,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalIconButton(
                            onClick = { showDenyDialog = true },
                            shapes = approvalShapes,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                            modifier = Modifier.size(IconButtonDefaults.extraSmallContainerSize()),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Cancel01,
                                contentDescription = stringResource(R.string.chat_message_tool_deny),
                                modifier = Modifier.size(IconButtonDefaults.extraSmallIconSize),
                            )
                        }
                        FilledIconButton(
                            onClick = { onToolApproval(tool.toolCallId, true, "") },
                            shapes = approvalShapes,
                            modifier = Modifier.size(IconButtonDefaults.extraSmallContainerSize()),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Tick02,
                                contentDescription = stringResource(R.string.chat_message_tool_approve),
                                modifier = Modifier.size(IconButtonDefaults.extraSmallIconSize),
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
                val completionStatus = when {
                    style != ChainOfThoughtStyle.CARD -> null
                    isDenied -> ToolCompletionStatus.DENIED
                    failed -> ToolCompletionStatus.FAILED
                    else -> null
                }
                if (completedDuration != null || completionStatus != null) {
                    {
                        ToolCompletedExtra(
                            duration = completedDuration,
                            status = completionStatus,
                            failed = failed && !isDenied,
                        )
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
                    if (compactEditPreview != null) {
                        CompactToolEditPreview(preview = compactEditPreview)
                    }
                    if (showRendererSummary) {
                        renderer.Summary(context)
                    }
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
internal fun CompactToolEditPreview(preview: ToolCompactEditPreview) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val primary = MaterialTheme.colorScheme.primary
    val targetStyle = remember(onSurface) {
        SpanStyle(color = onSurface, fontWeight = FontWeight.Medium)
    }
    val oldValueStyle = remember {
        SpanStyle(textDecoration = TextDecoration.LineThrough)
    }
    val newValueStyle = remember(primary) {
        SpanStyle(color = primary, fontWeight = FontWeight.SemiBold)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        preview.target?.let { target ->
            val styledTarget = remember(target, targetStyle) {
                val head = target.substringBeforeLast(" · ")
                buildAnnotatedString {
                    withStyle(targetStyle) { append(head) }
                    append(target.substring(head.length))
                }
            }
            Text(
                text = styledTarget,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        preview.changes.forEach { line ->
            Text(
                text = line,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        preview.overflow?.let { more ->
            Text(
                text = more,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (preview.hasDiff) {
            val addLabel = stringResource(R.string.add)
            val deleteLabel = stringResource(R.string.ex_agent_edit_op_delete)
            val diffText = remember(
                preview.removedLine,
                preview.addedLine,
                addLabel,
                deleteLabel,
                oldValueStyle,
                newValueStyle,
            ) {
                buildAnnotatedString {
                    when {
                        preview.removedLine != null && preview.addedLine != null -> {
                            withStyle(oldValueStyle) { append(preview.removedLine) }
                            append("\u2002")
                            withStyle(newValueStyle) { append(preview.addedLine) }
                        }

                        preview.removedLine != null -> {
                            append(deleteLabel)
                            append("\u2002")
                            withStyle(oldValueStyle) { append(preview.removedLine) }
                        }

                        preview.addedLine != null -> {
                            append(addLabel)
                            append("\u2002")
                            withStyle(newValueStyle) { append(preview.addedLine) }
                        }
                    }
                }
            }
            Text(
                text = diffText,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
        extra = if (totalDuration != null) {
            { ToolCompletedExtra(duration = totalDuration, status = null) }
        } else {
            null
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
                                    text = renderer.compactTitle(itemContext),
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

@Composable
internal fun rememberMcpServer(toolName: String, assistant: Assistant?): McpServerConfig? {
    val servers = LocalSettings.current.mcpServers
    val preferredIds = assistant?.mcpServers.orEmpty()
    return remember(servers, toolName, preferredIds) { servers.findByMcpToolName(toolName, preferredIds) }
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
        extra = if (tool.isExecuted && tool.approvalState is ToolApprovalState.Denied) {
            { ToolStatusIcon(ToolCompletionStatus.DENIED) }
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
                                shape = MaterialTheme.shapes.medium,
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
                            imageVector = HugeIcons.Tick02,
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

private enum class ToolCompletionStatus {
    FAILED,
    DENIED,
}

@Composable
private fun ToolStatusIcon(
    status: ToolCompletionStatus,
    modifier: Modifier = Modifier,
) {
    val imageVector = when (status) {
        ToolCompletionStatus.FAILED -> HugeIcons.ExclamationMark
        ToolCompletionStatus.DENIED -> HugeIcons.Cancel01
    }
    val contentDescription = stringResource(
        when (status) {
            ToolCompletionStatus.FAILED -> R.string.error_title_operation
            ToolCompletionStatus.DENIED -> R.string.chat_message_tool_denied
        }
    )
    val tint = when (status) {
        ToolCompletionStatus.FAILED -> MaterialTheme.semanticColors.error.foreground
        ToolCompletionStatus.DENIED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        modifier = modifier.size(IconButtonDefaults.extraSmallIconSize),
        tint = tint,
    )
}

@Composable
private fun ChainOfThoughtScope.ToolCompletedExtra(
    duration: Duration?,
    status: ToolCompletionStatus?,
    failed: Boolean = false,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (duration != null) {
            Text(
                text = duration.toString(DurationUnit.SECONDS, 1),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = stepLabelColor(failed = failed),
            )
        }
        if (status != null) {
            ToolStatusIcon(status = status)
        }
    }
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

    SimpleInputDialog(
        title = stringResource(R.string.chat_message_tool_deny_dialog_title),
        value = reason,
        onValueChange = { reason = it },
        onDismiss = onDismiss,
        onConfirm = { onConfirm(reason) },
        confirmText = stringResource(R.string.chat_message_tool_deny),
        cancelText = stringResource(android.R.string.cancel),
        label = stringResource(R.string.chat_message_tool_deny_dialog_hint),
        minLines = 2,
        maxLines = 4,
    )
}
