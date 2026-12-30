package me.rerere.rikkahub.ui.components.message.tools

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineBreak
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
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.enhancement.settingsagent.STALE_TOOL_APPROVAL_CODE
import me.rerere.rikkahub.enhancement.settingsagent.STALE_TOOL_APPROVAL_MESSAGE
import me.rerere.rikkahub.enhancement.settingsagent.ToolErrorBanner
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextInJson
import me.rerere.rikkahub.data.ai.mcp.findByMcpToolName
import me.rerere.rikkahub.data.ai.tools.CONVERSATION_READ_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.MemoryToolNames
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.stripMcpToolPrefix
import me.rerere.rikkahub.enhancement.context.ReadHistoryMessageToolUI
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolUI
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.animateSheetContentHeight
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.modifier.maxHeightFraction
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.components.FormItem
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontWeight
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
 * 卡片样式下，前序可见工具步骤已展示的上下文目标身份。
 * 仅用于连续可见卡片省略重复上下文名；审批、失败、详情页、文本样式与折叠后首条可见调用不使用省略。
 */
sealed interface ToolContextScope {
    data class Workspace(val key: String, val displayName: String) : ToolContextScope

    data class LorebookBook(val bookKey: String, val bookName: String) : ToolContextScope

    data class LorebookEntry(
        val bookKey: String?,
        val entryKey: String,
        val entryName: String,
    ) : ToolContextScope

    data class Extension(
        val id: String?,
        val displayName: String,
        val hasExplicitName: Boolean,
    ) : ToolContextScope {
        fun matchesInherited(inherited: ToolContextScope?): Boolean {
            val prev = inherited as? Extension ?: return false
            if (id != null && prev.id != null && id != prev.id) return false
            return if (hasExplicitName) {
                prev.displayName == displayName
            } else {
                (id != null && prev.id == id) || prev.displayName == displayName
            }
        }
    }

    data class Skill(
        val skillName: String,
        val fileName: String? = null,
        val server: String? = null,
    ) : ToolContextScope

    data class SettingsEntity(
        val collection: String,
        val entityKey: String,
        val displayName: String,
    ) : ToolContextScope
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

    /** 解析上下文身份时是否需要读取工具输出 JSON；默认 false 以避免反复解析大输出 */
    fun needsOutputForContextScope(arguments: JsonElement): Boolean = false

    /** 当前步骤在卡片标题中承载的上下文身份；返回 null 表示不延续并中断前序上下文 */
    fun contextScope(context: ToolUIContext, settings: Settings? = null): ToolContextScope? = null

    /** 折叠步骤的图标 */
    fun icon(context: ToolUIContext): ImageVector = HugeIcons.Tools

    /** 折叠步骤的标题（仅展示工具调用动作、必要种类或批量数量） */
    @Composable
    fun title(context: ToolUIContext): String =
        stringResource(R.string.chat_message_tool_call_title)

    /** 卡片样式下可承接前序可见上下文的标题；默认与 [title] 一致 */
    @Composable
    fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String = title(context)

    /** 连续安全只读分组的组标题动作部分；返回 null 时回退到 genericTitle */
    @Composable
    fun groupHeaderTitle(contexts: List<ToolUIContext>): String? = null

    /** 连续安全只读分组中单个子项的结构化目标标题（不含重复工具动作名） */
    @Composable
    fun groupItemTitle(context: ToolUIContext): ToolTargetLabel? = null

    /** 连续安全只读分组中单个子项是否有除 [groupItemTitle] 外的正文摘要 */
    fun hasGroupItemSummary(context: ToolUIContext): Boolean = hasSummary(context)

    /** 连续安全只读分组中单个子项的正文摘要；默认复用 [Summary] */
    @Composable
    fun GroupItemSummary(context: ToolUIContext) {
        Summary(context)
    }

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

    override fun icon(context: ToolUIContext): ImageVector =
        if (context.tool.toolName.startsWith("ext__")) HugeIcons.Code else HugeIcons.Tools

    @Composable
    override fun title(context: ToolUIContext): String {
        val name = context.tool.toolName
        return ToolUIRegistry.genericTitleRes(name)?.let { stringResource(it) }
            ?: stringResource(R.string.chat_message_tool_call_title)
    }

