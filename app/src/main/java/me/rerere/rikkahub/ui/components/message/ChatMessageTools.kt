package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.text.style.LineBreak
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
import me.rerere.hugeicons.stroke.SecurityCheck
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.findByMcpToolName
import me.rerere.rikkahub.data.ai.mcp.toolDisplayName
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.enhancement.settingsagent.safeAgentLabel
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.isExecuting
import me.rerere.rikkahub.data.model.isStreamingArguments
import me.rerere.rikkahub.ui.components.ai.McpServerIcon
import me.rerere.rikkahub.ui.components.message.tools.DefaultToolPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolCompactEditPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolContextScope
import me.rerere.rikkahub.ui.components.message.tools.ToolQueryLine
import me.rerere.rikkahub.ui.components.message.tools.ToolExpandToggleRow
import me.rerere.rikkahub.ui.components.message.tools.ToolSegmentedItemSurface
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLabel
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLine
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.components.message.tools.getStringContent
import me.rerere.rikkahub.ui.components.message.tools.shellSucceeded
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
    val title = serverToolActionTitle(tool)
    val query = remember(tool.toolName, tool.input, tool.status) {
        serverToolQuery(tool)
    }
    val unknownToolName = remember(tool.toolName) {
        serverToolUnknownName(tool)
    }
    val hasContent = query != null || unknownToolName != null
    val canOpen = interactive && completedCard && (tool.input.hasServerToolData() || tool.output.hasServerToolData())
    var showDetails by remember(tool.toolCallId, canOpen) { mutableStateOf(false) }
    ControlledChainOfThoughtStep(
        expanded = hasContent,
        onExpandedChange = null,
        contentVisible = hasContent,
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
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = if (completedCard && failed) {
            { ToolStatusIcon(ToolCompletionStatus.FAILED) }
        } else {
            null
        },
        onClick = if (canOpen) ({ showDetails = true }) else null,
        content = if (hasContent) {
            {
                if (query != null) {
                    ToolQueryLine(query = query)
                } else if (unknownToolName != null) {
                    ToolTargetLine(
                        target = ToolTargetLabel(primary = unknownToolName, monospacePrimary = true),
                        maxLines = 2,
                    )
                }
            }
        } else {
            null
        },
    )

    if (showDetails) {
        EditorSheet(page = tool.toolCallId, onDismiss = { showDetails = false }) {
            EditorPage(title = title, onCancel = { showDetails = false }) {
                if (unknownToolName != null) {
                    ToolTargetLine(
                        target = ToolTargetLabel(primary = unknownToolName, monospacePrimary = true),
                        maxLines = Int.MAX_VALUE,
                    )
                }
                ServerToolData(stringResource(R.string.chat_message_usage_input), tool.input)
                ServerToolData(stringResource(R.string.chat_message_tool_call_result), tool.output)
            }
        }
    }
}

private fun serverToolActionRes(toolName: String): Int? = when (toolName.lowercase()) {
    "web_search", "google_search" -> R.string.tool_ui_search_web_default
    "file_search" -> R.string.tool_ui_file_search
    "url_context", "web_fetch" -> R.string.chat_message_tool_scrape_web
    "code_execution", "code_interpreter", "bash_code_execution" -> R.string.tool_ui_code_execution
    "image_generation" -> R.string.setting_page_built_in_tools_image_generation
    else -> null
}

@Composable
internal fun serverToolActionTitle(tool: UIMessagePart.ServerTool): String =
    stringResource(serverToolActionRes(tool.toolName) ?: R.string.chat_message_tool_call_title)

private fun serverToolQuery(tool: UIMessagePart.ServerTool): String? {
    val action = serverToolActionRes(tool.toolName)
    // 不从任意服务端工具的入参推断正文。搜索接口可能传单条 query 或 queries 数组。
    if (tool.status != ServerToolStatus.COMPLETED ||
        (action != R.string.tool_ui_search_web_default && action != R.string.tool_ui_file_search)
    ) return null
    val queries = tool.input?.jsonObjectOrNull?.get("queries") as? JsonArray
    return safeAgentLabel(tool.input.getStringContent("query") ?: (queries?.firstOrNull() as? JsonPrimitive)?.contentOrNull)
}

