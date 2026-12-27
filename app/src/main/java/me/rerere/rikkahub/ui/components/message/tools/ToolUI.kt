package me.rerere.rikkahub.ui.components.message.tools

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.ui.UIMessagePart
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.CONVERSATION_READ_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.MemoryToolNames
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.stripMcpToolPrefix
import me.rerere.rikkahub.enhancement.context.ReadHistoryMessageToolUI
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolUI
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.animateSheetContentHeight
import me.rerere.rikkahub.ui.modifier.maxHeightFraction
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.components.FormItem
import java.text.NumberFormat
import java.util.Locale

/**
 * 工具调用的渲染上下文, 预解析好工具入参与输出, 避免各渲染器重复解析
 */
data class ToolUIContext(
    val tool: UIMessagePart.Tool,
    /** 工具入参 ([UIMessagePart.Tool.input] 的 JSON 解析结果) */
    val arguments: JsonElement,
    /** 输出文本部件解析出的 JSON, 工具未执行时为 null */
    val content: JsonElement?,
    /** 该工具调用是否在生成中 */
    val loading: Boolean,
    /** 发起该工具调用的助手, 拿不到时为 null */
    val assistant: Assistant? = null,
) {
    internal val memoryRead = if (tool.toolName == MemoryToolNames.READ && tool.isExecuted) {
        val result = content?.jsonObjectOrNull
        val files = result?.get("files") as? JsonArray
        val missing = result?.get("not_found") as? JsonArray
        if (files != null || !missing.isNullOrEmpty()) {
            MemoryReadResult(
                found = files.orEmpty().mapNotNull { it.getStringContent("path") },
                missing = missing.orEmpty().mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull },
            )
        } else {
            null
        }
    } else {
        null
    }
}

internal data class MemoryReadResult(val found: List<String>, val missing: List<String>) {
    val allMissing: Boolean get() = found.isEmpty() && missing.isNotEmpty()
}

/** 卡片样式下成功完成编辑工具的紧凑预览，支持文本差异或按操作顺序列出的字段变化。 */
data class ToolCompactEditPreview(
    val target: String? = null,
    val removedLine: String? = null,
    val addedLine: String? = null,
    val changes: List<AnnotatedString> = emptyList(),
    val overflow: String? = null,
) {
    val hasDiff: Boolean get() = removedLine != null || addedLine != null
    val isEmpty: Boolean get() = target == null && !hasDiff && changes.isEmpty()
}

/**
 * 单个工具的 UI 渲染器
 *
 * 在 [ToolUIRegistry] 注册后, 聊天消息中对应的工具调用将使用该渲染器展示;
 * 未注册的工具 fallback 到接口的默认实现 (通用标题/图标 + JSON 详情)
 */
interface ToolUIRenderer {
    /** 渲染器对应的工具名 */
    val toolName: String

    /**
     * 不依赖入参的通用工具名称资源，用于参数流式生成、通知和悬浮窗等场景。
     * 返回 null 时由 [ToolUIRegistry.displayToolName] 回退为去掉 MCP 前缀的工具名。
     */
    @get:StringRes
    val genericTitleRes: Int?
        get() = null

    /** 折叠步骤的图标 */
    fun icon(context: ToolUIContext): ImageVector = HugeIcons.Tools

    /** 折叠步骤的标题 */
    @Composable
    fun title(context: ToolUIContext): String =
        stringResource(R.string.chat_message_tool_call_generic, context.tool.toolName)

    /** 卡片样式下成功完成单行展示的精简标题；完整详情页标题仍使用 [title] */
    @Composable
    fun compactTitle(context: ToolUIContext): String = title(context)

    /**
     * 卡片样式下成功完成编辑工具的可选紧凑预览（目标名称 + 首处变更对比）。
     * 默认返回 null，保持原单行卡片展示。
     */
    @Composable
    fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? = null

    /** 步骤展开时是否显示内联摘要 */
    fun hasSummary(context: ToolUIContext): Boolean = false

    /** 步骤展开时的内联摘要 */
    @Composable
    fun Summary(context: ToolUIContext) {
    }