    override fun hasSummary(context: ToolUIContext): Boolean {
        val name = context.tool.toolName
        return staleToolApprovalMessage(context.content) != null ||
            (ToolUIRegistry.genericTitleRes(name) == null && name.isNotBlank())
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        val staleError = staleToolApprovalMessage(context.content)
        val name = context.tool.toolName
        val showIdentity = ToolUIRegistry.genericTitleRes(name) == null && name.isNotBlank()
        if (!showIdentity && staleError == null) return
        if (!showIdentity) {
            if (staleError != null) ToolErrorBanner(staleError)
            return
        }
        val servers = LocalSettings.current.mcpServers
        val preferredIds = context.assistant?.mcpServers.orEmpty()
        val mcpServer = remember(servers, name, preferredIds) {
            servers.findByMcpToolName(name, preferredIds)
        }
        val identity = remember(name, mcpServer) {
            parseDynamicToolIdentity(name, mcpServer)
        }

        if (context.tool.isPending) {
            // 审批必须保留真实原名与来源在内容区且不截断，不能被服务器自定义标题代替。
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val sourcePrefix = when (identity.kind) {
                    DynamicToolSourceKind.MCP -> stringResource(R.string.ex_agent_path_mcp_servers)
                    DynamicToolSourceKind.EXTENSION -> stringResource(R.string.ex_agent_path_enabled_extension_ids)
                    DynamicToolSourceKind.GENERIC -> null
                }
                if (sourcePrefix != null) {
                    ToolTargetLine(
                        target = ToolTargetLabel(primary = sourcePrefix, secondary = identity.sourceName),
                        maxLines = Int.MAX_VALUE,
                    )
                }
                Text(
                    text = identity.rawName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = Int.MAX_VALUE,
                )
            }
            return
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolTargetLine(
                target = ToolTargetLabel(
                    primary = identity.displayName,
                    secondary = identity.sourceName,
                    monospacePrimary = identity.kind != DynamicToolSourceKind.MCP || mcpServer == null,
                ),
                maxLines = 2,
            )
            if (staleError != null) {
                ToolErrorBanner(staleError)
            }
        }
    }

    // 审批和详情保留来源，非审批状态省略 MCP 服务器或扩展前缀。
    @Composable
    override fun compactTitle(context: ToolUIContext): String = title(context)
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
        ReadDocumentToolUI,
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
    showToolName: Boolean = false,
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
                style = MaterialTheme.typography.titleMediumEmphasized.copy(lineBreak = LineBreak.Heading),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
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

internal fun staleToolApprovalMessage(content: JsonElement?): String? =
    if (content?.getStringContent("code") == STALE_TOOL_APPROVAL_CODE) STALE_TOOL_APPROVAL_MESSAGE else null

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
        if (renderer === DefaultToolUIRenderer &&
            ToolUIRegistry.genericTitleRes(context.tool.toolName) == null &&
            context.tool.toolName.isNotBlank()
        ) {
            val servers = LocalSettings.current.mcpServers
            val preferredIds = context.assistant?.mcpServers.orEmpty()
            val mcpServer = remember(servers, context.tool.toolName, preferredIds) {
                servers.findByMcpToolName(context.tool.toolName, preferredIds)
            }
            val identity = remember(context.tool.toolName, mcpServer) {
                parseDynamicToolIdentity(context.tool.toolName, mcpServer)
            }
            if (identity.kind != DynamicToolSourceKind.GENERIC || context.tool.isPending) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val sourcePrefix = when (identity.kind) {
                            DynamicToolSourceKind.MCP -> stringResource(R.string.ex_agent_path_mcp_servers)
                            DynamicToolSourceKind.EXTENSION -> stringResource(R.string.ex_agent_path_enabled_extension_ids)
                            DynamicToolSourceKind.GENERIC -> null
                        }
                        if (sourcePrefix != null) {
                            ToolTargetLine(
                                target = ToolTargetLabel(primary = sourcePrefix, secondary = identity.sourceName),
                                maxLines = Int.MAX_VALUE,
                            )
                        }
                        if (!context.tool.isPending && identity.displayName != identity.rawName) {
                            Text(
                                text = identity.displayName,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = identity.rawName,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = Int.MAX_VALUE,
                        )
                    }
                }
            }
        }
        staleToolApprovalMessage(context.content)?.let { staleError ->
            ToolErrorBanner(staleError)
        }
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
            val displayArguments = remember(renderer, context.arguments) {
                if (renderer === TextToSpeechToolUI) redactFreeTextInJson(context.arguments) else context.arguments
            }
            HighlightCodeBlock(
                code = JsonInstantPretty.encodeToString(displayArguments),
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