private fun serverToolUnknownName(tool: UIMessagePart.ServerTool): String? {
    if (serverToolActionRes(tool.toolName) != null || tool.toolName.isBlank()) return null
    return ToolUIRegistry.displayToolName(tool.toolName)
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
private fun streamingToolTitle(
    tool: UIMessagePart.Tool,
    assistant: Assistant?,
    truncateLabel: Boolean,
): String {
    val title = rememberMcpServer(tool.toolName, assistant)?.toolDisplayName(tool.toolName)
        ?: ToolUIRegistry.genericTitle(tool.toolName)
    return if (truncateLabel) truncateToolProgressLabel(title) else title
}

@Composable
internal fun streamingToolArgumentsLabel(
    tool: UIMessagePart.Tool,
    assistant: Assistant?,
    truncateLabel: Boolean,
): String {
    val count = tool.streamingInputChars ?: 0
    return listOfNotNull(
        streamingToolTitle(tool, assistant, truncateLabel),
        stringResource(R.string.tool_status_argument_progress),
        if (count > 0) stringResource(R.string.ex_agent_character_count, count) else null,
    ).joinToString(" · ")
}

@Composable
private fun ChainOfThoughtScope.StreamingToolArgumentsStep(
    tool: UIMessagePart.Tool,
    assistant: Assistant?,
) {
    val label = streamingToolTitle(tool, assistant, truncateLabel = style == ChainOfThoughtStyle.TEXT)
    val count = tool.streamingInputChars ?: 0
    ChainOfThoughtStep(
        icon = { DotLoading(size = 10.dp) },
        label = {
            Column {
                Text(
                    text = label,
                    style = stepLabelTextStyle,
                    color = stepLabelColor(),
                    maxLines = stepLabelMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.tool_status_argument_progress),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.shimmer(isLoading = true),
                )
            }
        },
        extra = if (count > 0) {
            {
                Text(
                    text = stringResource(R.string.ex_agent_character_count, count),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = stepLabelColor(),
                    maxLines = 1,
                )
            }
        } else null,
    )
}