    /** 点击步骤后的详情, 渲染在 BottomSheet 内 */
    @Composable
    fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        DefaultToolPreview(context = context)
    }
}

/** 仅拼接已筛选的显示名与统计数据，原始参数留在详情里。 */
internal fun toolRowTitle(action: String, vararg parts: String?): String =
    (listOf(action) + parts.filterNotNull()).filter { it.isNotBlank() }.distinct().joinToString(" · ")

@Composable
internal fun textLengthTitle(action: String, text: String?): String =
    toolRowTitle(action, text?.let { stringResource(R.string.ex_agent_character_count, it.codePointCount(0, it.length)) })

private object DefaultToolUIRenderer : ToolUIRenderer {
    override val toolName: String get() = ""

    @Composable
    override fun title(context: ToolUIContext): String {
        val name = context.tool.toolName
        return ToolUIRegistry.genericTitleRes(name)?.let { stringResource(it) }
            ?: stringResource(R.string.chat_message_tool_call_generic, name)
    }

    // 审批和详情保留来源，只有已完成的紧凑行可以省略 MCP 服务器或扩展前缀。
    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val name = context.tool.toolName
        return if ("__" in name) {
            stringResource(R.string.chat_message_tool_call_generic, ToolUIRegistry.displayToolName(name))
        } else {
            title(context)
        }
    }
}

/**
 * 工具 UI 渲染器注册表, 为新工具定制渲染时在 [renderers] 中注册即可
 */
object ToolUIRegistry {
    private val renderers: Map<String, ToolUIRenderer> = listOf(
        SearchWebToolUI,
        ScrapeWebToolUI,
        GetTimeInfoToolUI,
        ClipboardToolUI,
        TextToSpeechToolUI,
        GetScreenTimeToolUI,
        CalendarQueryToolUI,
        CalendarCreateToolUI,
        ChartDisplayToolUI,
        UseSkillToolUI,
        SaveSkillToolUI,
        PresentWorkspaceFileToolUI,
        RecentChatsToolUI,
        ConversationSearchToolUI,
        EditFileToolUI,
        ReadFileToolUI,
        WriteFileToolUI,
        ShellToolUI,
        PhoneUseToolUI,
        ReadHistoryMessageToolUI,
    ).plus(MemoryFileToolUI.all).plus(SettingsAgentToolUI.all).associateBy { it.toolName }

    /** 查找工具对应的渲染器, 未注册时返回默认渲染器 */
    fun resolve(toolName: String): ToolUIRenderer = renderers[toolName] ?: DefaultToolUIRenderer

    /** 去掉 MCP 服务器前缀，供未注册工具与通用展示回退使用 */
    fun displayToolName(toolName: String): String = stripMcpToolPrefix(toolName)

    /** 查找不依赖入参的本地化通用名称资源 ID（含 ask_user 等特殊工具）；未注册工具返回 null */
    @StringRes
    fun genericTitleRes(toolName: String): Int? = when (toolName) {
        ASK_USER_TOOL_NAME -> R.string.assistant_page_local_tools_ask_user_title
        CONVERSATION_READ_TOOL_NAME -> R.string.tool_ui_conversation_read
        "workspace_shell_output" -> R.string.tool_ui_shell_output
        "workspace_shell_kill" -> R.string.tool_ui_shell_kill
        "eval_javascript" -> R.string.assistant_page_local_tools_javascript_engine_title
        else -> renderers[toolName]?.genericTitleRes
    }

    /** 在 Compose 中获取不依赖入参的本地化通用工具名称，不解析入参 JSON */
    @Composable
    fun genericTitle(toolName: String): String {
        val res = genericTitleRes(toolName)
        return if (res != null) stringResource(res) else displayToolName(toolName)
    }

    /** 在非 Compose 场景（如系统通知）中获取不依赖入参的本地化通用工具名称 */
    fun genericTitle(context: Context, toolName: String): String {
        val res = genericTitleRes(toolName)
        return if (res != null) context.getString(res) else displayToolName(toolName)
    }
}

private const val STREAMING_TOOL_LABEL_MAX_CHARS = 32

/** 按区域设置格式化工具流式参数字符数（例如 8326 -> "8,326"，0 -> "0"） */
internal fun formatToolInputCharCount(chars: Int, locale: Locale = Locale.getDefault()): String =
    NumberFormat.getIntegerInstance(locale).format(chars.coerceAtLeast(0))

/** 单行展示时裁剪过长的工具名（例如超长 MCP 工具名），避免挤压末尾字符数 */
internal fun truncateToolProgressLabel(
    label: String,
    maxChars: Int = STREAMING_TOOL_LABEL_MAX_CHARS,
): String = if (label.length > maxChars) label.take(maxChars) + "…" else label

/** 在 Compose 中格式化流式参数进度文案，例如“正在生成参数 · 写入文件 · 8,326 字符” */
@Composable
internal fun formatGeneratingToolArguments(
    toolName: String,
    inputChars: Int,
    truncateLabel: Boolean = false,
): String {
    val rawLabel = ToolUIRegistry.genericTitle(toolName)
    val label = if (truncateLabel) truncateToolProgressLabel(rawLabel) else rawLabel
    return stringResource(
        R.string.tool_status_generating_arguments,
        label,
        formatToolInputCharCount(inputChars),
    )
}

/** 在非 Compose 场景中格式化流式参数进度文案 */
internal fun formatGeneratingToolArguments(
    context: Context,
    toolName: String,
    inputChars: Int,
): String = context.getString(
    R.string.tool_status_generating_arguments,
    ToolUIRegistry.genericTitle(context, toolName),
    formatToolInputCharCount(inputChars),
)

@Composable
internal fun Modifier.toolDetailSize(): Modifier =
    fillMaxWidth().maxHeightFraction(0.8f).animateSheetContentHeight()

@Composable
internal fun ToolDetailHeader(
    renderer: ToolUIRenderer,
    context: ToolUIContext,
    title: String = renderer.title(context),
    showToolName: Boolean = true,
    actions: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CardGroupIcon(
            icon = renderer.icon(context),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (showToolName) {
                Text(
                    text = context.tool.toolName,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        actions?.invoke()
    }
}

internal fun JsonElement?.getStringContent(key: String): String? =
    this?.jsonObjectOrNull?.get(key)?.jsonPrimitiveOrNull?.contentOrNull

/**
 * 默认工具详情: 入参与输出的 JSON 高亮展示
 *
 * @param headerActions 标题栏右侧的附加操作区
 */
@Composable
fun DefaultToolPreview(
    context: ToolUIContext,
    headerActions: (@Composable () -> Unit)? = null,
) {
    val renderer = ToolUIRegistry.resolve(context.tool.toolName)
    Column(
        modifier = Modifier
            .toolDetailSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ToolDetailHeader(renderer, context, showToolName = false, actions = headerActions)
        // 这两类工具的文件跳转和语音重播操作原来只在行内摘要中提供。
        if (context.tool.isExecuted) {
            when (renderer) {
                is MemoryFileToolUI -> renderer.FileLinks(context, showAll = true)
                TextToSpeechToolUI -> if (renderer.hasSummary(context)) renderer.Summary(context)
            }
        }
        FormItem(
            label = {
                Text(stringResource(R.string.chat_message_tool_call_label, context.tool.toolName))
            }
        ) {
            HighlightCodeBlock(
                code = JsonInstantPretty.encodeToString(context.arguments),
                language = "json",
                style = TextStyle(fontSize = 10.sp, lineHeight = 12.sp)
            )
        }
        if (context.tool.output.isNotEmpty()) {
            FormItem(
                label = {
                    Text(stringResource(R.string.chat_message_tool_call_result))
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    context.tool.output.fastForEach { part ->
                        when (part) {
                            is UIMessagePart.Text -> HighlightCodeBlock(
                                code = runCatching {
                                    JsonInstantPretty.encodeToString(
                                        JsonInstant.parseToJsonElement(part.text)
                                    )
                                }.getOrElse { part.text },
                                language = "json",
                                style = TextStyle(fontSize = 10.sp, lineHeight = 12.sp)
                            )

                            is UIMessagePart.Image -> ZoomableAsyncImage(
                                model = part.url,
                                contentDescription = null,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            else -> {}
                        }
                    }
                }
            }
        }
    }
}