@Composable
fun ChainOfThoughtScope.ChatMessageToolStep(
    tool: UIMessagePart.Tool,
    loading: Boolean = false,
    assistant: Assistant? = null,
    inheritedContext: ToolContextScope? = null,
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
    val isPending = tool.isPending
    val isDenied = tool.approvalState is ToolApprovalState.Denied
    val shellResult = if (tool.toolName == "workspace_shell") shellSucceeded(outputJson) else true
    val hasToolError = isDenied || shellResult == false ||
        outputJson?.jsonObjectOrNull?.get("error").let { it != null && it !is JsonNull }
    val failed = hasToolError || context.memoryRead?.allMissing == true
    val isAutoApproved = tool.approvalState is ToolApprovalState.AutoApproved
    // 自动审核没有放行的理由，帮助用户判断要不要批准
    val pendingReason = (tool.approvalState as? ToolApprovalState.Pending)?.reason?.takeIf { isPending }.orEmpty()
    val images = tool.output.filterIsInstance<UIMessagePart.Image>()
    val duration = rememberToolDuration(tool, isExecuting)

    val baseTitle = renderer.title(context, inheritedContext = null)
    val showRendererSummary = renderer.hasSummary(context)
    // 摘要由注册的渲染器决定; 图片输出与拒绝原因为所有工具通用
    val hasExtraContent = showRendererSummary || isDenied || pendingReason.isNotEmpty() || images.isNotEmpty()
    ControlledChainOfThoughtStep(
        expanded = hasExtraContent,
        onExpandedChange = null,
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
                maxLines = stepLabelMaxLines,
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
                if (isAutoApproved || completedDuration != null || completionStatus != null) {
                    {
                        ToolCompletedExtra(
                            duration = completedDuration,
                            status = completionStatus,
                            autoApproved = isAutoApproved,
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
                    if (pendingReason.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                R.string.chat_message_tool_review_reason,
                                redactFreeTextSecrets(pendingReason),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (isDenied) {
                        val reason = redactFreeTextSecrets((tool.approvalState as ToolApprovalState.Denied).reason)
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
                (tool.approvalState as? ToolApprovalState.AutoApproved)?.let { AutoApprovalBanner(reason = it.reason) }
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

/** 工具详情顶部的提示：这个调用没有经过用户，由自动审核放行 */
@Composable
private fun AutoApprovalBanner(reason: String) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = HugeIcons.SecurityCheck,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.chat_message_tool_auto_approved),
                    style = MaterialTheme.typography.labelLarge,
                )
                if (reason.isNotBlank()) {
                    Text(text = redactFreeTextSecrets(reason), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun CompactToolEditPreview(preview: ToolCompactEditPreview, maxChangeLines: Int = 2) {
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
                maxLines = maxChangeLines,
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

private const val MAX_INLINE_READ_ITEMS = 4

/**
 * 连续成功的同一安全设置只读工具分组行：
 * 卡片样式默认展开以直接呈现分段子项，文本样式默认折叠；点击任意子项可打开该次调用的完整详情 BottomSheet。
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
    var expanded by remember(groupKey, style) { mutableStateOf(style == ChainOfThoughtStyle.CARD) }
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
            val contexts = remember(itemContexts) { itemContexts.map { it.second } }
            val groupAction = renderer.groupHeaderTitle(contexts) ?: ToolUIRegistry.genericTitle(toolName)
            Text(
                text = stringResource(R.string.ex_agent_read_group, groupAction, tools.size),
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
                var showAll by remember(groupKey) { mutableStateOf(false) }
                val overflow = itemContexts.size - MAX_INLINE_READ_ITEMS
                val visible = if (showAll || overflow <= 0) itemContexts else itemContexts.subList(0, MAX_INLINE_READ_ITEMS)
                visible.fastForEachIndexed { index, (itemKey, itemContext, itemDuration) ->
                    val itemTitle = renderer.groupItemTitle(itemContext)
                    val hasItemSummary = renderer.hasGroupItemSummary(itemContext)
                    ToolSegmentedItemSurface(
                        index = index,
                        count = visible.size,
                        onClick = { selectedToolKey = itemKey },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                if (itemTitle != null) {
                                    ToolTargetLine(target = itemTitle, maxLines = 2)
                                } else if (hasItemSummary) {
                                    renderer.GroupItemSummary(itemContext)
                                } else {
                                    Text(
                                        text = renderer.title(itemContext),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontWeight = FontWeight.Medium,
                                            lineBreak = LineBreak.Heading,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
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
                        if (itemTitle != null && hasItemSummary) {
                            renderer.GroupItemSummary(itemContext)
                        }
                    }
                }
                if (overflow > 0) {
                    ToolExpandToggleRow(
                        expanded = showAll,
                        moreText = stringResource(R.string.chain_of_thought_show_more_steps, overflow),
                        onToggle = { showAll = !showAll },
                    )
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
                text = if (questions.size <= 1) {
                    stringResource(R.string.assistant_page_local_tools_ask_user_title)
                } else {
                    stringResource(R.string.chat_message_tool_ask_questions, questions.size)
                },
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
    autoApproved: Boolean = false,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (autoApproved) {
            Icon(
                imageVector = HugeIcons.SecurityCheck,
                contentDescription = stringResource(R.string.chat_message_tool_auto_approved),
                modifier = Modifier.size(14.dp),
                tint = stepIconTint(),
            )
        }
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
